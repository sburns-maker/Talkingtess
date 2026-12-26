#pragma once

#include <atomic>
#include <functional>
#include <string>
#include <vector>

struct llama_model;
struct llama_context;
struct llama_batch_ext;

namespace tess {

enum class ComputeBackendMode : int {
    AUTO = 0,
    CPU_ONLY = 1,
    VULKAN_GPU = 2,
};

struct TessGpuDeviceInfo {
    bool gpu_available = false;
    std::string name;
    std::string description;
    size_t free_bytes = 0;
    size_t total_bytes = 0;
};

struct TessBackendStatus {
    bool model_loaded = false;
    bool using_gpu = false;
    std::string active_backend;
    std::string gpu_device_name;
    std::string gpu_device_desc;
    int offloaded_layers = 0;
    int total_layers = 0;
    int requested_backend_mode = static_cast<int>(ComputeBackendMode::AUTO);
    int requested_gpu_layers = 0;
    std::string fallback_reason;
};

struct TessGenerationStats {
    int prompt_tokens = 0;
    int cached_prefix_tokens = 0;
    int generated_tokens = 0;
    int context_used = 0;
    int context_limit = 0;
    double prompt_eval_ms = 0.0;
    double ttft_ms = 0.0;
    double generation_ms = 0.0;
    double tokens_per_sec = 0.0;
    bool cancelled = false;
    std::string error;
};

/**
 * Pure C++17 inference wrapper around llama.cpp's stable C API.
 * Supports CPU (ARM KleidiAI) and dynamic Vulkan GPU offloading with automatic CPU recovery.
 * Shared between the Android JNI bridge and the standalone Linux host test harness.
 *
 * Threading contract:
 *  - Only one generation/load/unload call may run at a time (serialized by caller).
 *  - requestCancel() is lock-free and safe to call from any thread (e.g. Android UI thread).
 */
class TessLlamaEngine {
public:
    TessLlamaEngine() = default;
    ~TessLlamaEngine();

    TessLlamaEngine(const TessLlamaEngine&) = delete;
    TessLlamaEngine& operator=(const TessLlamaEngine&) = delete;

    bool initBackend(const std::string& native_lib_dir);
    TessGpuDeviceInfo probeGpuDevice() const;
    std::string probeGpuJson() const;

    bool loadModel(
        const std::string& model_path,
        int n_ctx = 2048,
        int n_threads = 4,
        int n_batch = 256,
        int backend_mode = static_cast<int>(ComputeBackendMode::AUTO),
        int n_gpu_layers = 0
    );
    void unloadModel();
    void shutdown();

    bool isModelLoaded() const;
    void setThreads(int n_threads);
    void requestCancel();
    int countTokens(const std::string& text) const;
    int contextLimit() const { return n_ctx_; }
    std::string systemInfo() const;
    std::string loadedBackends() const;
    TessBackendStatus backendStatus() const { return status_; }
    std::string backendStatusJson() const;
    std::string lastError() const { return last_error_; }

    /**
     * Generates a response stream for [prompt].
     * Invokes [on_token] with validated UTF-8 text chunks as they arrive.
     * Returning false from [on_token] cancels generation cleanly.
     */
    TessGenerationStats generateStream(
        const std::string& prompt,
        int max_tokens,
        float temperature,
        float top_p,
        int top_k,
        float repeat_penalty,
        const std::function<bool(const std::string&)>& on_token
    );

    static bool isValidUtf8(const std::string& s);
    static std::string sanitizeUtf8(const std::string& s);
    static std::string escapeJson(const std::string& s);

private:
    bool tryLoadWithParams(
        const std::string& model_path,
        int n_ctx,
        int n_threads,
        int n_batch,
        bool force_cpu_devices,
        int n_gpu_layers,
        std::string& out_error
    );
    bool decodeBatchRange(const std::vector<int32_t>& tokens, int start_pos, int count, bool want_last_logit);

    bool backend_initialized_ = false;
    llama_model* model_ = nullptr;
    llama_context* ctx_ = nullptr;
    llama_batch_ext* batch_ = nullptr;
    int n_ctx_ = 2048;
    int n_batch_ = 256;
    int n_threads_ = 4;
    std::vector<int32_t> tokens_in_kv_;
    std::atomic<bool> cancel_requested_{false};
    TessBackendStatus status_;
    std::string last_error_;
};

} // namespace tess
