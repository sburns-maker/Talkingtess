package com.talkingtess.avatar.speech

import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.lipsync.AudioEnvelopeFrame
import com.talkingtess.avatar.llm.CpuWorkloadCoordinator
import com.talkingtess.avatar.llm.DeviceResourceMonitor
import com.talkingtess.avatar.robot.ReflexCatalog
import com.talkingtess.avatar.robot.ReflexEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Locale

data class ReflexCacheProgress(
    val cachedCount: Int = 0,
    val totalCount: Int = ReflexCatalog.ALL.size + ReflexCatalog.RIVAL_QUIPS.size,
    val isGenerating: Boolean = false,
    val activeVoiceKey: String = "",
)

/**
 * Disk-backed binary PCM16 + lip-sync envelope cache (`.rfx`) for instant Reflex playback (~2-8 ms load).
 * Populated opportunistically during idle foreground moments without starving live LLM/TTS/UI.
 */
class ReflexAudioCache(
    private val cacheRootDir: File,
    private val neuralTts: NeuralTtsEngine? = null,
    private val cpuCoordinator: CpuWorkloadCoordinator? = null,
    private val resourceMonitor: DeviceResourceMonitor? = null,
    private val isLiveSpeechBusy: () -> Boolean = { false },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var warmupJob: Job? = null

    // Prioritize high-frequency conversational reactions first so instant replies work early.
    private val allEntries: List<ReflexEntry> = (ReflexCatalog.ALL + ReflexCatalog.RIVAL_QUIPS)
        .sortedBy { entry ->
            when (entry.category) {
                com.talkingtess.avatar.robot.ReflexCategory.WAKE_ACK -> 0
                com.talkingtess.avatar.robot.ReflexCategory.GREETING -> 1
                com.talkingtess.avatar.robot.ReflexCategory.ACKNOWLEDGMENT -> 2
                com.talkingtess.avatar.robot.ReflexCategory.THINKING_FILLER -> 3
                com.talkingtess.avatar.robot.ReflexCategory.LAUGHTER -> 4
                com.talkingtess.avatar.robot.ReflexCategory.SURPRISE -> 5
                com.talkingtess.avatar.robot.ReflexCategory.SARCASM -> 6
                com.talkingtess.avatar.robot.ReflexCategory.PLAYFUL_INSULT -> 7
                com.talkingtess.avatar.robot.ReflexCategory.BOREDOM -> 8
            }
        }

    private val _progress = MutableStateFlow(ReflexCacheProgress(totalCount = allEntries.size))
    val progress: StateFlow<ReflexCacheProgress> = _progress.asStateFlow()

    fun voiceKey(packId: String, voiceId: String, speed: Float): String {
        val speedTag = String.format(Locale.US, "%.2f", KokoroVoiceCatalog.clampSpeed(speed)).replace('.', '_')
        return "${packId}_${voiceId}_$speedTag"
    }

    fun entryFile(packId: String, voiceId: String, speed: Float, entryId: String): File =
        File(File(cacheRootDir, voiceKey(packId, voiceId, speed)), "$entryId.rfx")

    fun countCached(packId: String, voiceId: String, speed: Float): Int {
        val dir = File(cacheRootDir, voiceKey(packId, voiceId, speed))
        if (!dir.isDirectory) return 0
        return allEntries.count { File(dir, "${it.id}.rfx").isFile }
    }

    fun refreshProgress(packId: String, voiceId: String, speed: Float) {
        val key = voiceKey(packId, voiceId, speed)
        _progress.value = ReflexCacheProgress(
            cachedCount = countCached(packId, voiceId, speed),
            totalCount = allEntries.size,
            isGenerating = warmupJob?.isActive == true,
            activeVoiceKey = key,
        )
    }

    fun load(packId: String, voiceId: String, speed: Float, entry: ReflexEntry): SynthesizedSpeech? {
        val f = entryFile(packId, voiceId, speed, entry.id)
        if (!f.isFile || f.length() < 24L) return null
        return runCatching { decodeRfx(f, entry.text) }.getOrNull()
    }

    fun save(packId: String, voiceId: String, speed: Float, entry: ReflexEntry, speech: SynthesizedSpeech): Boolean {
        val target = entryFile(packId, voiceId, speed, entry.id)
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        return runCatching {
            encodeRfx(tmp, speech)
            if (target.exists()) target.delete()
            check(tmp.renameTo(target)) { "Atomic rename failed" }
            true
        }.onFailure {
            tmp.delete()
        }.getOrDefault(false)
    }

    fun startBackgroundWarmup(packId: String, voiceId: String, speed: Float) {
        val engine = neuralTts ?: return
        val resolvedPackId = engine.findBestReadyPackId(packId) ?: return
        val key = voiceKey(resolvedPackId, voiceId, speed)
        if (warmupJob?.isActive == true && _progress.value.activeVoiceKey == key) return
        pauseWarmup()

        warmupJob = scope.launch {
            var count = countCached(resolvedPackId, voiceId, speed)
            _progress.value = ReflexCacheProgress(count, allEntries.size, isGenerating = true, activeVoiceKey = key)
            try {
                for (entry in allEntries) {
                    if (!isActive) break
                    if (entryFile(resolvedPackId, voiceId, speed, entry.id).isFile) continue

                    // Yield immediately whenever live conversation, TTS, or thermal pressure is active.
                    while (isActive && shouldYieldForLiveWork()) {
                        delay(750L)
                    }
                    if (!isActive || !engine.isPackReady(resolvedPackId)) break

                    val synth = try {
                        engine.synthesizeSentence(resolvedPackId, voiceId, speed, entry.text)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        null
                    }
                    if (synth != null && save(resolvedPackId, voiceId, speed, entry, synth)) {
                        count++
                        _progress.value = ReflexCacheProgress(count, allEntries.size, isGenerating = true, activeVoiceKey = key)
                    }
                    // Yield between entries so CPU & battery stay cool.
                    delay(180L)
                }
                TessDiagnostics.record("REFLEX", "Cache warmup finished: $count/${allEntries.size} ($key)")
            } catch (_: CancellationException) {
                // Paused cleanly
            } finally {
                _progress.value = ReflexCacheProgress(
                    cachedCount = countCached(packId, voiceId, speed),
                    totalCount = allEntries.size,
                    isGenerating = false,
                    activeVoiceKey = key,
                )
            }
        }
    }

    fun pauseWarmup() {
        warmupJob?.cancel()
        warmupJob = null
        val cur = _progress.value
        if (cur.isGenerating) {
            _progress.value = cur.copy(isGenerating = false)
        }
    }

    private fun shouldYieldForLiveWork(): Boolean {
        if (isLiveSpeechBusy()) return true
        if (cpuCoordinator?.isLlmGenerating() == true) return true
        if (cpuCoordinator?.isTtsSynthesizing() == true) return true
        val thermal = resourceMonitor?.snapshot()?.thermalLevel ?: 0
        return thermal >= 2 // pause under MODERATE+ thermal throttling
    }

    companion object {
        private const val MAGIC = 0x54524658 // "TRFX"
        private const val VERSION = 1

        fun encodeRfx(file: File, speech: SynthesizedSpeech) {
            DataOutputStream(BufferedOutputStream(FileOutputStream(file), 16 * 1024)).use { out ->
                out.writeInt(MAGIC)
                out.writeInt(VERSION)
                out.writeInt(speech.sampleRate)
                out.writeFloat(speech.durationSec)
                out.writeInt(speech.pcm16.size)
                for (s in speech.pcm16) {
                    out.writeShort(s.toInt())
                }
                out.writeInt(speech.envelopeFrames.size)
                for (frame in speech.envelopeFrames) {
                    out.writeFloat(frame.rms)
                    out.writeFloat(frame.lowEnergy)
                    out.writeFloat(frame.highZcr)
                }
            }
        }

        fun decodeRfx(file: File, text: String): SynthesizedSpeech {
            DataInputStream(BufferedInputStream(FileInputStream(file), 16 * 1024)).use { input ->
                val magic = input.readInt()
                val version = input.readInt()
                check(magic == MAGIC && version == VERSION) { "Invalid RFX header" }
                val sampleRate = input.readInt().coerceIn(8000, 48000)
                val durationSec = input.readFloat().coerceAtLeast(0.05f)
                val pcmCount = input.readInt()
                check(pcmCount in 1..(48000 * 30)) { "Invalid PCM length: $pcmCount" }
                val pcm = ShortArray(pcmCount) { input.readShort() }
                val envCount = input.readInt().coerceIn(0, 5000)
                val frames = ArrayList<AudioEnvelopeFrame>(envCount)
                repeat(envCount) {
                    frames.add(
                        AudioEnvelopeFrame(
                            rms = input.readFloat(),
                            lowEnergy = input.readFloat(),
                            highZcr = input.readFloat(),
                        )
                    )
                }
                return SynthesizedSpeech(
                    text = text,
                    samples = FloatArray(0),
                    pcm16 = pcm,
                    sampleRate = sampleRate,
                    envelopeFrames = frames,
                    durationSec = durationSec,
                    synthMs = 0L,
                    rtf = 0f,
                )
            }
        }
    }
}
