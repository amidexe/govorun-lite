#ifndef GOVORUN_PREFIX_SEARCH_H
#define GOVORUN_PREFIX_SEARCH_H

#include "llama.h"

#include <algorithm>
#include <array>
#include <charconv>
#include <chrono>
#include <cmath>
#include <deque>
#include <fstream>
#include <limits>
#include <memory>
#include <queue>
#include <stdexcept>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

namespace govorun {

struct WordPath {
    std::string_view word;
    const llama_token* tokens;
    uint32_t tokenCount;
    uint32_t placeCases = 0;
};

inline std::vector<llama_token> parseTokens(std::string_view values, int vocabularySize) {
    std::vector<llama_token> out;
    while (!values.empty()) {
        const auto comma = values.find(',');
        const auto part = values.substr(0, comma);
        int value = 0;
        const auto res = std::from_chars(part.data(), part.data() + part.size(), value);
        if (part.empty() || res.ec != std::errc() || res.ptr != part.data() + part.size() ||
                value < 0 || value >= vocabularySize) {
            throw std::invalid_argument("Invalid token ID");
        }
        out.push_back(value);
        if (comma == std::string_view::npos) break;
        values.remove_prefix(comma + 1);
    }
    if (out.empty()) throw std::invalid_argument("Empty word path");
    return out;
}

class PrefixCatalogue {
public:
    PrefixCatalogue(const std::string& path, int vocabularySize) {
        if (path.size() >= 4 && path.compare(path.size() - 4, 4, ".bin") == 0) {
            loadPacked(path, vocabularySize);
            return;
        }
        std::ifstream in(path);
        std::string line;
        const std::string suffix = "\t" + std::to_string(vocabularySize) + "\t";
        const std::string original = "GOVRANK-1" + suffix;
        const std::string withPlaces = "GOVRANK-2" + suffix;
        if (!std::getline(in, line) || (line.compare(0, original.size(), original) != 0 &&
                line.compare(0, withPlaces.size(), withPlaces) != 0)) {
            throw std::invalid_argument("Invalid prefix catalogue header");
        }
        const bool hasPlaceCases = line.compare(0, withPlaces.size(), withPlaces) == 0;
        while (std::getline(in, line)) {
            const size_t tab = line.find('\t');
            if (tab == std::string::npos || tab == 0) throw std::invalid_argument("Invalid prefix catalogue entry");
            auto word = line.substr(0, tab);
            if (!words_.empty() && word <= words_.back().word) {
                throw std::invalid_argument("Prefix catalogue entries must be sorted and unique");
            }
            const auto payload = std::string_view(line).substr(tab + 1);
            const size_t separator = payload.find('\t');
            uint32_t placeCases = 0;
            if (separator != std::string_view::npos) {
                const auto mask = payload.substr(separator + 1);
                const auto result = std::from_chars(mask.data(), mask.data() + mask.size(), placeCases);
                if (!hasPlaceCases || result.ec != std::errc() || result.ptr != mask.data() + mask.size()
                        || placeCases == 0 || placeCases > 0xffffff) {
                    throw std::invalid_argument("Invalid place cases");
                }
            }
            auto ids = parseTokens(payload.substr(0, separator), vocabularySize);
            const auto& owned = textWords_.emplace_back(std::move(word), std::move(ids));
            words_.push_back({owned.first, owned.second.data(), static_cast<uint32_t>(owned.second.size()), placeCases});
        }
        if (!in.eof() || words_.empty()) throw std::invalid_argument("Unreadable prefix catalogue");
    }

    PrefixCatalogue(const PrefixCatalogue&) = delete;
    PrefixCatalogue& operator=(const PrefixCatalogue&) = delete;

    auto matching(std::string_view prefix) const {
        const auto begin = std::lower_bound(words_.begin(), words_.end(), prefix,
            [](const WordPath& path, std::string_view key) { return path.word < key; });
        const auto end = std::partition_point(begin, words_.end(), [prefix](const WordPath& path) {
            return path.word.compare(0, prefix.size(), prefix) == 0;
        });
        return std::pair{begin, end};
    }

private:
    void loadPacked(const std::string& path, int vocabularySize) {
        std::ifstream in(path, std::ios::binary | std::ios::ate);
        const auto size = in.tellg();
        if (size < 12 || size > 64 * 1024 * 1024) throw std::invalid_argument("Invalid packed catalogue size");
        packedData_.resize(static_cast<size_t>(size));
        auto& data = packedData_;
        in.seekg(0);
        if (!in.read(data.data(), data.size()) || data.compare(0, 4, "GPC1") != 0) {
            throw std::invalid_argument("Invalid packed catalogue header");
        }
        size_t position = 4;
        auto get = [&data, &position](size_t width) {
            if (width > data.size() - position) throw std::invalid_argument("Truncated packed catalogue");
            uint32_t value = 0;
            for (size_t byte = 0; byte < width; ++byte) {
                value |= static_cast<uint32_t>(static_cast<unsigned char>(data[position++])) << (8 * byte);
            }
            return value;
        };
        if (get(4) != static_cast<uint32_t>(vocabularySize)) throw std::invalid_argument("Mismatched packed vocabulary");
        const auto count = get(4);
        if (count == 0 || count > (data.size() - position) / 11) throw std::invalid_argument("Invalid packed row count");
        words_.reserve(count);
        // Token views must remain valid while the packed rows are being read.
        packedTokens_.reserve((data.size() - position) / 2);
        for (uint32_t row = 0; row < count; ++row) {
            const auto wordLength = get(2);
            const auto tokenCount = get(2);
            const auto placeCases = get(4);
            if (wordLength == 0 || tokenCount == 0 || placeCases > 0xffffff ||
                    wordLength + tokenCount * 2 > data.size() - position) {
                throw std::invalid_argument("Invalid packed catalogue entry");
            }
            const std::string_view word(data.data() + position, wordLength);
            position += wordLength;
            if (!words_.empty() && word <= words_.back().word) throw std::invalid_argument("Unsorted packed catalogue");
            const auto tokenOffset = packedTokens_.size();
            for (uint32_t token = 0; token < tokenCount; ++token) {
                const auto id = get(2);
                if (id >= static_cast<uint32_t>(vocabularySize)) throw std::invalid_argument("Invalid packed token");
                packedTokens_.push_back(static_cast<llama_token>(id));
            }
            words_.push_back({word, packedTokens_.data() + tokenOffset, tokenCount, placeCases});
        }
        if (position != data.size()) throw std::invalid_argument("Trailing packed catalogue data");
    }

    std::string packedData_;
    std::vector<llama_token> packedTokens_;
    std::deque<std::pair<std::string, std::vector<llama_token>>> textWords_;
    std::vector<WordPath> words_;
};

struct CandidateScore {
    std::string_view word;
    double logProbability;
};

inline bool better(const CandidateScore& left, const CandidateScore& right) {
    if (left.logProbability == right.logProbability) return left.word < right.word;
    return left.logProbability > right.logProbability;
}

class PrefixSearch {
    using PathIterator = std::vector<const WordPath*>::const_iterator;

    struct PathRange {
        PathIterator begin;
        PathIterator end;
        size_t depth;
    };

    static PathIterator firstChild(const PathRange& range) {
        auto word = range.begin;
        while (word != range.end && (*word)->tokenCount == range.depth) ++word;
        return word;
    }
public:
    using Deadline = std::chrono::steady_clock::time_point;

    struct Prepared {
        std::vector<const WordPath*> paths;
    };

    struct Prefill {
        std::vector<llama_token> history;
        std::vector<float> logits;
        size_t branches = 0;
        bool valid = false;
    };

    PrefixSearch(llama_context* context, int vocabularySize, size_t limit, size_t decodeBudget,
                 size_t batchWidth = 1, const std::vector<llama_token>* boundaryTokens = nullptr,
                 Deadline deadline = Deadline::max())
        : context_(context), vocabularySize_(vocabularySize), limit_(limit),
          budget_(decodeBudget == 0 ? std::numeric_limits<size_t>::max() : decodeBudget),
          batchWidth_(batchWidth), boundaryTokens_(boundaryTokens), deadline_(deadline) {
        if (batchWidth == 0 || batchWidth > maxBatch ||
            (batchWidth > 1 && (decodeBudget == 0 || decodeBudget >= llama_n_seq_max(context)))) {
            throw std::invalid_argument("Invalid batched search size");
        }
    }

    template <typename Iterator>
    static Prepared prepare(Iterator begin, Iterator end, std::string_view literal, size_t maxTokens,
                            uint32_t placeCases = 0) {
        Prepared prepared;
        prepared.paths.reserve(static_cast<size_t>(end - begin));
        for (auto it = begin; it != end; ++it) {
            if (it->word == literal || it->tokenCount > maxTokens ||
                    (it->placeCases != 0 && (it->placeCases & placeCases) == 0)) continue;
            prepared.paths.push_back(&*it);
        }
        // Each token prefix then forms a contiguous range. Descend only into branches
        // the search visits, without allocating a node for every dictionary path.
        std::sort(prepared.paths.begin(), prepared.paths.end(), [](const WordPath* a, const WordPath* b) {
            return std::lexicographical_compare(a->tokens, a->tokens + a->tokenCount,
                b->tokens, b->tokens + b->tokenCount);
        });
        return prepared;
    }

    template <typename Iterator>
    std::vector<CandidateScore> rank(std::vector<llama_token>& history, Iterator begin, Iterator end,
                                     std::string_view literal, uint32_t placeCases = 0, Prefill* prefill = nullptr) {
        if (history.size() >= llama_n_ctx(context_)) return {};
        return rank(history, prepare(begin, end, literal, llama_n_ctx(context_) - history.size(), placeCases), prefill);
    }

    std::vector<CandidateScore> rank(std::vector<llama_token>& history, const Prepared& prepared,
                                     Prefill* prefill = nullptr) {
        matched_ = prepared.paths.size();
        if (prepared.paths.empty() || limit_ == 0 || deadlineReached()) return {};
        const PathRange root{prepared.paths.begin(), prepared.paths.end(), 0};
        if (batchWidth_ > 1 && (history.size() > llama_n_ctx(context_) ||
            budget_ > llama_n_ctx(context_) - history.size())) {
            throw std::invalid_argument("Batched search exceeds the prefix context capacity");
        }
        if (batchWidth_ == 1) prefill = nullptr;
        loadHistory(history, prefill);
        if (batchWidth_ == 1) walk(root, static_cast<int>(history.size()), 0);
        else walkBatches(root, static_cast<int>(history.size()), prefill ? prefill->logits.data()
                                                                        : llama_get_logits_ith(context_, -1));
        if (prefill) {
            prefill->branches = expanded_;
            prefill->valid = true;
        }
        std::vector<CandidateScore> scores;
        while (!best_.empty()) {
            scores.push_back(best_.top());
            best_.pop();
        }
        std::reverse(scores.begin(), scores.end());
        return scores;
    }

    void warmHistory(std::vector<llama_token>& history, Prefill& prefill) {
        if (batchWidth_ == 1 || history.empty() || history.size() >= llama_n_ctx(context_)) return;
        loadHistory(history, &prefill);
        prefill.branches = 0;
        prefill.valid = true;
    }

    size_t expansions() const { return expanded_; }
    size_t matched() const { return matched_; }
    bool budgetReached() const { return incomplete_; }

private:
    static constexpr size_t maxBatch = 8;
    struct Better {
        bool operator()(const CandidateScore& a, const CandidateScore& b) const { return better(a, b); }
    };
    struct Branch {
        llama_token token;
        PathRange child;
        double bound;
    };
    struct Pending {
        Branch branch;
        llama_seq_id parent;
        llama_pos position;
    };
    struct PendingOrder {
        bool operator()(const Pending& a, const Pending& b) const {
            if (a.branch.bound != b.branch.bound) return a.branch.bound < b.branch.bound;
            if (a.branch.token != b.branch.token) return a.branch.token > b.branch.token;
            return a.parent > b.parent;
        }
    };

    void loadHistory(std::vector<llama_token>& history, Prefill* prefill) {
        auto memory = llama_get_memory(context_);
        bool reused = prefill && prefill->valid && prefill->history == history;
        if (reused) {
            for (size_t id = 1; id <= prefill->branches; ++id) {
                if (!llama_memory_seq_rm(memory, static_cast<llama_seq_id>(id), 0, -1)) {
                    reused = false;
                    break;
                }
            }
        }
        if (prefill) prefill->valid = false;
        if (!reused) {
            llama_memory_clear(memory, false);
            decode(history.data(), static_cast<int>(history.size()));
            if (prefill) {
                prefill->history = history;
                const auto* logits = llama_get_logits_ith(context_, -1);
                prefill->logits.assign(logits, logits + vocabularySize_);
            }
        }
    }

    void decode(llama_token* tokens, int size) {
#pragma clang diagnostic push
#pragma clang diagnostic ignored "-Wdeprecated-declarations"
        const int status = llama_decode(context_, llama_batch_get_one(tokens, size));
#pragma clang diagnostic pop
        if (status != 0) throw std::runtime_error("Prefix decode failed");
    }

    void consider(CandidateScore score) {
        if (best_.size() < limit_) best_.push(score);
        else if (better(score, best_.top())) {
            best_.pop();
            best_.push(score);
        }
    }

    bool prune(double upper) const {
        return best_.size() == limit_ && upper < best_.top().logProbability;
    }

    bool deadlineReached() const {
        return deadline_ != Deadline::max() && std::chrono::steady_clock::now() >= deadline_;
    }

    std::vector<Branch> branchesAt(const PathRange& range, double previous, const float* logits) {
        const double maximum = *std::max_element(logits, logits + vocabularySize_);
        double sum = 0.0;
        for (int i = 0; i < vocabularySize_; ++i) sum += std::exp(logits[i] - maximum);
        const double normalizer = maximum + std::log(sum);

        const auto first = firstChild(range);
        if (boundaryTokens_ && first != range.begin) {
            double boundaryMass = 0.0;
            for (const auto token : *boundaryTokens_) boundaryMass += std::exp(logits[token] - maximum);
            if (boundaryMass > 0) {
                const double score = previous + std::log(boundaryMass / sum);
                for (auto word = range.begin; word != first; ++word) consider({(*word)->word, score});
            }
        }

        std::vector<Branch> branches;
        for (auto begin = first; begin != range.end;) {
            const auto token = (*begin)->tokens[range.depth];
            // Distinct following tokens are ordered within this range.
            const auto end = std::partition_point(begin + 1, range.end, [range, token](const WordPath* path) {
                return path->tokens[range.depth] == token;
            });
            const double bound = previous + logits[token] - normalizer;
            if (!prune(bound)) {
                const PathRange child{begin, end, range.depth + 1};
                const auto descendants = boundaryTokens_ ? begin : firstChild(child);
                for (auto word = begin; word != descendants; ++word) consider({(*word)->word, bound});
                if (descendants != end) branches.push_back({token, child, bound});
            }
            begin = end;
        }
        return branches;
    }

    void walk(const PathRange& range, int past, double previous) {
        auto branches = branchesAt(range, previous, llama_get_logits_ith(context_, -1));
        std::sort(branches.begin(), branches.end(), [](const Branch& a, const Branch& b) {
            return a.bound == b.bound ? a.token < b.token : a.bound > b.bound;
        });
        for (auto branch : branches) {
            if (prune(branch.bound)) break;
            if (expanded_ == budget_ || deadlineReached()) {
                incomplete_ = true;
                return;
            }
            ++expanded_;
            auto token = branch.token;
            decode(&token, 1);
            walk(branch.child, past + 1, branch.bound);
            if (!llama_memory_seq_rm(llama_get_memory(context_), 0, past, -1)) {
                throw std::runtime_error("Cannot discard prefix branch");
            }
        }
    }

    void walkBatches(const PathRange& root, int historySize, const float* rootLogits) {
        auto memory = llama_get_memory(context_);
        std::priority_queue<Pending, std::vector<Pending>, PendingOrder> frontier;
        for (const auto& branch : branchesAt(root, 0, rootLogits)) {
            frontier.push({branch, 0, historySize});
        }
        while (!frontier.empty() && !prune(frontier.top().branch.bound)) {
            if (expanded_ == budget_ || deadlineReached()) {
                incomplete_ = true;
                break;
            }
            std::array<Pending, maxBatch> active{};
            std::array<llama_token, maxBatch> tokens{};
            std::array<llama_pos, maxBatch> positions{};
            std::array<llama_seq_id, maxBatch> sequences{};
            std::array<llama_seq_id*, maxBatch> sequencePointers{};
            std::array<int32_t, maxBatch> sequenceCounts{};
            std::array<int8_t, maxBatch> output{};
            size_t count = 0;
            while (count < batchWidth_ && expanded_ < budget_ && !frontier.empty() &&
                   !prune(frontier.top().branch.bound)) {
                auto& item = active[count];
                item = frontier.top();
                frontier.pop();
                tokens[count] = item.branch.token;
                positions[count] = item.position;
                sequences[count] = static_cast<llama_seq_id>(++expanded_);
                sequencePointers[count] = &sequences[count];
                sequenceCounts[count] = 1;
                output[count] = 1;
                // Every branch sees the same prefix state as a sequential decode of its path.
                llama_memory_seq_cp(memory, item.parent, sequences[count], 0, item.position);
                ++count;
            }
            llama_batch batch{static_cast<int32_t>(count), tokens.data(), nullptr, positions.data(),
                              sequenceCounts.data(), sequencePointers.data(), output.data()};
            if (llama_decode(context_, batch) != 0) throw std::runtime_error("Batched prefix decode failed");
            for (size_t i = 0; i < count; ++i) {
                const auto& item = active[i];
                const auto* logits = llama_get_logits_ith(context_, static_cast<int32_t>(i));
                for (const auto& branch : branchesAt(item.branch.child, item.branch.bound, logits)) {
                    frontier.push({branch, sequences[i], item.position + 1});
                }
            }
        }
    }

    llama_context* context_;
    int vocabularySize_;
    size_t limit_;
    size_t budget_;
    size_t batchWidth_;
    const std::vector<llama_token>* boundaryTokens_;
    Deadline deadline_;
    size_t matched_ = 0;
    size_t expanded_ = 0;
    bool incomplete_ = false;
    std::priority_queue<CandidateScore, std::vector<CandidateScore>, Better> best_;
};

} // namespace govorun

#endif
