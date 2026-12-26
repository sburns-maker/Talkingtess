package com.talkingtess.avatar

import com.talkingtess.avatar.animation.*
import org.junit.Assert.*
import org.junit.Test

class RobotFacePoseTest {
    @Test fun audioJawDrivesMouthOnlyDuringSpeech() {
        val weights = FloatArray(BlendshapeIndex.COUNT)
        weights[BlendshapeIndex.JAW_OPEN] = 0.75f
        weights[BlendshapeIndex.MOUTH_PUCKER] = 0.25f
        val pose = AvatarPose(morphWeights = weights)
        assertEquals(0.75f, RobotFacePose.from(pose, ConversationPhase.SPEAKING).mouthOpen, 0f)
        assertEquals(0.25f, RobotFacePose.from(pose, ConversationPhase.SPEAKING).roundMouth, 0f)
        for (phase in listOf(ConversationPhase.IDLE, ConversationPhase.LISTENING, ConversationPhase.THINKING)) {
            val display = RobotFacePose.from(pose, phase)
            assertEquals(0f, display.mouthOpen, 0f)
            assertEquals(0f, display.roundMouth, 0f)
        }
    }

    @Test fun malformedRigValuesAreSafeAndBlinksAreIndependent() {
        val weights = FloatArray(BlendshapeIndex.COUNT)
        weights[BlendshapeIndex.EYE_BLINK_L] = 2f
        weights[BlendshapeIndex.EYE_BLINK_R] = 0.3f
        weights[BlendshapeIndex.JAW_OPEN] = Float.NaN
        val face = RobotFacePose.from(AvatarPose(morphWeights = weights, leftEyeYaw = Float.POSITIVE_INFINITY), ConversationPhase.SPEAKING)
        assertEquals(1f, face.blinkLeft, 0f)
        assertEquals(0.3f, face.blinkRight, 0f)
        assertEquals(0f, face.mouthOpen, 0f)
        assertEquals(0f, face.gazeX, 0f)
        assertEquals(0f, RobotFacePose.from(AvatarPose(morphWeights = floatArrayOf()), ConversationPhase.IDLE).smile, 0f)
    }
}
