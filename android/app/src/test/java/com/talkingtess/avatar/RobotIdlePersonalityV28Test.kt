package com.talkingtess.avatar

import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.RobotFacePose
import com.talkingtess.avatar.robot.RobotExpression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RobotIdlePersonalityV28Test {

    @Test
    fun amusementShowsDuchenneLowerLidLiftAndSkepticismIsAsymmetric() {
        val amused = RobotFacePose.from(AvatarPose(), ConversationPhase.IDLE, RobotExpression.AMUSEMENT, 0.5f)
        assertTrue("Amusement should raise lower lids", amused.lowerLidLiftLeft >= 0.30f)
        assertEquals(amused.lowerLidLiftLeft, amused.lowerLidLiftRight, 0.01f)

        val skeptic = RobotFacePose.from(AvatarPose(), ConversationPhase.IDLE, RobotExpression.SKEPTICISM, 0.5f)
        assertTrue("Skepticism should be asymmetric", skeptic.upperLidDroopLeft > skeptic.upperLidDroopRight)
        assertTrue("Skeptical lower lid should lift asymmetrically", skeptic.lowerLidLiftLeft > skeptic.lowerLidLiftRight)
    }

    @Test
    fun idleMicroBehaviorsTriggerCuriousGlanceDoubleBlinkAndSideEye() {
        val glance = RobotFacePose.from(
            AvatarPose(), ConversationPhase.IDLE, RobotExpression.NEUTRAL, 0f,
            elapsedSec = 7.8f, sarcasmLevel = 0.7f,
        )
        assertEquals("curious-glance", glance.idleMicroBehavior)

        val doubleBlink = RobotFacePose.from(
            AvatarPose(), ConversationPhase.IDLE, RobotExpression.NEUTRAL, 0f,
            elapsedSec = 13.08f, sarcasmLevel = 0.7f,
        )
        assertEquals("double-blink", doubleBlink.idleMicroBehavior)
        assertTrue(doubleBlink.blinkLeft >= 0.9f)

        val sideEye = RobotFacePose.from(
            AvatarPose(), ConversationPhase.IDLE, RobotExpression.NEUTRAL, 0f,
            elapsedSec = 19.2f, sarcasmLevel = 0.8f,
        )
        assertEquals("side-eye", sideEye.idleMicroBehavior)
        assertTrue(sideEye.gazeX < -0.2f)
    }

    @Test
    fun faceTrackingBlendsUserGazeAndUpdatesPupilOffsetWithinBounds() {
        val tracked = RobotFacePose.from(
            AvatarPose(), ConversationPhase.IDLE, RobotExpression.NEUTRAL, 0f,
            elapsedSec = 2f, faceTrackX = 0.8f, faceTrackY = -0.6f, faceTrackDetected = true,
        )
        assertTrue("Eyes should track right toward user", tracked.gazeX > 0.4f)
        assertTrue("Pupil highlight offset should follow gazeX", tracked.pupilOffsetX > 0.2f)
        assertTrue("Pupil offsets must remain bounded", tracked.pupilOffsetX in -0.6f..0.6f && tracked.pupilOffsetY in -0.5f..0.5f)
    }
}
