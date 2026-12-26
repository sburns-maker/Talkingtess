package com.talkingtess.avatar

import com.talkingtess.avatar.speech.AssistantWakeWordSanitizer
import com.talkingtess.avatar.speech.EchoAndLoopGuard
import com.talkingtess.avatar.speech.VadEndpointTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VadEchoAndCooldownTest {

    @Test
    fun vadTriggersEarlyEndpointAfterSilenceAndStablePartial() {
        val vad = VadEndpointTracker(shortPhraseSilenceMs = 680L, longClauseSilenceMs = 850L)
        vad.onRms(0.05f, 0L)
        vad.onRms(0.65f, 100L)
        vad.onPartial("Hey Tess", 180L)
        vad.onRms(0.58f, 350L)
        vad.onRms(0.04f, 450L)

        // Too soon after voice stopped
        assertFalse(vad.shouldTriggerEarlyEndpoint(800L))
        // After >=680 ms quiet + stable partial
        assertTrue(vad.shouldTriggerEarlyEndpoint(1_060L))
        // Only fires once per utterance
        assertFalse(vad.shouldTriggerEarlyEndpoint(1_500L))
    }

    @Test
    fun echoGuardRejectsSelfVoiceAndRespectsPostSpeechTailDelay() {
        val guard = EchoAndLoopGuard()
        guard.recordTessSpeech("You have an actual robot right here and you are consulting the puck", endedAtMs = 5_000L)

        assertTrue(guard.isSelfEcho("actual robot right here consulting the puck", nowMs = 5_600L))
        assertFalse(guard.isSelfEcho("What is the weather tomorrow morning", nowMs = 5_600L))
        // Outside echo window, even similar words are allowed
        assertFalse(guard.isSelfEcho("actual robot right here", nowMs = 9_000L))

        assertEquals(320L, guard.recommendedMicReopenDelayMs(nowMs = 5_100L, baseDelayMs = 0L))
        assertEquals(0L, guard.recommendedMicReopenDelayMs(nowMs = 5_600L, baseDelayMs = 0L))
    }

    @Test
    fun rivalLoopBreakerEscalatesCooldownAfterRepeatedTriggers() {
        val guard = EchoAndLoopGuard(
            baseRivalCooldownMs = 120_000L,
            escalatedRivalCooldownMs = 300_000L,
            rivalBurstWindowMs = 200_000L,
        )
        assertTrue(guard.allowRivalReaction(1_000L))
        assertFalse(guard.allowRivalReaction(60_000L))
        assertTrue(guard.allowRivalReaction(125_000L))
        // Second trigger within burst window escalates cooldown to 300s
        assertTrue(guard.isRivalCooldownActive(400_000L))
        assertFalse(guard.isRivalCooldownActive(430_000L))
    }

    @Test
    fun sanitizerRemovesAssistantWakeCommandsFromSpokenOutput() {
        val s1 = AssistantWakeWordSanitizer.sanitize("Alexa, turn off the kitchen lights!")
        assertFalse(s1.lowercase().contains("alexa"))
        val s2 = AssistantWakeWordSanitizer.sanitize("Maybe ask Hey Google or Hey Siri about that.")
        assertFalse(s2.lowercase().contains("hey google"))
        assertFalse(s2.lowercase().contains("hey siri"))
    }
}
