package com.talkingtess.avatar

import com.talkingtess.avatar.speech.OfflineListeningModel
import org.junit.Assert.*
import org.junit.Test

class OfflineListeningModelTest {
    private fun validTable(): List<String> =
        listOf("<blk> 0", "<sos/eos> 1", "<unk> 2") + (3..501).map { "token$it $it" }

    @Test fun acceptsCompleteSequentialVocabulary() {
        assertTrue(OfflineListeningModel.validTokens(validTable()))
    }

    @Test fun rejectsTruncatedOrHtmlPayload() {
        assertFalse(OfflineListeningModel.validTokens(validTable().dropLast(1)))
        assertFalse(OfflineListeningModel.validTokens(listOf("<html>not a vocabulary</html>")))
    }

    @Test fun rejectsDuplicateSymbolAndWrongId() {
        val table = validTable().toMutableList()
        table[4] = "token3 4"
        assertFalse(OfflineListeningModel.validTokens(table))
        table[4] = "token4 99"
        assertFalse(OfflineListeningModel.validTokens(table))
    }
}
