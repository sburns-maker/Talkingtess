package com.talkingtess.avatar

import com.talkingtess.avatar.lipsync.AudioEnvelopeFrame
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.robot.ReflexCatalog
import com.talkingtess.avatar.robot.ReflexCategory
import com.talkingtess.avatar.robot.ReflexSelector
import com.talkingtess.avatar.speech.ReflexAudioCache
import com.talkingtess.avatar.speech.SynthesizedSpeech
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Locale
import kotlin.random.Random

class ReflexSystemAndCacheTest {

    @Test
    fun catalogHas100To200DistinctWakeWordFreeReactionsAcrossAllCategories() {
        val total = ReflexCatalog.ALL.size
        assertTrue("Expected 100..200 reflex entries, got $total", total in 100..200)
        assertEquals(total, ReflexCatalog.ALL.map { it.id }.distinct().size)
        assertEquals(total, ReflexCatalog.ALL.map { it.text }.distinct().size)

        for (cat in ReflexCategory.entries) {
            val count = ReflexCatalog.BY_CATEGORY[cat].orEmpty().size
            assertTrue("Category $cat has too few entries ($count)", count >= 12)
        }

        val allLines = (ReflexCatalog.ALL + ReflexCatalog.RIVAL_QUIPS).map { it.text.lowercase(Locale.ROOT) }
        for (line in allLines) {
            for (forbidden in ReflexCatalog.FORBIDDEN_WAKE_TOKENS) {
                assertFalse("Forbidden wake token '$forbidden' found in: $line", line.contains(forbidden))
            }
        }
    }

    @Test
    fun selectorRespectsFamilyFriendlySarcasmAndAntiRepetition() {
        val selector = ReflexSelector(historyCapacity = 16, random = Random(42))
        val family = CompanionSettings(familyFriendly = true, sarcasmLevel = 0.85f)
        val edgy = CompanionSettings(familyFriendly = false, sarcasmLevel = 0.85f)

        val pickedIds = mutableListOf<String>()
        repeat(14) {
            val entry = selector.select(ReflexCategory.SARCASM, family)
            assertTrue("Family-friendly mode must not pick PG roast ${entry.id}", entry.familyFriendlyOk)
            pickedIds += entry.id
        }
        assertEquals("Anti-repetition should avoid repeats within category pool", pickedIds.size, pickedIds.distinct().size)

        // With familyFriendly=false and high sarcasm, PG sarcasm entries become eligible
        var sawEdgy = false
        repeat(40) {
            if (!selector.select(ReflexCategory.PLAYFUL_INSULT, edgy).familyFriendlyOk) {
                sawEdgy = true
            }
        }
        assertTrue("Expected at least one edgy PG roast when familyFriendly=false", sawEdgy)
    }

    @Test
    fun selectorIgnoresSubstantiveAndMemoryRequests() {
        val selector = ReflexSelector()
        assertEquals(ReflexCategory.GREETING, selector.matchCategory("Hey Tess!"))
        assertEquals(ReflexCategory.LAUGHTER, selector.matchCategory("haha"))
        assertEquals(ReflexCategory.SURPRISE, selector.matchCategory("Whoa!"))
        assertEquals(ReflexCategory.ACKNOWLEDGMENT, selector.matchCategory("Thanks!"))
        assertNull(selector.matchCategory("Remember that my dog likes cheese"))
        assertNull(selector.matchCategory("What is the distance to Mars?"))
        assertNull(selector.matchCategory("Explain why the sky turns orange at sunset"))
    }

    @Test
    fun rfxBinaryCacheRoundTripsPcmAndEnvelopeExactly() {
        val dir = Files.createTempDirectory("tess_rfx_unit").toFile()
        try {
            val cache = ReflexAudioCache(dir)
            val entry = ReflexCatalog.ALL.first()
            val pcm = shortArrayOf(0, 1200, -1200, 18500, -24000, 32767, -32768)
            val env = listOf(
                AudioEnvelopeFrame(rms = 0.25f, lowEnergy = 0.6f, highZcr = 0.1f),
                AudioEnvelopeFrame(rms = 0.85f, lowEnergy = 0.2f, highZcr = 0.3f),
            )
            val speech = SynthesizedSpeech(entry.text, FloatArray(0), pcm, 24_000, env, 0.42f, 380L, 0.9f)

            assertTrue(cache.save("kokoro-int8-v1_0", "af_heart", 1.0f, entry, speech))
            assertEquals(1, cache.countCached("kokoro-int8-v1_0", "af_heart", 1.0f))

            val loaded = cache.load("kokoro-int8-v1_0", "af_heart", 1.0f, entry)
            assertNotNull(loaded)
            loaded!!
            assertEquals(24_000, loaded.sampleRate)
            assertEquals(0.42f, loaded.durationSec, 0.001f)
            assertEquals(0L, loaded.synthMs)
            assertTrue(pcm.contentEquals(loaded.pcm16))
            assertEquals(2, loaded.envelopeFrames.size)
            assertEquals(0.85f, loaded.envelopeFrames[1].rms, 0.001f)
        } finally {
            dir.deleteRecursively()
        }
    }
}
