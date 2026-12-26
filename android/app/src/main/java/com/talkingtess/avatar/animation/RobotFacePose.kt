package com.talkingtess.avatar.animation

import com.talkingtess.avatar.robot.RobotExpression
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight display-only projection of the existing mouth and eye rig plus
 * Mini Tess v2.7.0 coordinated expression kinematics (skepticism, eye roll,
 * amusement, surprise, boredom, sleep).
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
            var eyeRoll = 0f
            var mouthSkew = 0f
            var sleeping = false

            when (resolvedExpr) {
                RobotExpression.LISTENING -> {
                    browTiltL = -0.15f
                    browTiltR = 0.15f
                }
                RobotExpression.THINKING -> {
                    gazeX = 0.55f + gazeX * 0.2f
                    gazeY = 0.42f
                    browTiltL = 0.20f
                    browTiltR = -0.28f
                }
                RobotExpression.SPEAKING -> {
                    browTiltL = 0f
                    browTiltR = 0f
                }
                RobotExpression.SKEPTICISM -> {
                    droopL = 0.36f
                    droopR = 0.04f
                    browTiltL = 0.30f
                    browTiltR = -0.35f
                    gazeX = 0.45f
                    mouthSkew = -0.55f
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
                    } else {
                        droopL = 0.34f
                        droopR = 0.14f
                        gazeX = 0.5f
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
                }
                RobotExpression.SURPRISE -> {
                    browTiltL = -0.25f
                    browTiltR = 0.25f
                    gazeY = 0.10f
                }
                RobotExpression.BOREDOM -> {
                    droopL = 0.48f
                    droopR = 0.48f
                    gazeX = -0.38f
                    gazeY = -0.18f
                    smile = 0.05f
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
            )
        }
    }
}
