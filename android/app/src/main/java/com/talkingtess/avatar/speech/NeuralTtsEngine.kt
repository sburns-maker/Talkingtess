package com.talkingtess.avatar.speech

import com.talkingtess.avatar.lipsync.AudioEnvelopeFrame
import kotlinx.coroutines.flow.StateFlow

enum class NeuralTtsStatus {
    NO_MODEL,
    READY_TO_LOAD,
    LOADING,
    READY,
    SYNTHESIZING,
    UNAVAILABLE,
    ERROR,
}

data class NeuralTtsStats(
    val activePackId: String? = null,
    val activePackName: String = "None",
    val activeVoiceId: String = KokoroVoiceCatalog.DEFAULT_VOICE.id,
    val activeVoiceName: String = KokoroVoiceCatalog.DEFAULT_VOICE.displayName,
    val activeSpeakerSid: Int = KokoroVoiceCatalog.DEFAULT_VOICE.sid,
    val appliedSpeed: Float = KokoroVoiceCatalog.DEFAULT_SPEED,
    val onnxProvider: String = "cpu",
    val status: NeuralTtsStatus = NeuralTtsStatus.NO_MODEL,
    val sampleRate: Int = 24_000,
    val loadTimeMs: Long = 0L,
    val lastSynthMs: Long = 0L,
    val lastAudioSec: Float = 0f,
    val lastRtf: Float = 0f,
    val activeThreads: Int = 0,
    val hasEnglishTn: Boolean = false,
    val lastError: String? = null,
)

data class SynthesizedSpeech(
    val text: String,
    val samples: FloatArray,
    val pcm16: ShortArray,
    val sampleRate: Int,
    val envelopeFrames: List<AudioEnvelopeFrame>,
    val durationSec: Float,
    val synthMs: Long,
    val rtf: Float,
    val packId: String? = null,
    val voiceId: String? = null,
    val speakerSid: Int = -1,
    val appliedSpeed: Float = 1.0f,
)

/**
 * Pure JVM-testable contract for offline neural TTS (implemented by KokoroTtsService via sherpa-onnx).
 */
interface NeuralTtsEngine {
    val stats: StateFlow<NeuralTtsStats>

    fun isPackReady(packId: String): Boolean
    fun findBestReadyPackId(preferredPackId: String): String? = if (isPackReady(preferredPackId)) preferredPackId else null
    fun cancelSynthesis()
    fun unloadModel()
    fun onAppForegrounded()
    fun onAppBackgrounded()
    fun onTrimMemory(level: Int)

    suspend fun synthesizeSentence(
        packId: String,
        voiceId: String,
        speed: Float,
        text: String,
    ): SynthesizedSpeech?
}
