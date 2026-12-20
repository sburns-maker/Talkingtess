package com.talkingtess.avatar

import com.talkingtess.avatar.animation.BlendshapeIndex
import com.talkingtess.avatar.renderer.AvatarRigMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class AvatarRigMathTest {

    @Test
    fun morphSlotValidationSanitizesValuesAndGuardsFilamentLimits() {
        val names = BlendshapeIndex.NAMES.toTypedArray()
        val map = AvatarRigMath.buildMorphSlotMap(53, names)
        assertEquals(53, map.size)

        val pose = FloatArray(BlendshapeIndex.COUNT)
        pose[BlendshapeIndex.EYE_BLINK_L] = 0.85f
        pose[BlendshapeIndex.JAW_OPEN] = 1.6f // out of range -> clamp to 1
        pose[BlendshapeIndex.MOUTH_SMILE_L] = Float.NaN // invalid -> 0
        pose[BlendshapeIndex.MOUTH_SMILE_R] = Float.POSITIVE_INFINITY // invalid -> 0
        pose[BlendshapeIndex.CHEEK_SQUINT_L] = -0.3f // negative -> clamp to 0

        val scratch = FloatArray(53)
        val written = AvatarRigMath.populateValidatedMorphWeights(map, 53, pose, scratch)
        assertEquals(53, written)
        assertEquals(0.85f, scratch[BlendshapeIndex.EYE_BLINK_L], 1e-4f)
        assertEquals(1.0f, scratch[BlendshapeIndex.JAW_OPEN], 1e-4f)
        assertEquals(0f, scratch[BlendshapeIndex.MOUTH_SMILE_L], 1e-4f)
        assertEquals(0f, scratch[BlendshapeIndex.MOUTH_SMILE_R], 1e-4f)
        assertEquals(0f, scratch[BlendshapeIndex.CHEEK_SQUINT_L], 1e-4f)

        // Mismatched smaller live count signals caller to allocate right-sized array
        val mismatch = AvatarRigMath.populateValidatedMorphWeights(map, 12, pose, scratch)
        assertEquals(-1, mismatch)
        val safe = AvatarRigMath.buildRightSizedMorphWeights(map, 12, pose)
        assertEquals(12, safe.size)

        // Zero live count skips setMorphWeights safely
        assertEquals(0, AvatarRigMath.populateValidatedMorphWeights(map, 0, pose, scratch))

        // Clamp above Filament's 256 limit
        val hugeMap = AvatarRigMath.buildMorphSlotMap(400, null)
        assertEquals(AvatarRigMath.MAX_FILAMENT_MORPH_TARGETS, hugeMap.size)
    }

    @Test
    fun eyeBoneYawMovesGazeHorizontallyAlongHeadXWithoutRollingIris() {
        // Exact Blender-exported rest rotation matrix for LeftEye/RightEye:
        // local +X -> head -X, local +Y -> head +Z (pupil forward), local +Z -> head +Y (up)
        val restEye = floatArrayOf(
            -1f, 0f, 0f, 0f,
            0f, 0f, 1f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f,
        )
        val tmp = FloatArray(16)
        val out = FloatArray(16)

        // Yaw left/right by +0.2 rad should deflect pupil direction (column 1 = local +Y) in X and keep Y ≈ 0
        AvatarRigMath.computeEyeBoneMatrix(restEye, pitchRad = 0f, yawRad = 0.2f, tmpDelta = tmp, outResult = out)
        val pupilX = out[4]
        val pupilY = out[5]
        val pupilZ = out[6]
        assertTrue("Expected noticeable horizontal gaze deflection, got $pupilX", abs(pupilX) > 0.18f)
        assertEquals("Pure yaw must not pitch gaze vertically", 0f, pupilY, 1e-4f)
        assertTrue("Pupil must remain aimed forward (+Z)", pupilZ > 0.95f)
        val len = sqrt(pupilX * pupilX + pupilY * pupilY + pupilZ * pupilZ)
        assertEquals("Eye rotation matrix must remain orthonormal", 1f, len, 1e-4f)

        // Pure vertical pitch should move pupil in Y while keeping X ≈ 0
        AvatarRigMath.computeEyeBoneMatrix(restEye, pitchRad = 0.18f, yawRad = 0f, tmpDelta = tmp, outResult = out)
        assertEquals("Pure pitch must not yaw gaze horizontally", 0f, out[4], 1e-4f)
        assertTrue("Expected upward gaze pitch, got ${out[5]}", out[5] > 0.16f)
        assertTrue("Pupil must remain aimed forward (+Z)", out[6] > 0.95f)
    }

    @Test
    fun standardHeadBoneMatrixRemainsFiniteAndAppliesPitchSignCorrectly() {
        val rest = FloatArray(16).also { AvatarRigMath.setIdentity(it) }
        val tmp = FloatArray(16)
        val out = FloatArray(16)

        // Positive Rx (+0.2 rad) tilts +Z (column 2: nose forward) downward (-Y)
        AvatarRigMath.computeStandardBoneMatrix(
            restLocal = rest, tx = 0f, ty = 0.002f, tz = 0f,
            pitchRad = 0.2f, yawRad = 0f, rollRad = 0f, scaleY = 1f,
            tmpDelta = tmp, outResult = out,
        )
        assertTrue("All matrix elements must be finite", out.all { it.isFinite() })
        assertTrue("Positive Rx tilts nose downward (-Y), got ${out[9]}", out[9] < -0.18f)
        assertEquals(0.002f, out[13], 1e-5f)
    }
}
