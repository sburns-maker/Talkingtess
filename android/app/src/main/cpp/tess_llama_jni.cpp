#include "tess_llama_engine.h"

#include "llama.h"

#include <android/log.h>
#include <jni.h>

#include <string>

#define LOG_TAG "TessLlamaJNI"

namespace {

tess::TessLlamaEngine g_engine;

void androidLogCallback(enum ggml_log_level level, const char* text, void*) {
    if (!text) return;
    int prio = ANDROID_LOG_DEBUG;
    switch (level) {
        case GGML_LOG_LEVEL_ERROR: prio = ANDROID_LOG_ERROR; break;
        case GGML_LOG_LEVEL_WARN:  prio = ANDROID_LOG_WARN; break;
        case GGML_LOG_LEVEL_INFO:  prio = ANDROID_LOG_INFO; break;
        default:                   prio = ANDROID_LOG_DEBUG; break;
    }
    __android_log_print(prio, LOG_TAG, "%s", text);
}

std::string fromJString(JNIEnv* env, jstring jstr) {
    if (!jstr) return {};
    const char* chars = env->GetStringUTFChars(jstr, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(jstr, chars);
    return result;
}

jstring toSafeJString(JNIEnv* env, const std::string& raw) {
    const std::string clean = tess::TessLlamaEngine::sanitizeUtf8(raw);
    return env->NewStringUTF(clean.c_str());
}

jobject makeStatsObject(JNIEnv* env, const tess::TessGenerationStats& stats) {
    jclass cls = env->FindClass("com/talkingtess/avatar/llm/NativeGenerationStats");
    if (!cls) {
        return nullptr;
    }
    jmethodID ctor = env->GetMethodID(cls, "<init>", "(IIIIIDDDDZLjava/lang/String;)V");
    if (!ctor) {
        env->DeleteLocalRef(cls);
        return nullptr;
    }
    jstring jerr = toSafeJString(env, stats.error);
    jobject obj = env->NewObject(
        cls,
        ctor,
        static_cast<jint>(stats.prompt_tokens),
        static_cast<jint>(stats.cached_prefix_tokens),
        static_cast<jint>(stats.generated_tokens),
        static_cast<jint>(stats.context_used),
        static_cast<jint>(stats.context_limit),
        static_cast<jdouble>(stats.prompt_eval_ms),
        static_cast<jdouble>(stats.ttft_ms),
        static_cast<jdouble>(stats.generation_ms),
        static_cast<jdouble>(stats.tokens_per_sec),
        static_cast<jboolean>(stats.cancelled ? JNI_TRUE : JNI_FALSE),
        jerr
    );
    if (jerr) env->DeleteLocalRef(jerr);
    env->DeleteLocalRef(cls);
    return obj;
}

} // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeInit(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring nativeLibDir
) {
    llama_log_set(androidLogCallback, nullptr);
    const std::string dir = fromJString(env, nativeLibDir);
    const bool ok = g_engine.initBackend(dir);
    __android_log_print(
        ANDROID_LOG_INFO,
        LOG_TAG,
        "nativeInit ok=%d backends=%s gpu=%s",
        ok ? 1 : 0,
        g_engine.loadedBackends().c_str(),
        g_engine.probeGpuJson().c_str()
    );
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeProbeGpuDevices(
    JNIEnv* env,
    jobject /*thiz*/
) {
    return toSafeJString(env, g_engine.probeGpuJson());
}

JNIEXPORT jstring JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeGetBackendStatus(
    JNIEnv* env,
    jobject /*thiz*/
) {
    return toSafeJString(env, g_engine.backendStatusJson());
}

JNIEXPORT jboolean JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeLoadModel(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring modelPath,
    jint nCtx,
    jint nThreads,
    jint nBatch,
    jint backendMode,
    jint nGpuLayers
) {
    const std::string path = fromJString(env, modelPath);
    const bool ok = g_engine.loadModel(
        path,
        static_cast<int>(nCtx),
        static_cast<int>(nThreads),
        static_cast<int>(nBatch),
        static_cast<int>(backendMode),
        static_cast<int>(nGpuLayers)
    );
    if (!ok) {
        __android_log_print(
            ANDROID_LOG_ERROR,
            LOG_TAG,
            "nativeLoadModel failed: %s",
            g_engine.lastError().c_str()
        );
    } else {
        const auto st = g_engine.backendStatus();
        __android_log_print(
            ANDROID_LOG_INFO,
            LOG_TAG,
            "nativeLoadModel loaded nCtx=%d nThreads=%d backend=%s offloaded=%d/%d fallback=%s path=%s",
            g_engine.contextLimit(),
            static_cast<int>(nThreads),
            st.active_backend.c_str(),
            st.offloaded_layers,
            st.total_layers,
            st.fallback_reason.c_str(),
            path.c_str()
        );
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeUnloadModel(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    g_engine.unloadModel();
    __android_log_print(ANDROID_LOG_INFO, LOG_TAG, "nativeUnloadModel complete");
}

JNIEXPORT jboolean JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeIsModelLoaded(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    return g_engine.isModelLoaded() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeSetThreads(
    JNIEnv* /*env*/,
    jobject /*thiz*/,
    jint nThreads
) {
    g_engine.setThreads(static_cast<int>(nThreads));
}

JNIEXPORT void JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeCancelGeneration(
    JNIEnv* /*env*/,
    jobject /*thiz*/
) {
    g_engine.requestCancel();
}

JNIEXPORT jint JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeCountTokens(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring text
) {
    const std::string str = fromJString(env, text);
    return static_cast<jint>(g_engine.countTokens(str));
}

JNIEXPORT jstring JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeGetSystemInfo(
    JNIEnv* env,
    jobject /*thiz*/
) {
    return toSafeJString(env, g_engine.systemInfo());
}

JNIEXPORT jstring JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeGetLoadedBackends(
    JNIEnv* env,
    jobject /*thiz*/
) {
    return toSafeJString(env, g_engine.loadedBackends());
}

JNIEXPORT jstring JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeGetLastError(
    JNIEnv* env,
    jobject /*thiz*/
) {
    return toSafeJString(env, g_engine.lastError());
}

JNIEXPORT jobject JNICALL
Java_com_talkingtess_avatar_llm_LlamaNativeBridge_nativeGenerateStream(
    JNIEnv* env,
    jobject /*thiz*/,
    jstring prompt,
    jint maxTokens,
    jfloat temperature,
    jfloat topP,
    jint topK,
    jfloat repeatPenalty,
    jobject callback
) {
    const std::string promptStr = fromJString(env, prompt);

    jmethodID onTokenMethod = nullptr;
    if (callback) {
        jclass cbCls = env->GetObjectClass(callback);
        if (cbCls) {
            onTokenMethod = env->GetMethodID(cbCls, "onToken", "(Ljava/lang/String;)Z");
            env->DeleteLocalRef(cbCls);
        }
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            onTokenMethod = nullptr;
        }
    }

    const tess::TessGenerationStats stats = g_engine.generateStream(
        promptStr,
        static_cast<int>(maxTokens),
        static_cast<float>(temperature),
        static_cast<float>(topP),
        static_cast<int>(topK),
        static_cast<float>(repeatPenalty),
        [&](const std::string& token) -> bool {
            if (!callback || !onTokenMethod) {
                return true;
            }
            jstring jtok = toSafeJString(env, token);
            if (!jtok) {
                return false;
            }
            const jboolean keepGoing = env->CallBooleanMethod(callback, onTokenMethod, jtok);
            env->DeleteLocalRef(jtok);
            if (env->ExceptionCheck()) {
                __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, "Token callback threw Java exception; aborting stream");
                env->ExceptionClear();
                return false;
            }
            return keepGoing == JNI_TRUE;
        }
    );

    return makeStatsObject(env, stats);
}

} // extern "C"
