package com.talkingtess.avatar.hardware

import android.os.Build
import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.robot.RobotExpression
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Hardware optimization profiles tuned for Samsung Galaxy Z Fold 6 (SM-F956*, Adreno 750)
 * and Samsung Galaxy S20 FE (SM-G781*, Adreno 650), with clean fallbacks for generic ARM64 devices.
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
        recommendedRobotConcurrentTtsThreads = 3,
        supportsAggressivePrewarm = true,
        recommendedContextSize = 2048,
        recommendedModelHint = "Qwen3 1.7B/4B (Vulkan GPU) + Kokoro Studio FP32",
    ),
    GALAXY_S20_FE(
        displayName = "Galaxy S20 FE (SM-G781)",
        recommendedRobotLlmThreads = 4,
        recommendedRobotConcurrentLlmThreads = 3,
        recommendedRobotConcurrentTtsThreads = 2,
        supportsAggressivePrewarm = true,
        recommendedContextSize = 1536,
        recommendedModelHint = "Qwen3 0.6B/1.7B (Vulkan partial/full) + Kokoro FP32/INT8",
    ),
    GENERIC_FLAGSHIP(
        displayName = "ARM64 High-Memory",
        recommendedRobotLlmThreads = 5,
        recommendedRobotConcurrentLlmThreads = 3,
        recommendedRobotConcurrentTtsThreads = 3,
        supportsAggressivePrewarm = true,
        recommendedContextSize = 2048,
        recommendedModelHint = "Qwen3 1.7B (Vulkan GPU) + Kokoro Studio FP32",
    ),
    GENERIC_COMPACT(
        displayName = "ARM64 Standard",
        recommendedRobotLlmThreads = 3,
        recommendedRobotConcurrentLlmThreads = 2,
        recommendedRobotConcurrentTtsThreads = 1,
        supportsAggressivePrewarm = false,
        recommendedContextSize = 1536,
        recommendedModelHint = "Qwen3 0.6B + Kokoro Compact INT8",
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
// ESP32 Bluetooth LE Pan/Tilt MG90S Servo Head Actuator + Safety Calibration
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
 * Calibration offsets, adjustable soft travel limits, axis polarity, and safety lock
 * for dual MG90S pan-and-tilt micro servos.
 */
data class ServoCalibrationConfig(
    val panCenterOffsetDeg: Float = 0f,
    val tiltCenterOffsetDeg: Float = 0f,
    val panMinDeg: Float = -45f,
    val panMaxDeg: Float = 45f,
    val tiltMinDeg: Float = -15f,
    val tiltMaxDeg: Float = 20f,
    val invertPan: Boolean = false,
    val invertTilt: Boolean = false,
    val maxSpeedDegPerSec: Float = 90f,
    val isCalibrated: Boolean = false,
    val liveMovementArmed: Boolean = false,
) {
    /** Applies axis inversion, soft user limits, center trim offset, and hard MG90S stops. */
    fun apply(raw: HeadPoseCommand): HeadPoseCommand {
        val safePanMin = panMinDeg.coerceIn(HARD_MIN_PAN_DEG, 0f)
        val safePanMax = panMaxDeg.coerceIn(0f, HARD_MAX_PAN_DEG)
        val safeTiltMin = tiltMinDeg.coerceIn(HARD_MIN_TILT_DEG, 0f)
        val safeTiltMax = tiltMaxDeg.coerceIn(0f, HARD_MAX_TILT_DEG)
        val safeSpeedCap = maxSpeedDegPerSec.coerceIn(Esp32ServoProtocol.MIN_SPEED_DEG_PER_SEC, Esp32ServoProtocol.MAX_SPEED_DEG_PER_SEC)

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
            )
        )
    }

    companion object {
        const val HARD_MIN_PAN_DEG = -75f
        const val HARD_MAX_PAN_DEG = 75f
        const val HARD_MIN_TILT_DEG = -30f
        const val HARD_MAX_TILT_DEG = 35f
    }
}

/**
 * Deterministic ASCII-framed BLE protocol for ESP32 dual-MG90S pan-tilt servo firmware.
 * Target transport: BLE Nordic UART Service (NUS).
 * Frame format: `TESS1 Y:+12.5 P:-04.0 V:090 C:<XX>\n` where XX is XOR CRC-8 over payload before ` C:`.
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
 * Translates AvatarPose + RobotExpression + optional face-tracking offsets into deadband-filtered,
 * rate-limited MG90S servo packets.
 *
 * Hard safety invariant:
 * Automatic movement (`maybeSendPose`) is strictly blocked unless
 * `enabled && transport.state == CONNECTED && calibration.isCalibrated && calibration.liveMovementArmed`.
 * Manual calibration commands (`sendCalibrationCenter`, `sendCalibrationJog`, `sendCalibrationTestPose`)
 * work whenever `enabled && transport.state == CONNECTED` so horns can be aligned safely before arming.
 */
class HeadActuatorBridge(
    private val transport: HeadActuatorTransport = DisconnectedBleHeadActuatorTransport(),
    private val minDeltaDeg: Float = 1.2f,
    private val minIntervalMs: Long = 50L,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    var calibration: ServoCalibrationConfig = ServoCalibrationConfig(),
) {
    private var lastSentMs = 0L
    private var lastYaw = Float.NaN
    private var lastPitch = Float.NaN
    var enabled: Boolean = false

    val connectionState: ActuatorConnectionState get() = transport.state
    val statusText: String get() = transport.statusText
    val isLiveMovementPermitted: Boolean
        get() = enabled &&
            transport.state == ActuatorConnectionState.CONNECTED &&
            calibration.isCalibrated &&
            calibration.liveMovementArmed

    fun connect(address: String): Boolean {
        if (!enabled || address.isBlank()) return false
        return transport.connect(address.trim())
    }

    fun disconnect() {
        lastYaw = Float.NaN
        lastPitch = Float.NaN
        transport.disconnect()
    }

    fun center(): Boolean = sendCalibrationCenter()

    fun sendCalibrationCenter(): Boolean = sendCalibrationTestPose(0f, 0f, 70f)

    fun sendCalibrationJog(deltaYawDeg: Float, deltaPitchDeg: Float): Boolean {
        val baseYaw = if (lastYaw.isFinite()) lastYaw else 0f
        val basePitch = if (lastPitch.isFinite()) lastPitch else 0f
        return sendCalibrationTestPose(baseYaw + deltaYawDeg, basePitch + deltaPitchDeg, 65f)
    }

    fun sendCalibrationTestPose(yawDeg: Float, pitchDeg: Float, speedDegPerSec: Float = 75f): Boolean {
        if (!enabled || transport.state != ActuatorConnectionState.CONNECTED) return false
        val logical = HeadPoseCommand(yawDeg = yawDeg, pitchDeg = pitchDeg, speedDegPerSec = speedDegPerSec)
        val calibrated = calibration.apply(logical)
        val frame = Esp32ServoProtocol.encode(calibrated)
        val ok = transport.sendFrame(frame)
        if (ok) {
            lastYaw = yawDeg.coerceIn(calibration.panMinDeg, calibration.panMaxDeg)
            lastPitch = pitchDeg.coerceIn(calibration.tiltMinDeg, calibration.tiltMaxDeg)
            lastSentMs = clockMs()
        }
        return ok
    }

    fun mapPoseToCommand(
        pose: AvatarPose,
        expression: RobotExpression,
        faceTrackX: Float = 0f,
        faceTrackY: Float = 0f,
        faceTrackDetected: Boolean = false,
    ): HeadPoseCommand {
        val radToDeg = 57.29578f
        val baseYaw = (pose.headYaw + pose.neckYaw) * radToDeg * 1.4f
        val basePitch = (pose.headPitch + pose.neckPitch) * radToDeg * 1.2f
        val (exprYaw, exprPitch, speed) = when (expression) {
            RobotExpression.SLEEP -> Triple(0f, -18f, 35f)
            RobotExpression.BOREDOM -> Triple(-12f, -10f, 45f)
            RobotExpression.LISTENING -> Triple(0f, 6f, 95f)
            RobotExpression.THINKING -> Triple(14f, 8f, 65f)
            RobotExpression.SURPRISE -> Triple(0f, 10f, 150f)
            RobotExpression.SKEPTICISM -> Triple(-8f, 4f, 85f)
            RobotExpression.EYE_ROLL -> Triple(10f, 9f, 110f)
            RobotExpression.AMUSEMENT -> Triple(0f, 5f, 120f)
            RobotExpression.SPEAKING, RobotExpression.NEUTRAL -> Triple(0f, 0f, 90f)
        }
        val trackYaw = if (faceTrackDetected && expression != RobotExpression.SLEEP) {
            (-faceTrackX.coerceIn(-1f, 1f)) * 22f
        } else 0f
        val trackPitch = if (faceTrackDetected && expression != RobotExpression.SLEEP) {
            (-faceTrackY.coerceIn(-1f, 1f)) * 14f
        } else 0f

        return calibration.apply(
            HeadPoseCommand(
                yawDeg = baseYaw + exprYaw + trackYaw,
                pitchDeg = basePitch + exprPitch + trackPitch,
                speedDegPerSec = speed,
            )
        )
    }

    fun maybeSendPose(
        pose: AvatarPose,
        expression: RobotExpression,
        nowMs: Long = clockMs(),
        faceTrackX: Float = 0f,
        faceTrackY: Float = 0f,
        faceTrackDetected: Boolean = false,
    ): String? {
        if (!isLiveMovementPermitted) return null
        if (nowMs - lastSentMs < minIntervalMs) return null
        val cmd = mapPoseToCommand(pose, expression, faceTrackX, faceTrackY, faceTrackDetected)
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
