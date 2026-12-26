package com.talkingtess.avatar.llm

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import com.talkingtess.avatar.hardware.DeviceProfile
import com.talkingtess.avatar.hardware.DeviceProfileTier
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

data class DeviceResourceSnapshot(
    val totalRamMb: Long,
    val availableRamMb: Long,
    val lowMemory: Boolean,
    val appJavaHeapMb: Long,
    val appNativeHeapMb: Long,
    val cpuCores: Int,
    val thermalStatusLabel: String,
    val thermalLevel: Int,
    val recommendedThreads: Int,
)

data class ModelMemoryAssessment(
    val fitsComfortably: Boolean,
    val warning: String? = null,
)

/**
 * Monitors RAM, CPU cores, and Android thermal status so on-device llama.cpp inference
 * (CPU ARM KleidiAI or Vulkan GPU) and Kokoro neural TTS stay balanced without overheating.
 */
class DeviceResourceMonitor(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val activityManager = runCatching {
        appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    }.getOrNull()
    private val powerManager = runCatching {
        appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    }.getOrNull()

    fun snapshot(): DeviceResourceSnapshot {
        val memInfo = ActivityManager.MemoryInfo()
        val hasMem = runCatching {
            activityManager?.getMemoryInfo(memInfo)
            activityManager != null
        }.getOrDefault(false)

        val totalMb = if (hasMem) memInfo.totalMem / (1024L * 1024L) else 0L
        val availMb = if (hasMem) memInfo.availMem / (1024L * 1024L) else 0L
        val lowMem = if (hasMem) memInfo.lowMemory else false

        val rt = Runtime.getRuntime()
        val javaUsedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val nativeUsedMb = runCatching { Debug.getNativeHeapAllocatedSize() / (1024L * 1024L) }.getOrDefault(0L)
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        val thermalLevel = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE }
                .getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        } else {
            0
        }

        val thermalLabel = thermalLabelFor(thermalLevel)
        val recThreads = recommendThreads(cores, thermalLevel, lowMem)

        return DeviceResourceSnapshot(
            totalRamMb = totalMb,
            availableRamMb = availMb,
            lowMemory = lowMem,
            appJavaHeapMb = javaUsedMb,
            appNativeHeapMb = nativeUsedMb,
            cpuCores = cores,
            thermalStatusLabel = thermalLabel,
            thermalLevel = thermalLevel,
            recommendedThreads = recThreads,
        )
    }

    fun checkModelMemoryFit(spec: LocalModelSpec): ModelMemoryAssessment {
        val snap = snapshot()
        if (snap.totalRamMb <= 0L) return ModelMemoryAssessment(true)
        val totalGb = snap.totalRamMb / 1024.0
        if (snap.availableRamMb > 0L && snap.availableRamMb < spec.estimatedRuntimeRamMb) {
            return ModelMemoryAssessment(
                fitsComfortably = false,
                warning = "Low free RAM (${snap.availableRamMb} MB free; ~${spec.estimatedRuntimeRamMb} MB recommended). Consider Qwen3 0.6B or closing other apps.",
            )
        }
        if (totalGb + 0.6 < spec.minRecommendedRamGb) {
            return ModelMemoryAssessment(
                fitsComfortably = false,
                warning = "Device has ${String.format(Locale.US, "%.1f", totalGb)} GB RAM; ${spec.displayName} works best with ${spec.minRecommendedRamGb}+ GB.",
            )
        }
        return ModelMemoryAssessment(true)
    }

    companion object {
        const val FULL_GPU_LAYERS = 99

        fun recommendThreads(cpuCores: Int, thermalLevel: Int, lowMemory: Boolean): Int {
            // Mini Tess v2.8.0 no longer runs Filament 3D rendering, freeing extra CPU cores for AI & TTS.
            val base = when {
                cpuCores >= 8 -> 5
                cpuCores >= 6 -> 4
                cpuCores >= 4 -> 3
                else -> 1
            }
            val throttled = when {
                thermalLevel >= 4 -> 1 // CRITICAL+
                thermalLevel >= 3 -> 2 // SEVERE
                thermalLevel >= 2 -> minOf(base, 3) // MODERATE
                lowMemory -> minOf(base, 2)
                else -> base
            }
            return throttled.coerceIn(1, 5)
        }

        /**
         * Selects safe Vulkan GPU offload layer count based on device tier, model size,
         * available RAM, and thermal state.
         * requestedLayers: -1 = Auto, 0 = CPU only, 1..99 = explicit user layer count.
         */
        fun resolveGpuLayers(
            tier: DeviceProfileTier,
            backendMode: ComputeBackendMode,
            requestedLayers: Int,
            modelId: String,
            availableRamMb: Long,
            thermalLevel: Int,
        ): Int {
            if (backendMode == ComputeBackendMode.CPU_ONLY) return 0
            if (requestedLayers == 0) return 0
            if (requestedLayers > 0) {
                return if (thermalLevel >= 4) 0 else requestedLayers.coerceIn(1, FULL_GPU_LAYERS)
            }
            // AUTO mode heuristics tuned for Galaxy Z Fold 6 (Adreno 750) and Galaxy S20 FE (Adreno 650).
            if (thermalLevel >= 3) return 0
            if (availableRamMb in 1L..1499L) return 0
            val lower = modelId.lowercase(Locale.US)
            val is4b = lower.contains("4b")
            val is1p7b = lower.contains("1.7b") || lower.contains("1p7b")
            return when (tier) {
                DeviceProfileTier.GALAXY_Z_FOLD_6 -> when {
                    is4b && (availableRamMb == 0L || availableRamMb >= 4500L) -> FULL_GPU_LAYERS
                    is4b && availableRamMb >= 3200L -> 20
                    is4b -> 12
                    is1p7b && (availableRamMb == 0L || availableRamMb >= 2400L) -> FULL_GPU_LAYERS
                    is1p7b -> 18
                    else -> FULL_GPU_LAYERS
                }
                DeviceProfileTier.GALAXY_S20_FE -> when {
                    is4b -> if (availableRamMb >= 3400L) 10 else 0
                    is1p7b && (availableRamMb == 0L || availableRamMb >= 3200L) -> 28
                    is1p7b && availableRamMb >= 2100L -> 16
                    is1p7b -> 8
                    else -> if (availableRamMb == 0L || availableRamMb >= 1800L) FULL_GPU_LAYERS else 12
                }
                DeviceProfileTier.GENERIC_FLAGSHIP -> when {
                    is4b && availableRamMb >= 4200L -> 24
                    is4b -> 10
                    is1p7b && (availableRamMb == 0L || availableRamMb >= 2600L) -> FULL_GPU_LAYERS
                    is1p7b -> 16
                    else -> FULL_GPU_LAYERS
                }
                DeviceProfileTier.GENERIC_COMPACT -> when {
                    is4b -> 0
                    is1p7b && availableRamMb >= 2600L -> 12
                    !is1p7b && (availableRamMb == 0L || availableRamMb >= 1900L) -> 20
                    else -> 0
                }
            }
        }

        private fun thermalLabelFor(level: Int): String = when (level) {
            0 -> "Nominal"
            1 -> "Light"
            2 -> "Moderate (throttled)"
            3 -> "Severe (throttled)"
            4 -> "Critical (1 thread)"
            5 -> "Emergency"
            6 -> "Shutdown"
            else -> "Unknown ($level)"
        }
    }
}

/**
 * Coordinates CPU thread budgets between llama.cpp and Kokoro 82M ONNX TTS.
 * In v2.8.0 (Filament retired), Kokoro Studio FP32 receives 3–5 threads solo
 * and 3–4 threads concurrently when LLM inference is offloaded to Vulkan GPU!
 */
class CpuWorkloadCoordinator {
    private val llmGenerating = AtomicBoolean(false)
    private val ttsSynthesizing = AtomicBoolean(false)
    private val robotHeadlessMode = AtomicBoolean(true)
    private val llmUsingGpu = AtomicBoolean(false)

    fun setLlmGenerating(active: Boolean) {
        llmGenerating.set(active)
    }

    fun setTtsSynthesizing(active: Boolean) {
        ttsSynthesizing.set(active)
    }

    fun setRobotHeadlessMode(enabled: Boolean) {
        robotHeadlessMode.set(enabled)
    }

    fun setLlmUsingGpu(usingGpu: Boolean) {
        llmUsingGpu.set(usingGpu)
    }

    fun isLlmGenerating(): Boolean = llmGenerating.get()
    fun isTtsSynthesizing(): Boolean = ttsSynthesizing.get()
    fun isRobotHeadlessMode(): Boolean = robotHeadlessMode.get()
    fun isLlmUsingGpu(): Boolean = llmUsingGpu.get()

    fun recommendLlmThreads(snapshot: DeviceResourceSnapshot): Int {
        val tier = DeviceProfile.detect(
            totalRamMb = snapshot.totalRamMb,
            cpuCores = snapshot.cpuCores,
        )
        return when {
            snapshot.thermalLevel >= 4 -> 1
            snapshot.thermalLevel >= 3 -> 2
            llmUsingGpu.get() -> minOf(3, recommendLlmThreads(snapshot.cpuCores, snapshot.thermalLevel, snapshot.lowMemory, ttsSynthesizing.get()))
            ttsSynthesizing.get() -> DeviceProfile.recommendedRobotConcurrentSplit(tier, snapshot.thermalLevel).first
            snapshot.thermalLevel >= 2 || snapshot.lowMemory -> minOf(tier.recommendedRobotLlmThreads, 3)
            else -> tier.recommendedRobotLlmThreads
        }.coerceIn(1, 5)
    }

    fun recommendTtsThreads(snapshot: DeviceResourceSnapshot): Int {
        val tier = DeviceProfile.detect(
            totalRamMb = snapshot.totalRamMb,
            cpuCores = snapshot.cpuCores,
        )
        return when {
            snapshot.thermalLevel >= 3 -> 1
            snapshot.thermalLevel >= 2 || snapshot.lowMemory -> 2
            // When LLM is running on Vulkan GPU, CPU is mostly free for Kokoro Studio FP32!
            llmUsingGpu.get() && snapshot.cpuCores >= 8 -> 4
            llmUsingGpu.get() && snapshot.cpuCores >= 6 -> 3
            llmGenerating.get() -> DeviceProfile.recommendedRobotConcurrentSplit(tier, snapshot.thermalLevel).second
            snapshot.cpuCores >= 8 && snapshot.totalRamMb >= 9_500L -> 5
            snapshot.cpuCores >= 8 -> 4
            else -> 2
        }.coerceIn(1, 5)
    }

    companion object {
        fun recommendLlmThreads(
            cpuCores: Int,
            thermalLevel: Int,
            lowMemory: Boolean,
            ttsActive: Boolean,
        ): Int {
            val base = DeviceResourceMonitor.recommendThreads(cpuCores, thermalLevel, lowMemory)
            if (!ttsActive) return base
            return when {
                thermalLevel >= 4 -> 1
                cpuCores >= 8 -> minOf(base, 3)
                else -> minOf(base, 2)
            }.coerceIn(1, 3)
        }

        fun recommendTtsThreads(
            cpuCores: Int,
            thermalLevel: Int,
            lowMemory: Boolean,
            llmActive: Boolean,
            llmOnGpu: Boolean = false,
        ): Int {
            val maxSolo = when {
                thermalLevel >= 3 -> 1
                thermalLevel >= 2 || lowMemory -> 2
                cpuCores >= 8 -> 4
                else -> 2
            }
            if (!llmActive || llmOnGpu) return maxSolo.coerceIn(1, 4)
            return when {
                thermalLevel >= 3 || cpuCores <= 4 -> 1
                else -> minOf(maxSolo, 2)
            }.coerceIn(1, 2)
        }
    }
}
