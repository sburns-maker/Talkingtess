package com.talkingtess.avatar.animation

/** Lightweight display-only projection of the existing mouth and eye rig. */
data class RobotFacePose(
    val blinkLeft: Float = 0f,
    val blinkRight: Float = 0f,
    val gazeX: Float = 0f,
    val gazeY: Float = 0f,
    val mouthOpen: Float = 0f,
    val smile: Float = 0.25f,
    val roundMouth: Float = 0f,
) {
    companion object {
        fun from(pose: AvatarPose, phase: ConversationPhase): RobotFacePose {
            fun finite(value: Float) = if (value.isFinite()) value else 0f
            fun weight(index: Int) = finite(pose.morphWeights.getOrElse(index) { 0f }).coerceIn(0f, 1f)
            val speech = phase == ConversationPhase.SPEAKING
            return RobotFacePose(
                blinkLeft = weight(BlendshapeIndex.EYE_BLINK_L),
                blinkRight = weight(BlendshapeIndex.EYE_BLINK_R),
                gazeX = (finite(pose.leftEyeYaw) * 4f + finite(pose.rightEyeYaw) * 4f).coerceIn(-1f, 1f),
                gazeY = (finite(pose.leftEyePitch) * 4f + finite(pose.rightEyePitch) * 4f).coerceIn(-1f, 1f),
                mouthOpen = if (speech) weight(BlendshapeIndex.JAW_OPEN) else 0f,
                smile = ((weight(BlendshapeIndex.MOUTH_SMILE_L) + weight(BlendshapeIndex.MOUTH_SMILE_R)) * 0.5f).coerceIn(0f, 1f),
                roundMouth = if (speech) maxOf(weight(BlendshapeIndex.MOUTH_PUCKER), weight(BlendshapeIndex.MOUTH_FUNNEL)) else 0f,
            )
        }
    }
}
