package com.talkingtess.avatar.speech

import com.talkingtess.avatar.memory.CompanionSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceQueueAndFallbackTest {

    @Test
    fun voiceCatalogContainsUniqueVerifiedFemalePresetsAndDefaults() {
        val ids = KokoroVoiceCatalog.FEMALE_VOICES.map { it.id }
        val sids = KokoroVoiceCatalog.FEMALE_VOICES.map { it.sid }
        assertEquals(ids.size, ids.distinct().size)
        assertEquals(sids.size, sids.distinct().size)
        assertTrue(KokoroVoiceCatalog.FEMALE_VOICES.size >= 10)
        assertTrue(KokoroVoiceCatalog.FEMALE_VOICES.any { it.accent == VoiceAccent.US })
        assertTrue(KokoroVoiceCatalog.FEMALE_VOICES.any { it.accent == VoiceAccent.UK })
        assertEquals("af_heart", KokoroVoiceCatalog.DEFAULT_VOICE.id)
        assertEquals(3, KokoroVoiceCatalog.DEFAULT_VOICE.sid)
        assertEquals("kokoro-int8-v1_0", KokoroVoiceCatalog.COMPACT_INT8.id)
        assertTrue(KokoroVoiceCatalog.COMPACT_INT8.recommended)
    }

    @Test
    fun speedClampingAndDefaultCompanionSettingsAreValid() {
        assertEquals(KokoroVoiceCatalog.MIN_SPEED, KokoroVoiceCatalog.clampSpeed(0.2f), 0.001f)
        assertEquals(KokoroVoiceCatalog.MAX_SPEED, KokoroVoiceCatalog.clampSpeed(2.5f), 0.001f)
        assertEquals(1.1f, KokoroVoiceCatalog.clampSpeed(1.1f), 0.001f)

        val defaults = CompanionSettings()
        assertEquals(VoiceEngineMode.AUTO_NEURAL, defaults.voiceEngineMode)
        assertEquals("kokoro-int8-v1_0", defaults.selectedVoicePackId)
        assertEquals("af_heart", defaults.selectedVoiceId)
        assertEquals(1.0f, defaults.speechSpeed, 0.001f)
    }

    @Test
    fun unknownVoiceAndPackIdsFallbackSafelyToDefaults() {
        assertEquals(KokoroVoiceCatalog.COMPACT_INT8.id, KokoroVoiceCatalog.findPackById("nonexistent").id)
        assertEquals(KokoroVoiceCatalog.DEFAULT_VOICE.id, KokoroVoiceCatalog.findVoiceById("nonexistent").id)
    }
}
