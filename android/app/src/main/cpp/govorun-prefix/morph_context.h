#ifndef GOVORUN_MORPH_CONTEXT_H
#define GOVORUN_MORPH_CONTEXT_H

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fcntl.h>
#include <stdexcept>
#include <string>
#include <string_view>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <vector>

namespace govorun {

class MorphContext {
    static constexpr int buckets = 32768;
    static constexpr int embedding = 32;
    static constexpr int hidden = 64;
    static constexpr std::array<int, 9> widths{3, 6, 2, 3, 2, 3, 3, 3, 2};
    static constexpr int total = 27;
    static constexpr int contextSize = 5;
    static constexpr size_t parameterCount = widths.size() + total + buckets * embedding
        + hidden * embedding + hidden + total * hidden + total;
    static constexpr size_t indexRecord = 16;
    static constexpr size_t readingRecord = 16;

    class Mapping {
    public:
        explicit Mapping(const std::string& path) {
            const int fd = open(path.c_str(), O_RDONLY | O_CLOEXEC);
            if (fd < 0) throw std::runtime_error("Cannot open grammatical model");
            struct stat status {};
            if (fstat(fd, &status) == 0 && S_ISREG(status.st_mode)
                    && status.st_size >= 8 + parameterCount * 4 + 8
                    && status.st_size < 32 * 1024 * 1024) {
                size = static_cast<size_t>(status.st_size);
                void* mapped = mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0);
                if (mapped != MAP_FAILED) bytes = static_cast<const uint8_t*>(mapped);
            }
            close(fd);
            if (!bytes) throw std::runtime_error("Cannot map grammatical model");
        }

        ~Mapping() { if (bytes) munmap(const_cast<uint8_t*>(bytes), size); }
        Mapping(const Mapping&) = delete;
        Mapping& operator=(const Mapping&) = delete;
        const uint8_t* bytes = nullptr;
        size_t size = 0;
    };

public:
    using Forecast = std::array<double, total>;

    explicit MorphContext(const std::string& path) : data_(path) {
        if (std::memcmp(data_.bytes, "GVMHEAD1", 8) != 0) throw std::runtime_error("Unknown grammatical model");
        const size_t table = 8 + parameterCount * sizeof(float);
        vocabulary_ = get<uint32_t>(table);
        readings_ = get<uint32_t>(table + sizeof(uint32_t));
        index_ = table + 2 * sizeof(uint32_t);
        forms_ = index_ + vocabulary_ * indexRecord;
        if (vocabulary_ == 0 || data_.size != forms_ + readings_ * readingRecord) {
            throw std::runtime_error("Invalid grammatical dictionary");
        }
        for (int i = 0; i < total; ++i) {
            if (!(parameter(widths.size() + i) > 0)) throw std::runtime_error("Invalid grammar prior");
        }
    }

    Forecast predict(std::string_view text, std::string_view prefix) const {
        const auto words = split(text);
        const auto prefixWords = split(prefix);
        const std::string canonical = prefixWords.empty() ? "" : prefixWords[0];
        std::vector<uint32_t> ids;
        ids.reserve(contextSize * 4 + 5);
        for (size_t j = 0; j < std::min<size_t>(contextSize, words.size()); ++j) {
            const auto& word = words[words.size() - 1 - j];
            const auto label = std::to_string(j) + ":";
            ids.push_back(feature(label + "w" + word));
            for (int size = 1; size <= 3; ++size) {
                ids.push_back(feature(label + "s" + std::to_string(size) + tail(word, size)));
            }
        }
        ids.push_back(feature("p" + canonical));
        ids.push_back(feature("p2" + canonical.substr(0, 4)));
        ids.push_back(feature("p3" + canonical.substr(0, 6)));
        ids.push_back(feature("w1p:" + (words.empty() ? "" : words.back()) + ":" + canonical.substr(0, 4)));
        std::string endings = "s1s2:";
        if (words.size() >= 2) endings += tail(words[words.size() - 2], 2) + ":";
        if (!words.empty()) endings += tail(words.back(), 2);
        ids.push_back(feature(endings));

        std::array<double, embedding> pooled{};
        const size_t table = widths.size() + total;
        for (const auto id : ids) {
            for (int j = 0; j < embedding; ++j) pooled[j] += parameter(table + id * embedding + j);
        }
        const double denominator = std::sqrt(static_cast<double>(ids.size()));
        for (auto& value : pooled) value /= denominator;

        std::array<double, hidden> memory{};
        const auto first = table + buckets * embedding;
        for (int i = 0; i < hidden; ++i) {
            double value = parameter(first + hidden * embedding + i);
            for (int j = 0; j < embedding; ++j) value += pooled[j] * parameter(first + i * embedding + j);
            memory[i] = 0.5 * value * (1.0 + std::erf(value / std::sqrt(2.0)));
        }
        Forecast results{};
        const auto second = first + hidden * (embedding + 1);
        for (int i = 0; i < total; ++i) {
            double value = parameter(second + total * hidden + i);
            for (int j = 0; j < hidden; ++j) value += memory[j] * parameter(second + i * hidden + j);
            results[i] = value;
        }
        int start = 0;
        for (const int width : widths) {
            const double maximum = *std::max_element(results.begin() + start, results.begin() + start + width);
            double sum = 0;
            for (int i = start; i < start + width; ++i) {
                results[i] = std::exp(results[i] - maximum);
                sum += results[i];
            }
            for (int i = start; i < start + width; ++i) results[i] /= sum * parameter(widths.size() + i);
            start += width;
        }
        return results;
    }

    double adjustment(std::string_view word, const Forecast& posterior) const {
        const uint64_t key = wordHash(word);
        uint32_t low = 0, high = vocabulary_;
        while (low < high) {
            const uint32_t mid = low + (high - low) / 2;
            if (get<uint64_t>(index_ + mid * indexRecord) < key) low = mid + 1;
            else high = mid;
        }
        const size_t offset = index_ + low * indexRecord;
        if (low >= vocabulary_ || get<uint64_t>(offset) != key) return 0;
        const auto start = get<uint32_t>(offset + sizeof(uint64_t));
        const auto count = get<uint32_t>(offset + sizeof(uint64_t) + sizeof(uint32_t));
        if (start > readings_ || count > readings_ - start || count > 32) return 0;
        std::array<double, widths.size()> sums{};
        double mass = 0;
        for (uint32_t j = start; j < start + count; ++j) {
            const size_t reading = forms_ + j * readingRecord;
            const float probability = get<float>(reading);
            if (!(probability >= 0 && probability <= 1)) return 0;
            mass += probability;
            int begin = 0;
            for (size_t i = 0; i < widths.size(); ++i) {
                const int8_t label = get<int8_t>(reading + sizeof(float) + i);
                if (label >= widths[i]) return 0;
                sums[i] += probability * (label < 0 ? 1 : posterior[begin + label]);
                begin += widths[i];
            }
        }
        double result = 0;
        for (size_t i = 0; i < widths.size(); ++i) {
            const auto ratio = std::clamp(sums[i] + std::max(0.0, 1.0 - mass), 0.25, 4.0);
            result += parameter(i) * std::log(ratio);
        }
        return result;
    }

private:
    template <class T>
    T get(size_t offset) const {
        T value;
        std::memcpy(&value, data_.bytes + offset, sizeof(value));
        return value;
    }

    float parameter(size_t id) const { return get<float>(8 + id * sizeof(float)); }

    static std::string tail(const std::string& word, size_t count) {
        return word.size() > 2 * count ? word.substr(word.size() - 2 * count) : word;
    }

    static std::vector<std::string> split(std::string_view input) {
        std::vector<std::string> words;
        std::string word;
        for (size_t at = 0; at < input.size();) {
            const auto byte = static_cast<uint8_t>(input[at]);
            uint32_t codepoint = byte;
            if ((byte == 0xd0 || byte == 0xd1) && at + 1 < input.size()) {
                codepoint = ((byte & 31u) << 6) | (static_cast<uint8_t>(input[at + 1]) & 63u);
                at += 2;
            } else if (input.substr(at, 3) == "…") {
                codepoint = 0x2026;
                at += 3;
            } else {
                ++at;
            }
            if (codepoint >= 0x410 && codepoint <= 0x42f) codepoint += 32;
            if (codepoint == 0x401 || codepoint == 0x451) codepoint = 0x435;
            if (codepoint >= 0x430 && codepoint <= 0x44f) {
                word.push_back(static_cast<char>(0xc0 | (codepoint >> 6)));
                word.push_back(static_cast<char>(0x80 | (codepoint & 63)));
            } else {
                if (!word.empty()) {
                    words.push_back(std::move(word));
                    word.clear();
                }
                if (codepoint == '.' || codepoint == '!' || codepoint == '?' || codepoint == '\r'
                        || codepoint == '\n' || codepoint == 0x2026) words.clear();
            }
        }
        if (!word.empty()) words.push_back(std::move(word));
        return words;
    }

    static uint32_t feature(std::string_view text) {
        uint32_t value = 0xffffffffu;
        for (const unsigned char byte : text) {
            value ^= byte;
            for (int i = 0; i < 8; ++i) value = (value >> 1) ^ (0xedb88320u & (0u - (value & 1u)));
        }
        return 1 + (~value) % (buckets - 1);
    }

    static uint64_t wordHash(std::string_view word) {
        uint64_t value = 0xcbf29ce484222325ULL;
        for (const unsigned char byte : word) value = (value ^ byte) * 0x100000001b3ULL;
        return value;
    }

    Mapping data_;
    size_t index_ = 0;
    size_t forms_ = 0;
    uint32_t vocabulary_ = 0;
    uint32_t readings_ = 0;
};

} // namespace govorun

#endif
