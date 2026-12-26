package com.talkingtess.avatar

import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.hardware.ActuatorConnectionState
import com.talkingtess.avatar.hardware.Esp32ServoProtocol
import com.talkingtess.avatar.hardware.HeadActuatorBridge
import com.talkingtess.avatar.hardware.HeadActuatorTransport
import com.talkingtess.avatar.hardware.HeadPoseCommand
import com.talkingtess.avatar.hardware.ServoCalibrationConfig
import com.talkingtess.avatar.robot.FaceTrackMath
import com.talkingtess.avatar.robot.RobotExpression
import com.talkingtess.avatar.robot.TrackedFaceState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Esp32CalibrationAndFaceTrackV28Test {

    private class MockBleTransport(override var state: ActuatorConnectionState = ActuatorConnectionState.CONNECTED) : HeadActuatorTransport {
        val frames = mutableListOf<String>()
        override val statusText: String get() = state.label
        override fun connect(deviceAddress: String): Boolean = true
        override fun disconnect() { state = ActuatorConnectionState.DISCONNECTED }
        override fun sendFrame(frame: String): Boolean {
            if (state != ActuatorConnectionState.CONNECTED) return false
            frames.add(frame)
            return true
        }
    }

    @Test
    fun calibrationAppliesInversionLimitsTrimAndSafetyLockEnforced() {
        val cal = ServoCalibrationConfig(
            panCenterOffsetDeg = 5f,
            tiltCenterOffsetDeg = -2f,
            panMinDeg = -30f,
            panMaxDeg = 30f,
            invertPan = true,
            maxSpeedDegPerSec = 100f,
            isCalibrated = false,
            liveMovementArmed = false,
        )
        val cmd = cal.apply(HeadPoseCommand(yawDeg = 50f, pitchDeg = 10f, speedDegPerSec = 160f))
        // 50 inverted = -50 -> clamped to -30 -> +5 trim = -25
        assertEquals(-25f, cmd.yawDeg, 0.01f)
        assertEquals(8f, cmd.pitchDeg, 0.01f)
        assertEquals(100f, cmd.speedDegPerSec, 0.01f)

        val transport = MockBleTransport()
        val bridge = HeadActuatorBridge(transport, clockMs = { 50L }, calibration = cal)
        bridge.enabled = true

        // Blocked while uncalibrated
        assertNull(bridge.maybeSendPose(AvatarPose(), RobotExpression.LISTENING, nowMs = 100L))
        // Manual center calibration works while connected
        assertTrue(bridge.sendCalibrationCenter())
        assertEquals(1, transport.frames.size)

        // Armed + calibrated allows live movement with face tracking
        bridge.calibration = cal.copy(isCalibrated = true, liveMovementArmed = true)
        assertNotNull(bridge.maybeSendPose(AvatarPose(), RobotExpression.NEUTRAL, nowMs = 200L, faceTrackX = 0.8f, faceTrackDetected = true))

        // Disconnecting immediately blocks live movement
        transport.disconnect()
        assertNull(bridge.maybeSendPose(AvatarPose(), RobotExpression.SURPRISE, nowMs = 300L))
    }

    @Test
    fun crc8XorMatchesEsp32FirmwareProtocolContract() {
        val frame = Esp32ServoProtocol.encode(HeadPoseCommand(yawDeg = 12.5f, pitchDeg = -4.0f, speedDegPerSec = 90f))
        val cIdx = frame.indexOf(" C:")
        assertTrue(cIdx > 0)
        val payload = frame.substring(0, cIdx)
        val expectedHex = String.format(java.util.Locale.US, "%02X", Esp32ServoProtocol.crc8Xor(payload))
        assertEquals(expectedHex, frame.substring(cIdx + 3, cIdx + 5))
    }

    @Test
    fun faceTrackNormalizationMirroringAndDeadbandSmoothingWorkCleanly() {
        val (nx, ny) = FaceTrackMath.normalizeAndMirror(pixelX = 80f, pixelY = 60f, width = 320, height = 240, mirrorHorizontal = true)
        assertEquals(0.5f, nx, 0.01f)
        assertEquals(-0.5f, ny, 0.01f)

        val prev = TrackedFaceState(detected = true, normX = 0.5f, normY = -0.5f, confidence = 0.9f, updatedAtMs = 100L)
        val insideDeadband = FaceTrackMath.smooth(prev, rawX = 0.51f, rawY = -0.49f, confidence = 0.9f, nowMs = 300L)
        assertEquals(0.5f, insideDeadband.normX, 0.0001f)
        val moved = FaceTrackMath.smooth(prev, rawX = 0.9f, rawY = -0.5f, confidence = 0.9f, nowMs = 500L, alpha = 0.5f)
        assertEquals(0.7f, moved.normX, 0.01f)
    }
}
