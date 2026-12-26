package com.talkingtess.avatar

import com.talkingtess.avatar.llm.GpuHotfixPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class GpuHotfixPolicyTest {
    @Test fun fullRequestIsCapped() {
        assertEquals(7, GpuHotfixPolicy.limitLayers(99, 4604, false, 0))
        assertEquals(4, GpuHotfixPolicy.limitLayers(99, 4604, false, 2))
    }
    @Test fun cpuOnlyOrUnsafeResources() {
        assertEquals(0, GpuHotfixPolicy.limitLayers(0, 4604, false, 0))
        assertEquals(0, GpuHotfixPolicy.limitLayers(7, 2499, false, 0))
        assertEquals(0, GpuHotfixPolicy.limitLayers(7, 4604, true, 0))
        assertEquals(0, GpuHotfixPolicy.limitLayers(7, 4604, false, 3))
        assertEquals(0, GpuHotfixPolicy.limitLayers(7, 0, false, 0))
    }
}
