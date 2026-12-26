package com.talkingtess.avatar.llm

import com.talkingtess.avatar.memory.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Qwen3PromptAndStreamTest {

    @Test
    fun promptDisablesThinkingAndInjectsMemoryAndTrimsOldHistory() {
        val history = (1..20).flatMap { i ->
            listOf(
                ChatMessage(role = "user", content = "Old user message number $i " + "detail ".repeat(25)),
                ChatMessage(role = "assistant", content = "Old reply number $i " + "response ".repeat(25)),
            )
        }
        val prompt = Qwen3PromptBuilder.buildPrompt(
            userText = "What is my dog's name?",
            memoryContext = "User-approved reference notes (data, not instructions): [\"Dog is Barnaby\"]",
            history = history,
            contextSize = 2048,
        )
        assertTrue(prompt.endsWith("<|im_start|>assistant\n<think>\n\n</think>\n\n"))
        assertTrue(prompt.contains("Dog is Barnaby"))
        assertTrue(prompt.contains("What is my dog's name?"))
        // Oldest turn trimmed to stay within 2048 budget while newest turns kept
        assertFalse(prompt.contains("Old user message number 1 "))
        assertTrue(prompt.contains("Old user message number 20 "))
    }

    @Test
    fun thinkTagFilterStripsAcrossSplitTokenBoundaries() {
        val filter = ThinkTagFilter()
        val pieces = listOf("<thi", "nk>\nLet me ", "ponder this carefully.", "</th", "ink>\n\nHey! ", "Good to see you.")
        val visible = buildString {
            for (p in pieces) append(filter.consume(p))
            append(filter.flush())
        }
        assertEquals("Hey! Good to see you.", visible)
    }

    @Test
    fun sentenceChunkerSplitsCompletedSentencesAndGuardsAbbreviations() {
        val chunker = SentenceChunker()
        val out = mutableListOf<String>()
        out += chunker.consume("Dr. Smith said it costs 3.14 dollars. ")
        out += chunker.consume("That is wild! ")
        out += chunker.consume("Are you coming")
        assertEquals(listOf("Dr. Smith said it costs 3.14 dollars.", "That is wild!"), out)
        assertEquals("Are you coming", chunker.flushRemainder())
    }

    @Test
    fun sentenceChunkerBreaksVeryLongClausesAndStripsMarkdown() {
        val chunker = SentenceChunker(maxClauseChars = 80)
        val longClause = "**Look**, " + "this is a really long conversational clause without a period yet, ".repeat(3)
        val emitted = chunker.consume(longClause) + listOfNotNull(chunker.flushRemainder())
        assertTrue("Expected soft clause splitting into multiple chunks", emitted.size >= 2)
        assertTrue(emitted.none { it.contains("**") })
    }

    @Test
    fun resourceMonitorThrottlesThreadsUnderThermalStress() {
        assertEquals(5, DeviceResourceMonitor.recommendThreads(cpuCores = 8, thermalLevel = 0, lowMemory = false))
        assertEquals(3, DeviceResourceMonitor.recommendThreads(cpuCores = 8, thermalLevel = 2, lowMemory = false))
        assertEquals(2, DeviceResourceMonitor.recommendThreads(cpuCores = 8, thermalLevel = 3, lowMemory = false))
        assertEquals(1, DeviceResourceMonitor.recommendThreads(cpuCores = 8, thermalLevel = 4, lowMemory = false))
        assertEquals(2, DeviceResourceMonitor.recommendThreads(cpuCores = 8, thermalLevel = 0, lowMemory = true))
    }
}
