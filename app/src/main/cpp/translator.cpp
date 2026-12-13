// Adapted from MSpeech (MIT). Bound keyboard work and release encoder state per layer.
// Freococo MyanmarTranslator 210M Pro. Native inference based on the author's
// Apache-2.0 model definition. See THIRD_PARTY_NOTICES.md for the pinned release.
#include <jni.h>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>
#include <cstring>
#include <cstdint>
#include <functional>
#include <string>
#include <unordered_map>
#include <sentencepiece_processor.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <stdexcept>
#include <memory>
#include <vector>

namespace {
using Floats = std::vector<float>;
using Weight = const uint16_t *;
constexpr int width = 768, head = 64, inner = 2816, layers = 8, vocab = 65664;
constexpr int english = 65537, bos = 1, eos = 2, maxInput = 128, maxOutput = 192;

void require(bool ok) {
    if (!ok) throw std::runtime_error("Invalid translation model. Remove it and download it again.");
}

// Keep weights file-backed, expanding at most a tile at a time instead of
// materializing an additional 844 MB float32 copy on the device.
void expand(Weight source, float *dest, size_t count) {
    for (size_t i = 0; i < count; ++i) {
        uint32_t bits = uint32_t(source[i]) << 16;
        memcpy(dest + i, &bits, sizeof(bits));
    }
}

struct Tensor {
    int64_t rows, columns, start, end;
};
using Tensors = std::unordered_map<std::string, Tensor>;

struct Weights {
    static constexpr size_t size = 421812880;
    const uint8_t *data;
    const Tensors &tensors;
    size_t base = 0;

    static const uint8_t *map(const std::string &path) {
        const int file = open(path.c_str(), O_RDONLY | O_CLOEXEC);
        require(file >= 0);
        struct stat info {};
        const bool expectedSize = fstat(file, &info) == 0 && info.st_size == size;
        void *mapping = expectedSize ? mmap(nullptr, size, PROT_READ, MAP_PRIVATE, file, 0) : MAP_FAILED;
        close(file);
        require(mapping != MAP_FAILED);
        return static_cast<const uint8_t *>(mapping);
    }

    Weights(const std::string &path, const Tensors &entries) : data(map(path)), tensors(entries) {
        uint64_t headerSize = 0;
        memcpy(&headerSize, data, sizeof(headerSize));
        if (headerSize == 0 || headerSize >= 1024 * 1024 || headerSize % 8 != 0) {
            munmap(const_cast<uint8_t *>(data), size);
            require(false);
        }
        base = 8 + headerSize;
    }

    ~Weights() { munmap(const_cast<uint8_t *>(data), size); }
    Weights(const Weights &) = delete;
    Weights &operator=(const Weights &) = delete;

    Weight get(const std::string &name, int rows, int cols = 0) const {
        const auto &entry = tensors.at(name + ".weight");
        require(entry.rows == rows && entry.columns == cols &&
                entry.start >= 0 && entry.start % 2 == 0 && entry.start < entry.end &&
                uint64_t(entry.end) <= size - base && entry.end - entry.start == 2LL * rows * std::max(cols, 1));
        return reinterpret_cast<Weight>(data + base + entry.start);
    }
};

// All model operations use row-major matrices and contiguous vectors.
enum MatrixOrder { CblasRowMajor };
enum Transpose { CblasNoTrans, CblasTrans };

float cblas_sdot(int count, const float *a, int, const float *b, int) {
    float sum0 = 0, sum1 = 0, sum2 = 0, sum3 = 0;
    int i = 0;
    for (; i + 3 < count; i += 4) {
        sum0 += a[i] * b[i];
        sum1 += a[i + 1] * b[i + 1];
        sum2 += a[i + 2] * b[i + 2];
        sum3 += a[i + 3] * b[i + 3];
    }
    float total = (sum0 + sum1) + (sum2 + sum3);
    for (; i < count; ++i) total += a[i] * b[i];
    return total;
}

void cblas_sgemv(MatrixOrder, Transpose transpose, int rows, int cols, float scale,
                 const float *matrix, int stride, const float *x, int, float, float *out, int) {
    if (transpose == CblasNoTrans) {
        for (int i = 0; i < rows; ++i) out[i] = scale * cblas_sdot(cols, matrix + i * stride, 1, x, 1);
    } else {
        std::fill(out, out + cols, 0.f);
        for (int i = 0; i < rows; ++i) {
            const float value = x[i] * scale;
            for (int j = 0; j < cols; ++j) out[j] += matrix[i * stride + j] * value;
        }
    }
}

void cblas_sgemm(MatrixOrder, Transpose, Transpose, int rows, int cols, int shared, float scale,
                 const float *a, int strideA, const float *b, int strideB, float, float *out, int strideOut) {
    for (int i = 0; i < rows; ++i)
        for (int j = 0; j < cols; ++j)
            out[i * strideOut + j] = scale * cblas_sdot(shared, a + i * strideA, 1, b + j * strideB, 1);
}

void cblas_saxpy(int count, float scale, const float *x, int, float *y, int) {
    for (int i = 0; i < count; ++i) y[i] += scale * x[i];
}

void cblas_sscal(int count, float scale, float *x, int) {
    for (int i = 0; i < count; ++i) x[i] *= scale;
}

struct Attention {
    Weight q, kv, out, qNorm, kNorm;
    Floats keys, values;
};

struct Layer {
    Attention self, cross;
    Weight norm1, norm2, norm3, gateUp, down;

    void load(Weights &w, const std::string &prefix, bool decoder) {
        auto get = [&](const char *suffix, int rows, int cols = 0) {
            return w.get(prefix + suffix, rows, cols);
        };
        norm1 = get("norm1", width);
        norm2 = get("norm2", width);
        gateUp = get("mlp.gate_up", 2 * inner, width);
        down = get("mlp.down", width, inner);
        self.q = get("self_attn.qkv", 3 * width, width);
        self.kv = self.q + width * width;
        self.out = get("self_attn.out", width, width);
        self.qNorm = get("self_attn.q_norm", head);
        self.kNorm = get("self_attn.k_norm", head);
        if (decoder) {
            norm3 = get("norm3", width);
            cross.q = get("cross_attn.q_proj", width, width);
            cross.kv = get("cross_attn.kv_proj", 2 * width, width);
            cross.out = get("cross_attn.out", width, width);
            cross.qNorm = get("cross_attn.q_norm", head);
            cross.kNorm = get("cross_attn.k_norm", head);
        }
    }
};

void normalize(float *x, Weight weight, int n) {
    float sum = cblas_sdot(n, x, 1, x, 1);
    float scale = 1.f / std::sqrt(sum / n + 1e-6f);
    float factors[width];
    expand(weight, factors, n);
    for (int i = 0; i < n; ++i) x[i] *= scale * factors[i];
}

Floats normalized(Floats x, Weight w) {
    for (size_t i = 0; i < x.size(); i += width) normalize(x.data() + i, w, width);
    return x;
}

void prepareHeads(Floats &x, Weight norm, int position, bool rotary) {
    for (size_t i = 0; i < x.size(); i += head) {
        float *p = x.data() + i;
        normalize(p, norm, head);
        if (!rotary) continue;
        // Q and K use the same permutation, so interleaving the rotated pairs
        // preserves their dot product.
        for (int j = 0; j < head; j += 2) {
            float angle = (position + i / width) * std::pow(10000.f, -float(j) / head);
            float c = std::cos(angle), s = std::sin(angle), a = p[j], b = p[j+1];
            p[j] = a*c - b*s;
            p[j+1] = a*s + b*c;
        }
    }
}

struct Network {
    Weights weights;
    Weight embedding, encNorm, decNorm;
    std::array<Layer, layers> encoder, decoder;
    sentencepiece::SentencePieceProcessor tokenizer;
    static constexpr int tileRows = 64;
    Floats tile = Floats(tileRows * inner);

    Network(const std::string &directory, const Tensors &tensors)
        : weights(directory + "/model.safetensors", tensors) {
        embedding = weights.get("embed_tokens", vocab, width);
        encNorm = weights.get("enc_norm", width);
        decNorm = weights.get("dec_norm", width);
        for (int i = 0; i < layers; ++i) {
            encoder[i].load(weights, "encoder." + std::to_string(i) + ".", false);
            decoder[i].load(weights, "decoder." + std::to_string(i) + ".", true);
        }
        require(tokenizer.Load(directory + "/tokenizer.model").ok()
                && tokenizer.GetPieceSize() == 65536 && tokenizer.bos_id() == bos && tokenizer.eos_id() == eos);
    }

    Floats project(const Floats &x, Weight w, int out, int in = width) {
        int rows = int(x.size()) / in;
        Floats y(rows * out);
        for (int offset = 0; offset < out; offset += tileRows) {
            int count = std::min(tileRows, out - offset);
            expand(w + offset * in, tile.data(), count * in);
            if (rows == 1) {
                cblas_sgemv(CblasRowMajor, CblasNoTrans, count, in, 1, tile.data(), in,
                            x.data(), 1, 0, y.data() + offset, 1);
            } else {
                cblas_sgemm(CblasRowMajor, CblasNoTrans, CblasTrans, rows, count, in,
                            1, x.data(), in, tile.data(), in, 0, y.data() + offset, out);
            }
        }
        return y;
    }

    Floats embed(const std::vector<int> &ids) {
        Floats x(ids.size() * width);
        for (size_t i = 0; i < ids.size(); ++i) {
            require(ids[i] >= 0 && ids[i] < vocab);
            expand(embedding + ids[i] * width, x.data() + i * width, width);
        }
        cblas_sscal(int(x.size()), std::sqrt(float(width)), x.data(), 1);
        return x;
    }

    void addKeys(Attention &attention, const Floats &x, bool rotary) {
        auto keys = project(x, attention.kv, width);
        auto values = project(x, attention.kv + width * width, width);
        prepareHeads(keys, attention.kNorm, int(attention.keys.size()) / width, rotary);
        // Encoder and cross-attention project the whole sequence once. Transfer
        // ownership instead of duplicating both buffers at the allocation peak.
        if (attention.keys.capacity() == 0) {
            attention.keys = std::move(keys);
            attention.values = std::move(values);
        } else {
            attention.keys.insert(attention.keys.end(), keys.begin(), keys.end());
            attention.values.insert(attention.values.end(), values.begin(), values.end());
        }
    }

    void attend(Floats &state, Weight norm, Attention &attention, bool self) {
        auto x = normalized(state, norm);
        auto q = project(x, attention.q, width);
        prepareHeads(q, attention.qNorm, int(attention.keys.size()) / width, self);
        if (self) addKeys(attention, x, true);
        int length = int(attention.keys.size()) / width;
        Floats scores(length), context(q.size());
        for (size_t i = 0; i < q.size(); i += head) {
            int h = i % width;
            cblas_sgemv(CblasRowMajor, CblasNoTrans, length, head, 0.125f,
                        attention.keys.data() + h, width, q.data() + i, 1, 0, scores.data(), 1);
            float highest = *std::max_element(scores.begin(), scores.end()), sum = 0;
            for (float &v : scores) { v = std::exp(v - highest); sum += v; }
            cblas_sgemv(CblasRowMajor, CblasTrans, length, head, 1.f / sum,
                        attention.values.data() + h, width, scores.data(), 1, 0, context.data() + i, 1);
        }
        auto delta = project(context, attention.out, width);
        cblas_saxpy(int(state.size()), 1, delta.data(), 1, state.data(), 1);
    }

    void feedForward(Floats &state, Weight norm, Layer &layer) {
        auto x = normalized(state, norm);
        auto gate = project(x, layer.gateUp, inner);
        auto up = project(x, layer.gateUp + width * inner, inner);
        for (size_t i = 0; i < gate.size(); ++i) gate[i] *= up[i] / (1.f + std::exp(-gate[i]));
        auto delta = project(gate, layer.down, width, inner);
        cblas_saxpy(int(state.size()), 1, delta.data(), 1, state.data(), 1);
    }

    std::vector<int> encode(const std::string &text) {
        std::vector<int> ids;
        // Passing a C string would silently translate only the prefix before a NUL.
        if (text.find('\0') != std::string::npos)
            throw std::runtime_error("The text contains an unsupported null character.");
        require(tokenizer.Encode(text, &ids).ok());
        return ids;
    }

    std::string translate(const std::string &text, const std::function<bool(size_t)> &cancelled) {
        auto ids = encode(text);
        if (ids.empty() || ids.size() > maxInput)
            throw std::runtime_error("Choose a shorter passage.");
        // Reuse the tokenizer and mapped weights, never the previous sentence's
        // attention buffers. Release them before allocating encoder scratch.
        for (auto &layer : decoder) {
            Floats().swap(layer.self.keys);
            Floats().swap(layer.self.values);
            Floats().swap(layer.cross.keys);
            Floats().swap(layer.cross.values);
        }
        ids.insert(ids.begin(), english);
        ids.push_back(eos);
        // Budget source, normalized input, gate/up and output before touching
        // their pages. Check each layer again as the decoder cache grows.
        const size_t encoderBytes = ids.size() * (3 * width + 2 * inner) * sizeof(float);
        const size_t crossBytes = ids.size() * 2 * width * sizeof(float);
        if (cancelled(encoderBytes)) return {};
        auto source = embed(ids);
        for (auto &layer : encoder) {
            if (cancelled(encoderBytes)) return {};
            layer.self.keys.clear();
            layer.self.values.clear();
            attend(source, layer.norm1, layer.self, true);
            Floats().swap(layer.self.keys);
            Floats().swap(layer.self.values);
            feedForward(source, layer.norm2, layer);
        }
        source = normalized(std::move(source), encNorm);
        for (auto &layer : decoder) {
            if (cancelled(crossBytes)) return {};
            addKeys(layer.cross, source, false);
            layer.self.keys.reserve(maxOutput * width);
            layer.self.values.reserve(maxOutput * width);
        }
        Floats().swap(source);
        std::vector<int> result;
        std::vector<bool> seen(65536);
        int current = bos;
        for (int step = 0; step < maxOutput; ++step) {
            auto x = embed({current});
            for (auto &layer : decoder) {
                if (cancelled(65536 * sizeof(float))) return {};
                attend(x, layer.norm1, layer.self, true);
                attend(x, layer.norm2, layer.cross, false);
                feedForward(x, layer.norm3, layer);
            }
            auto logits = project(normalized(std::move(x), decNorm), embedding, 65536);
            current = eos;
            for (int token = 4; token < 65536; ++token) {
                if (seen[token]) logits[token] *= logits[token] > 0 ? 1.f / 1.12f : 1.12f;
                if (logits[token] > logits[current]) current = token;
            }
            if (current == eos) {
                std::string output;
                require(tokenizer.Decode(result, &output).ok());
                return output;
            }
            result.push_back(current);
            seen[current] = true;
        }
        throw std::runtime_error("Translation did not finish. Try a shorter transcript.");
    }
};

std::string fromJava(JNIEnv *env, jstring value) {
    const char *bytes = env->GetStringUTFChars(value, nullptr);
    if (!bytes) throw std::runtime_error("Input unavailable");
    std::string text(bytes);
    env->ReleaseStringUTFChars(value, bytes);
    return text;
}
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_org_pyin_keyboard_OfflineTranslation_translateNative(
    JNIEnv *env, jobject, jstring directory, jbyteArray input, jobjectArray names,
    jlongArray metadata, jobject cancelled) {
    try {
        const jsize count = env->GetArrayLength(names);
        require(count > 0 && count < 4096 && env->GetArrayLength(metadata) == count * 4);
        std::vector<jlong> entries(count * 4);
        env->GetLongArrayRegion(metadata, 0, entries.size(), entries.data());
        Tensors tensors;
        for (jsize i = 0; i < count; ++i) {
            auto name = static_cast<jstring>(env->GetObjectArrayElement(names, i));
            const size_t index = 4 * i;
            tensors.emplace(fromJava(env, name), Tensor{entries[index], entries[index + 1],
                                                       entries[index + 2], entries[index + 3]});
            env->DeleteLocalRef(name);
        }
        std::string text(env->GetArrayLength(input), '\0');
        env->GetByteArrayRegion(input, 0, text.size(), reinterpret_cast<jbyte *>(text.data()));
        const auto type = env->GetObjectClass(cancelled);
        const auto isCancelled = env->GetMethodID(type, "get", "()Z");
        if (!isCancelled || env->ExceptionCheck()) return nullptr;
        Network engine(fromJava(env, directory), tensors);
        auto output = engine.translate(text, [&](size_t) { return env->CallBooleanMethod(cancelled, isCancelled); });
        if (output.empty()) return nullptr;
        jbyteArray result = env->NewByteArray(output.size());
        if (result) env->SetByteArrayRegion(result, 0, output.size(), reinterpret_cast<const jbyte *>(output.data()));
        return result;
    } catch (const std::exception &) {
        return nullptr;
    }
}
