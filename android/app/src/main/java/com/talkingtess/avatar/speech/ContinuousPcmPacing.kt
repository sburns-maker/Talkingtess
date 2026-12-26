package com.talkingtess.avatar.speech

import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.lipsync.AudioEnvelopeFrame
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Verified live metadata describing what voice engine actually played the most recent utterance.
 * Exposed in the Mini Tess UI and diagnostics so Android TTS fallback is never silent.
 */
data class ActiveVoicePlaybackState(
    val engineLabel: String = "Checking…",
    val packId: String? = null,
    val voiceId: String = KokoroVoiceCatalog.DEFAULT_VOICE.id,
    val voiceName: String = KokoroVoiceCatalog.DEFAULT_VOICE.displayName,
    val speakerSid: Int = KokoroVoiceCatalog.DEFAULT_VOICE.sid,
    val appliedSpeed: Float = KokoroVoiceCatalog.DEFAULT_SPEED,
    val onnxProvider: String = "cpu",
    val isNeuralActive: Boolean = false,
    val isFallbackToAndroid: Boolean = false,
    val fallbackWarning: String? = null,
) {
    fun shortPillLabel(): String = when {
        isFallbackToAndroid -> "Android TTS (fallback)"
        isNeuralActive -> {
            val tier = if (packId == KokoroVoiceCatalog.STUDIO_FP32.id) "FP32" else "INT8"
            "$tier · $voiceName · ${String.format(java.util.Locale.US, "%.2fx", appliedSpeed)}"
        }
        else -> engineLabel
    }
}

data class ScheduledLipSyncSegment(
    val startFrame: Long,
    val speechEndFrame: Long,
    val totalEndFrame: Long,
    val text: String,
    val frames: List<AudioEnvelopeFrame>,
    val durationSec: Float,
)

/**
 * Pure JVM-testable helper for continuous AudioTrack streaming:
 * - Raised-cosine micro-fades (4 ms) remove clicks/pops at clause boundaries
 * - Natural prosodic breath pauses between back-to-back sentences/clauses
 * - Frame-accurate lip-sync timeline lookup from cumulative AudioTrack.playbackHeadPosition
 */
object ContinuousPcmPacing {
    /** Applies a short raised-cosine fade-in/out to prevent clicks between concatenated clauses. */
    fun applyDeclickFade(pcm: ShortArray, sampleRate: Int, fadeMs: Float = 4f): ShortArray {
        if (pcm.isEmpty()) return pcm
        val fadeSamples = ((sampleRate * fadeMs) / 1000f).roundToInt().coerceIn(8, pcm.size / 2)
        if (fadeSamples <= 1) return pcm
        val out = pcm.copyOf()
        for (i in 0 until fadeSamples) {
            val gain = 0.5f * (1f - cos((PI * i.toDouble()) / fadeSamples.toDouble()).toFloat())
            out[i] = (out[i] * gain).roundToInt().toShort()
            val tailIdx = out.size - 1 - i
            out[tailIdx] = (out[tailIdx] * gain).roundToInt().toShort()
        }
        return out
    }

    /** Computes natural inter-clause breath pause duration (in ms) from trailing punctuation & emotion. */
    fun prosodicPauseMs(text: String, emotion: Emotion = Emotion.NEUTRAL): Int {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return 0
        val base = when {
            trimmed.endsWith("...") || trimmed.endsWith("…") || trimmed.endsWith("—") -> 250
            trimmed.endsWith("?") -> 205
            trimmed.endsWith("!") -> 195
            trimmed.endsWith(".") -> 160
            trimmed.endsWith(";") || trimmed.endsWith(":") -> 125
            trimmed.endsWith(",") || trimmed.endsWith("–") -> 85
            else -> 110
        }
        val factor = when (emotion) {
            Emotion.HAPPY, Emotion.LAUGHING, Emotion.SURPRISED -> 0.88f
            Emotion.EMPATHETIC, Emotion.THOUGHTFUL -> 1.15f
            else -> 1.0f
        }
        return (base * factor).roundToInt().coerceIn(50, 360)
    }

    /** Subtle emotional pacing offset centered around the user's configured speech speed. */
    fun effectiveSpeedForEmotion(baseSpeed: Float, emotion: Emotion): Float {
        val mod = when (emotion) {
            Emotion.HAPPY, Emotion.LAUGHING -> 1.03f
            Emotion.SURPRISED -> 1.05f
            Emotion.EMPATHETIC, Emotion.THOUGHTFUL -> 0.96f
            else -> 1.0f
        }
        return KokoroVoiceCatalog.clampSpeed(baseSpeed * mod)
    }

    fun pauseFrames(sampleRate: Int, pauseMs: Int): Int =
        ((sampleRate.toLong() * pauseMs.coerceAtLeast(0)) / 1000L).toInt()
}

/**
 * Thread-safe timeline mapping a continuous AudioTrack's monotonic playback frame head
 * to the active sentence's LipSyncEngine envelope & relative time.
 */
class ContinuousLipSyncTimeline {
    private val lock = Any()
    private val segments = ArrayList<ScheduledLipSyncSegment>()
    private var lastQueriedIndex = -1

    fun clear() {
        synchronized(lock) {
            segments.clear()
            lastQueriedIndex = -1
        }
    }

    fun append(
        startFrame: Long,
        speechFrames: Int,
        pauseFrames: Int,
        text: String,
        frames: List<AudioEnvelopeFrame>,
        durationSec: Float,
    ): ScheduledLipSyncSegment {
        val seg = ScheduledLipSyncSegment(
            startFrame = startFrame,
            speechEndFrame = startFrame + speechFrames.coerceAtLeast(0),
            totalEndFrame = startFrame + speechFrames.coerceAtLeast(0) + pauseFrames.coerceAtLeast(0),
            text = text,
            frames = frames,
            durationSec = durationSec.coerceAtLeast(0.01f),
        )
        synchronized(lock) {
            segments.add(seg)
        }
        return seg
    }

    /**
     * Resolves `(segment, isNewSegment, localTimeSec)` for the given playback head frame.
     * Returns null when no segment covers [headFrame].
     */
    fun sampleAtFrame(headFrame: Long, sampleRate: Int): Triple<ScheduledLipSyncSegment, Boolean, Float>? {
        val sr = sampleRate.coerceAtLeast(8000).toFloat()
        synchronized(lock) {
            for (i in segments.indices) {
                val seg = segments[i]
                if (headFrame in seg.startFrame until seg.totalEndFrame) {
                    val isNew = (i != lastQueriedIndex)
                    lastQueriedIndex = i
                    val localFrames = (headFrame - seg.startFrame).coerceAtLeast(0L)
                    val localSec = if (headFrame >= seg.speechEndFrame) {
                        seg.durationSec // inside quiet breath pause
                    } else {
                        (localFrames / sr).coerceIn(0f, seg.durationSec)
                    }
                    return Triple(seg, isNew, localSec)
                }
            }
            if (segments.isNotEmpty() && headFrame >= segments.last().totalEndFrame) {
                return null
            }
            return null
        }
    }

    fun size(): Int = synchronized(lock) { segments.size }
}
