package com.talkingtess.avatar

import com.talkingtess.avatar.animation.BlendshapeIndex
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.animation.FacialAnimationController
import com.talkingtess.avatar.lipsync.AudioEnvelopeFrame
import com.talkingtess.avatar.lipsync.LipSyncEngine
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.GraphicsQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class LivingAvatarV23Test {

    @Test
    fun graphicsQualityPresetsCoverAllThreeProfilesWithBalancedDefault() {
        assertEquals(GraphicsQuality.BALANCED, CompanionSettings().graphicsQuality)
        assertEquals(3, GraphicsQuality.entries.size)
        for (q in GraphicsQuality.entries) {
            assertTrue("Preset ${q.name} label must be non-blank", q.label.isNotBlank())
            assertTrue("Preset ${q.name} detail must be non-blank", q.detail.isNotBlank())
        }
    }

    @Test
    fun neutralEyeContactIsCalibratedToCameraLevelWithNaturalConvergence() {
        val controller = FacialAnimationController(LipSyncEngine(), Random(99))
        controller.setEmotionState(Emotion.NEUTRAL)
        controller.phase = ConversationPhase.IDLE
        // Let springs settle and average neutral eye pitch over calm gaze frames
        var pitchSum = 0f
        var convSum = 0f
        val samples = 120
        repeat(samples) {
            val pose = controller.update(1f / 60f)
            pitchSum += pose.leftEyePitch
            convSum += (pose.rightEyeYaw - pose.leftEyeYaw) * 0.5f
        }
        val avgPitch = pitchSum / samples
        val avgConv = convSum / samples
        // Eye-to-camera geometry: eye y=+0.035m, cam y=+0.028m, dz≈0.855m -> pitch ≈ -0.006 rad
        assertTrue("Average neutral eye pitch should aim directly at camera ($avgPitch)", avgPitch in -0.06f..0.05f)
        // Half convergence ≈ atan(0.0307 / 0.8555) ≈ 0.034 rad
        assertTrue("Average inward eye convergence should match camera distance ($avgConv)", avgConv in 0.025f..0.045f)
    }

    @Test
    fun idleStateAppliesRelaxedRestingEyelidsAndNonRepetitivePostureDrift() {
        val controller = FacialAnimationController(LipSyncEngine(), Random(17))
        controller.setEmotionState(Emotion.NEUTRAL)
        controller.phase = ConversationPhase.IDLE

        var settledPose = controller.update(1f / 60f)
        val yawsEarly = mutableListOf<Float>()
        val yawsLater = mutableListOf<Float>()
        repeat(180) {
            settledPose = controller.update(1f / 60f)
            if (it in 60..119) yawsEarly.add(settledPose.headYaw)
        }
        // Soft relaxed resting eyelids avoid uncanny wide-eyed stare
        assertTrue(
            "Idle resting lids should have gentle softness (${settledPose.morphWeights[BlendshapeIndex.EYE_SQUINT_L]})",
            settledPose.morphWeights[BlendshapeIndex.EYE_SQUINT_L] >= 0.04f,
        )
        // Continue forward and confirm posture drift is not a frozen or identically repeating sample
        repeat(240) {
            settledPose = controller.update(1f / 60f)
            if (it in 180..239) yawsLater.add(settledPose.headYaw)
        }
        val avgDiff = yawsEarly.zip(yawsLater).map { abs(it.first - it.second) }.average()
        assertTrue("Posture drift should evolve organically over time (avgDiff=$avgDiff)", avgDiff > 0.0005)
    }

    @Test
    fun conversationalLipSyncRespectsNaturalNonExaggeratedMouthCeilings() {
        val engine = LipSyncEngine()
        val loudFrames = List(120) { AudioEnvelopeFrame(rms = 0.98f, lowEnergy = 0.95f, highZcr = 0.35f) }
        engine.prepareUtteranceFromAudio("Oh, hello! What a wonderful open conversation!", loudFrames, 2.4f)

        var maxJaw = 0f
        var maxFunnel = 0f
        var t = 0f
        while (t < 2.4f) {
            val (w, _) = engine.sample(t, 1f / 60f)
            maxJaw = maxOf(maxJaw, w[BlendshapeIndex.JAW_OPEN])
            maxFunnel = maxOf(maxFunnel, w[BlendshapeIndex.MOUTH_FUNNEL])
            t += 1f / 60f
        }
        assertTrue("Conversational speech should still open jaw clearly ($maxJaw)", maxJaw > 0.28f)
        assertTrue("Conversational jaw opening should stay natural <= 0.58 ($maxJaw)", maxJaw <= 0.58f)
        assertTrue("Conversational funnel should stay natural <= 0.55 ($maxFunnel)", maxFunnel <= 0.55f)
    }
}
