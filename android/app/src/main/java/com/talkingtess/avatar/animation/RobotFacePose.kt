package com.talkingtess.avatar.animation

import com.talkingtess.avatar.robot.RobotExpression
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight display-only projection of the mouth and eye rig plus
 * Mini Tess v2.8.0 expressive kinematics:
 *  - Lower eyelid Duchenne smile / skeptical squint lifts
 *  - Specular eye depth / pupil gaze offset
 *  - Natural idle micro-behaviors (micro-saccades, curious glances, double-blinks)
 *  - Smooth opt-in face-tracked eye contact blending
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
    val lowerLidLiftLeft: Float = 0f,
    val lowerLidLiftRight: Float = 0f,
    val pupilOffsetX: Float = 0f,
    val pupilOffsetY: Float = 0f,
    val browTiltLeft: Float = 0f,
    val browTiltRight: Float = 0f,
    val eyeRollAngle: Float = 0f,
    val mouthSkew: Float = 0f,
    val sleeping: Boolean = false,
    val idleMicroBehavior: String = "",
) {
    companion object {
        fun from(pose: AvatarPose, phase: ConversationPhase): RobotFacePose =
            from(pose, phase, RobotExpression.NEUTRAL, 0f)

        fun from(
            pose: AvatarPose,
            phase: ConversationPhase,
            expression: RobotExpression,
            expressionAgeSec: Float,
        ): RobotFacePose = from(
            pose = pose,
            phase = phase,
            expression = expression,
            expressionAgeSec = expressionAgeSec,
            elapsedSec = 0f,
            faceTrackX = 0f,
            faceTrackY = 0f,
            faceTrackDetected = false,
            sarcasmLevel = 0.5f,
        )

        fun from(
            pose: AvatarPose,
            phase: ConversationPhase,
            expression: RobotExpression,
            expressionAgeSec: Float,
            elapsedSec: Float,
            faceTrackX: Float = 0f,
            faceTrackY: Float = 0f,
            faceTrackDetected: Boolean = false,
            sarcasmLevel: Float = 0.5f,
        ): RobotFacePose {
            fun finite(value: Float) = if (value.isFinite()) value else 0f
            fun weight(index: Int) = finite(pose.morphWeights.getOrElse(index) { 0f }).coerceIn(0f, 1f)
            val speech = phase == ConversationPhase.SPEAKING
            var baseBlinkL = weight(BlendshapeIndex.EYE_BLINK_L)
            var baseBlinkR = weight(BlendshapeIndex.EYE_BLINK_R)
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
            var lowerL = 0f
            var lowerR = 0f
            var browTiltL = 0f
            var browTiltR = 0f
            var eyeRoll = 0f
            var mouthSkew = 0f
            var sleeping = false
            var microLabel = ""

            when (resolvedExpr) {
                RobotExpression.LISTENING -> {
                    browTiltL = -0.15f
                    browTiltR = 0.15f
                    lowerL = 0.06f
                    lowerR = 0.06f
                }
                RobotExpression.THINKING -> {
                    gazeX = 0.55f + gazeX * 0.2f
                    gazeY = 0.42f
                    browTiltL = 0.20f
                    browTiltR = -0.28f
                    lowerL = 0.14f
                    lowerR = 0.18f
                }
                RobotExpression.SPEAKING -> {
                    browTiltL = 0f
                    browTiltR = 0f
                    lowerL = (smile * 0.24f).coerceIn(0f, 0.25f)
                    lowerR = (smile * 0.24f).coerceIn(0f, 0.25f)
                }
                RobotExpression.SKEPTICISM -> {
                    droopL = 0.36f
                    droopR = 0.04f
                    lowerL = 0.28f
                    lowerR = 0.10f
                    browTiltL = 0.30f
                    browTiltR = -0.35f
                    gazeX = 0.45f
                    mouthSkew = -0.55f
                }
                RobotExpression.EYE_ROLL -> {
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
                        lowerL = 0.22f
                        lowerR = 0.12f
                        gazeX = 0.5f
                    }
                    browTiltL = 0.15f
                    browTiltR = -0.18f
                    mouthSkew = -0.45f
                }
                RobotExpression.AMUSEMENT -> {
                    smile = maxOf(smile, 0.72f)
                    droopL = 0.14f
                    droopR = 0.14f
                    // Warm Duchenne lower-lid smile lift
                    lowerL = 0.36f
                    lowerR = 0.36f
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
                    lowerL = 0.10f
                    lowerR = 0.10f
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

            // Independent organic idle micro-behaviors when calm & awake.
            if (resolvedExpr == RobotExpression.NEUTRAL && phase == ConversationPhase.IDLE && !sleeping && elapsedSec > 0f) {
                val saccadeX = sin(elapsedSec * 0.47f) * 0.07f + sin(elapsedSec * 1.13f) * 0.04f
                val saccadeY = sin(elapsedSec * 0.39f + 1.2f) * 0.05f
                gazeX += saccadeX
                gazeY += saccadeY

                val cycle = elapsedSec % 24f
                when {
                    // Curious room glance
                    cycle in 6.5f..9.2f -> {
                        val u = (cycle - 6.5f) / 2.7f
                        val w = sin(u * PI.toFloat())
                        gazeX += w * 0.42f
                        gazeY += w * 0.14f
                        browTiltR += w * -0.16f
                        microLabel = "curious-glance"
                    }
                    // Quick playful double-blink
                    cycle in 13.0f..13.18f || cycle in 13.34f..13.52f -> {
                        baseBlinkL = maxOf(baseBlinkL, 0.92f)
                        baseBlinkR = maxOf(baseBlinkR, 0.92f)
                        microLabel = "double-blink"
                    }
                    // Subtle sarcastic side-eye when high sarcasm is enabled
                    cycle in 18.0f..20.5f && sarcasmLevel >= 0.5f -> {
                        val u = (cycle - 18.0f) / 2.5f
                        val w = sin(u * PI.toFloat())
                        gazeX -= w * 0.48f
                        droopL = maxOf(droopL, w * 0.28f)
                        lowerL = maxOf(lowerL, w * 0.18f)
                        browTiltL += w * 0.20f
                        mouthSkew -= w * 0.32f
                        microLabel = "side-eye"
                    }
                }
            }

            // Smooth opt-in face-tracked eye contact blending (never overrides sleep or eye-roll arc).
            if (faceTrackDetected && !sleeping && resolvedExpr != RobotExpression.EYE_ROLL) {
                val fx = finite(faceTrackX).coerceIn(-1f, 1f)
                val fy = finite(faceTrackY).coerceIn(-1f, 1f)
                val blend = if (resolvedExpr == RobotExpression.THINKING) 0.25f else 0.72f
                gazeX = gazeX * (1f - blend) + fx * blend
                gazeY = gazeY * (1f - blend) + (-fy) * blend
            }

            val finalGazeX = gazeX.coerceIn(-1f, 1f)
            val finalGazeY = gazeY.coerceIn(-1f, 1f)

            return RobotFacePose(
                blinkLeft = baseBlinkL.coerceIn(0f, 1f),
                blinkRight = baseBlinkR.coerceIn(0f, 1f),
                gazeX = finalGazeX,
                gazeY = finalGazeY,
                mouthOpen = if (speech) weight(BlendshapeIndex.JAW_OPEN) else 0f,
                smile = smile.coerceIn(0f, 1f),
                roundMouth = if (speech) maxOf(weight(BlendshapeIndex.MOUTH_PUCKER), weight(BlendshapeIndex.MOUTH_FUNNEL)) else 0f,
                expression = resolvedExpr,
                upperLidDroopLeft = droopL.coerceIn(0f, 1f),
                upperLidDroopRight = droopR.coerceIn(0f, 1f),
                lowerLidLiftLeft = lowerL.coerceIn(0f, 1f),
                lowerLidLiftRight = lowerR.coerceIn(0f, 1f),
                pupilOffsetX = (finalGazeX * 0.55f).coerceIn(-0.6f, 0.6f),
                pupilOffsetY = (-finalGazeY * 0.45f).coerceIn(-0.5f, 0.5f),
                browTiltLeft = browTiltL,
                browTiltRight = browTiltR,
                eyeRollAngle = eyeRoll,
                mouthSkew = mouthSkew,
                sleeping = sleeping,
                idleMicroBehavior = microLabel,
            )
        }
    }
}
