package com.talkingtess.avatar.llm

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager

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
 * Monitors RAM, CPU cores, and Android thermal status so on-device llama.cpp CPU inference
 * runs smoothly alongside Filament 1.70.0 GPU rendering without starving the device.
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
                warning = "Device has ${String.format(java.util.Locale.US, "%.1f", totalGb)} GB RAM; ${spec.displayName} works best with ${spec.minRecommendedRamGb}+ GB.",
            )
        }
        return ModelMemoryAssessment(true)
    }

    companion object {
        fun recommendThreads(cpuCores: Int, thermalLevel: Int, lowMemory: Boolean): Int {
            // Keep at least half the cores / big-core budget free for Filament rendering & UI/audio.
            val base = when {
                cpuCores >= 8 -> 4
                cpuCores >= 6 -> 3
                cpuCores >= 4 -> 2
                else -> 1
            }
            val throttled = when {
                thermalLevel >= 4 -> 1 // CRITICAL+
                thermalLevel >= 3 -> 2 // SEVERE
                thermalLevel >= 2 -> minOf(base, 3) // MODERATE
                lowMemory -> minOf(base, 2)
                else -> base
            }
            return throttled.coerceIn(1, 4)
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
 * Coordinates CPU thread budgets between on-device llama.cpp generation and Kokoro 82M ONNX TTS
 * so simultaneous inference + neural speech stays responsive alongside Filament 3D rendering.
 */
class CpuWorkloadCoordinator {
    private val llmGenerating = java.util.concurrent.atomic.AtomicBoolean(false)
    private val ttsSynthesizing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val robotHeadlessMode = java.util.concurrent.atomic.AtomicBoolean(false)

    fun setLlmGenerating(active: Boolean) {
        llmGenerating.set(active)
    }

    fun setTtsSynthesizing(active: Boolean) {
        ttsSynthesizing.set(active)
    }

    fun setRobotHeadlessMode(enabled: Boolean) {
        robotHeadlessMode.set(enabled)
    }

    fun isLlmGenerating(): Boolean = llmGenerating.get()
    fun isTtsSynthesizing(): Boolean = ttsSynthesizing.get()
    fun isRobotHeadlessMode(): Boolean = robotHeadlessMode.get()

    fun recommendLlmThreads(snapshot: DeviceResourceSnapshot): Int =
        if (robotHeadlessMode.get()) {
            val tier = com.talkingtess.avatar.hardware.DeviceProfile.detect(
                totalRamMb = snapshot.totalRamMb,
                cpuCores = snapshot.cpuCores,
            )
            if (ttsSynthesizing.get()) {
                com.talkingtess.avatar.hardware.DeviceProfile.recommendedRobotConcurrentSplit(tier, snapshot.thermalLevel).first
            } else {
                when {
                    snapshot.thermalLevel >= 4 -> 1
                    snapshot.thermalLevel >= 3 -> 2
                    snapshot.thermalLevel >= 2 || snapshot.lowMemory -> minOf(tier.recommendedRobotLlmThreads, 3)
                    else -> tier.recommendedRobotLlmThreads
                }.coerceIn(1, 5)
            }
        } else {
            recommendLlmThreads(
                cpuCores = snapshot.cpuCores,
                thermalLevel = snapshot.thermalLevel,
                lowMemory = snapshot.lowMemory,
                ttsActive = ttsSynthesizing.get(),
            )
        }

    fun recommendTtsThreads(snapshot: DeviceResourceSnapshot): Int =
        if (robotHeadlessMode.get()) {
            val tier = com.talkingtess.avatar.hardware.DeviceProfile.detect(
                totalRamMb = snapshot.totalRamMb,
                cpuCores = snapshot.cpuCores,
            )
            if (llmGenerating.get()) {
                com.talkingtess.avatar.hardware.DeviceProfile.recommendedRobotConcurrentSplit(tier, snapshot.thermalLevel).second
            } else {
                when {
                    snapshot.thermalLevel >= 3 -> 1
                    snapshot.thermalLevel >= 2 || snapshot.lowMemory -> 2
                    snapshot.cpuCores >= 8 -> 3
                    else -> 2
                }.coerceIn(1, 3)
            }
        } else {
            recommendTtsThreads(
                cpuCores = snapshot.cpuCores,
                thermalLevel = snapshot.thermalLevel,
                lowMemory = snapshot.lowMemory,
                llmActive = llmGenerating.get(),
            )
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
        ): Int {
            val maxSolo = when {
                thermalLevel >= 3 -> 1
                thermalLevel >= 2 || lowMemory -> 2
                cpuCores >= 8 -> 3
                else -> 2
            }
            if (!llmActive) return maxSolo.coerceIn(1, 3)
            return when {
                thermalLevel >= 3 || cpuCores <= 4 -> 1
                else -> minOf(maxSolo, 2)
            }.coerceIn(1, 2)
        }
    }
}
