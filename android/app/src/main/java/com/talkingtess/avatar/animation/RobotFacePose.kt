package com.talkingtess.avatar.animation

import com.talkingtess.avatar.robot.RobotExpression
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Display-only AMOLED burn-in and thermal pacing policy tuned for extended desk operation
 * on Samsung Galaxy S20 FE (SM-G781) and other OLED devices.
 */
object DeskDisplayPolicy {
    private const val DRIFT_PERIOD_X_SEC = 97f
    private const val DRIFT_PERIOD_Y_SEC = 131f

    /**
     * Slow Lissajous pixel orbit to avoid static AMOLED subpixel burn-in.
     * Returns (0, 0) when reducedMotion is enabled.
     */
    fun burnInOffsetPx(
        elapsedSec: Float,
        maxDriftX: Float = 14f,
        maxDriftY: Float = 10f,
        reducedMotion: Boolean = false,
    ): Pair<Float, Float> {
        if (reducedMotion || !elapsedSec.isFinite()) return 0f to 0f
        val x = sin((2.0 * PI * elapsedSec / DRIFT_PERIOD_X_SEC).toFloat()) * maxDriftX.coerceAtLeast(0f)
        val y = sin((2.0 * PI * elapsedSec / DRIFT_PERIOD_Y_SEC).toFloat() + 0.85f) * maxDriftY.coerceAtLeast(0f)
        return x to y
    }

    /**
     * Smooth dimming curve to preserve OLED longevity and reduce heat during long idle desk sessions.
     */
    fun displayBrightnessFactor(
        sleeping: Boolean,
        idleSec: Float,
        thermalLevel: Int,
    ): Float {
        val base = when {
            sleeping -> 0.45f
            idleSec >= 180f -> 0.72f
            idleSec >= 90f -> {
                val t = ((idleSec - 90f) / 90f).coerceIn(0f, 1f)
                1.0f - 0.28f * t
            }
            else -> 1.0f
        }
        return if (thermalLevel >= 3) minOf(base, 0.65f) else base
    }

    /**
     * Adaptive frame pacing for smooth expressions without cooking the SoC on desk stand.
     */
    fun targetFrameIntervalMs(
        phase: ConversationPhase,
        expression: RobotExpression,
        thermalLevel: Int,
        sleeping: Boolean,
    ): Long {
        if (sleeping || thermalLevel >= 3) return 66L // ~15 FPS
        if (thermalLevel == 2) return 50L // ~20 FPS
        val highMotion = phase == ConversationPhase.SPEAKING ||
            phase == ConversationPhase.LISTENING ||
            expression == RobotExpression.EYE_ROLL ||
            expression == RobotExpression.SURPRISE ||
            expression == RobotExpression.CONFUSION ||
            expression == RobotExpression.EXCITEMENT
        if (highMotion) return 16L // ~60 FPS active
        if (expression == RobotExpression.SLEEPINESS) return 50L // ~20 FPS drowsy
        return 33L // ~30 FPS idle
    }

    /**
     * Pauses non-urgent background tasks (reflex warmup, proactive chatter/polling) under heat or low RAM.
     */
    fun shouldDeferBackgroundWork(thermalLevel: Int, lowMemory: Boolean): Boolean =
        thermalLevel >= 3 || lowMemory
}

/**
 * Lightweight display-only projection of the mouth and eye rig plus Mini Tess v2.9.1
 * coordinated expression kinematics covering idle, listening, thinking, speaking,
 * happiness, excitement, confusion, concern, annoyance, amusement, sleepiness, sleep,
 * sarcasm, skepticism, eye roll, surprise, and boredom.
 */
data class RobotFacePose(
    val blinkLeft: Float = 0f,
    val blinkRight: Float = 0f,
    val gazeX: Float = 0f,
    val gazeY: Float = 0f,
    val mouthOpen: Float = 0f,
    val smile: Float = 0.25f,
    val roundMouth: Float = 0f,
    val expression: RobotExpression = RobotExpression.NEUTRAL,
    val upperLidDroopLeft: Float = 0f,
    val upperLidDroopRight: Float = 0f,
    val browTiltLeft: Float = 0f,
    val browTiltRight: Float = 0f,
    val eyeRollAngle: Float = 0f,
    val mouthSkew: Float = 0f,
    val sleeping: Boolean = false,
    val browRaiseLeft: Float = 0f,
    val browRaiseRight: Float = 0f,
) {
    companion object {
        fun from(pose: AvatarPose, phase: ConversationPhase): RobotFacePose =
            from(pose, phase, RobotExpression.NEUTRAL, 0f)

        fun from(
            pose: AvatarPose,
            phase: ConversationPhase,
            expression: RobotExpression,
            expressionAgeSec: Float,
        ): RobotFacePose {
            fun finite(value: Float) = if (value.isFinite()) value else 0f
            fun weight(index: Int) = finite(pose.morphWeights.getOrElse(index) { 0f }).coerceIn(0f, 1f)
            val speech = phase == ConversationPhase.SPEAKING
            val baseBlinkL = weight(BlendshapeIndex.EYE_BLINK_L)
            val baseBlinkR = weight(BlendshapeIndex.EYE_BLINK_R)
            var gazeX = (finite(pose.leftEyeYaw) * 4f + finite(pose.rightEyeYaw) * 4f).coerceIn(-1f, 1f)
            var gazeY = (finite(pose.leftEyePitch) * 4f + finite(pose.rightEyePitch) * 4f).coerceIn(-1f, 1f)
            var smile = ((weight(BlendshapeIndex.MOUTH_SMILE_L) + weight(BlendshapeIndex.MOUTH_SMILE_R)) * 0.5f).coerceIn(0f, 1f)

            val resolvedExpr = when {
                expression != RobotExpression.NEUTRAL -> expression
                phase == ConversationPhase.LISTENING -> RobotExpression.LISTENING
                phase == ConversationPhase.THINKING -> RobotExpression.THINKING
                phase == ConversationPhase.SPEAKING -> RobotExpression.SPEAKING
                else -> RobotExpression.NEUTRAL
            }

            var droopL = 0f
            var droopR = 0f
            var browTiltL = 0f
            var browTiltR = 0f
            var browRaiseL = 0f
            var browRaiseR = 0f
            var eyeRoll = 0f
            var mouthSkew = 0f
            var sleeping = false

            when (resolvedExpr) {
                RobotExpression.LISTENING -> {
                    browTiltL = -0.15f
                    browTiltR = 0.15f
                    browRaiseL = 0.25f
                    browRaiseR = 0.25f
                }
                RobotExpression.THINKING -> {
                    gazeX = 0.55f + gazeX * 0.2f
                    gazeY = 0.42f
                    browTiltL = 0.20f
                    browTiltR = -0.28f
                    browRaiseL = -0.10f
                    browRaiseR = 0.35f
                }
                RobotExpression.SPEAKING -> {
                    browTiltL = 0f
                    browTiltR = 0f
                    browRaiseL = 0.10f + weight(BlendshapeIndex.BROW_OUTER_UP_L) * 0.4f
                    browRaiseR = 0.10f + weight(BlendshapeIndex.BROW_OUTER_UP_R) * 0.4f
                }
                RobotExpression.HAPPINESS -> {
                    smile = maxOf(smile, 0.82f)
                    droopL = 0.05f
                    droopR = 0.05f
                    browTiltL = -0.14f
                    browTiltR = 0.14f
                    browRaiseL = 0.25f
                    browRaiseR = 0.25f
                }
                RobotExpression.EXCITEMENT -> {
                    smile = maxOf(smile, 0.90f)
                    browTiltL = -0.22f
                    browTiltR = 0.22f
                    browRaiseL = 0.75f
                    browRaiseR = 0.75f
                    gazeY = (gazeY + 0.16f + sin(expressionAgeSec.coerceAtLeast(0f) * 8f) * 0.08f).coerceIn(-1f, 1f)
                }
                RobotExpression.CONCERN -> {
                    droopL = 0.16f
                    droopR = 0.16f
                    browTiltL = -0.32f
                    browTiltR = 0.32f
                    browRaiseL = 0.12f
                    browRaiseR = 0.12f
                    gazeY = -0.08f
                    smile = 0.05f
                }
                RobotExpression.ANNOYANCE -> {
                    droopL = 0.42f
                    droopR = 0.42f
                    browTiltL = 0.42f
                    browTiltR = -0.42f
                    browRaiseL = -0.35f
                    browRaiseR = -0.35f
                    mouthSkew = -0.35f
                    smile = 0.02f
                }
                RobotExpression.SARCASM -> {
                    droopL = 0.38f
                    droopR = 0.10f
                    browTiltL = 0.28f
                    browTiltR = -0.32f
                    browRaiseL = -0.22f
                    browRaiseR = 0.70f
                    gazeX = 0.42f
                    mouthSkew = -0.60f
                    smile = 0.40f
                }
                RobotExpression.SKEPTICISM -> {
                    droopL = 0.36f
                    droopR = 0.04f
                    browTiltL = 0.30f
                    browTiltR = -0.35f
                    browRaiseL = -0.20f
                    browRaiseR = 0.65f
                    gazeX = 0.45f
                    mouthSkew = -0.55f
                }
                RobotExpression.CONFUSION -> {
                    droopL = 0.24f
                    droopR = 0.0f
                    browTiltL = 0.34f
                    browTiltR = -0.26f
                    browRaiseL = -0.15f
                    browRaiseR = 0.55f
                    gazeX = -0.34f
                    gazeY = 0.24f
                    mouthSkew = 0.42f
                    smile = 0.08f
                }
                RobotExpression.EYE_ROLL -> {
                    // Smooth 1.3s upward-and-across arc before settling into skepticism.
                    val dur = 1.3f
                    val t = (expressionAgeSec.coerceAtLeast(0f) / dur).coerceIn(0f, 1f)
                    if (t < 1f) {
                        val arc = t * PI.toFloat()
                        eyeRoll = sin(arc)
                        gazeX = -cos(arc) * 0.85f
                        gazeY = sin(arc) * 0.95f
                        droopL = 0.26f
                        droopR = 0.26f
                        browRaiseL = 0.30f
                        browRaiseR = 0.30f
                    } else {
                        droopL = 0.34f
                        droopR = 0.14f
                        gazeX = 0.5f
                        browRaiseL = -0.10f
                        browRaiseR = 0.40f
                    }
                    browTiltL = 0.15f
                    browTiltR = -0.18f
                    mouthSkew = -0.45f
                }
                RobotExpression.AMUSEMENT -> {
                    smile = maxOf(smile, 0.72f)
                    droopL = 0.16f
                    droopR = 0.16f
                    browTiltL = -0.18f
                    browTiltR = 0.18f
                    browRaiseL = 0.35f
                    browRaiseR = 0.35f
                }
                RobotExpression.SURPRISE -> {
                    browTiltL = -0.25f
                    browTiltR = 0.25f
                    browRaiseL = 0.85f
                    browRaiseR = 0.85f
                    gazeY = 0.10f
                }
                RobotExpression.BOREDOM -> {
                    droopL = 0.48f
                    droopR = 0.48f
                    browRaiseL = -0.35f
                    browRaiseR = -0.35f
                    gazeX = -0.38f
                    gazeY = -0.18f
                    smile = 0.05f
                }
                RobotExpression.SLEEPINESS -> {
                    sleeping = false
                    droopL = 0.68f
                    droopR = 0.68f
                    browRaiseL = -0.25f
                    browRaiseR = -0.25f
                    gazeY = -0.25f
                    smile = 0.14f
                }
                RobotExpression.SLEEP -> {
                    sleeping = true
                    droopL = 0.95f
                    droopR = 0.95f
                    smile = 0.18f
                }
                RobotExpression.NEUTRAL -> Unit
            }

            return RobotFacePose(
                blinkLeft = baseBlinkL,
                blinkRight = baseBlinkR,
                gazeX = gazeX.coerceIn(-1f, 1f),
                gazeY = gazeY.coerceIn(-1f, 1f),
                mouthOpen = if (speech) weight(BlendshapeIndex.JAW_OPEN) else 0f,
                smile = smile.coerceIn(0f, 1f),
                roundMouth = if (speech) maxOf(weight(BlendshapeIndex.MOUTH_PUCKER), weight(BlendshapeIndex.MOUTH_FUNNEL)) else 0f,
                expression = resolvedExpr,
                upperLidDroopLeft = droopL.coerceIn(0f, 1f),
                upperLidDroopRight = droopR.coerceIn(0f, 1f),
                browTiltLeft = browTiltL,
                browTiltRight = browTiltR,
                eyeRollAngle = eyeRoll,
                mouthSkew = mouthSkew,
                sleeping = sleeping,
                browRaiseLeft = browRaiseL.coerceIn(-1f, 1f),
                browRaiseRight = browRaiseR.coerceIn(-1f, 1f),
            )
        }
    }
}
