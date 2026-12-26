package com.talkingtess.avatar

import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.RobotFacePose
import com.talkingtess.avatar.hardware.ActuatorConnectionState
import com.talkingtess.avatar.hardware.DeviceProfile
import com.talkingtess.avatar.hardware.DeviceProfileTier
import com.talkingtess.avatar.hardware.Esp32ServoProtocol
import com.talkingtess.avatar.hardware.HeadActuatorBridge
import com.talkingtess.avatar.hardware.HeadActuatorTransport
import com.talkingtess.avatar.hardware.HeadPoseCommand
import com.talkingtess.avatar.robot.ReflexSelector
import com.talkingtess.avatar.robot.RobotExpression
import com.talkingtess.avatar.robot.RobotInitiative
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeBleTransport : HeadActuatorTransport {
    override var state: ActuatorConnectionState = ActuatorConnectionState.CONNECTED
    override val statusText: String = "Fake Connected"
    val sent = mutableListOf<String>()
    override fun connect(deviceAddress: String): Boolean = true
    override fun disconnect() { state = ActuatorConnectionState.DISCONNECTED }
    override fun sendFrame(frame: String): Boolean {
        sent += frame
        return true
    }
}

class RobotExpressionsAndHardwareTest {

    @Test
    fun allNineRobotExpressionsProduceDistinctKinematicsAndEyeRollArcs() {
        val pose = AvatarPose()
        val listening = RobotFacePose.from(pose, ConversationPhase.LISTENING, RobotExpression.LISTENING, 0f)
        val thinking = RobotFacePose.from(pose, ConversationPhase.THINKING, RobotExpression.THINKING, 0f)
        val speaking = RobotFacePose.from(pose, ConversationPhase.SPEAKING, RobotExpression.SPEAKING, 0f)
        val skeptic = RobotFacePose.from(pose, ConversationPhase.IDLE, RobotExpression.SKEPTICISM, 0f)
        val rollMid = RobotFacePose.from(pose, ConversationPhase.IDLE, RobotExpression.EYE_ROLL, 0.65f)
        val amused = RobotFacePose.from(pose, ConversationPhase.IDLE, RobotExpression.AMUSEMENT, 0f)
        val surprise = RobotFacePose.from(pose, ConversationPhase.IDLE, RobotExpression.SURPRISE, 0f)
        val boredom = RobotFacePose.from(pose, ConversationPhase.IDLE, RobotExpression.BOREDOM, 0f)
        val sleep = RobotFacePose.from(pose, ConversationPhase.IDLE, RobotExpression.SLEEP, 0f)

        assertEquals(RobotExpression.LISTENING, listening.expression)
        assertEquals(RobotExpression.THINKING, thinking.expression)
        assertEquals(RobotExpression.SPEAKING, speaking.expression)
        assertTrue(skeptic.upperLidDroopLeft > skeptic.upperLidDroopRight)
        assertTrue("Eye roll at midpoint should arc upward", rollMid.gazeY > 0.8f && rollMid.eyeRollAngle > 0.9f)
        assertTrue(amused.smile > 0.6f)
        assertEquals(RobotExpression.SURPRISE, surprise.expression)
        assertTrue(boredom.upperLidDroopLeft >= 0.45f)
        assertTrue(sleep.sleeping && sleep.upperLidDroopLeft >= 0.9f)
    }

    @Test
    fun immediateExpressionAndInitiativeSleepProgressionWork() {
        val selector = ReflexSelector()
        assertEquals(RobotExpression.AMUSEMENT, selector.pickImmediateExpression("Haha that joke was hilarious"))
        assertEquals(RobotExpression.SURPRISE, selector.pickImmediateExpression("Whoa seriously?"))
        assertEquals(RobotExpression.EYE_ROLL, selector.pickImmediateExpression("Yeah right, whatever"))
        assertEquals(RobotExpression.BOREDOM, selector.pickImmediateExpression("I'm so bored"))

        val init = RobotInitiative()
        init.reset(0L)
        assertEquals(RobotExpression.NEUTRAL, init.idleExpression(60_000L, 12))
        assertEquals(RobotExpression.BOREDOM, init.idleExpression(150_000L, 12))
        assertEquals(RobotExpression.SLEEP, init.idleExpression(310_000L, 12))
        assertEquals(RobotExpression.SLEEP, init.idleExpression(10_000L, 23, quietEnabled = true))
        assertEquals(RobotExpression.NEUTRAL, init.idleExpression(10_000L, 23, quietEnabled = false))
    }

    @Test
    fun deviceProfileDetectsGalaxyZFold6AndS20FeAndFoldableLayout() {
        assertEquals(
            DeviceProfileTier.GALAXY_Z_FOLD_6,
            DeviceProfile.detect(model = "SM-F956U", device = "q6q", totalRamMb = 12_000L, cpuCores = 8),
        )
        assertEquals(
            DeviceProfileTier.GALAXY_S20_FE,
            DeviceProfile.detect(model = "SM-G781U", device = "r8q", totalRamMb = 6_000L, cpuCores = 8),
        )
        assertTrue(DeviceProfile.isFoldableInnerDisplay(widthDp = 884, heightDp = 736))
        assertFalse(DeviceProfile.isFoldableInnerDisplay(widthDp = 915, heightDp = 412))
    }

    @Test
    fun esp32ProtocolClampsFormatsCrcAndBridgeRateLimitsSafely() {
        val packet = Esp32ServoProtocol.encode(HeadPoseCommand(yawDeg = 120f, pitchDeg = -80f, speedDegPerSec = 500f))
        assertTrue(packet.startsWith("TESS1 Y:+65.0 P:-25.0 V:180 C:"))
        assertTrue(packet.endsWith("\n"))
        val ack = Esp32ServoProtocol.parseAck("OK Y:+12.5 P:-04.0")
        assertTrue(ack.ok)
        assertEquals(12.5f, ack.currentYawDeg, 0.01f)

        // Default disconnected bridge is safe no-op
        val disconnected = HeadActuatorBridge()
        disconnected.enabled = true
        assertNull(disconnected.maybeSendPose(AvatarPose(), RobotExpression.LISTENING, nowMs = 100L))

        // Connected transport blocks live movement until calibrated AND armed
        val transport = FakeBleTransport()
        val bridge = HeadActuatorBridge(transport, minDeltaDeg = 1.5f, minIntervalMs = 50L)
        bridge.enabled = true
        assertNull("Uncalibrated/unarmed bridge must block live pose", bridge.maybeSendPose(AvatarPose(), RobotExpression.LISTENING, nowMs = 100L))
        bridge.calibration = com.talkingtess.avatar.hardware.ServoCalibrationConfig(
            isCalibrated = true,
            liveMovementArmed = true,
        )
        assertNotNull(bridge.maybeSendPose(AvatarPose(), RobotExpression.LISTENING, nowMs = 100L))
        assertNull("Rate limit should suppress immediate next frame", bridge.maybeSendPose(AvatarPose(), RobotExpression.SURPRISE, nowMs = 120L))
        assertNull("Deadband should suppress unchanged pose", bridge.maybeSendPose(AvatarPose(), RobotExpression.LISTENING, nowMs = 200L))
        assertNotNull(bridge.maybeSendPose(AvatarPose(), RobotExpression.SLEEP, nowMs = 220L))
        assertEquals(2, transport.sent.size)
    }
}
