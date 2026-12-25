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
                const std::string& catalogue, const std::string& boundaryPath = {}, bool swipeOnly = false)
        : model_(nullptr, llama_model_free), context_(nullptr, llama_free),
          wordBoundary_(!boundaryPath.empty()),
          batched_(swipeOnly || wordBoundary_ || std::ifstream(catalogue + ".batched").good()) {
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
        // Swipe candidates already come from the decoder. The exercise process
        // does not need the typed-prefix catalogue or its expanded token index.
        if (!swipeOnly) catalogue_ = std::make_unique<govorun::PrefixCatalogue>(catalogue, vocabularySize_);
    }

    bool warmHistory(const std::string& text) {
        if (!batched_ || wordBoundary_ || text.empty()) return false;
        return prepareHistory(text);
    }

    std::vector<govorun::CandidateScore> suggest(const std::string& text, const std::string& prefix,
                                                 uint32_t placeCases, govorun::PrefixSearch::Deadline deadline) {
        auto history = encode(text);
        if (!catalogue_ || history.empty()) return {};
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

    // Compare complete spellings on the prefix worker, sharing its existing history cache.
    // Incomplete search results must never count as evidence against a longer spelling.
    double swipeMargin(const std::string& text, const std::string& first, const std::string& second) {
        if (!batched_ || wordBoundary_ || text.empty() || first.empty() || second.empty()) return NAN;
        auto history = encode(text);
        auto a = tokenizer_.EncodeAsIds(first + " ");
        auto b = tokenizer_.EncodeAsIds(second + " ");
        if (a.empty() || b.empty() || a == b || a.size() + b.size() > 12) return NAN;
        const std::array<govorun::WordPath, 2> paths = {{
            {first, a.data(), static_cast<uint32_t>(a.size())},
            {second, b.data(), static_cast<uint32_t>(b.size())}
        }};
        govorun::PrefixSearch search(context_.get(), vocabularySize_, paths.size(), a.size() + b.size(), batchWidth);
        auto scores = search.rank(history, paths.begin(), paths.end(), "", 0, &prefill_);
        if (scores.size() != paths.size()) return NAN;
        const double margin = scores[0].logProbability - scores[1].logProbability;
        return scores[0].word == second ? margin : -margin;
    }

    // Rank complete words together against the same three-word prefix.
    // Reject partial output so a token budget never favors shorter words.
    // The full word pass shares the prefix. Compare each opening token with
    // the same token at a neutral sentence start, so frequent prefixes don't
    // automatically win. Only this model's neutral logits survive across texts.
    std::vector<double> swipeStarts(const std::string& text, const std::string& options) {
        if (!batched_ || wordBoundary_ || text.empty() || text.size() > 1024 ||
            options.empty() || options.size() > 2048) return {};
        std::vector<llama_token> first;
        for (size_t pos = 0; pos <= options.size();) {
            const auto tab = options.find('\t', pos);
            if (pos == tab || pos == options.size() || first.size() == 18) return {};
            const auto tokens = tokenizer_.EncodeAsIds(options.substr(pos, tab - pos) + " ");
            if (tokens.empty() || tokens.size() > 16 || tokens.front() < 0 ||
                tokens.front() >= vocabularySize_) return {};
            first.push_back(tokens.front());
            if (tab == std::string::npos) break;
            pos = tab + 1;
        }
        if (first.size() < 2) return {};
        auto normalizer = [](const std::vector<float>& logits) {
            const double peak = *std::max_element(logits.begin(), logits.end());
            double total = 0.0;
            for (float v : logits) total += std::exp(v - peak);
            return peak + std::log(total);
        };
        if (startLogits_.empty()) {
            if (!prepareHistory({}) || prefill_.logits.size() != static_cast<size_t>(vocabularySize_)) return {};
            startNormalizer_ = normalizer(prefill_.logits);
            if (!std::isfinite(startNormalizer_)) return {};
            prefill_.valid = false;
            startLogits_.swap(prefill_.logits);
        }
        if (!prepareHistory(text) || prefill_.logits.size() != startLogits_.size()) return {};
        const double delta = normalizer(prefill_.logits) - startNormalizer_;
        std::vector<double> hints;
        hints.reserve(first.size());
        for (const auto token : first) {
            const double gain = static_cast<double>(prefill_.logits[token]) - startLogits_[token] - delta;
            if (!std::isfinite(gain)) return {};
            hints.push_back(gain);
        }
        return hints;
    }

    std::vector<double> swipeScores(const std::string& text, const std::string& options) {
        if (!batched_ || wordBoundary_ || text.empty() || text.size() > 1024 || options.size() > 512) return {};
        std::vector<std::string> words;
        for (size_t pos = 0; pos <= options.size();) {
            const size_t tab = options.find('\t', pos);
            auto piece = options.substr(pos, tab - pos);
            if (piece.empty() || std::find(words.begin(), words.end(), piece) != words.end()) return {};
            words.push_back(std::move(piece));
            if (tab == std::string::npos) break;
            pos = tab + 1;
        }
        if (words.size() < 2 || words.size() > 7) return {};
        std::vector<std::vector<llama_token>> tokens;
        std::vector<govorun::WordPath> paths;
        tokens.reserve(words.size());
        paths.reserve(words.size());
        size_t total = 0;
        for (const auto& word : words) {
            tokens.emplace_back(tokenizer_.EncodeAsIds(word + " "));
            const auto& ids = tokens.back();
            if (ids.empty() || ids.size() > 16) return {};
            paths.push_back({word, ids.data(), static_cast<uint32_t>(ids.size())});
            total += ids.size();
        }
        if (total > decodeLimit) return {};
        auto history = encode(text);
        if (history.empty()) return {};
        govorun::PrefixSearch search(context_.get(), vocabularySize_, paths.size(), total, batchWidth);
        auto scores = search.rank(history, paths.begin(), paths.end(), "", 0, &prefill_);
        if (scores.size() != paths.size()) return {};
        std::vector<double> result(words.size(), NAN);
        for (const auto& score : scores) {
            auto i = std::find(words.begin(), words.end(), score.word);
            if (i == words.end() || !std::isfinite(score.logProbability)) return {};
            auto& target = result[i - words.begin()];
            if (!std::isnan(target)) return {};
            target = score.logProbability;
        }
        return result;
    }

    void attachGrammar(const std::string& path) {
        grammar_ = std::make_unique<govorun::MorphContext>(path);
    }

private:
    bool prepareHistory(const std::string& text) {
        auto history = encode(text);
        govorun::PrefixSearch search(context_.get(), vocabularySize_, batchedResultLimit, decodeLimit, batchWidth);
        search.warmHistory(history, prefill_);
        return prefill_.valid && prefill_.history == history;
    }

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
    std::vector<float> startLogits_;
    double startNormalizer_ = 0.0;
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
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_openSwipe(
        JNIEnv* env, jclass, jbyteArray modelPath, jbyteArray tokenizerPath, jbyteArray libraryPath) {
    try {
        return reinterpret_cast<jlong>(new PrefixModel(readUtf8(env, modelPath),
            readUtf8(env, tokenizerPath), readUtf8(env, libraryPath), {}, {}, true));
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

extern "C" JNIEXPORT jdouble JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_swipeMargin(
        JNIEnv* env, jclass, jlong model, jbyteArray history, jbyteArray first, jbyteArray second) {
    if (!model || !history || !first || !second) return NAN;
    try {
        return reinterpret_cast<PrefixModel*>(model)->swipeMargin(
            readUtf8(env, history), readUtf8(env, first), readUtf8(env, second));
    } catch (const std::exception&) {
        return NAN;
    }
}

static jdoubleArray swipeResults(
        JNIEnv* env, jlong model, jbyteArray history, jbyteArray candidates, bool starts) {
    if (!model || !history || !candidates) return nullptr;
    try {
        auto* engine = reinterpret_cast<PrefixModel*>(model);
        const auto text = readUtf8(env, history);
        const auto words = readUtf8(env, candidates);
        const auto scores = starts ? engine->swipeStarts(text, words) : engine->swipeScores(text, words);
        if (scores.empty()) return nullptr;
        const auto count = static_cast<jsize>(scores.size());
        auto result = env->NewDoubleArray(count);
        if (result) env->SetDoubleArrayRegion(result, 0, count, scores.data());
        return result;
    } catch (const std::exception&) {
        return nullptr;
    }
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_swipeScores(
        JNIEnv* env, jclass, jlong model, jbyteArray history, jbyteArray candidates) {
    return swipeResults(env, model, history, candidates, false);
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_swipeStarts(
        JNIEnv* env, jclass, jlong model, jbyteArray history, jbyteArray candidates) {
    return swipeResults(env, model, history, candidates, true);
}

extern "C" JNIEXPORT void JNICALL
Java_ru_govorun_keyboard_suggestions_ContextualPrefixNative_close(JNIEnv*, jclass, jlong model) {
    delete reinterpret_cast<PrefixModel*>(model);
}
