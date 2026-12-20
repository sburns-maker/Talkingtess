package com.talkingtess.avatar.renderer

import com.talkingtess.avatar.animation.BlendshapeIndex
import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure JVM rig & morph-target math helper used by [TessFilamentRenderer] and unit-tested
 * without Android OpenGL/JNI dependencies.
 *
 * Filament's `RenderableManager.setMorphWeights(inst, weights, offset)` accepts at most 256
 * targets per entity (`offset + weights.size <= 256`) and reads `weights.size` directly from JNI.
 * All bone transforms use column-major 4x4 matrices matching OpenGL / glTF / Filament conventions.
 */
object AvatarRigMath {
    const val MAX_FILAMENT_MORPH_TARGETS = 256

    /**
     * Builds a safe mapping from glTF morph slot index to [BlendshapeIndex], bounded to
     * [MAX_FILAMENT_MORPH_TARGETS].
     */
    fun buildMorphSlotMap(morphCount: Int, targetNames: Array<String>?): IntArray {
        val safeCount = morphCount.coerceIn(0, MAX_FILAMENT_MORPH_TARGETS)
        return IntArray(safeCount) { slot ->
            val name = targetNames?.getOrNull(slot).orEmpty()
            BlendshapeIndex.BY_NAME[name] ?: -1
        }
    }

    /**
     * Populates [scratch] with finite, clamped morph weights mapped from [poseWeights].
     *
     * @return the number of validated weights written into [scratch] (0 means skip calling
     *         Filament), or `-1` if [scratch] is larger than [liveMorphCount] or
     *         [MAX_FILAMENT_MORPH_TARGETS] and the caller should allocate a right-sized array.
     */
    fun populateValidatedMorphWeights(
        slotToBlendshape: IntArray,
        liveMorphCount: Int,
        poseWeights: FloatArray,
        scratch: FloatArray,
    ): Int {
        if (liveMorphCount <= 0 || slotToBlendshape.isEmpty()) return 0
        val maxAllowed = minOf(liveMorphCount, MAX_FILAMENT_MORPH_TARGETS)
        if (scratch.size > maxAllowed) return -1
        val usable = minOf(maxAllowed, slotToBlendshape.size, scratch.size)
        for (slot in 0 until usable) {
            val bsIdx = slotToBlendshape[slot]
            val raw = if (bsIdx in poseWeights.indices) poseWeights[bsIdx] else 0f
            scratch[slot] = if (raw.isFinite()) raw.coerceIn(0f, 1f) else 0f
        }
        for (slot in usable until scratch.size) {
            scratch[slot] = 0f
        }
        return usable
    }

    /**
     * Computes a right-sized validated weight array when [populateValidatedMorphWeights]
     * indicates the cached scratch array does not match the live entity target count.
     */
    fun buildRightSizedMorphWeights(
        slotToBlendshape: IntArray,
        liveMorphCount: Int,
        poseWeights: FloatArray,
    ): FloatArray {
        val safeCount = minOf(liveMorphCount, MAX_FILAMENT_MORPH_TARGETS, slotToBlendshape.size)
            .coerceAtLeast(0)
        return FloatArray(safeCount).also { out ->
            populateValidatedMorphWeights(slotToBlendshape, safeCount, poseWeights, out)
        }
    }

    /**
     * Computes `restLocal * T(tx, ty, tz) * Ry(yaw) * Rx(pitch) * Rz(roll) * S(1, scaleY, 1)`
     * for upright glTF bones (`Chest`, `Neck`, `Head`) whose local axes are `+X right, +Y up, +Z front`.
     */
    fun computeStandardBoneMatrix(
        restLocal: FloatArray,
        tx: Float,
        ty: Float,
        tz: Float,
        pitchRad: Float,
        yawRad: Float,
        rollRad: Float,
        scaleY: Float,
        tmpDelta: FloatArray,
        outResult: FloatArray,
    ) {
        setIdentity(tmpDelta)
        translate(tmpDelta, tx, ty, tz)
        if (yawRad != 0f) rotateY(tmpDelta, yawRad)
        if (pitchRad != 0f) rotateX(tmpDelta, pitchRad)
        if (rollRad != 0f) rotateZ(tmpDelta, rollRad)
        if (scaleY != 1f) scale(tmpDelta, 1f, scaleY, 1f)
        multiply4x4(outResult, restLocal, tmpDelta)
    }

    /**
     * Computes eye rotation for Blender-exported glTF eye bones (`LeftEye`, `RightEye`),
     * whose rest quaternion `(0, +sqrt(2)/2, +sqrt(2)/2, 0)` maps:
     *  - bone-local `+X` -> head `-X`
     *  - bone-local `+Y` -> head `+Z` (pupil gaze direction)
     *  - bone-local `+Z` -> head `+Y` (vertical up axis)
     *
     * Rotating around bone-local `+Z` by `yawRad` produces horizontal eye yaw around head `+Y`,
     * and rotating around bone-local `+X` by `+pitchRad` produces vertical eye pitch around head `+X`
     * without introducing iris roll (since local `+Z` maps to head `+Y` and local `+Y` maps to head `+Z`).
     */
    fun computeEyeBoneMatrix(
        restLocal: FloatArray,
        pitchRad: Float,
        yawRad: Float,
        tmpDelta: FloatArray,
        outResult: FloatArray,
    ) {
        setIdentity(tmpDelta)
        if (yawRad != 0f) rotateZ(tmpDelta, yawRad)
        if (pitchRad != 0f) rotateX(tmpDelta, pitchRad)
        multiply4x4(outResult, restLocal, tmpDelta)
    }

    fun setIdentity(m: FloatArray) {
        for (i in 0 until 16) m[i] = 0f
        m[0] = 1f; m[5] = 1f; m[10] = 1f; m[15] = 1f
    }

    private fun translate(m: FloatArray, tx: Float, ty: Float, tz: Float) {
        for (i in 0 until 4) {
            m[12 + i] += m[i] * tx + m[4 + i] * ty + m[8 + i] * tz
        }
    }

    private fun scale(m: FloatArray, sx: Float, sy: Float, sz: Float) {
        for (i in 0 until 4) {
            m[i] *= sx
            m[4 + i] *= sy
            m[8 + i] *= sz
        }
    }

    private fun rotateX(m: FloatArray, rad: Float) {
        val c = cos(rad)
        val s = sin(rad)
        for (i in 0 until 4) {
            val m1 = m[4 + i]
            val m2 = m[8 + i]
            m[4 + i] = m1 * c + m2 * s
            m[8 + i] = m2 * c - m1 * s
        }
    }

    private fun rotateY(m: FloatArray, rad: Float) {
        val c = cos(rad)
        val s = sin(rad)
        for (i in 0 until 4) {
            val m0 = m[i]
            val m2 = m[8 + i]
            m[i] = m0 * c - m2 * s
            m[8 + i] = m0 * s + m2 * c
        }
    }

    private fun rotateZ(m: FloatArray, rad: Float) {
        val c = cos(rad)
        val s = sin(rad)
        for (i in 0 until 4) {
            val m0 = m[i]
            val m1 = m[4 + i]
            m[i] = m0 * c + m1 * s
            m[4 + i] = m1 * c - m0 * s
        }
    }

    fun multiply4x4(out: FloatArray, a: FloatArray, b: FloatArray) {
        for (col in 0 until 4) {
            val bc0 = b[col * 4]
            val bc1 = b[col * 4 + 1]
            val bc2 = b[col * 4 + 2]
            val bc3 = b[col * 4 + 3]
            out[col * 4] = a[0] * bc0 + a[4] * bc1 + a[8] * bc2 + a[12] * bc3
            out[col * 4 + 1] = a[1] * bc0 + a[5] * bc1 + a[9] * bc2 + a[13] * bc3
            out[col * 4 + 2] = a[2] * bc0 + a[6] * bc1 + a[10] * bc2 + a[14] * bc3
            out[col * 4 + 3] = a[3] * bc0 + a[7] * bc1 + a[11] * bc2 + a[15] * bc3
        }
    }
}
