#include "tess_llama_engine.h"

#include "ggml-backend.h"
#include "llama.h"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <random>
#include <sstream>

namespace tess {

namespace {

using SteadyClock = std::chrono::steady_clock;

double elapsedMs(SteadyClock::time_point start, SteadyClock::time_point end) {
    return std::chrono::duration<double, std::milli>(end - start).count();
}

bool abortCheckCallback(void* user_data) {
    const auto* cancel_flag = static_cast<const std::atomic<bool>*>(user_data);
    return cancel_flag != nullptr && cancel_flag->load(std::memory_order_relaxed);
}

constexpr std::array<const char*, 3> kStopStrings = {
    "<|im_end|>",
    "<|im_start|>",
    "<|endoftext|>",
};

size_t longestStopPrefixLen(const std::string& text) {
    size_t max_len = 0;
    for (const char* stop : kStopStrings) {
        const size_t slen = std::strlen(stop);
        const size_t limit = std::min(slen - 1, text.size());
        for (size_t len = limit; len > max_len; --len) {
            if (text.compare(text.size() - len, len, stop, len) == 0) {
                max_len = len;
                break;
            }
        }
    }
    return max_len;
}

size_t findFirstStopString(const std::string& text) {
    size_t best = std::string::npos;
    for (const char* stop : kStopStrings) {
        const size_t pos = text.find(stop);
        if (pos != std::string::npos && (best == std::string::npos || pos < best)) {
            best = pos;
        }
    }
    return best;
}

size_t trailingIncompleteUtf8Len(const std::string& s) {
    if (s.empty()) {
        return 0;
    }
    const size_t n = s.size();
    const size_t max_back = std::min<size_t>(3, n);
    for (size_t back = 1; back <= max_back; ++back) {
        const unsigned char c = static_cast<unsigned char>(s[n - back]);
        if ((c & 0xC0) == 0x80) {
            continue;
        }
        size_t expected = 1;
        if ((c & 0xE0) == 0xC0) {
            expected = 2;
        } else if ((c & 0xF0) == 0xE0) {
            expected = 3;
        } else if ((c & 0xF8) == 0xF0) {
            expected = 4;
        }
        if (expected > back) {
            return back;
        }
        break;
    }
    return 0;
}

std::vector<int32_t> tokenizeText(const llama_vocab* vocab, const std::string& text, bool add_special, bool parse_special) {
    if (!vocab || text.empty()) {
        return {};
    }
    const int32_t n_est = static_cast<int32_t>(text.size()) + 16;
    std::vector<int32_t> tokens(n_est);
    int32_t n_tokens = llama_tokenize(
        vocab,
        text.c_str(),
        static_cast<int32_t>(text.size()),
        tokens.data(),
        static_cast<int32_t>(tokens.size()),
        add_special,
        parse_special
    );
    if (n_tokens < 0) {
        tokens.resize(static_cast<size_t>(-n_tokens));
        n_tokens = llama_tokenize(
            vocab,
            text.c_str(),
            static_cast<int32_t>(text.size()),
            tokens.data(),
            static_cast<int32_t>(tokens.size()),
            add_special,
            parse_special
        );
    }
    if (n_tokens < 0) {
        return {};
    }
    tokens.resize(static_cast<size_t>(n_tokens));
    return tokens;
}

std::string tokenToPiece(const llama_vocab* vocab, int32_t token) {
    char buf[256];
    int32_t n = llama_token_to_piece(vocab, token, buf, sizeof(buf), 0, false);
    if (n < 0) {
        std::string large(static_cast<size_t>(-n), '\0');
        n = llama_token_to_piece(vocab, token, large.data(), static_cast<int32_t>(large.size()), 0, false);
        if (n < 0) {
            return {};
        }
        large.resize(static_cast<size_t>(n));
        return large;
    }
    return std::string(buf, static_cast<size_t>(n));
}

std::string cpuBackendLabel() {
    const size_t reg_count = ggml_backend_reg_count();
    for (size_t i = 0; i < reg_count; ++i) {
        const char* name = ggml_backend_reg_name(ggml_backend_reg_get(i));
        if (name && std::strstr(name, "CPU") != nullptr) {
            return std::string("CPU (") + name + ")";
        }
    }
    return "CPU";
}

} // namespace

TessLlamaEngine::~TessLlamaEngine() {
    shutdown();
}

std::string TessLlamaEngine::escapeJson(const std::string& raw) {
    const std::string s = sanitizeUtf8(raw);
    std::string out;
    out.reserve(s.size() + 8);
    for (unsigned char c : s) {
        switch (c) {
            case '\"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\b': out += "\\b"; break;
            case '\f': out += "\\f"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[8];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", static_cast<unsigned int>(c));
                    out += buf;
                } else {
                    out.push_back(static_cast<char>(c));
                }
        }
    }
    return out;
}

bool TessLlamaEngine::initBackend(const std::string& native_lib_dir) {
    if (backend_initialized_) {
        return true;
    }
    if (!native_lib_dir.empty()) {
        ggml_backend_load_all_from_path(native_lib_dir.c_str());
    } else {
        ggml_backend_load_all();
    }
    llama_backend_init();
    backend_initialized_ = true;
    last_error_.clear();
    return true;
}

TessGpuDeviceInfo TessLlamaEngine::probeGpuDevice() const {
    TessGpuDeviceInfo info;
    const size_t dev_count = ggml_backend_dev_count();
    for (size_t i = 0; i < dev_count; ++i) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        if (!dev) continue;
        const enum ggml_backend_dev_type dtype = ggml_backend_dev_type(dev);
        if (dtype == GGML_BACKEND_DEVICE_TYPE_GPU || dtype == GGML_BACKEND_DEVICE_TYPE_IGPU) {
            const char* name = ggml_backend_dev_name(dev);
            const char* desc = ggml_backend_dev_description(dev);
            size_t free_b = 0;
            size_t total_b = 0;
            ggml_backend_dev_memory(dev, &free_b, &total_b);
            info.gpu_available = true;
            info.name = name ? name : "GPU";
            info.description = desc ? desc : info.name;
            info.free_bytes = free_b;
            info.total_bytes = total_b;
            break;
        }
    }
    return info;
}

std::string TessLlamaEngine::probeGpuJson() const {
    const TessGpuDeviceInfo gpu = probeGpuDevice();
    const size_t free_mb = gpu.free_bytes / (1024ULL * 1024ULL);
    const size_t total_mb = gpu.total_bytes / (1024ULL * 1024ULL);
    std::ostringstream oss;
    oss << "{"
        << "\"gpuAvailable\":" << (gpu.gpu_available ? "true" : "false") << ","
        << "\"deviceName\":\"" << escapeJson(gpu.name) << "\","
        << "\"deviceDescription\":\"" << escapeJson(gpu.description) << "\","
        << "\"freeMb\":" << free_mb << ","
        << "\"totalMb\":" << total_mb << ","
        << "\"backends\":\"" << escapeJson(loadedBackends()) << "\""
        << "}";
    return oss.str();
}

std::string TessLlamaEngine::backendStatusJson() const {
    std::ostringstream oss;
    oss << "{"
        << "\"modelLoaded\":" << (status_.model_loaded ? "true" : "false") << ","
        << "\"usingGpu\":" << (status_.using_gpu ? "true" : "false") << ","
        << "\"activeBackend\":\"" << escapeJson(status_.active_backend) << "\","
        << "\"gpuDeviceName\":\"" << escapeJson(status_.gpu_device_name) << "\","
        << "\"gpuDeviceDesc\":\"" << escapeJson(status_.gpu_device_desc) << "\","
        << "\"offloadedLayers\":" << status_.offloaded_layers << ","
        << "\"totalLayers\":" << status_.total_layers << ","
        << "\"requestedBackendMode\":" << status_.requested_backend_mode << ","
        << "\"requestedGpuLayers\":" << status_.requested_gpu_layers << ","
        << "\"fallbackReason\":\"" << escapeJson(status_.fallback_reason) << "\""
        << "}";
    return oss.str();
}

bool TessLlamaEngine::tryLoadWithParams(
    const std::string& model_path,
    int n_ctx,
    int n_threads,
    int n_batch,
    bool force_cpu_devices,
    int n_gpu_layers,
    std::string& out_error
) {
    out_error.clear();
    n_ctx_ = std::clamp(n_ctx, 512, 4096);
    n_threads_ = std::clamp(n_threads, 1, 8);
    n_batch_ = std::clamp(n_batch, 32, 512);

    llama_model_params mparams = llama_model_default_params();
    std::vector<ggml_backend_dev_t> cpu_devices;
    if (force_cpu_devices) {
        const size_t dev_count = ggml_backend_dev_count();
        for (size_t i = 0; i < dev_count; ++i) {
            ggml_backend_dev_t dev = ggml_backend_dev_get(i);
            if (!dev) continue;
            const enum ggml_backend_dev_type dtype = ggml_backend_dev_type(dev);
            if (dtype == GGML_BACKEND_DEVICE_TYPE_CPU) {
                cpu_devices.push_back(dev);
            }
        }
        if (!cpu_devices.empty()) {
            cpu_devices.push_back(nullptr);
            mparams.devices = cpu_devices.data();
        }
        mparams.n_gpu_layers = 0;
    } else {
        mparams.n_gpu_layers = std::max(0, n_gpu_layers);
    }
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;
    mparams.vocab_only = false;

    model_ = llama_model_load_from_file(model_path.c_str(), mparams);
    if (!model_) {
        out_error = "Failed to load GGUF model from " + model_path;
        return false;
    }

    const int train_ctx = llama_model_n_ctx_train(model_);
    if (train_ctx > 0 && n_ctx_ > train_ctx) {
        n_ctx_ = train_ctx;
    }

    const bool gpu_active = !force_cpu_devices && n_gpu_layers > 0;
    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(n_ctx_);
    cparams.n_batch = static_cast<uint32_t>(n_batch_);
    cparams.n_ubatch = static_cast<uint32_t>(n_batch_);
    cparams.n_seq_max = 1;
    cparams.n_threads = n_threads_;
    cparams.n_threads_batch = n_threads_;
    cparams.offload_kqv = gpu_active;
    cparams.op_offload = gpu_active;
    cparams.no_perf = false;
    // Keep abort_callback wired: executes during CPU prefill / CPU layers;
    // GPU decode checks cancel_requested_ between every token in generateStream().
    cparams.abort_callback = abortCheckCallback;
    cparams.abort_callback_data = &cancel_requested_;

    ctx_ = llama_init_from_model(model_, cparams);
    if (!ctx_) {
        out_error = "Failed to allocate llama_context (n_ctx=" + std::to_string(n_ctx_) +
                    ", gpu_layers=" + std::to_string(gpu_active ? n_gpu_layers : 0) + ")";
        llama_model_free(model_);
        model_ = nullptr;
        return false;
    }

    batch_ = llama_batch_ext_init(ctx_);
    if (!batch_) {
        out_error = "Failed to initialize llama_batch_ext";
        llama_free(ctx_);
        ctx_ = nullptr;
        llama_model_free(model_);
        model_ = nullptr;
        return false;
    }

    tokens_in_kv_.clear();
    cancel_requested_.store(false, std::memory_order_relaxed);
    return true;
}

bool TessLlamaEngine::loadModel(
    const std::string& model_path,
    int n_ctx,
    int n_threads,
    int n_batch,
    int backend_mode,
    int n_gpu_layers
) {
    last_error_.clear();
    if (!backend_initialized_) {
        initBackend("");
    }
    if (model_path.empty()) {
        last_error_ = "Model path is empty";
        return false;
    }

    unloadModel();

    status_ = TessBackendStatus{};
    status_.requested_backend_mode = backend_mode;
    status_.requested_gpu_layers = std::max(0, n_gpu_layers);

    const TessGpuDeviceInfo gpu = probeGpuDevice();
    status_.gpu_device_name = gpu.name;
    status_.gpu_device_desc = gpu.description;

    const auto mode = static_cast<ComputeBackendMode>(std::clamp(backend_mode, 0, 2));
    const bool wants_gpu = (mode != ComputeBackendMode::CPU_ONLY) && (n_gpu_layers > 0);

    std::string load_err;
    bool loaded = false;
    bool used_gpu = false;
    int actual_requested_gpu_layers = 0;

    if (wants_gpu && gpu.gpu_available) {
        actual_requested_gpu_layers = std::max(0, n_gpu_layers);
        loaded = tryLoadWithParams(model_path, n_ctx, n_threads, n_batch, false, actual_requested_gpu_layers, load_err);
        if (loaded) {
            used_gpu = true;
        } else {
            status_.fallback_reason = "Vulkan GPU load failed (" + load_err + "); recovered on CPU";
            // Clean fallback to pure CPU devices.
            loaded = tryLoadWithParams(model_path, n_ctx, n_threads, n_batch, true, 0, load_err);
        }
    } else {
        if (mode == ComputeBackendMode::VULKAN_GPU && !gpu.gpu_available) {
            status_.fallback_reason = "No Vulkan GPU device detected by ggml; running on CPU";
        }
        loaded = tryLoadWithParams(model_path, n_ctx, n_threads, n_batch, true, 0, load_err);
    }

    if (!loaded) {
        last_error_ = load_err;
        status_.model_loaded = false;
        status_.using_gpu = false;
        status_.active_backend = "Unavailable";
        return false;
    }

    const int total_layers = std::max(0, static_cast<int>(llama_model_n_layer(model_)));
    status_.model_loaded = true;
    status_.total_layers = total_layers;
    if (used_gpu && gpu.gpu_available && actual_requested_gpu_layers > 0) {
        status_.using_gpu = true;
        status_.offloaded_layers = std::min(total_layers, actual_requested_gpu_layers);
        status_.active_backend = "Vulkan GPU (" + (gpu.description.empty() ? gpu.name : gpu.description) + ")";
    } else {
        status_.using_gpu = false;
        status_.offloaded_layers = 0;
        status_.active_backend = cpuBackendLabel();
    }
    return true;
}

void TessLlamaEngine::unloadModel() {
    if (batch_) {
        llama_batch_ext_free(batch_);
        batch_ = nullptr;
    }
    if (ctx_) {
        llama_free(ctx_);
        ctx_ = nullptr;
    }
    if (model_) {
        llama_model_free(model_);
        model_ = nullptr;
    }
    tokens_in_kv_.clear();
    cancel_requested_.store(false, std::memory_order_relaxed);
    status_.model_loaded = false;
    status_.using_gpu = false;
    status_.offloaded_layers = 0;
    status_.total_layers = 0;
}

void TessLlamaEngine::shutdown() {
    unloadModel();
    if (backend_initialized_) {
        llama_backend_free();
        backend_initialized_ = false;
    }
}

bool TessLlamaEngine::isModelLoaded() const {
    return model_ != nullptr && ctx_ != nullptr && batch_ != nullptr;
}

void TessLlamaEngine::setThreads(int n_threads) {
    n_threads_ = std::clamp(n_threads, 1, 8);
    if (ctx_) {
        llama_set_n_threads(ctx_, n_threads_, n_threads_);
    }
}

void TessLlamaEngine::requestCancel() {
    cancel_requested_.store(true, std::memory_order_relaxed);
}

int TessLlamaEngine::countTokens(const std::string& text) const {
    if (!model_ || text.empty()) {
        return 0;
    }
    const llama_vocab* vocab = llama_model_get_vocab(model_);
    const auto tokens = tokenizeText(vocab, text, false, true);
    return static_cast<int>(tokens.size());
}

std::string TessLlamaEngine::systemInfo() const {
    const char* info = llama_print_system_info();
    return info ? std::string(info) : "";
}

std::string TessLlamaEngine::loadedBackends() const {
    std::ostringstream oss;
    const size_t reg_count = ggml_backend_reg_count();
    for (size_t i = 0; i < reg_count; ++i) {
        if (i > 0) oss << ", ";
        const char* name = ggml_backend_reg_name(ggml_backend_reg_get(i));
        oss << (name ? name : "unknown");
    }
    const size_t dev_count = ggml_backend_dev_count();
    if (dev_count > 0) {
        oss << " [devices: ";
        for (size_t i = 0; i < dev_count; ++i) {
            if (i > 0) oss << ", ";
            ggml_backend_dev_t dev = ggml_backend_dev_get(i);
            const char* name = ggml_backend_dev_name(dev);
            const char* desc = ggml_backend_dev_description(dev);
            oss << (name ? name : "unknown");
            if (desc && desc[0] != '\0' && std::strcmp(desc, name ? name : "") != 0) {
                oss << "(" << desc << ")";
            }
        }
        oss << "]";
    }
    return oss.str();
}

bool TessLlamaEngine::decodeBatchRange(
    const std::vector<int32_t>& tokens,
    int start_pos,
    int count,
    bool want_last_logit
) {
    llama_batch_ext_clear(batch_);
    for (int i = 0; i < count; ++i) {
        const int32_t idx = llama_batch_ext_add_token(batch_, 0, tokens[static_cast<size_t>(i)]);
        if (idx < 0) {
            last_error_ = "llama_batch_ext_add_token failed with code " + std::to_string(idx);
            return false;
        }
        const llama_pos pos = static_cast<llama_pos>(start_pos + i);
        if (!llama_batch_ext_set_pos(batch_, idx, &pos)) {
            last_error_ = "llama_batch_ext_set_pos failed";
            return false;
        }
        const bool want_logits = want_last_logit && (i == count - 1);
        if (!llama_batch_ext_set_output_logits(batch_, idx, want_logits)) {
            last_error_ = "llama_batch_ext_set_output_logits failed";
            return false;
        }
    }
    const int32_t rc = llama_process(ctx_, LLAMA_PROCESS_TYPE_DECODE, batch_);
    if (rc != 0) {
        if (!cancel_requested_.load(std::memory_order_relaxed)) {
            last_error_ = "llama_process failed with code " + std::to_string(rc);
        }
        return false;
    }
    return true;
}

TessGenerationStats TessLlamaEngine::generateStream(
    const std::string& prompt,
    int max_tokens,
    float temperature,
    float top_p,
    int top_k,
    float repeat_penalty,
    const std::function<bool(const std::string&)>& on_token
) {
    TessGenerationStats stats;
    stats.context_limit = n_ctx_;

    if (!isModelLoaded()) {
        stats.error = "Model is not loaded";
        last_error_ = stats.error;
        return stats;
    }

    cancel_requested_.store(false, std::memory_order_relaxed);
    last_error_.clear();

    const llama_vocab* vocab = llama_model_get_vocab(model_);
    const int32_t n_vocab = llama_vocab_n_tokens(vocab);
    std::vector<int32_t> prompt_tokens = tokenizeText(vocab, prompt, false, true);
    if (prompt_tokens.empty()) {
        stats.error = "Prompt tokenized to zero tokens";
        last_error_ = stats.error;
        return stats;
    }

    const int safe_max_tokens = std::clamp(max_tokens, 16, std::max(16, n_ctx_ / 2));
    const int max_prompt_tokens = std::max(64, n_ctx_ - safe_max_tokens - 8);
    if (static_cast<int>(prompt_tokens.size()) > max_prompt_tokens) {
        const size_t drop = prompt_tokens.size() - static_cast<size_t>(max_prompt_tokens);
        prompt_tokens.erase(prompt_tokens.begin(), prompt_tokens.begin() + static_cast<ptrdiff_t>(drop));
        tokens_in_kv_.clear();
    }
    stats.prompt_tokens = static_cast<int>(prompt_tokens.size());

    size_t common_len = 0;
    const size_t max_common = std::min(tokens_in_kv_.size(), prompt_tokens.size());
    while (common_len < max_common && tokens_in_kv_[common_len] == prompt_tokens[common_len]) {
        ++common_len;
    }
    if (common_len == prompt_tokens.size() && common_len > 0) {
        --common_len;
    }
    stats.cached_prefix_tokens = static_cast<int>(common_len);

    llama_memory_t mem = llama_get_memory(ctx_);
    if (common_len == 0) {
        llama_memory_clear(mem, true);
        tokens_in_kv_.clear();
    } else if (common_len < tokens_in_kv_.size()) {
        if (!llama_memory_seq_rm(mem, 0, static_cast<llama_pos>(common_len), -1)) {
            llama_memory_clear(mem, true);
            tokens_in_kv_.clear();
            common_len = 0;
            stats.cached_prefix_tokens = 0;
        } else {
            tokens_in_kv_.resize(common_len);
        }
    }

    const auto t_start = SteadyClock::now();

    const size_t prompt_len = prompt_tokens.size();
    for (size_t offset = common_len; offset < prompt_len; offset += static_cast<size_t>(n_batch_)) {
        if (cancel_requested_.load(std::memory_order_relaxed)) {
            stats.cancelled = true;
            stats.context_used = static_cast<int>(tokens_in_kv_.size());
            return stats;
        }
        const size_t chunk_len = std::min(static_cast<size_t>(n_batch_), prompt_len - offset);
        std::vector<int32_t> chunk(
            prompt_tokens.begin() + static_cast<ptrdiff_t>(offset),
            prompt_tokens.begin() + static_cast<ptrdiff_t>(offset + chunk_len)
        );
        const bool is_last_chunk = (offset + chunk_len == prompt_len);
        if (!decodeBatchRange(chunk, static_cast<int>(offset), static_cast<int>(chunk_len), is_last_chunk)) {
            if (cancel_requested_.load(std::memory_order_relaxed)) {
                stats.cancelled = true;
            } else {
                stats.error = last_error_;
            }
            stats.context_used = static_cast<int>(tokens_in_kv_.size());
            return stats;
        }
        tokens_in_kv_.insert(tokens_in_kv_.end(), chunk.begin(), chunk.end());
    }

    const auto t_prompt_done = SteadyClock::now();
    stats.prompt_eval_ms = elapsedMs(t_start, t_prompt_done);

    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler* smpl = llama_sampler_chain_init(sparams);
    const int safe_top_k = std::max(1, top_k);
    const float safe_top_p = std::clamp(top_p, 0.05f, 1.0f);
    const float safe_temp = std::clamp(temperature, 0.0f, 2.0f);
    const float safe_penalty = std::max(1.0f, repeat_penalty);

    std::random_device rd;
    const uint32_t seed = static_cast<uint32_t>(rd());

    llama_sampler_chain_add(smpl, llama_sampler_init_top_k(safe_top_k));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(safe_top_p, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(n_vocab, 64, safe_penalty, 0.0f, 0.0f));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(safe_temp));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(seed));

    std::string pending_buf;
    bool got_first_token = false;
    bool hit_stop = false;
    const auto t_gen_start = SteadyClock::now();

    auto emitChunk = [&](const std::string& raw) -> bool {
        if (raw.empty()) {
            return true;
        }
        const std::string safe = sanitizeUtf8(raw);
        if (safe.empty() || !on_token) {
            return true;
        }
        if (!got_first_token) {
            got_first_token = true;
            stats.ttft_ms = elapsedMs(t_start, SteadyClock::now());
        }
        if (!on_token(safe)) {
            cancel_requested_.store(true, std::memory_order_relaxed);
            stats.cancelled = true;
            return false;
        }
        return true;
    };

    for (int step = 0; step < safe_max_tokens; ++step) {
        if (cancel_requested_.load(std::memory_order_relaxed)) {
            stats.cancelled = true;
            break;
        }
        if (static_cast<int>(tokens_in_kv_.size()) >= n_ctx_ - 2) {
            break;
        }

        const llama_token next_tok = llama_sampler_sample(smpl, ctx_, -1);
        llama_sampler_accept(smpl, next_tok);

        if (llama_vocab_is_eog(vocab, next_tok)) {
            break;
        }

        const std::string piece = tokenToPiece(vocab, next_tok);
        ++stats.generated_tokens;

        if (!piece.empty()) {
            pending_buf += piece;

            const size_t stop_pos = findFirstStopString(pending_buf);
            if (stop_pos != std::string::npos) {
                const std::string before_stop = pending_buf.substr(0, stop_pos);
                pending_buf.clear();
                emitChunk(before_stop);
                hit_stop = true;
                break;
            }

            size_t hold = longestStopPrefixLen(pending_buf);
            const size_t utf8_hold = trailingIncompleteUtf8Len(pending_buf);
            if (utf8_hold > hold) {
                hold = utf8_hold;
            }
            if (pending_buf.size() > hold) {
                const size_t emit_len = pending_buf.size() - hold;
                const std::string to_emit = pending_buf.substr(0, emit_len);
                pending_buf.erase(0, emit_len);
                if (!emitChunk(to_emit)) {
                    break;
                }
            }
        }

        std::vector<int32_t> one = { next_tok };
        const int next_pos = static_cast<int>(tokens_in_kv_.size());
        if (!decodeBatchRange(one, next_pos, 1, true)) {
            if (cancel_requested_.load(std::memory_order_relaxed)) {
                stats.cancelled = true;
            } else {
                stats.error = last_error_;
            }
            break;
        }
        tokens_in_kv_.push_back(next_tok);
    }

    if (!hit_stop && !stats.cancelled && stats.error.empty() && !pending_buf.empty()) {
        const size_t stop_pos = findFirstStopString(pending_buf);
        const std::string tail = (stop_pos == std::string::npos)
            ? pending_buf
            : pending_buf.substr(0, stop_pos);
        emitChunk(tail);
    }

    llama_sampler_free(smpl);

    const auto t_end = SteadyClock::now();
    stats.generation_ms = elapsedMs(t_gen_start, t_end);
    if (!got_first_token) {
        stats.ttft_ms = stats.prompt_eval_ms;
    }
    if (stats.generation_ms > 0.0 && stats.generated_tokens > 0) {
        stats.tokens_per_sec = (static_cast<double>(stats.generated_tokens) * 1000.0) / stats.generation_ms;
    }
    stats.context_used = static_cast<int>(tokens_in_kv_.size());
    return stats;
}

bool TessLlamaEngine::isValidUtf8(const std::string& s) {
    size_t i = 0;
    const size_t n = s.size();
    while (i < n) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        if (c <= 0x7F) {
            ++i;
        } else if ((c & 0xE0) == 0xC0) {
            if (i + 1 >= n || (static_cast<unsigned char>(s[i + 1]) & 0xC0) != 0x80) return false;
            if (c < 0xC2) return false;
            i += 2;
        } else if ((c & 0xF0) == 0xE0) {
            if (i + 2 >= n) return false;
            const unsigned char c1 = static_cast<unsigned char>(s[i + 1]);
            const unsigned char c2 = static_cast<unsigned char>(s[i + 2]);
            if ((c1 & 0xC0) != 0x80 || (c2 & 0xC0) != 0x80) return false;
            if (c == 0xE0 && c1 < 0xA0) return false;
            if (c == 0xED && c1 >= 0xA0) return false;
            i += 3;
        } else if ((c & 0xF8) == 0xF0) {
            if (i + 3 >= n) return false;
            const unsigned char c1 = static_cast<unsigned char>(s[i + 1]);
            const unsigned char c2 = static_cast<unsigned char>(s[i + 2]);
            const unsigned char c3 = static_cast<unsigned char>(s[i + 3]);
            if ((c1 & 0xC0) != 0x80 || (c2 & 0xC0) != 0x80 || (c3 & 0xC0) != 0x80) return false;
            if (c == 0xF0 && c1 < 0x90) return false;
            if (c > 0xF4 || (c == 0xF4 && c1 > 0x8F)) return false;
            i += 4;
        } else {
            return false;
        }
    }
    return true;
}

std::string TessLlamaEngine::sanitizeUtf8(const std::string& s) {
    if (isValidUtf8(s)) {
        return s;
    }
    std::string out;
    out.reserve(s.size());
    size_t i = 0;
    const size_t n = s.size();
    while (i < n) {
        const unsigned char c = static_cast<unsigned char>(s[i]);
        if (c <= 0x7F) {
            out.push_back(static_cast<char>(c));
            ++i;
        } else if ((c & 0xE0) == 0xC0 && c >= 0xC2 && i + 1 < n &&
                   (static_cast<unsigned char>(s[i + 1]) & 0xC0) == 0x80) {
            out.append(s, i, 2);
            i += 2;
        } else if ((c & 0xF0) == 0xE0 && i + 2 < n &&
                   (static_cast<unsigned char>(s[i + 1]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(s[i + 2]) & 0xC0) == 0x80 &&
                   !(c == 0xE0 && static_cast<unsigned char>(s[i + 1]) < 0xA0) &&
                   !(c == 0xED && static_cast<unsigned char>(s[i + 1]) >= 0xA0)) {
            out.append(s, i, 3);
            i += 3;
        } else if ((c & 0xF8) == 0xF0 && i + 3 < n &&
                   (static_cast<unsigned char>(s[i + 1]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(s[i + 2]) & 0xC0) == 0x80 &&
                   (static_cast<unsigned char>(s[i + 3]) & 0xC0) == 0x80 &&
                   !(c == 0xF0 && static_cast<unsigned char>(s[i + 1]) < 0x90) &&
                   !(c > 0xF4 || (c == 0xF4 && static_cast<unsigned char>(s[i + 1]) > 0x8F))) {
            out.append(s, i, 4);
            i += 4;
        } else {
            ++i;
        }
    }
    return out;
}

} // namespace tess
