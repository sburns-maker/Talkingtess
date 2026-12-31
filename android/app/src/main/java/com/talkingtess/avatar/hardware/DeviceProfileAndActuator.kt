package com.talkingtess.avatar.hardware

import android.os.Build
import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.robot.RobotExpression
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Hardware optimization profiles tuned for Samsung Galaxy Z Fold 6 (SM-F956*)
 * and Samsung Galaxy S20 FE (SM-G781*), with clean fallbacks for generic ARM64 devices.
 */
enum class DeviceProfileTier(
    val displayName: String,
    val recommendedRobotLlmThreads: Int,
    val recommendedRobotConcurrentLlmThreads: Int,
    val recommendedRobotConcurrentTtsThreads: Int,
    val supportsAggressivePrewarm: Boolean,
    val recommendedContextSize: Int,
    val recommendedModelHint: String,
) {
    GALAXY_Z_FOLD_6(
        displayName = "Galaxy Z Fold 6",
        recommendedRobotLlmThreads = 5,
        recommendedRobotConcurrentLlmThreads = 4,
        recommendedRobotConcurrentTtsThreads = 2,
        supportsAggressivePrewarm = true,
        recommendedContextSize = 2048,
        recommendedModelHint = "Qwen3 1.7B or 4B + Kokoro INT8/FP32",
    ),
    GALAXY_S20_FE(
        displayName = "Galaxy S20 FE (SM-G781)",
        recommendedRobotLlmThreads = 4,
        recommendedRobotConcurrentLlmThreads = 3,
        recommendedRobotConcurrentTtsThreads = 2,
        supportsAggressivePrewarm = true,
        recommendedContextSize = 1536,
        recommendedModelHint = "Qwen3 0.6B or 1.7B + Kokoro INT8",
    ),
    GENERIC_FLAGSHIP(
        displayName = "ARM64 High-Memory",
        recommendedRobotLlmThreads = 5,
        recommendedRobotConcurrentLlmThreads = 3,
        recommendedRobotConcurrentTtsThreads = 2,
        supportsAggressivePrewarm = true,
        recommendedContextSize = 2048,
        recommendedModelHint = "Qwen3 1.7B + Kokoro INT8",
    ),
    GENERIC_COMPACT(
        displayName = "ARM64 Standard",
        recommendedRobotLlmThreads = 3,
        recommendedRobotConcurrentLlmThreads = 2,
        recommendedRobotConcurrentTtsThreads = 1,
        supportsAggressivePrewarm = false,
        recommendedContextSize = 1536,
        recommendedModelHint = "Qwen3 0.6B + Kokoro INT8",
    ),
}

object DeviceProfile {
    fun detect(
        model: String = runCatching { Build.MODEL.orEmpty() }.getOrDefault(""),
        device: String = runCatching { Build.DEVICE.orEmpty() }.getOrDefault(""),
        totalRamMb: Long = 0L,
        cpuCores: Int = Runtime.getRuntime().availableProcessors(),
    ): DeviceProfileTier {
        val m = model.uppercase(Locale.US)
        val d = device.lowercase(Locale.US)
        return when {
            m.contains("SM-F956") || m.contains("F956") || d.contains("q6q") ||
                (cpuCores >= 8 && totalRamMb >= 10_500L && m.contains("FOLD")) ->
                DeviceProfileTier.GALAXY_Z_FOLD_6
            m.contains("SM-G781") || m.contains("G781") || d.contains("r8q") ->
                DeviceProfileTier.GALAXY_S20_FE
            cpuCores >= 8 && totalRamMb >= 9_500L ->
                DeviceProfileTier.GENERIC_FLAGSHIP
            else -> DeviceProfileTier.GENERIC_COMPACT
        }
    }

    fun isFoldableInnerDisplay(widthDp: Int, heightDp: Int): Boolean {
        val minSide = minOf(widthDp, heightDp)
        val maxSide = maxOf(widthDp, heightDp)
        if (minSide <= 0 || maxSide <= 0) return false
        val aspect = maxSide.toFloat() / minSide.toFloat()
        return minSide >= 580 && aspect < 1.5f
    }

    fun recommendedRobotConcurrentSplit(tier: DeviceProfileTier, thermalLevel: Int): Pair<Int, Int> =
        when {
            thermalLevel >= 4 -> 1 to 1
            thermalLevel >= 3 -> 2 to 1
            else -> tier.recommendedRobotConcurrentLlmThreads to tier.recommendedRobotConcurrentTtsThreads
        }
}

// ---------------------------------------------------------------------------
// ESP32 Bluetooth LE Pan/Tilt Head Actuator Abstraction (No Hardware Required)
// ---------------------------------------------------------------------------

enum class ActuatorConnectionState(val label: String) {
    DISCONNECTED("Disconnected (software-only)"),
    SCANNING("Scanning…"),
    CONNECTING("Connecting…"),
    CONNECTED("Connected"),
    ERROR("Connection error"),
}

data class HeadPoseCommand(
    val yawDeg: Float,
    val pitchDeg: Float,
    val speedDegPerSec: Float = 90f,
)

data class Esp32Ack(
    val ok: Boolean,
    val currentYawDeg: Float = 0f,
    val currentPitchDeg: Float = 0f,
    val raw: String = "",
)

/**
 * Configurable calibration & mechanical safety envelope for the ESP32 dual-servo enclosure.
 * Defaults are conservative — verify pin assignments, horn alignment, and clearances on the
 * actual 3D-printed assembly before enabling live movement.
 */
data class ServoCalibrationConfig(
    val panPin: Int = 18,
    val tiltPin: Int = 19,
    val panMinDeg: Float = -45f,
    val panMaxDeg: Float = 45f,
    val tiltMinDeg: Float = -15f,
    val tiltMaxDeg: Float = 20f,
    val panCenterOffsetDeg: Float = 0f,
    val tiltCenterOffsetDeg: Float = 0f,
    val invertPan: Boolean = false,
    val invertTilt: Boolean = false,
    val maxSpeedDegPerSec: Float = 95f,
    val isCalibrated: Boolean = false,
    val liveMovementArmed: Boolean = false,
) {
    fun apply(raw: HeadPoseCommand): HeadPoseCommand {
        val safePanMin = minOf(panMinDeg, panMaxDeg).coerceIn(HARD_MIN_PAN_DEG, 0f)
        val safePanMax = maxOf(panMinDeg, panMaxDeg).coerceIn(0f, HARD_MAX_PAN_DEG)
        val safeTiltMin = minOf(tiltMinDeg, tiltMaxDeg).coerceIn(HARD_MIN_TILT_DEG, 0f)
        val safeTiltMax = maxOf(tiltMinDeg, tiltMaxDeg).coerceIn(0f, HARD_MAX_TILT_DEG)
        val safeSpeedCap = maxSpeedDegPerSec.coerceIn(
            Esp32ServoProtocol.MIN_SPEED_DEG_PER_SEC,
            Esp32ServoProtocol.MAX_SPEED_DEG_PER_SEC,
        )

        val logicalYaw = (if (raw.yawDeg.isFinite()) raw.yawDeg else 0f) * (if (invertPan) -1f else 1f)
        val logicalPitch = (if (raw.pitchDeg.isFinite()) raw.pitchDeg else 0f) * (if (invertTilt) -1f else 1f)
        val clampedYaw = logicalYaw.coerceIn(safePanMin, safePanMax) + panCenterOffsetDeg.coerceIn(-20f, 20f)
        val clampedPitch = logicalPitch.coerceIn(safeTiltMin, safeTiltMax) + tiltCenterOffsetDeg.coerceIn(-20f, 20f)
        val clampedSpeed = (if (raw.speedDegPerSec.isFinite()) raw.speedDegPerSec else safeSpeedCap)
            .coerceAtMost(safeSpeedCap)

        return Esp32ServoProtocol.clamp(
            HeadPoseCommand(
                yawDeg = clampedYaw.coerceIn(HARD_MIN_PAN_DEG, HARD_MAX_PAN_DEG),
                pitchDeg = clampedPitch.coerceIn(HARD_MIN_TILT_DEG, HARD_MAX_TILT_DEG),
                speedDegPerSec = clampedSpeed,
            ),
        )
    }

    companion object {
        const val HARD_MIN_PAN_DEG = -65f
        const val HARD_MAX_PAN_DEG = 65f
        const val HARD_MIN_TILT_DEG = -25f
        const val HARD_MAX_TILT_DEG = 30f
    }
}

/**
 * Deterministic ASCII-framed serial/BLE protocol for ESP32 pan-tilt servo firmware.
 * Target transport: BLE Nordic UART Service (NUS).
 * Pose frame : `TESS1 Y:+12.5 P:-04.0 V:090 C:<XX>\n`
 * Safety cmds: `TESS1 ESTOP C:<XX>\n`, `TESS1 RESUME C:<XX>\n`
 * XX = uppercase hex XOR CRC-8 over ASCII payload before ` C:`.
 */
object Esp32ServoProtocol {
    const val NUS_SERVICE_UUID = "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
    const val NUS_TX_CHAR_UUID = "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
    const val NUS_RX_CHAR_UUID = "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"

    const val MIN_YAW_DEG = -65f
    const val MAX_YAW_DEG = 65f
    const val MIN_PITCH_DEG = -25f
    const val MAX_PITCH_DEG = 30f
    const val MIN_SPEED_DEG_PER_SEC = 10f
    const val MAX_SPEED_DEG_PER_SEC = 180f

    fun clamp(command: HeadPoseCommand): HeadPoseCommand = HeadPoseCommand(
        yawDeg = (if (command.yawDeg.isFinite()) command.yawDeg else 0f).coerceIn(MIN_YAW_DEG, MAX_YAW_DEG),
        pitchDeg = (if (command.pitchDeg.isFinite()) command.pitchDeg else 0f).coerceIn(MIN_PITCH_DEG, MAX_PITCH_DEG),
        speedDegPerSec = (if (command.speedDegPerSec.isFinite()) command.speedDegPerSec else 90f)
            .coerceIn(MIN_SPEED_DEG_PER_SEC, MAX_SPEED_DEG_PER_SEC),
    )

    fun crc8Xor(payload: String): Int {
        var crc = 0
        for (b in payload.toByteArray(Charsets.US_ASCII)) {
            crc = crc xor (b.toInt() and 0xFF)
        }
        return crc and 0xFF
    }

    fun encode(raw: HeadPoseCommand): String {
        val c = clamp(raw)
        val payload = String.format(
            Locale.US,
            "TESS1 Y:%+05.1f P:%+05.1f V:%03d",
            c.yawDeg,
            c.pitchDeg,
            c.speedDegPerSec.roundToInt(),
        )
        val checksum = crc8Xor(payload)
        return String.format(Locale.US, "%s C:%02X\n", payload, checksum)
    }

    fun encodeEmergencyStop(): String {
        val payload = "TESS1 ESTOP"
        return String.format(Locale.US, "%s C:%02X\n", payload, crc8Xor(payload))
    }

    fun encodeResume(): String {
        val payload = "TESS1 RESUME"
        return String.format(Locale.US, "%s C:%02X\n", payload, crc8Xor(payload))
    }

    fun parseAck(line: String): Esp32Ack {
        val trimmed = line.trim()
        if (!trimmed.startsWith("OK")) return Esp32Ack(ok = false, raw = trimmed)
        val yaw = Regex("Y:([+-]?\\d+(?:\\.\\d+)?)").find(trimmed)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
        val pitch = Regex("P:([+-]?\\d+(?:\\.\\d+)?)").find(trimmed)?.groupValues?.get(1)?.toFloatOrNull() ?: 0f
        return Esp32Ack(ok = true, currentYawDeg = yaw, currentPitchDeg = pitch, raw = trimmed)
    }
}

interface HeadActuatorTransport {
    val state: ActuatorConnectionState
    val statusText: String
    fun connect(deviceAddress: String): Boolean
    fun disconnect()
    fun sendFrame(frame: String): Boolean
}

/** Safe default transport used when no ESP32 hardware is paired or enabled. */
class DisconnectedBleHeadActuatorTransport : HeadActuatorTransport {
    override val state: ActuatorConnectionState = ActuatorConnectionState.DISCONNECTED
    override val statusText: String = "No ESP32 head connected (app fully functional)"
    override fun connect(deviceAddress: String): Boolean = false
    override fun disconnect() = Unit
    override fun sendFrame(frame: String): Boolean = false
}

/**
 * Translates AvatarPose + RobotExpression into deadband-filtered, rate-limited servo packets.
 * Safe and zero-cost when disabled or disconnected.
 */
class HeadActuatorBridge(
    private val transport: HeadActuatorTransport = DisconnectedBleHeadActuatorTransport(),
    private val minDeltaDeg: Float = 1.2f,
    private val minIntervalMs: Long = 50L,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private var lastSentMs = 0L
    private var lastYaw = Float.NaN
    private var lastPitch = Float.NaN
    var enabled: Boolean = false

    val connectionState: ActuatorConnectionState get() = transport.state
    val statusText: String get() = transport.statusText

    fun connect(address: String): Boolean {
        if (!enabled || address.isBlank()) return false
        return transport.connect(address.trim())
    }

    fun disconnect() = transport.disconnect()

    fun center(): Boolean {
        if (!enabled) return false
        val frame = Esp32ServoProtocol.encode(HeadPoseCommand(0f, 0f, 80f))
        val ok = transport.sendFrame(frame)
        if (ok) {
            lastYaw = 0f
            lastPitch = 0f
            lastSentMs = clockMs()
        }
        return ok
    }

    fun mapPoseToCommand(pose: AvatarPose, expression: RobotExpression): HeadPoseCommand {
        val radToDeg = 57.29578f
        val baseYaw = (pose.headYaw + pose.neckYaw) * radToDeg * 1.4f
        val basePitch = (pose.headPitch + pose.neckPitch) * radToDeg * 1.2f
        val (exprYaw, exprPitch, speed) = when (expression) {
            RobotExpression.SLEEP -> Triple(0f, -18f, 35f)
            RobotExpression.SLEEPINESS -> Triple(-4f, -12f, 40f)
            RobotExpression.BOREDOM -> Triple(-12f, -10f, 45f)
            RobotExpression.LISTENING -> Triple(0f, 6f, 95f)
            RobotExpression.THINKING -> Triple(14f, 8f, 65f)
            RobotExpression.HAPPINESS -> Triple(0f, 4f, 105f)
            RobotExpression.EXCITEMENT -> Triple(0f, 12f, 145f)
            RobotExpression.SURPRISE -> Triple(0f, 10f, 150f)
            RobotExpression.CONCERN -> Triple(-6f, -4f, 60f)
            RobotExpression.ANNOYANCE -> Triple(8f, -5f, 90f)
            RobotExpression.SARCASM -> Triple(-9f, 4f, 80f)
            RobotExpression.SKEPTICISM -> Triple(-8f, 4f, 85f)
            RobotExpression.EYE_ROLL -> Triple(10f, 9f, 110f)
            RobotExpression.AMUSEMENT -> Triple(0f, 5f, 120f)
            RobotExpression.CONFUSION -> Triple(-10f, 6f, 80f)
            RobotExpression.SPEAKING, RobotExpression.NEUTRAL -> Triple(0f, 0f, 90f)
        }
        return Esp32ServoProtocol.clamp(
            HeadPoseCommand(
                yawDeg = baseYaw + exprYaw,
                pitchDeg = basePitch + exprPitch,
                speedDegPerSec = speed,
            )
        )
    }

    fun maybeSendPose(pose: AvatarPose, expression: RobotExpression, nowMs: Long = clockMs()): String? {
        if (!enabled || transport.state != ActuatorConnectionState.CONNECTED) return null
        if (nowMs - lastSentMs < minIntervalMs) return null
        val cmd = mapPoseToCommand(pose, expression)
        val movedEnough = lastYaw.isNaN() ||
            abs(cmd.yawDeg - lastYaw) >= minDeltaDeg ||
            abs(cmd.pitchDeg - lastPitch) >= minDeltaDeg
        if (!movedEnough) return null
        val frame = Esp32ServoProtocol.encode(cmd)
        if (!transport.sendFrame(frame)) return null
        lastYaw = cmd.yawDeg
        lastPitch = cmd.pitchDeg
        lastSentMs = nowMs
        return frame
    }
}
