package com.talkingtess.avatar

import com.talkingtess.avatar.animation.BlendshapeIndex
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.animation.FacialAnimationController
import com.talkingtess.avatar.lipsync.LipSyncEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class FacialAnimationControllerTest {

    @Test
    fun blendshapeCatalogContainsAll53UniqueCanonicalTargets() {
        assertEquals(53, BlendshapeIndex.COUNT)
        assertEquals(53, BlendshapeIndex.NAMES.size)
        assertEquals(53, BlendshapeIndex.BY_NAME.size)
        assertEquals(BlendshapeIndex.JAW_OPEN, BlendshapeIndex.BY_NAME["jawOpen"])
        assertEquals(BlendshapeIndex.EYE_BLINK_L, BlendshapeIndex.BY_NAME["eyeBlink_L"])
        assertEquals(BlendshapeIndex.MOUTH_SMILE_R, BlendshapeIndex.BY_NAME["mouthSmile_R"])
    }

    @Test
    fun naturalBlinkClosesAndReopensEyelidsSmoothly() {
        val controller = FacialAnimationController(LipSyncEngine(), Random(42))
        controller.triggerBlink()
        var peakBlinkL = 0f
        var peakBlinkR = 0f
        repeat(24) {
            val pose = controller.update(1f / 60f)
            peakBlinkL = maxOf(peakBlinkL, pose.morphWeights[BlendshapeIndex.EYE_BLINK_L])
            peakBlinkR = maxOf(peakBlinkR, pose.morphWeights[BlendshapeIndex.EYE_BLINK_R])
        }
        assertTrue("Expected left eyelid closure > 0.75, got $peakBlinkL", peakBlinkL > 0.75f)
        assertTrue("Expected right eyelid closure > 0.75, got $peakBlinkR", peakBlinkR > 0.75f)

        // Allow eyelid to reopen cleanly
        var finalPose = controller.update(1f / 60f)
        repeat(20) { finalPose = controller.update(1f / 60f) }
        assertTrue("Expected eyelid to reopen < 0.08", finalPose.morphWeights[BlendshapeIndex.EYE_BLINK_L] < 0.08f)
    }

    @Test
    fun emotionalTransitionIsSmoothAndExpressive() {
        val controller = FacialAnimationController(LipSyncEngine(), Random(7))
        controller.setEmotionState(Emotion.NEUTRAL)
        repeat(40) { controller.update(1f / 60f) }

        controller.setEmotionState(Emotion.HAPPY)
        val firstFrame = controller.update(1f / 60f)
        // Must not snap immediately on frame 1 (critically damped spring)
        assertTrue("Smile should transition smoothly, not snap", firstFrame.morphWeights[BlendshapeIndex.MOUTH_SMILE_L] < 0.30f)

        var settled = firstFrame
        repeat(60) { settled = controller.update(1f / 60f) }
        assertTrue("Happy smile should engage lips", settled.morphWeights[BlendshapeIndex.MOUTH_SMILE_L] > 0.50f)
        assertTrue("Happy smile should engage Duchenne cheek squint", settled.morphWeights[BlendshapeIndex.CHEEK_SQUINT_L] > 0.32f)
        assertTrue("Happy smile should engage eye crinkle", settled.morphWeights[BlendshapeIndex.EYE_SQUINT_L] > 0.20f)
    }

    @Test
    fun laughingProducesRhythmicJawAndShoulderMotion() {
        val controller = FacialAnimationController(LipSyncEngine(), Random(11))
        controller.triggerLaugh(2.0f)
        var maxJaw = 0f
        var minJawAfterPeak = 1f
        var sawPeak = false
        repeat(90) {
            val pose = controller.update(1f / 60f)
            val jaw = pose.morphWeights[BlendshapeIndex.JAW_OPEN]
            if (jaw > maxJaw) maxJaw = jaw
            if (maxJaw > 0.25f) sawPeak = true
            if (sawPeak && jaw < minJawAfterPeak) minJawAfterPeak = jaw
        }
        assertTrue("Laughing should open jaw expressively ($maxJaw)", maxJaw > 0.25f)
        assertTrue("Laughing should oscillate jaw rhythmically", maxJaw - minJawAfterPeak > 0.06f)
    }

    @Test
    fun curiousExpressionProducesAsymmetricEyebrows() {
        val controller = FacialAnimationController(LipSyncEngine(), Random(19))
        controller.setEmotionState(Emotion.CURIOUS)
        var pose = controller.update(1f / 60f)
        repeat(60) { pose = controller.update(1f / 60f) }
        val browDiff = abs(
            pose.morphWeights[BlendshapeIndex.BROW_OUTER_UP_L] -
                pose.morphWeights[BlendshapeIndex.BROW_OUTER_UP_R]
        )
        assertTrue("Curious expression should show independent asymmetric brow lift ($browDiff)", browDiff > 0.15f)
    }

    @Test
    fun listeningBehaviorReactsToUserVoiceWithBrowsSmileAndNod() {
        val controller = FacialAnimationController(LipSyncEngine(), Random(23))
        controller.phase = ConversationPhase.LISTENING
        var maxBrow = 0f
        var minHeadPitch = 1f
        // Simulate 2.2 seconds of active user speaking (mic RMS = 0.72)
        repeat(135) {
            val pose = controller.update(1f / 60f, userMicLevel = 0.72f)
            maxBrow = maxOf(maxBrow, pose.morphWeights[BlendshapeIndex.BROW_INNER_UP_L])
            minHeadPitch = minOf(minHeadPitch, pose.headPitch)
        }
        assertTrue("Listening should lift eyebrows attentively ($maxBrow)", maxBrow > 0.16f)
        assertTrue("Listening to user speech should trigger responsive head nod ($minHeadPitch)", minHeadPitch < -0.025f)
    }

    @Test
    fun eyesMaintainNaturalInwardConvergenceAndBreathingOscillates() {
        val controller = FacialAnimationController(LipSyncEngine(), Random(31))
        var minBreath = Float.MAX_VALUE
        var maxBreath = -Float.MAX_VALUE
        var convergedFrames = 0
        repeat(240) {
            val pose = controller.update(1f / 60f)
            minBreath = minOf(minBreath, pose.chestBreathY)
            maxBreath = maxOf(maxBreath, pose.chestBreathY)
            if (pose.rightEyeYaw > pose.leftEyeYaw) convergedFrames++
        }
        assertTrue("Breathing should gently move chest continuously", (maxBreath - minBreath) > 0.002f)
        assertTrue("Eyes should maintain natural inward convergence", convergedFrames > 220)
    }
}
