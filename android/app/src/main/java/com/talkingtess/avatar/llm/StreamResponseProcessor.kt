package com.talkingtess.avatar.llm

/**
 * Streaming text filters for on-device Qwen3 output:
 *  - ThinkTagFilter: strips `<think>...</think>` blocks even when split across arbitrary token boundaries.
 *  - SentenceChunker: flushes complete spoken sentences immediately so TTS starts speaking while generation continues.
 */
class ThinkTagFilter {
    private val openTag = "<think>"
    private val closeTag = "</think>"
    private var inThink = false
    private var leadingWhitespacePending = true
    private val pending = StringBuilder()

    fun consume(chunk: String): String {
        if (chunk.isEmpty()) return ""
        pending.append(chunk)
        val out = StringBuilder()

        while (pending.isNotEmpty()) {
            if (inThink) {
                val closeIdx = pending.indexOf(closeTag)
                if (closeIdx >= 0) {
                    pending.delete(0, closeIdx + closeTag.length)
                    inThink = false
                } else {
                    val hold = longestSuffixPrefix(pending, closeTag)
                    if (pending.length > hold) {
                        pending.delete(0, pending.length - hold)
                    }
                    break
                }
            } else {
                val openIdx = pending.indexOf(openTag)
                if (openIdx >= 0) {
                    appendVisible(out, pending.substring(0, openIdx))
                    pending.delete(0, openIdx + openTag.length)
                    inThink = true
                } else {
                    val hold = longestSuffixPrefix(pending, openTag)
                    if (pending.length > hold) {
                        val emitEnd = pending.length - hold
                        appendVisible(out, pending.substring(0, emitEnd))
                        pending.delete(0, emitEnd)
                    }
                    break
                }
            }
        }
        return out.toString()
    }

    fun flush(): String {
        val out = StringBuilder()
        if (!inThink && pending.isNotEmpty()) {
            appendVisible(out, pending.toString())
        }
        pending.setLength(0)
        return out.toString()
    }

    private fun appendVisible(out: StringBuilder, text: String) {
        if (text.isEmpty()) return
        if (leadingWhitespacePending) {
            val trimmed = text.trimStart()
            if (trimmed.isEmpty()) return
            leadingWhitespacePending = false
            out.append(trimmed)
        } else {
            out.append(text)
        }
    }

    private fun longestSuffixPrefix(buf: StringBuilder, tag: String): Int {
        val maxLen = minOf(buf.length, tag.length - 1)
        for (len in maxLen downTo 1) {
            var matches = true
            for (i in 0 until len) {
                if (buf[buf.length - len + i] != tag[i]) {
                    matches = false
                    break
                }
            }
            if (matches) return len
        }
        return 0
    }
}

class SentenceChunker(
    private val maxClauseChars: Int = 160,
    private val minSentenceChars: Int = 8,
    private val eagerFirstClause: Boolean = false,
    private val firstClauseMinChars: Int = 24,
    private val firstClauseMaxChars: Int = 72,
) {
    private val buffer = StringBuilder()
    private var emittedFirstChunk = false

    fun consume(chunk: String): List<String> {
        if (chunk.isEmpty()) return emptyList()
        buffer.append(chunk)
        val emitted = mutableListOf<String>()

        while (true) {
            val splitAt = findSentenceBoundary(buffer)
            if (splitAt >= 0) {
                val raw = buffer.substring(0, splitAt).trim()
                buffer.delete(0, splitAt)
                while (buffer.isNotEmpty() && buffer[0].isWhitespace()) {
                    buffer.deleteCharAt(0)
                }
                val clean = cleanForSpeech(raw)
                if (clean.isNotEmpty()) {
                    emitted.add(clean)
                    emittedFirstChunk = true
                }
            } else if (eagerFirstClause && !emittedFirstChunk && buffer.length >= firstClauseMinChars) {
                val clauseBreak = findEagerFirstClauseBreak(buffer)
                if (clauseBreak <= 0) break
                val raw = buffer.substring(0, clauseBreak).trim()
                buffer.delete(0, clauseBreak)
                while (buffer.isNotEmpty() && buffer[0].isWhitespace()) {
                    buffer.deleteCharAt(0)
                }
                val clean = cleanForSpeech(raw)
                if (clean.isNotEmpty()) {
                    emitted.add(clean)
                    emittedFirstChunk = true
                }
            } else if (buffer.length > maxClauseChars) {
                val softSplit = findSoftClauseBreak(buffer, maxClauseChars)
                if (softSplit <= 0) break
                val raw = buffer.substring(0, softSplit).trim()
                buffer.delete(0, softSplit)
                while (buffer.isNotEmpty() && buffer[0].isWhitespace()) {
                    buffer.deleteCharAt(0)
                }
                val clean = cleanForSpeech(raw)
                if (clean.isNotEmpty()) {
                    emitted.add(clean)
                    emittedFirstChunk = true
                }
            } else {
                break
            }
        }
        return emitted
    }

    private fun findEagerFirstClauseBreak(text: CharSequence): Int {
        // Prefer natural prosodic pause punctuation once enough words are buffered.
        for (i in (firstClauseMinChars - 1) until text.length) {
            val c = text[i]
            if (c == ',' || c == ';' || c == ':' || c == '—' || c == '–') {
                if (i + 1 < text.length && text[i + 1].isWhitespace()) {
                    return i + 1
                }
            }
        }
        // Fallback: split on whitespace if first clause runs long without punctuation.
        if (text.length >= firstClauseMaxChars) {
            for (i in minOf(firstClauseMaxChars, text.length - 1) downTo firstClauseMinChars) {
                if (text[i].isWhitespace()) return i
            }
        }
        return -1
    }

    fun flushRemainder(): String? {
        val clean = cleanForSpeech(buffer.toString())
        buffer.setLength(0)
        return clean.takeIf { it.isNotEmpty() }
    }

    private fun findSentenceBoundary(text: CharSequence): Int {
        for (i in 0 until text.length) {
            val c = text[i]
            if (c == '\n') {
                if (i >= minSentenceChars || text.subSequence(0, i).any { it.isLetterOrDigit() }) {
                    return i + 1
                }
                continue
            }
            if (c == '.' || c == '!' || c == '?' || c == '…') {
                // Need at least one whitespace character after terminator to be sure decimals/ellipses ended.
                if (i + 1 >= text.length) continue
                val next = text[i + 1]
                // Consume closing quotes/parens if present right after punctuation
                var endIdx = i + 1
                var after = next
                if (after == '"' || after == '\'' || after == ')' || after == '”' || after == '’') {
                    if (endIdx + 1 >= text.length) continue
                    endIdx++
                    after = text[endIdx]
                }
                if (!after.isWhitespace()) continue
                if (c == '.') {
                    if (i > 0 && text[i - 1].isDigit()) continue
                    if (endsWithAbbreviation(text, i)) continue
                }
                if (endIdx >= minSentenceChars) {
                    return endIdx
                }
            }
        }
        return -1
    }

    private fun findSoftClauseBreak(text: CharSequence, limit: Int): Int {
        val searchEnd = minOf(limit, text.length - 1)
        for (i in searchEnd downTo maxOf(40, limit / 2)) {
            val c = text[i]
            if (c == ';' || c == ':' || c == ',' || c == '—' || c == '-') {
                if (i + 1 < text.length && text[i + 1].isWhitespace()) return i + 1
            }
        }
        for (i in searchEnd downTo maxOf(40, limit / 2)) {
            if (text[i].isWhitespace()) return i
        }
        return searchEnd
    }

    private fun endsWithAbbreviation(text: CharSequence, dotIndex: Int): Boolean {
        var start = dotIndex - 1
        while (start >= 0 && (text[start].isLetter() || text[start] == '.')) {
            start--
        }
        val token = text.subSequence(start + 1, dotIndex + 1).toString().lowercase()
        return token in ABBREVIATIONS
    }

    companion object {
        private val ABBREVIATIONS = setOf(
            "mr.", "mrs.", "ms.", "dr.", "prof.", "st.", "jr.", "sr.",
            "vs.", "etc.", "e.g.", "i.e.", "a.m.", "p.m.", "u.s.", "u.k.",
        )

        fun cleanForSpeech(raw: String): String {
            return raw
                .replace(Regex("```[\\s\\S]*?```"), " ")
                .replace(Regex("[*_`#~]+"), "")
                .replace(Regex("\\s+"), " ")
                .trim()
        }
    }
}
