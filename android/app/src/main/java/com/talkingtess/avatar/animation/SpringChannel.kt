package com.talkingtess.avatar.animation

import kotlin.math.exp

/**
 * Critically damped spring-damper for organic, overshoot-free biological motion.
 * Used across blendshapes, eye saccades, head/neck posture, and emotional transitions.
 */
class SpringChannel(
    initialValue: Float = 0f,
    private val angularFreq: Float = 12f,
) {
    var value: Float = initialValue
        private set
    private var velocity: Float = 0f

    fun step(target: Float, dtSeconds: Float, overrideFreq: Float = angularFreq): Float {
        val dt = dtSeconds.coerceIn(0.0005f, 0.06f)
        val w = overrideFreq.coerceAtLeast(0.5f)
        val delta = value - target
        val decay = exp(-w * dt)
        val newDelta = (delta + (velocity + w * delta) * dt) * decay
        velocity = (velocity - (velocity + w * delta) * w * dt) * decay
        value = target + newDelta
        return value
    }

    fun snap(target: Float) {
        value = target
        velocity = 0f
    }
}
