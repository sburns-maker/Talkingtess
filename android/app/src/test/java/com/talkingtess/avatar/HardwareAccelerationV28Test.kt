package com.talkingtess.avatar

import com.talkingtess.avatar.hardware.DeviceProfileTier
import com.talkingtess.avatar.llm.ComputeBackendMode
import com.talkingtess.avatar.llm.CpuWorkloadCoordinator
import com.talkingtess.avatar.llm.DeviceResourceMonitor
import com.talkingtess.avatar.llm.DeviceResourceSnapshot
import com.talkingtess.avatar.llm.GpuDeviceProbe
import com.talkingtess.avatar.llm.NativeBackendStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HardwareAccelerationV28Test {

    @Test
    fun gpuProbeAndBackendStatusNeverFakeGpuWhenOffloadedLayersZero() {
        val noGpu = GpuDeviceProbe.fromJson(
            """{"gpuAvailable":false,"deviceName":"","deviceDescription":"","freeMb":0,"totalMb":0,"backends":"CPU"}"""
        )
        assertFalse(noGpu.gpuAvailable)

        val fallback = NativeBackendStatus.fromJson(
            """{"modelLoaded":true,"usingGpu":false,"activeBackend":"CPU (ARM)","offloadedLayers":0,"totalLayers":28,"fallbackReason":"No Vulkan GPU"}"""
        )
        assertFalse(fallback.usingGpu)
        assertTrue(fallback.verifiedSummary().contains("fallback"))

        val fakeZero = NativeBackendStatus(
            modelLoaded = true,
            usingGpu = true,
            activeBackend = "Vulkan GPU",
            offloadedLayers = 0,
            totalLayers = 28,
        )
        assertFalse("Zero offloaded layers must not claim GPU", fakeZero.verifiedSummary().contains("0/28"))

        val verified = NativeBackendStatus(
            modelLoaded = true,
            usingGpu = true,
            activeBackend = "Vulkan GPU (Adreno (TM) 750)",
            offloadedLayers = 28,
            totalLayers = 28,
        )
        assertEquals("Vulkan GPU (Adreno (TM) 750) · 28/28 layers", verified.verifiedSummary())
    }

    @Test
    fun autoGpuLayerHeuristicsTuneForFold6AndS20FeAndRecoverOnPressure() {
        assertEquals(
            0,
            DeviceResourceMonitor.resolveGpuLayers(
                tier = DeviceProfileTier.GALAXY_Z_FOLD_6,
                backendMode = ComputeBackendMode.CPU_ONLY,
                requestedLayers = -1,
                modelId = "qwen3-1.7b-q4km",
                availableRamMb = 6000L,
                thermalLevel = 0,
            ),
        )
        assertEquals(
            DeviceResourceMonitor.FULL_GPU_LAYERS,
            DeviceResourceMonitor.resolveGpuLayers(
                tier = DeviceProfileTier.GALAXY_Z_FOLD_6,
                backendMode = ComputeBackendMode.AUTO,
                requestedLayers = -1,
                modelId = "qwen3-1.7b-q4km",
                availableRamMb = 5000L,
                thermalLevel = 0,
            ),
        )
        assertEquals(
            16,
            DeviceResourceMonitor.resolveGpuLayers(
                tier = DeviceProfileTier.GALAXY_S20_FE,
                backendMode = ComputeBackendMode.AUTO,
                requestedLayers = -1,
                modelId = "qwen3-1.7b-q4km",
                availableRamMb = 2500L,
                thermalLevel = 0,
            ),
        )
        assertEquals(
            0,
            DeviceResourceMonitor.resolveGpuLayers(
                tier = DeviceProfileTier.GALAXY_S20_FE,
                backendMode = ComputeBackendMode.AUTO,
                requestedLayers = -1,
                modelId = "qwen3-1.7b-q4km",
                availableRamMb = 1200L,
                thermalLevel = 0,
            ),
        )
        assertEquals(
            0,
            DeviceResourceMonitor.resolveGpuLayers(
                tier = DeviceProfileTier.GALAXY_Z_FOLD_6,
                backendMode = ComputeBackendMode.AUTO,
                requestedLayers = -1,
                modelId = "qwen3-1.7b-q4km",
                availableRamMb = 6000L,
                thermalLevel = 3,
            ),
        )
    }

    @Test
    fun gpuOffloadFreesCpuBudgetForKokoroStudioFp32() {
        val snap = DeviceResourceSnapshot(
            totalRamMb = 12_000L,
            availableRamMb = 6_000L,
            lowMemory = false,
            appJavaHeapMb = 64L,
            appNativeHeapMb = 128L,
            cpuCores = 8,
            thermalStatusLabel = "Nominal",
            thermalLevel = 0,
            recommendedThreads = 5,
        )
        val coord = CpuWorkloadCoordinator()
        coord.setLlmGenerating(true)
        coord.setLlmUsingGpu(false)
        val cpuTts = coord.recommendTtsThreads(snap)

        coord.setLlmUsingGpu(true)
        val gpuTts = coord.recommendTtsThreads(snap)
        assertTrue("Expected more TTS threads when LLM runs on GPU ($gpuTts > $cpuTts)", gpuTts > cpuTts)
    }
}
