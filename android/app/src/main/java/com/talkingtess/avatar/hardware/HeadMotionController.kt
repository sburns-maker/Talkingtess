package com.talkingtess.avatar.hardware

import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.animation.BlendshapeIndex
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.robot.RobotExpression
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

enum class HeadGesture(val label: String) {
    NONE("None"),
    NOD("Nod"),
    SHAKE("Shake"),
    CURIOUS_TILT("Curious tilt"),
    GREETING_PERK("Greeting perk"),
}

/**
 * Full in-memory ESP32 pan/tilt servo simulator so the app, calibration UI, gestures,
 * and emergency stop remain completely testable before physical hardware is connected.
 */
class SimulatedHeadActuatorTransport : HeadActuatorTransport {
    override var state: ActuatorConnectionState = ActuatorConnectionState.DISCONNECTED
        private set
    override var statusText: String = "Simulated ESP32 (disconnected)"
        private set

    var simulatedYawDeg: Float = 0f
        private set
    var simulatedPitchDeg: Float = 0f
        private set
    var simulatedEstopLatched: Boolean = false
        private set
    var lastAck: Esp32Ack = Esp32Ack(ok = true)
        private set
    val sentFrames: MutableList<String> = mutableListOf()

    override fun connect(deviceAddress: String): Boolean {
        state = ActuatorConnectionState.CONNECTED
        statusText = "Simulated ESP32 connected ($deviceAddress)"
        simulatedEstopLatched = false
        return true
    }

    override fun disconnect() {
        state = ActuatorConnectionState.DISCONNECTED
        statusText = "Simulated ESP32 (disconnected)"
    }

    fun simulateUnexpectedDisconnect() {
        state = ActuatorConnectionState.ERROR
        statusText = "Simulated ESP32 link lost"
    }

    override fun sendFrame(frame: String): Boolean {
        if (state != ActuatorConnectionState.CONNECTED) return false
        val trimmed = frame.trim()
        if (!trimmed.startsWith("TESS1 ")) return false
        val cIdx = trimmed.indexOf(" C:")
        if (cIdx < 0 || cIdx + 5 > trimmed.length) return false
        val payload = trimmed.substring(0, cIdx)
        val hex = trimmed.substring(cIdx + 3, cIdx + 5)
        val expected = "%02X".format(Esp32ServoProtocol.crc8Xor(payload))
        if (!hex.equals(expected, ignoreCase = true)) return false

        sentFrames.add(frame)
        if (sentFrames.size > 200) sentFrames.removeAt(0)

        return when {
            payload == "TESS1 ESTOP" -> {
                simulatedEstopLatched = true
                lastAck = Esp32Ack(ok = true, currentYawDeg = simulatedYawDeg, currentPitchDeg = simulatedPitchDeg, raw = "OK ESTOP")
                statusText = "Simulated ESP32 E-STOP latched"
                true
            }
            payload == "TESS1 RESUME" -> {
                simulatedEstopLatched = false
                lastAck = Esp32Ack(ok = true, currentYawDeg = simulatedYawDeg, currentPitchDeg = simulatedPitchDeg, raw = "OK RESUME")
                statusText = "Simulated ESP32 resumed"
                true
            }
            simulatedEstopLatched -> false
            else -> {
                val yaw = Regex("Y:([+-]?\\d+(?:\\.\\d+)?)").find(payload)?.groupValues?.get(1)?.toFloatOrNull() ?: simulatedYawDeg
                val pitch = Regex("P:([+-]?\\d+(?:\\.\\d+)?)").find(payload)?.groupValues?.get(1)?.toFloatOrNull() ?: simulatedPitchDeg
                simulatedYawDeg = yaw.coerceIn(Esp32ServoProtocol.MIN_YAW_DEG, Esp32ServoProtocol.MAX_YAW_DEG)
                simulatedPitchDeg = pitch.coerceIn(Esp32ServoProtocol.MIN_PITCH_DEG, Esp32ServoProtocol.MAX_PITCH_DEG)
                lastAck = Esp32Ack(
                    ok = true,
                    currentYawDeg = simulatedYawDeg,
                    currentPitchDeg = simulatedPitchDeg,
                    raw = String.format(java.util.Locale.US, "OK Y:%+05.1f P:%+05.1f", simulatedYawDeg, simulatedPitchDeg),
                )
                statusText = "Simulated Y:${"%.1f".format(simulatedYawDeg)}° P:${"%.1f".format(simulatedPitchDeg)}°"
                true
            }
        }
    }
}

/**
 * Pure-JVM procedural gesture and speech-sync offset generator for the 2-axis head.
 */
class HeadGestureEngine {
    private var activeGesture: HeadGesture = HeadGesture.NONE
    private var gestureElapsedSec: Float = 0f
    private var gestureDurationSec: Float = 0f

    fun trigger(gesture: HeadGesture) {
        if (gesture == HeadGesture.NONE) {
            clear()
            return
        }
        activeGesture = gesture
        gestureElapsedSec = 0f
        gestureDurationSec = when (gesture) {
            HeadGesture.NOD -> 0.95f
            HeadGesture.SHAKE -> 1.05f
            HeadGesture.CURIOUS_TILT -> 1.40f
            HeadGesture.GREETING_PERK -> 0.85f
            HeadGesture.NONE -> 0f
        }
    }

    fun clear() {
        activeGesture = HeadGesture.NONE
        gestureElapsedSec = 0f
        gestureDurationSec = 0f
    }

    fun currentGesture(): HeadGesture = activeGesture

    /**
     * Returns (deltaYawDeg, deltaPitchDeg) for the current frame.
     */
    fun sampleOffsets(
        dtSec: Float,
        phase: ConversationPhase,
        mouthOpen: Float,
        idleTimeSec: Float,
    ): Pair<Float, Float> {
        var yaw = 0f
        var pitch = 0f

        if (activeGesture != HeadGesture.NONE) {
            gestureElapsedSec += dtSec.coerceIn(0f, 0.1f)
            val t = (gestureElapsedSec / gestureDurationSec.coerceAtLeast(0.1f)).coerceIn(0f, 1f)
            val env = sin(t * PI.toFloat())
            when (activeGesture) {
                HeadGesture.NOD -> pitch += sin(t * 2f * PI.toFloat() * 2f) * 8.5f * env
                HeadGesture.SHAKE -> yaw += sin(t * 2f * PI.toFloat() * 2.5f) * 14f * env
                HeadGesture.CURIOUS_TILT -> {
                    yaw += 12f * env
                    pitch += 5f * env
                }
                HeadGesture.GREETING_PERK -> pitch += 9f * env
                HeadGesture.NONE -> Unit
            }
            if (gestureElapsedSec >= gestureDurationSec) {
                clear()
            }
        }

        // Subtle speech-synchronized vertical bob driven by live mouth envelope
        if (phase == ConversationPhase.SPEAKING && mouthOpen.isFinite()) {
            pitch += (mouthOpen.coerceIn(0f, 1f) - 0.15f) * 5.0f
        } else if (phase == ConversationPhase.IDLE && activeGesture == HeadGesture.NONE) {
            // Very slow organic idle sway to keep the enclosure feeling alive without wear
            yaw += sin(idleTimeSec * 0.22f) * 3.2f
            pitch += sin(idleTimeSec * 0.17f + 1.1f) * 1.8f
        }

        return yaw to pitch
    }
}

/**
 * Isolated modular ESP32 head controller managing transport switching (Simulated vs BLE),
 * calibration safety locks, gesture playback, deadband/rate-limiting, thermal deferral,
 * and emergency stop latching.
 */
class HeadMotionController(
    val simulator: SimulatedHeadActuatorTransport = SimulatedHeadActuatorTransport(),
    private var bleTransport: HeadActuatorTransport = DisconnectedBleHeadActuatorTransport(),
    private val minDeltaDeg: Float = 1.2f,
    private val minIntervalMs: Long = 55L,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    var calibration: ServoCalibrationConfig = ServoCalibrationConfig(),
) {
    val gestureEngine = HeadGestureEngine()
    private val poseMapper = HeadActuatorBridge()

    var enabled: Boolean = false
    var simulatedMode: Boolean = true
        private set
    var estopLatched: Boolean = false
        private set

    private var lastSentMs = 0L
    private var lastYaw = Float.NaN
    private var lastPitch = Float.NaN
    private var idleAccumSec = 0f

    private val activeTransport: HeadActuatorTransport
        get() = if (simulatedMode) simulator else bleTransport

    val connectionState: ActuatorConnectionState get() = activeTransport.state
    val statusText: String
        get() = when {
            estopLatched -> "EMERGENCY STOP latched — clear to resume"
            !enabled -> "Hardware disabled (software-only)"
            else -> activeTransport.statusText
        }

    val isLiveMovementPermitted: Boolean
        get() = enabled &&
            !estopLatched &&
            activeTransport.state == ActuatorConnectionState.CONNECTED &&
            calibration.isCalibrated &&
            calibration.liveMovementArmed

    fun setBleTransport(transport: HeadActuatorTransport) {
        bleTransport = transport
    }

    fun setSimulatedMode(useSimulator: Boolean) {
        if (simulatedMode == useSimulator) return
        activeTransport.disconnect()
        lastYaw = Float.NaN
        lastPitch = Float.NaN
        simulatedMode = useSimulator
    }

    fun connect(address: String = if (simulatedMode) "SIMULATED" else ""): Boolean {
        if (!enabled) return false
        val target = if (simulatedMode) address.ifBlank { "SIMULATED" } else address.trim()
        if (target.isEmpty()) return false
        return activeTransport.connect(target)
    }

    fun disconnect() {
        lastYaw = Float.NaN
        lastPitch = Float.NaN
        gestureEngine.clear()
        activeTransport.disconnect()
    }

    /**
     * Immediate emergency stop: clears active gesture, disarms live movement,
     * latches ESTOP locally, and transmits CRC-protected ESTOP frame if connected.
     */
    fun emergencyStop(): Boolean {
        estopLatched = true
        calibration = calibration.copy(liveMovementArmed = false)
        gestureEngine.clear()
        lastYaw = Float.NaN
        lastPitch = Float.NaN
        return if (activeTransport.state == ActuatorConnectionState.CONNECTED) {
            activeTransport.sendFrame(Esp32ServoProtocol.encodeEmergencyStop())
        } else {
            true
        }
    }

    fun clearEmergencyStop(rearmLive: Boolean = false): Boolean {
        val ok = if (activeTransport.state == ActuatorConnectionState.CONNECTED) {
            activeTransport.sendFrame(Esp32ServoProtocol.encodeResume())
        } else {
            true
        }
        if (ok) {
            estopLatched = false
            calibration = calibration.copy(
                liveMovementArmed = rearmLive && calibration.isCalibrated,
            )
        }
        return ok
    }

    fun center(): Boolean = sendCalibrationPose(0f, 0f, 65f)

    fun jog(deltaYawDeg: Float, deltaPitchDeg: Float): Boolean {
        val baseYaw = if (lastYaw.isFinite()) lastYaw else 0f
        val basePitch = if (lastPitch.isFinite()) lastPitch else 0f
        return sendCalibrationPose(baseYaw + deltaYawDeg, basePitch + deltaPitchDeg, 60f)
    }

    fun sendCalibrationPose(yawDeg: Float, pitchDeg: Float, speedDegPerSec: Float = 70f): Boolean {
        if (!enabled || estopLatched || activeTransport.state != ActuatorConnectionState.CONNECTED) return false
        val logical = HeadPoseCommand(yawDeg, pitchDeg, speedDegPerSec)
        val calibrated = calibration.apply(logical)
        val ok = activeTransport.sendFrame(Esp32ServoProtocol.encode(calibrated))
        if (ok) {
            lastYaw = yawDeg.coerceIn(calibration.panMinDeg, calibration.panMaxDeg)
            lastPitch = pitchDeg.coerceIn(calibration.tiltMinDeg, calibration.tiltMaxDeg)
            lastSentMs = clockMs()
        }
        return ok
    }

    fun triggerGesture(gesture: HeadGesture, forceForCalibration: Boolean = false): Boolean {
        if (!forceForCalibration && !isLiveMovementPermitted) return false
        if (estopLatched || !enabled) return false
        gestureEngine.trigger(gesture)
        return true
    }

    fun stepAndMaybeSend(
        pose: AvatarPose,
        expression: RobotExpression,
        phase: ConversationPhase,
        dtSec: Float,
        thermalLevel: Int = 0,
        nowMs: Long = clockMs(),
    ): String? {
        if (!isLiveMovementPermitted) return null
        if (nowMs - lastSentMs < minIntervalMs) return null
        // Protect servos and phone thermal budget during severe thermal throttling
        if (thermalLevel >= 3 && phase == ConversationPhase.IDLE && gestureEngine.currentGesture() == HeadGesture.NONE) {
            return null
        }
        idleAccumSec = if (phase == ConversationPhase.IDLE) (idleAccumSec + dtSec.coerceIn(0f, 0.2f)) % 600f else idleAccumSec
        val mouthOpen = pose.morphWeights.getOrElse(BlendshapeIndex.JAW_OPEN) { 0f }
        val base = poseMapper.mapPoseToCommand(pose, expression)
        val (gYaw, gPitch) = gestureEngine.sampleOffsets(dtSec, phase, mouthOpen, idleAccumSec)
        val combined = calibration.apply(
            HeadPoseCommand(
                yawDeg = base.yawDeg + gYaw,
                pitchDeg = base.pitchDeg + gPitch,
                speedDegPerSec = base.speedDegPerSec,
            ),
        )
        val movedEnough = lastYaw.isNaN() ||
            abs(combined.yawDeg - lastYaw) >= minDeltaDeg ||
            abs(combined.pitchDeg - lastPitch) >= minDeltaDeg
        if (!movedEnough) return null
        val frame = Esp32ServoProtocol.encode(combined)
        if (!activeTransport.sendFrame(frame)) return null
        lastYaw = combined.yawDeg
        lastPitch = combined.pitchDeg
        lastSentMs = nowMs
        return frame
    }
}
