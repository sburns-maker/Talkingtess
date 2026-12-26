package com.talkingtess.avatar.llm

/** Conservative temporary limits until native GPU failure isolation is qualified on hardware. */
object GpuHotfixPolicy {
    fun limitLayers(requested: Int, availableRamMb: Long, lowMemory: Boolean, thermalLevel: Int): Int {
        if (lowMemory || availableRamMb < 2500L || thermalLevel >= 3) return 0
        return requested.coerceIn(0, if (thermalLevel >= 2) 4 else 7)
    }
}
