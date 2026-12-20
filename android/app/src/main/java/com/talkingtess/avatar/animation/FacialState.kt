package com.talkingtess.avatar.animation

/**
 * Canonical 53 USC ICT-FaceKit ARKit-compatible blendshape channel definitions
 * matching the exact morph-target ordering exported in assets/models/tess_v2.glb.
 */
object BlendshapeIndex {
    val NAMES: List<String> = listOf(
        "browDown_L", "browDown_R", "browInnerUp_L", "browInnerUp_R",
        "browOuterUp_L", "browOuterUp_R", "cheekPuff_L", "cheekPuff_R",
        "cheekSquint_L", "cheekSquint_R", "eyeBlink_L", "eyeBlink_R",
        "eyeLookDown_L", "eyeLookDown_R", "eyeLookIn_L", "eyeLookIn_R",
        "eyeLookOut_L", "eyeLookOut_R", "eyeLookUp_L", "eyeLookUp_R",
        "eyeSquint_L", "eyeSquint_R", "eyeWide_L", "eyeWide_R",
        "jawForward", "jawLeft", "jawOpen", "jawRight",
        "mouthClose", "mouthDimple_L", "mouthDimple_R", "mouthFrown_L",
        "mouthFrown_R", "mouthFunnel", "mouthLeft", "mouthLowerDown_L",
        "mouthLowerDown_R", "mouthPress_L", "mouthPress_R", "mouthPucker",
        "mouthRight", "mouthRollLower", "mouthRollUpper", "mouthShrugLower",
        "mouthShrugUpper", "mouthSmile_L", "mouthSmile_R", "mouthStretch_L",
        "mouthStretch_R", "mouthUpperUp_L", "mouthUpperUp_R", "noseSneer_L",
        "noseSneer_R",
    )

    const val COUNT = 53

    const val BROW_DOWN_L = 0
    const val BROW_DOWN_R = 1
    const val BROW_INNER_UP_L = 2
    const val BROW_INNER_UP_R = 3
    const val BROW_OUTER_UP_L = 4
    const val BROW_OUTER_UP_R = 5
    const val CHEEK_PUFF_L = 6
    const val CHEEK_PUFF_R = 7
    const val CHEEK_SQUINT_L = 8
    const val CHEEK_SQUINT_R = 9
    const val EYE_BLINK_L = 10
    const val EYE_BLINK_R = 11
    const val EYE_LOOK_DOWN_L = 12
    const val EYE_LOOK_DOWN_R = 13
    const val EYE_LOOK_IN_L = 14
    const val EYE_LOOK_IN_R = 15
    const val EYE_LOOK_OUT_L = 16
    const val EYE_LOOK_OUT_R = 17
    const val EYE_LOOK_UP_L = 18
    const val EYE_LOOK_UP_R = 19
    const val EYE_SQUINT_L = 20
    const val EYE_SQUINT_R = 21
    const val EYE_WIDE_L = 22
    const val EYE_WIDE_R = 23
    const val JAW_FORWARD = 24
    const val JAW_LEFT = 25
    const val JAW_OPEN = 26
    const val JAW_RIGHT = 27
    const val MOUTH_CLOSE = 28
    const val MOUTH_DIMPLE_L = 29
    const val MOUTH_DIMPLE_R = 30
    const val MOUTH_FROWN_L = 31
    const val MOUTH_FROWN_R = 32
    const val MOUTH_FUNNEL = 33
    const val MOUTH_LEFT = 34
    const val MOUTH_LOWER_DOWN_L = 35
    const val MOUTH_LOWER_DOWN_R = 36
    const val MOUTH_PRESS_L = 37
    const val MOUTH_PRESS_R = 38
    const val MOUTH_PUCKER = 39
    const val MOUTH_RIGHT = 40
    const val MOUTH_ROLL_LOWER = 41
    const val MOUTH_ROLL_UPPER = 42
    const val MOUTH_SHRUG_LOWER = 43
    const val MOUTH_SHRUG_UPPER = 44
    const val MOUTH_SMILE_L = 45
    const val MOUTH_SMILE_R = 46
    const val MOUTH_STRETCH_L = 47
    const val MOUTH_STRETCH_R = 48
    const val MOUTH_UPPER_UP_L = 49
    const val MOUTH_UPPER_UP_R = 50
    const val NOSE_SNEER_L = 51
    const val NOSE_SNEER_R = 52

    val BY_NAME: Map<String, Int> = NAMES.withIndex().associate { (i, n) -> n to i }
}

enum class Emotion {
    NEUTRAL,
    WARM,
    HAPPY,
    LAUGHING,
    EMPATHETIC,
    CURIOUS,
    THOUGHTFUL,
    SURPRISED,
    PLAYFUL,
}

enum class ConversationPhase {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
}

/**
 * Snapshot of Tess's full 3D facial & upper-body rig pose for a single rendered frame.
 * All rotations are in radians in glTF Y-up (+Z front) space.
 */
data class AvatarPose(
    val morphWeights: FloatArray = FloatArray(BlendshapeIndex.COUNT),
    val headPitch: Float = 0f,
    val headYaw: Float = 0f,
    val headRoll: Float = 0f,
    val neckPitch: Float = 0f,
    val neckYaw: Float = 0f,
    val neckRoll: Float = 0f,
    val chestBreathY: Float = 0f,
    val chestBreathScale: Float = 1f,
    val chestSwayYaw: Float = 0f,
    val chestSwayRoll: Float = 0f,
    val leftEyePitch: Float = 0f,
    val leftEyeYaw: Float = 0f,
    val rightEyePitch: Float = 0f,
    val rightEyeYaw: Float = 0f,
)
