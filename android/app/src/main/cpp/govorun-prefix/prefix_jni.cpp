#include "prefix_search.h"
#include "morph_context.h"
#include "sentencepiece_processor.h"

#include <fstream>
#include <mutex>
#include <optional>
#include <jni.h>

namespace {

constexpr size_t historyLimit = 60;
constexpr int contextLimit = 128;
constexpr size_t resultLimit = 8;
constexpr size_t batchedResultLimit = 16;
constexpr size_t batchWidth = 4;
constexpr size_t decodeLimit = 64;
constexpr size_t wordBoundaryHistoryLimit = 96;
constexpr int wordBoundaryContextLimit = 256;
constexpr size_t wordBoundaryResultLimit = 24;
constexpr size_t wordBoundaryDecodeLimit = 96;
constexpr size_t wordBoundaryBatchWidth = 8;

std::string readUtf8(JNIEnv* env, jbyteArray value) {
    if (!value) return {};
    std::string result(static_cast<size_t>(env->GetArrayLength(value)), '\0');
    env->GetByteArrayRegion(value, 0, static_cast<jsize>(result.size()),
                            reinterpret_cast<jbyte*>(result.data()));
    return result;
}

class PrefixModel {
public:
    PrefixModel(const std::string& path, const std::string& spmPath, const std::string& libDir,
                const std::string& catalogue, const std::string& boundaryPath = {})
        : model_(nullptr, llama_model_free), context_(nullptr, llama_free),
          wordBoundary_(!boundaryPath.empty()),
          batched_(wordBoundary_ || std::ifstream(catalogue + ".batched").good()) {
        static std::once_flag initialized;
        std::call_once(initialized, [&] {
            llama_log_set([](ggml_log_level, const char*, void*) {}, nullptr);
            ggml_backend_load_all_from_path(libDir.c_str());
            llama_backend_init();
        });
        if (!wordBoundary_ && !tokenizer_.Load(spmPath).ok()) throw std::runtime_error("SentencePiece model unavailable");
        auto modelParams = llama_model_default_params();
        modelParams.n_gpu_layers = 0;
        model_.reset(llama_model_load_from_file(path.c_str(), modelParams));
        if (!model_) throw std::runtime_error("Prefix model unavailable");
        vocab_ = llama_model_get_vocab(model_.get());
        vocabularySize_ = llama_vocab_n_tokens(vocab_);
        if (!wordBoundary_ && vocabularySize_ != tokenizer_.GetPieceSize()) {
            throw std::runtime_error("Mismatched vocabulary");
        }
        if (wordBoundary_) {
            std::ifstream boundaryFile(boundaryPath);
            std::string values;
            if (!std::getline(boundaryFile, values)) throw std::runtime_error("Word boundaries unavailable");
            boundaries_ = govorun::parseTokens(values, vocabularySize_);
        }
        auto params = llama_context_default_params();
        params.n_ctx = wordBoundary_ ? wordBoundaryContextLimit : contextLimit;
        params.n_batch = params.n_ctx;
        params.n_ubatch = params.n_ctx;
        if (batched_) {
            params.n_seq_max = (wordBoundary_ ? wordBoundaryDecodeLimit : decodeLimit) + 1;
            params.kv_unified = true;
        }
        params.n_threads = 1;
        params.n_threads_batch = 1;
        params.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_DISABLED;
        context_.reset(llama_init_from_model(model_.get(), params));
        if (!context_) throw std::runtime_error("Prefix context unavailable");
        catalogue_ = std::make_unique<govorun::PrefixCatalogue>(catalogue, vocabularySize_);
    }

    bool warmHistory(const std::string& text) {
        if (!batched_ || wordBoundary_ || text.empty()) return false;
        auto history = encode(text);
        govorun::PrefixSearch search(context_.get(), vocabularySize_, batchedResultLimit, decodeLimit, batchWidth);
        search.warmHistory(history, prefill_);
        return prefill_.valid && prefill_.history == history;
    }

    std::vector<govorun::CandidateScore> suggest(const std::string& text, const std::string& prefix,
                                                 uint32_t placeCases, govorun::PrefixSearch::Deadline deadline) {
        auto history = encode(text);
        if (history.empty()) return {};
        const auto [begin, end] = catalogue_->matching(prefix);
        const size_t limit = wordBoundary_ ? wordBoundaryResultLimit : (batched_ ? batchedResultLimit : resultLimit);
        const size_t budget = wordBoundary_ ? wordBoundaryDecodeLimit : decodeLimit;
        const size_t width = wordBoundary_ ? wordBoundaryBatchWidth : (batched_ ? batchWidth : 1);
        govorun::PrefixSearch search(context_.get(), vocabularySize_, limit, budget, width,
                                    wordBoundary_ ? &boundaries_ : nullptr, deadline);
        if (prefix.empty() && !nextWordPaths_) {
            nextWordPaths_.emplace(govorun::PrefixSearch::prepare(
                begin, end, prefix, wordBoundary_ ? 6 : contextLimit - historyLimit - 1));
        }
        auto ranked = prefix.empty() ? search.rank(history, *nextWordPaths_, &prefill_)
                                     : search.rank(history, begin, end, prefix, placeCases, &prefill_);
        if (grammar_ && ranked.size() > 1) {
            const auto context = grammar_->predict(text, prefix);
            if (std::all_of(context.begin(), context.end(), [](double value) { return std::isfinite(value); })) {
                for (auto& candidate : ranked) {
                    const double score = grammar_->adjustment(candidate.word, context);
                    if (std::isfinite(score)) candidate.logProbability += score;
                }
                std::sort(ranked.begin(), ranked.end(), govorun::better);
            }
        }
        return ranked;
    }

    void attachGrammar(const std::string& path) {
        grammar_ = std::make_unique<govorun::MorphContext>(path);
    }

private:
    std::vector<llama_token> encode(const std::string& text) const {
        if (wordBoundary_) {
            std::vector<llama_token> history(text.size() + 4);
            const auto count = llama_tokenize(vocab_, text.data(), static_cast<int32_t>(text.size()),
                history.data(), static_cast<int32_t>(history.size()), false, true);
            if (count < 1) return {};
            history.resize(static_cast<size_t>(count));
            if (history.size() > wordBoundaryHistoryLimit) {
                history.erase(history.begin(), history.end() - wordBoundaryHistoryLimit);
            }
            return history;
        }
        auto history = tokenizer_.EncodeAsIds(text + " ");
        if (history.size() > historyLimit) {
            history.erase(history.begin(), history.end() - historyLimit);
        }
        history.insert(history.begin(), tokenizer_.bos_id());
        return history;
    }

    sentencepiece::SentencePieceProcessor tokenizer_;
    std::unique_ptr<llama_model, decltype(&llama_model_free)> model_;
    std::unique_ptr<llama_context, decltype(&llama_free)> context_;
    std::unique_ptr<govorun::PrefixCatalogue> catalogue_;
    std::optional<govorun::PrefixSearch::Prepared> nextWordPaths_;
    govorun::PrefixSearch::Prefill prefill_;
    std::unique_ptr<govorun::MorphContext> grammar_;
    std::vector<llama_token> boundaries_;
    const llama_vocab* vocab_ = nullptr;
    bool wordBoundary_;
    bool batched_;
    int vocabularySize_ = 0;
};

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_open(
        JNIEnv* env, jclass, jbyteArray modelPath, jbyteArray tokenizerPath,
        jbyteArray libraryPath, jbyteArray cataloguePath) {
    try {
        return reinterpret_cast<jlong>(new PrefixModel(readUtf8(env, modelPath),
            readUtf8(env, tokenizerPath), readUtf8(env, libraryPath), readUtf8(env, cataloguePath)));
    } catch (const std::exception&) {
        return 0;
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_openWordBoundary(
        JNIEnv* env, jclass, jbyteArray modelPath, jbyteArray libraryPath,
        jbyteArray cataloguePath, jbyteArray boundaryPath) {
    try {
        return reinterpret_cast<jlong>(new PrefixModel(readUtf8(env, modelPath), {},
            readUtf8(env, libraryPath), readUtf8(env, cataloguePath), readUtf8(env, boundaryPath)));
    } catch (const std::exception&) {
        return 0;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_attachGrammar(
        JNIEnv* env, jclass, jlong model, jbyteArray grammarPath) {
    if (model == 0 || !grammarPath) return JNI_FALSE;
    try {
        reinterpret_cast<PrefixModel*>(model)->attachGrammar(readUtf8(env, grammarPath));
        return JNI_TRUE;
    } catch (const std::exception&) {
        return JNI_FALSE;
    }
}

static jobjectArray suggestWords(JNIEnv* env, jlong model, jbyteArray history, jbyteArray prefix,
                                 jint placeCases, jdoubleArray probabilities,
                                 govorun::PrefixSearch::Deadline deadline = govorun::PrefixSearch::Deadline::max()) {
    if (model == 0 || !history || !prefix) return nullptr;
    try {
        const auto results = reinterpret_cast<PrefixModel*>(model)->suggest(
            readUtf8(env, history), readUtf8(env, prefix), static_cast<uint32_t>(placeCases), deadline);
        if (probabilities) {
            if (env->GetArrayLength(probabilities) < static_cast<jsize>(results.size())) return nullptr;
            std::vector<jdouble> values;
            values.reserve(results.size());
            for (const auto& result : results) values.push_back(result.logProbability);
            if (!values.empty()) {
                env->SetDoubleArrayRegion(probabilities, 0, static_cast<jsize>(values.size()), values.data());
            }
        }
        jclass stringClass = env->FindClass("java/lang/String");
        if (!stringClass) return nullptr;
        auto out = env->NewObjectArray(static_cast<jsize>(results.size()), stringClass, nullptr);
        if (!out) return nullptr;
        for (size_t i = 0; i < results.size(); ++i) {
            const std::string word(results[i].word);
            auto value = env->NewStringUTF(word.c_str());
            if (!value) return nullptr;
            env->SetObjectArrayElement(out, static_cast<jsize>(i), value);
            env->DeleteLocalRef(value);
        }
        return out;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_warmHistory(
        JNIEnv* env, jclass, jlong model, jbyteArray history) {
    if (model == 0 || !history) return JNI_FALSE;
    try {
        return reinterpret_cast<PrefixModel*>(model)->warmHistory(readUtf8(env, history));
    } catch (const std::exception&) {
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_suggest(
        JNIEnv* env, jclass, jlong model, jbyteArray history, jbyteArray prefix, jint placeCases) {
    return suggestWords(env, model, history, prefix, placeCases, nullptr);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_suggestWithin(
        JNIEnv* env, jclass, jlong model, jbyteArray history, jbyteArray prefix, jint placeCases, jlong budgetMs) {
    if (budgetMs <= 0) return nullptr;
    const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(budgetMs);
    return suggestWords(env, model, history, prefix, placeCases, nullptr, deadline);
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_suggestScored(
        JNIEnv* env, jclass, jlong model, jbyteArray history, jbyteArray prefix, jint placeCases,
        jdoubleArray probabilities) {
    return suggestWords(env, model, history, prefix, placeCases, probabilities);
}

extern "C" JNIEXPORT void JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_close(JNIEnv*, jclass, jlong model) {
    delete reinterpret_cast<PrefixModel*>(model);
}
