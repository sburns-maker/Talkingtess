#include "sherpa-onnx/c-api/c-api.h"
#include "tess_llama_engine.h"

#include <atomic>
#include <chrono>
#include <cmath>
#include <condition_variable>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <deque>
#include <fstream>
#include <iostream>
#include <mutex>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

using SteadyClock = std::chrono::steady_clock;

static double msSince(SteadyClock::time_point t0) {
    return std::chrono::duration<double, std::milli>(SteadyClock::now() - t0).count();
}

static long readRssMb() {
    std::ifstream in("/proc/self/statm");
    long s = 0, r = 0;
    if (in >> s >> r) {
        return (r * (sysconf(_SC_PAGESIZE) / 1024)) / 1024;
    }
    return -1;
}

struct AudioStats {
    int samples = 0;
    int sample_rate = 0;
    double duration_sec = 0.0;
    double synth_ms = 0.0;
    double rtf = 0.0;
    double peak = 0.0;
    double rms = 0.0;
    int non_finite = 0;
};

static AudioStats measureAudio(const SherpaOnnxGeneratedAudio* a, double synth_ms) {
    AudioStats st;
    if (!a || a->n <= 0 || a->sample_rate <= 0) return st;
    st.samples = a->n;
    st.sample_rate = a->sample_rate;
    st.duration_sec = static_cast<double>(a->n) / a->sample_rate;
    st.synth_ms = synth_ms;
    st.rtf = st.duration_sec > 0.0 ? (synth_ms / 1000.0) / st.duration_sec : 0.0;
    double sum_sq = 0.0;
    for (int i = 0; i < a->n; ++i) {
        float x = a->samples[i];
        if (!std::isfinite(x)) {
            ++st.non_finite;
            continue;
        }
        double ax = std::fabs(x);
        if (ax > st.peak) st.peak = ax;
        sum_sq += x * x;
    }
    st.rms = std::sqrt(sum_sq / a->n);
    return st;
}

static const SherpaOnnxOfflineTts* createKokoro(
    const std::string& dir,
    const std::string& model_file,
    const std::string& lexicon_file,
    const std::string& tn_path,
    int threads
) {
    std::string model = dir + "/" + model_file;
    std::string voices = dir + "/voices.bin";
    std::string tokens = dir + "/tokens.txt";
    std::string lex = dir + "/" + lexicon_file;
    SherpaOnnxOfflineTtsConfig cfg;
    std::memset(&cfg, 0, sizeof(cfg));
    cfg.model.kokoro.model = model.c_str();
    cfg.model.kokoro.voices = voices.c_str();
    cfg.model.kokoro.tokens = tokens.c_str();
    cfg.model.kokoro.lexicon = lex.c_str();
    cfg.model.kokoro.length_scale = 1.0f;
    cfg.model.num_threads = threads;
    cfg.model.debug = 0;
    cfg.model.provider = "cpu";
    cfg.rule_fsts = tn_path.empty() ? nullptr : tn_path.c_str();
    cfg.max_num_sentences = 1;
    cfg.silence_scale = 0.2f;
    return SherpaOnnxCreateOfflineTts(&cfg);
}

static std::atomic<int> g_cancel_cb_calls{0};
static int32_t cancelImmediatelyCallback(const float*, int32_t, float, void*) {
    g_cancel_cb_calls.fetch_add(1);
    return 0; // Abort synthesis immediately
}

static bool writeWavPcm16(const std::string& path, const float* samples, int n, int sr) {
    std::ofstream out(path, std::ios::binary);
    if (!out) return false;
    uint32_t data_bytes = static_cast<uint32_t>(n) * 2;
    uint32_t riff_size = 36 + data_bytes;
    uint16_t audio_fmt = 1, channels = 1, block_align = 2, bits = 16;
    uint32_t fmt_size = 16, byte_rate = static_cast<uint32_t>(sr) * 2;
    out.write("RIFF", 4);
    out.write(reinterpret_cast<const char*>(&riff_size), 4);
    out.write("WAVEfmt ", 8);
    out.write(reinterpret_cast<const char*>(&fmt_size), 4);
    out.write(reinterpret_cast<const char*>(&audio_fmt), 2);
    out.write(reinterpret_cast<const char*>(&channels), 2);
    out.write(reinterpret_cast<const char*>(&sr), 4);
    out.write(reinterpret_cast<const char*>(&byte_rate), 4);
    out.write(reinterpret_cast<const char*>(&block_align), 2);
    out.write(reinterpret_cast<const char*>(&bits), 2);
    out.write("data", 4);
    out.write(reinterpret_cast<const char*>(&data_bytes), 4);
    for (int i = 0; i < n; ++i) {
        float x = std::max(-1.0f, std::min(1.0f, samples[i] * 2.2f));
        int16_t s = static_cast<int16_t>(std::lround(x * 32767.0f));
        out.write(reinterpret_cast<const char*>(&s), 2);
    }
    return out.good();
}

int main(int argc, char** argv) {
    if (argc < 5) {
        std::cerr << "Usage: " << argv[0]
                  << " <kokoro_dir> <english_tn.fst> <qwen3_0.6b.gguf> <out_wav>\n";
        return 2;
    }
    const std::string kokoro_dir = argv[1];
    const std::string tn_path = argv[2];
    const std::string llm_path = argv[3];
    const std::string out_wav = argv[4];

    const long rss_start = readRssMb();
    std::cout << "RSS start: " << rss_start << " MB\n";

    // 1. Load Kokoro INT8 (US lexicon) with 2 threads
    auto t0 = SteadyClock::now();
    const SherpaOnnxOfflineTts* tts_us = createKokoro(kokoro_dir, "model.int8.onnx", "lexicon-us-en.txt", tn_path, 2);
    if (!tts_us) {
        std::cerr << "FAIL: createKokoro US returned null\n";
        return 1;
    }
    const double kokoro_load_ms = msSince(t0);
    const long rss_kokoro = readRssMb();
    std::cout << "Kokoro INT8 US loaded in " << kokoro_load_ms << " ms, sr="
              << SherpaOnnxOfflineTtsSampleRate(tts_us) << ", speakers="
              << SherpaOnnxOfflineTtsNumSpeakers(tts_us) << ", RSS=" << rss_kokoro << " MB\n";

    const std::string sample_text = "Hey! It is 3:30 PM, and it costs $12.50. I am so glad we can talk with a warm, natural voice.";

    // 2. Test multiple US female voices (af_heart=3, af_bella=2)
    auto synthOne = [&](const SherpaOnnxOfflineTts* tts, int sid, float speed, const std::string& text, const char* label, const std::string& save_path = "") {
        SherpaOnnxGenerationConfig gc;
        std::memset(&gc, 0, sizeof(gc));
        gc.sid = sid;
        gc.speed = speed;
        gc.silence_scale = 0.2f;
        auto g0 = SteadyClock::now();
        const SherpaOnnxGeneratedAudio* audio = SherpaOnnxOfflineTtsGenerateWithConfig(tts, text.c_str(), &gc, nullptr, nullptr);
        double elapsed = msSince(g0);
        AudioStats st = measureAudio(audio, elapsed);
        std::cout << "  [" << label << "] dur=" << st.duration_sec << "s synth=" << st.synth_ms
                  << "ms RTF=" << st.rtf << " peak=" << st.peak << " rms=" << st.rms
                  << " nonFinite=" << st.non_finite << "\n";
        if (!save_path.empty() && audio) {
            writeWavPcm16(save_path, audio->samples, audio->n, audio->sample_rate);
        }
        if (audio) SherpaOnnxDestroyOfflineTtsGeneratedAudio(audio);
        return st;
    };

    std::cout << "\n=== 1. Voice & Speed Verification (US) ===\n";
    auto st_heart_slow = synthOne(tts_us, 3, 0.85f, sample_text, "af_heart 0.85x");
    auto st_heart_norm = synthOne(tts_us, 3, 1.00f, sample_text, "af_heart 1.00x", out_wav);
    auto st_heart_fast = synthOne(tts_us, 3, 1.25f, sample_text, "af_heart 1.25x");
    auto st_bella = synthOne(tts_us, 2, 1.00f, "Hi there! I'm Bella, checking pronunciation for today.", "af_bella 1.00x");

    if (st_heart_norm.non_finite != 0 || st_heart_norm.rms < 0.01 || st_bella.rms < 0.01) {
        std::cerr << "FAIL: invalid or silent neural audio\n";
        return 1;
    }
    if (!(st_heart_slow.duration_sec > st_heart_norm.duration_sec &&
          st_heart_norm.duration_sec > st_heart_fast.duration_sec)) {
        std::cerr << "FAIL: speed scaling did not order durations properly\n";
        return 1;
    }

    // 3. Test mid-synthesis cancellation
    std::cout << "\n=== 2. Mid-Synthesis Cancellation ===\n";
    g_cancel_cb_calls.store(0);
    SherpaOnnxGenerationConfig cancel_gc;
    std::memset(&cancel_gc, 0, sizeof(cancel_gc));
    cancel_gc.sid = 3;
    cancel_gc.speed = 1.0f;
    cancel_gc.silence_scale = 0.2f;
    const std::string long_text =
        "This is sentence one about space exploration. "
        "This is sentence two about oceans and coral reefs. "
        "This is sentence three about warm coffee on a rainy morning.";
    const SherpaOnnxGeneratedAudio* cancelled_audio = SherpaOnnxOfflineTtsGenerateWithConfig(
        tts_us, long_text.c_str(), &cancel_gc, cancelImmediatelyCallback, nullptr
    );
    std::cout << "  callback_invocations=" << g_cancel_cb_calls.load()
              << " returned_samples=" << (cancelled_audio ? cancelled_audio->n : 0) << "\n";
    if (cancelled_audio) SherpaOnnxDestroyOfflineTtsGeneratedAudio(cancelled_audio);
    if (g_cancel_cb_calls.load() < 1) {
        std::cerr << "FAIL: cancellation callback was never invoked\n";
        return 1;
    }

    // 4. Simultaneous Qwen3-0.6B (llama.cpp, 2 threads) + Kokoro 82M INT8 (sherpa-onnx, 2 threads)
    std::cout << "\n=== 3. Simultaneous LLM + Kokoro TTS Streaming ===\n";
    tess::TessLlamaEngine llm;
    if (!llm.initBackend("") || !llm.loadModel(llm_path, 2048, 2, 256)) {
        std::cerr << "FAIL: llm load failed: " << llm.lastError() << "\n";
        return 1;
    }
    const long rss_both_loaded = readRssMb();
    std::cout << "  Both loaded RSS: " << rss_both_loaded << " MB\n";

    std::mutex mtx;
    std::condition_variable cv;
    std::deque<std::string> sentence_q;
    bool llm_done = false;
    double ttfa_ms = -1.0;
    int sentences_synthesized = 0;
    double total_audio_sec = 0.0;
    double total_tts_ms = 0.0;
    auto turn_start = SteadyClock::now();

    std::thread tts_worker([&]() {
        while (true) {
            std::string sentence;
            {
                std::unique_lock<std::mutex> lock(mtx);
                cv.wait(lock, [&]() { return !sentence_q.empty() || llm_done; });
                if (sentence_q.empty() && llm_done) break;
                sentence = std::move(sentence_q.front());
                sentence_q.pop_front();
            }
            SherpaOnnxGenerationConfig gc;
            std::memset(&gc, 0, sizeof(gc));
            gc.sid = 3;
            gc.speed = 1.0f;
            gc.silence_scale = 0.2f;
            auto g0 = SteadyClock::now();
            const SherpaOnnxGeneratedAudio* a = SherpaOnnxOfflineTtsGenerateWithConfig(
                tts_us, sentence.c_str(), &gc, nullptr, nullptr
            );
            double synth_ms = msSince(g0);
            if (ttfa_ms < 0.0) ttfa_ms = msSince(turn_start);
            auto st = measureAudio(a, synth_ms);
            if (a) SherpaOnnxDestroyOfflineTtsGeneratedAudio(a);
            sentences_synthesized++;
            total_audio_sec += st.duration_sec;
            total_tts_ms += st.synth_ms;
            std::cout << "  [TTS #" << sentences_synthesized << "] \"" << sentence
                      << "\" -> dur=" << st.duration_sec << "s synth=" << st.synth_ms
                      << "ms RTF=" << st.rtf << "\n";
        }
    });

    const std::string prompt =
        "<|im_start|>system\n"
        "You are Tess, a warm AI companion on a live video call. "
        "Reply in exactly 2 short cheerful sentences with no markdown or emojis.<|im_end|>\n"
        "<|im_start|>user\nSay hi and tell me one cozy tip for a rainy afternoon.<|im_end|>\n"
        "<|im_start|>assistant\n<think>\n\n</think>\n\n";

    std::string pending;
    std::string full_reply;
    auto pushReady = [&](const std::string& s) {
        if (s.size() < 4) return;
        std::lock_guard<std::mutex> lock(mtx);
        sentence_q.push_back(s);
        cv.notify_one();
    };
    const auto llm_stats = llm.generateStream(prompt, 96, 0.4f, 0.85f, 20, 1.1f, [&](const std::string& tok) {
        full_reply += tok;
        pending += tok;
        for (size_t i = 0; i + 1 < pending.size(); ++i) {
            char c = pending[i];
            if ((c == '.' || c == '!' || c == '?') && pending[i + 1] == ' ' && i >= 6) {
                std::string sent = pending.substr(0, i + 1);
                pending.erase(0, i + 2);
                pushReady(sent);
                break;
            }
        }
        return true;
    });
    if (!pending.empty()) pushReady(pending);
    {
        std::lock_guard<std::mutex> lock(mtx);
        llm_done = true;
    }
    cv.notify_all();
    tts_worker.join();

    const long rss_peak_end = readRssMb();
    std::cout << "  LLM reply: \"" << full_reply << "\"\n";
    std::cout << "  LLM TTFT=" << llm_stats.ttft_ms << "ms speed=" << llm_stats.tokens_per_sec
              << " tok/s gen=" << llm_stats.generated_tokens << "\n";
    std::cout << "  Simultaneous TTFA=" << ttfa_ms << "ms sentences=" << sentences_synthesized
              << " audio=" << total_audio_sec << "s tts_ms=" << total_tts_ms
              << " avg_RTF=" << (total_audio_sec > 0 ? (total_tts_ms / 1000.0) / total_audio_sec : 0)
              << " RSS_end=" << rss_peak_end << " MB\n";

    llm.unloadModel();
    llm.shutdown();
    SherpaOnnxDestroyOfflineTts(tts_us);

    // 5. Verify UK British English voice (bf_emma=21) with lexicon-gb-en.txt
    std::cout << "\n=== 4. British English Voice (bf_emma) ===\n";
    const SherpaOnnxOfflineTts* tts_uk = createKokoro(kokoro_dir, "model.int8.onnx", "lexicon-gb-en.txt", tn_path, 2);
    if (!tts_uk) {
        std::cerr << "FAIL: createKokoro UK returned null\n";
        return 1;
    }
    auto st_emma = synthOne(tts_uk, 21, 1.0f, "Hello! Lovely to have a proper chat with you today.", "bf_emma 1.00x");
    SherpaOnnxDestroyOfflineTts(tts_uk);
    if (st_emma.non_finite != 0 || st_emma.rms < 0.01) {
        std::cerr << "FAIL: UK voice silent or invalid\n";
        return 1;
    }

    if (sentences_synthesized < 1 || llm_stats.generated_tokens < 4) {
        std::cerr << "FAIL: simultaneous LLM+TTS did not complete properly\n";
        return 1;
    }

    std::cout << "\nALL KOKORO + SIMULTANEOUS LLAMA.CPP NATIVE TESTS PASSED!\n";
    return 0;
}
