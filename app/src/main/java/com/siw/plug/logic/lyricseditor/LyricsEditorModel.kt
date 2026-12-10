/*
 *     Copyright (C) 2026 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 */

package com.siw.plug.logic.lyricseditor

import com.siw.plug.logic.utils.SemanticLyrics
import java.text.BreakIterator
import java.util.Locale

enum class SyncMode { WORD, LINE }

data class EditorWord(
    val text: String,
    val begin: Long? = null,
    val end: Long? = null,
    val spaceAfter: Boolean = true
)

data class EditorLine(
    val words: List<EditorWord>,
    val background: Boolean = false,
    val begin: Long? = null,
    val end: Long? = null,
    /** Section header (e.g. "Verse") that starts at this line. */
    val section: String? = null,
    /** Vocal agent: 1 = `v1`, 2 = `v2` (duets). */
    val agent: Int = 1
) {
    /** An instrumental break row: only `...`, `…` or `•••`. These are skipped by sync and validation. */
    val instrumental: Boolean
        get() = text.filterNot { it.isWhitespace() }.let { it == "..." || it == "…" || it == "•••" }

    val text: String
        get() = buildString {
            words.forEachIndexed { i, w ->
                append(w.text)
                if (w.spaceAfter && i != words.lastIndex) append(' ')
            }
        }
}

object WordSplitter {
    private enum class Script { THAI, CJK, OTHER }

    private fun scriptOf(cp: Int): Script {
        return when (Character.UnicodeScript.of(cp)) {
            Character.UnicodeScript.THAI -> Script.THAI
            Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA -> Script.CJK
            else -> Script.OTHER
        }
    }

    private fun isPunctuation(cp: Int) = when (Character.getType(cp).toByte()) {
        Character.CONNECTOR_PUNCTUATION, Character.DASH_PUNCTUATION, Character.START_PUNCTUATION,
        Character.END_PUNCTUATION, Character.INITIAL_QUOTE_PUNCTUATION,
        Character.FINAL_QUOTE_PUNCTUATION, Character.OTHER_PUNCTUATION -> true
        else -> false
    }

    /**
     * Splits plain lines into words. Each `(text)` group is moved onto its own BG line directly below the
     * main line (outer parentheses stripped); the remaining main text keeps its order.
     */
    fun splitLines(text: String): List<EditorLine> {
        val out = mutableListOf<EditorLine>()
        var pendingSection: String? = null
        for (raw in text.lines()) {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) continue
            if (trimmed.length > 2 && trimmed.startsWith('[') && trimmed.endsWith(']')) {
                pendingSection = trimmed.substring(1, trimmed.length - 1).trim().takeIf { it.isNotEmpty() }
                continue
            }
            val (main, backgrounds) = extractParentheses(trimmed)
            val rows = buildList {
                if (main.isNotEmpty()) add(main to false)
                backgrounds.forEach { add(it to true) }
            }
            for ((rowText, bg) in rows) {
                val words = splitWords(rowText)
                if (words.isEmpty()) continue
                out += EditorLine(words, background = bg, section = pendingSection)
                pendingSection = null
            }
        }
        return out
    }

    /** Returns the line without its top-level `(...)` groups, and the trimmed contents of those groups. */
    fun extractParentheses(line: String): Pair<String, List<String>> {
        val main = StringBuilder()
        val groups = mutableListOf<String>()
        var i = 0
        while (i < line.length) {
            if (line[i] == '(') {
                var depth = 0
                var j = i
                while (j < line.length) {
                    if (line[j] == '(') depth++ else if (line[j] == ')' && --depth == 0) break
                    j++
                }
                if (j < line.length) {
                    line.substring(i + 1, j).trim().takeIf { it.isNotEmpty() }?.let(groups::add)
                    main.append(' ')
                    i = j + 1
                    continue
                }
            }
            main.append(line[i])
            i++
        }
        return main.toString().trim().replace(Regex("\\s+"), " ") to groups
    }

    /** Splits the word at [index] after [charPos] characters; an existing timing is divided proportionally. */
    fun splitAt(words: List<EditorWord>, index: Int, charPos: Int): List<EditorWord> {
        val w = words.getOrNull(index) ?: return words
        if (charPos <= 0 || charPos >= w.text.length) return words
        val mid = if (w.begin != null && w.end != null)
            w.begin + (w.end - w.begin) * charPos / w.text.length else null
        val first = EditorWord(w.text.substring(0, charPos), w.begin, mid, spaceAfter = false)
        val second = EditorWord(w.text.substring(charPos), mid, w.end, w.spaceAfter)
        return words.toMutableList().apply { set(index, first); add(index + 1, second) }
    }

    /** Whitespace-separated tokens stay whole; CJK is split per character and Thai by dictionary. */
    fun splitWords(line: String): List<EditorWord> {
        val out = mutableListOf<EditorWord>()
        for (token in line.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            if (out.isNotEmpty() && token.all { it == '-' }) {
                val prev = out.removeAt(out.lastIndex)
                out += prev.copy(text = prev.text + token, spaceAfter = true)
                continue
            }
            val tokenWords = mutableListOf<String>()
            var i = 0
            while (i < token.length) {
                val cp = token.codePointAt(i)
                val script = scriptOf(cp)
                var j = i
                while (j < token.length) {
                    val c = token.codePointAt(j)
                    val s = scriptOf(c)
                    if (s != script && !(isPunctuation(c) && j > i)) break
                    j += Character.charCount(c)
                }
                val run = token.substring(i, j)
                when (script) {
                    Script.THAI -> tokenWords += thaiSegments(run)
                    Script.CJK -> {
                        var k = 0
                        while (k < run.length) {
                            val c = run.codePointAt(k)
                            val len = Character.charCount(c)
                            if (isPunctuation(c) && tokenWords.isNotEmpty()) {
                                tokenWords[tokenWords.lastIndex] += run.substring(k, k + len)
                            } else tokenWords += run.substring(k, k + len)
                            k += len
                        }
                    }
                    Script.OTHER -> tokenWords += run
                }
                i = j
            }
            tokenWords.forEachIndexed { idx, w ->
                out += EditorWord(w, spaceAfter = idx == tokenWords.lastIndex)
            }
        }
        return out
    }

    private fun thaiSegments(text: String) = breakSegments(text, Locale.forLanguageTag("th"))

    private fun cjkSegments(text: String): List<String> {
        val kana = text.codePoints().anyMatch {
            val s = Character.UnicodeScript.of(it)
            s == Character.UnicodeScript.HIRAGANA || s == Character.UnicodeScript.KATAKANA
        }
        val pieces = breakSegments(text, if (kana) Locale.JAPANESE else Locale.CHINESE)
        return if (pieces.isEmpty()) listOf(text) else pieces
    }

    /** Dictionary word boundaries from the (ICU-backed) [BreakIterator]; punctuation sticks to the previous piece. */
    private fun breakSegments(text: String, locale: Locale): List<String> {
        val iterator = BreakIterator.getWordInstance(locale)
        iterator.setText(text)
        val result = mutableListOf<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            val piece = text.substring(start, end)
            if (piece.isNotBlank()) {
                if (piece.all { isPunctuation(it.code) } && result.isNotEmpty())
                    result[result.lastIndex] += piece
                else result += piece
            }
            start = end
            end = iterator.next()
        }
        return result
    }

    private const val LATIN_VOWELS = "aeiouyàáâãäåèéêëìíîïòóôõöùúûüýÿ"
    private val ONSETS = setOf(
        "bl", "br", "ch", "cl", "cr", "dr", "fl", "fr", "gl", "gr", "ph", "pl", "pr", "sc", "sh",
        "sk", "sl", "sm", "sn", "sp", "st", "sw", "th", "tr", "tw", "wh", "wr"
    )
    private val CODA_DIGRAPHS = setOf("ck", "ng", "nk")

    /** Splits a Latin word into syllables (heuristic); punctuation stays on the outer pieces. */
    fun syllables(word: String): List<String> {
        if (!word.trim('-').contains('-')) return syllablesOfToken(word)
        val out = mutableListOf<String>()
        var prefix = ""
        for (token in word.split(Regex("(?<=-)")).filter { it.isNotEmpty() }) {
            val core = token.trimEnd('-')
            val tail = token.substring(core.length)
            if (core.isEmpty()) {
                if (out.isEmpty()) prefix += tail else out[out.lastIndex] += tail
                continue
            }
            val syl = syllablesOfToken(core).toMutableList()
            syl[syl.lastIndex] += tail
            if (prefix.isNotEmpty()) { syl[0] = prefix + syl[0]; prefix = "" }
            out += syl
        }
        return if (out.isEmpty()) listOf(word) else out
    }

    private fun syllablesOfToken(token: String): List<String> {
        val start = token.indexOfFirst { it.isLetter() }
        if (start < 0) return listOf(token)
        val end = token.indexOfLast { it.isLetter() } + 1
        val core = token.substring(start, end)
        if (core.length < 4 || !core.all { it.isLetter() && it.code < 0x250 }) return listOf(token)
        val pieces = latinPieces(core).toMutableList()
        if (pieces.size == 1) return listOf(token)
        pieces[0] = token.substring(0, start) + pieces[0]
        pieces[pieces.lastIndex] += token.substring(end)
        return pieces
    }

    private fun latinPieces(core: String): List<String> {
        val lower = core.lowercase()
        val n = lower.length
        fun isV(i: Int) = lower[i] in LATIN_VOWELS && !(lower[i] == 'y' && i == 0)
        val groups = mutableListOf<IntRange>()
        var i = 0
        while (i < n) {
            if (isV(i)) {
                var j = i
                while (j + 1 < n && isV(j + 1)) j++
                groups += i..j
                i = j + 1
            } else i++
        }
        if (groups.size > 1) {
            val last = groups.last()
            val loneE = last.first == last.last && lower[last.first] == 'e'
            val silent = loneE && when {
                last.first == n - 1 -> !(n >= 3 && lower[n - 2] == 'l' && !isV(n - 3))
                last.first == n - 2 && n >= 3 && !isV(n - 3) -> when (lower[n - 1]) {
                    'd' -> lower[n - 3] !in "td"
                    's' -> lower[n - 3] !in "sxzcgh"
                    else -> false
                }
                else -> false
            }
            if (silent) groups.removeAt(groups.lastIndex)
        }
        if (groups.size < 2) return listOf(core)
        val cuts = mutableListOf(0)
        for (k in 0 until groups.lastIndex) {
            val a = groups[k].last
            val b = groups[k + 1].first
            val cluster = lower.substring(a + 1, b)
            cuts += when {
                cluster.isEmpty() -> b
                cluster.length == 1 -> a + 1
                cluster in CODA_DIGRAPHS -> b
                cluster.takeLast(2) in ONSETS -> b - 2
                else -> a + 2
            }
        }
        cuts += n
        return (0 until cuts.lastIndex).map { core.substring(cuts[it], cuts[it + 1]) }
    }

    /** Segments one word: Thai/CJK by dictionary boundaries, Latin by syllables. Never loses characters. */
    fun segmentText(text: String): List<String> {
        val out = mutableListOf<String>()
        var i = 0
        while (i < text.length) {
            val script = scriptOf(text.codePointAt(i))
            var j = i
            while (j < text.length) {
                val c = text.codePointAt(j)
                if (scriptOf(c) != script && !(isPunctuation(c) && j > i)) break
                j += Character.charCount(c)
            }
            val run = text.substring(i, j)
            out += when (script) {
                Script.THAI -> thaiSegments(run)
                Script.CJK -> cjkSegments(run)
                Script.OTHER -> syllables(run)
            }
            i = j
        }
        return if (out.joinToString("") == text) out else listOf(text)
    }

    /**
     * Auto-segments [words] while keeping every explicit space flag: only the last piece of a segmented word
     * inherits the original `spaceAfter`, so words never run together. Untimed pieces glued together
     * (no space) are re-segmented as one unit; timed words keep their timing, split proportionally.
     */
    fun segmentWords(words: List<EditorWord>): List<EditorWord> {
        fun untimed(w: EditorWord) = w.begin == null && w.end == null
        val out = mutableListOf<EditorWord>()
        var i = 0
        while (i < words.size) {
            var j = i
            while (untimed(words[i]) && j < words.lastIndex && !words[j].spaceAfter &&
                untimed(words[j + 1])) j++
            val group = words.subList(i, j + 1)
            val text = group.joinToString("") { it.text }
            val last = group.last()
            val pieces = segmentText(text)
            if (pieces.size <= 1) {
                out += group
            } else {
                val w = group.first()
                var done = 0
                pieces.forEachIndexed { k, piece ->
                    val from = done
                    done += piece.length
                    val proportional = w.begin != null && w.end != null
                    out += EditorWord(
                        piece,
                        begin = when {
                            proportional -> w.begin!! + (w.end!! - w.begin!!) * from / text.length
                            k == 0 -> w.begin
                            else -> null
                        },
                        end = when {
                            proportional -> w.begin!! + (w.end!! - w.begin!!) * done / text.length
                            k == pieces.lastIndex -> w.end
                            else -> null
                        },
                        spaceAfter = if (k == pieces.lastIndex) last.spaceAfter else false
                    )
                }
            }
            i = j + 1
        }
        return out
    }

    /**
     * Auto-segments every line, or only [lineIndex]; sections, agents and background flags are kept.
     * Timed words are split proportionally; a line with only line-level timing is spread over its new words.
     */
    fun autoSegment(lines: List<EditorLine>, lineIndex: Int? = null): List<EditorLine> =
        lines.mapIndexed { i, l ->
            if (l.instrumental || (lineIndex != null && i != lineIndex)) l
            else withLineTimingSpread(withImpliedEnd(lines, i), segmentWords(l.words)).copy(end = l.end)
        }

    /** A line with a start but no end (e.g. imported LRC) ends where the next line starts, as the writer does. */
    private fun withImpliedEnd(lines: List<EditorLine>, i: Int): EditorLine {
        val l = lines[i]
        val begin = l.begin ?: return l
        if (l.end != null) return l
        val next = lines.drop(i + 1).firstOrNull { !it.instrumental && it.begin != null }?.begin
        return l.copy(end = if (next != null && next > begin) minOf(next, begin + 6_000L) else begin + 3_000L)
    }

    private fun untimedWord(w: EditorWord) = w.begin == null && w.end == null

    /** If no word of [source] is timed but the line is, spreads the line span over [words] by character length. */
    private fun withLineTimingSpread(source: EditorLine, words: List<EditorWord>): EditorLine {
        val begin = source.begin
        val end = source.end
        if (begin == null || end == null || !words.all(::untimedWord)) return source.copy(words = words)
        return source.copy(words = distribute(words, begin, end))
    }

    /** Spreads [begin, end] over [words] proportionally to text length; exact start and end are preserved. */
    fun distribute(words: List<EditorWord>, begin: Long, end: Long): List<EditorWord> {
        val total = words.sumOf { it.text.length }.coerceAtLeast(1)
        var done = 0
        return words.mapIndexed { k, w ->
            val from = done
            done += w.text.length
            w.copy(
                begin = if (k == 0) begin else begin + (end - begin) * from / total,
                end = if (k == words.lastIndex) end else begin + (end - begin) * done / total
            )
        }
    }

    private fun normalized(text: String) = text.filterNot { it.isWhitespace() }.lowercase()

    /**
     * Like [splitLines], but timing from [existing] lines is carried over. Each new line is matched to an
     * old line with the same text, or else to the old line at the same position.
     */
    fun splitLinesKeepingTiming(text: String, existing: List<EditorLine>): List<EditorLine> {
        val fresh = splitLines(text)
        val used = BooleanArray(existing.size)
        val source = arrayOfNulls<Int>(fresh.size)
        fresh.forEachIndexed { i, l ->
            val key = normalized(l.text)
            val match = existing.indices.firstOrNull {
                !used[it] && existing[it].background == l.background && normalized(existing[it].text) == key
            }
            if (match != null) { used[match] = true; source[i] = match }
        }
        fresh.indices.forEach { i ->
            if (source[i] == null && i in existing.indices && !used[i] &&
                existing[i].background == fresh[i].background
            ) { used[i] = true; source[i] = i }
        }
        return fresh.mapIndexed { i, l ->
            val srcIndex = source[i] ?: return@mapIndexed l
            val old = existing[srcIndex]
            val implied = withImpliedEnd(existing, srcIndex)
            val timedWords = old.words.filterNot(::untimedWord)
            val begin = implied.begin ?: timedWords.mapNotNull { it.begin }.minOrNull()
            val end = implied.end ?: timedWords.mapNotNull { it.end }.maxOrNull()
            val samePieces = timedWords.isNotEmpty() && old.words.size == l.words.size &&
                old.words.indices.all { old.words[it].text == l.words[it].text }
            val words = when {
                samePieces -> l.words.mapIndexed { k, w ->
                    w.copy(begin = old.words[k].begin, end = old.words[k].end)
                }
                begin != null && end != null && end >= begin -> distribute(l.words, begin, end)
                else -> l.words
            }
            l.copy(words = words, begin = old.begin, end = old.end, agent = old.agent)
        }
    }

    fun merge(words: List<EditorWord>, index: Int): List<EditorWord> {
        if (index !in 0 until words.lastIndex) return words
        val a = words[index]
        val b = words[index + 1]
        val merged = EditorWord(a.text + b.text, a.begin, b.end ?: a.end, b.spaceAfter)
        return words.toMutableList().apply { set(index, merged); removeAt(index + 1) }
    }

    /** Replaces one word with the whitespace-separated pieces of [newText]; timings are cleared on a split. */
    fun replace(words: List<EditorWord>, index: Int, newText: String): List<EditorWord> {
        if (index !in words.indices) return words
        val pieces = newText.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (pieces.isEmpty()) return words.toMutableList().apply { removeAt(index) }
        val old = words[index]
        val replacement = pieces.mapIndexed { i, p ->
            EditorWord(
                p,
                spaceAfter = if (i == pieces.lastIndex) old.spaceAfter else true,
                begin = if (pieces.size == 1) old.begin else null,
                end = if (pieces.size == 1) old.end else null
            )
        }
        return words.toMutableList().apply { removeAt(index); addAll(index, replacement) }
    }
}

object TapSync {
    private const val MAX_TRAILING_MS = 2_000L
    private const val MAX_LINE_GAP_MS = 6_000L

    fun flatWords(lines: List<EditorLine>): List<Pair<Int, Int>> =
        lines.flatMapIndexed { li, l -> if (l.instrumental) emptyList() else l.words.indices.map { li to it } }

    /** Line indices that take part in line-level sync; instrumental rows are skipped. */
    fun lineSteps(lines: List<EditorLine>): List<Int> = lines.indices.filter { !lines[it].instrumental }

    private fun List<EditorLine>.updateWord(pos: Pair<Int, Int>, f: (EditorWord) -> EditorWord) =
        mapIndexed { li, line ->
            if (li != pos.first) line else line.copy(words = line.words.mapIndexed { wi, w ->
                if (wi == pos.second) f(w) else w
            })
        }

    /** Marks the start of word [flatIndex] and closes the previous word. */
    fun tapWord(lines: List<EditorLine>, flatIndex: Int, timeMs: Long): List<EditorLine> {
        val flat = flatWords(lines)
        if (flatIndex !in flat.indices) return lines
        var out = lines.updateWord(flat[flatIndex]) { it.copy(begin = timeMs, end = null) }
        if (flatIndex > 0) {
            val prev = flat[flatIndex - 1]
            val prevBegin = out[prev.first].words[prev.second].begin
            val prevEnd = out[prev.first].words[prev.second].end
            // A hold-stretched end that is still ahead of this tap is kept
            if (prevBegin != null && timeMs >= prevBegin && (prevEnd == null || prevEnd > timeMs)) {
                val end = if (prev.first == flat[flatIndex].first) timeMs
                else minOf(timeMs, prevBegin + MAX_TRAILING_MS)
                out = out.updateWord(prev) { it.copy(end = end) }
            }
        }
        return out
    }

    /** Sets both timings of a word; null clears. */
    fun setWordTimes(lines: List<EditorLine>, flatIndex: Int, begin: Long?, end: Long?): List<EditorLine> {
        val flat = flatWords(lines)
        if (flatIndex !in flat.indices) return lines
        return lines.updateWord(flat[flatIndex]) {
            it.copy(begin = begin?.coerceAtLeast(0), end = end?.coerceAtLeast(0))
        }
    }

    /** Hold release: stretches the end of the word at [flatIndex] to [endMs]. */
    fun holdWord(lines: List<EditorLine>, flatIndex: Int, endMs: Long): List<EditorLine> {
        val flat = flatWords(lines)
        val pos = flat.getOrNull(flatIndex) ?: return lines
        val begin = lines[pos.first].words[pos.second].begin ?: return lines
        return if (endMs > begin) lines.updateWord(pos) { it.copy(end = endMs) } else lines
    }

    fun holdLine(lines: List<EditorLine>, index: Int, endMs: Long): List<EditorLine> {
        val begin = lines.getOrNull(index)?.begin ?: return lines
        return if (endMs > begin) lines.mapIndexed { i, l -> if (i == index) l.copy(end = endMs) else l } else lines
    }

    fun setLineTimes(lines: List<EditorLine>, index: Int, begin: Long?, end: Long?): List<EditorLine> =
        lines.mapIndexed { i, l ->
            if (i == index) l.copy(begin = begin?.coerceAtLeast(0), end = end?.coerceAtLeast(0)) else l
        }

    private fun EditorLine.untimed() =
        copy(begin = null, end = null, words = words.map { it.copy(begin = null, end = null) })

    /** Resets the line and all its words to untimed; text, words, performer, section and BG flag are kept. */
    fun clearLineTiming(lines: List<EditorLine>, index: Int): List<EditorLine> =
        lines.mapIndexed { i, l -> if (i == index) l.untimed() else l }

    /** Resets every line and word to untimed, keeping all text and structure. */
    fun clearAllTimings(lines: List<EditorLine>): List<EditorLine> = lines.map { it.untimed() }

    fun nudgeWordEnd(lines: List<EditorLine>, flatIndex: Int, deltaMs: Long): List<EditorLine> {
        val flat = flatWords(lines)
        val pos = flat.getOrNull(flatIndex) ?: return lines
        val end = lines[pos.first].words[pos.second].end ?: return lines
        return lines.updateWord(pos) { it.copy(end = (end + deltaMs).coerceAtLeast(0)) }
    }

    fun nudgeLineEnd(lines: List<EditorLine>, index: Int, deltaMs: Long): List<EditorLine> {
        val end = lines.getOrNull(index)?.end ?: return lines
        return lines.mapIndexed { i, l -> if (i == index) l.copy(end = (end + deltaMs).coerceAtLeast(0)) else l }
    }

    fun setAgent(lines: List<EditorLine>, index: Int, agent: Int): List<EditorLine> =
        lines.mapIndexed { i, l -> if (i == index) l.copy(agent = agent) else l }

    fun setSection(lines: List<EditorLine>, index: Int, section: String?): List<EditorLine> =
        lines.mapIndexed { i, l -> if (i == index) l.copy(section = section?.trim()?.takeIf { it.isNotEmpty() }) else l }

    fun setSpaceAfter(lines: List<EditorLine>, li: Int, wi: Int, space: Boolean): List<EditorLine> =
        lines.mapIndexed { i, l ->
            if (i != li) l else l.copy(words = l.words.mapIndexed { x, w -> if (x == wi) w.copy(spaceAfter = space) else w })
        }

    fun tapLine(lines: List<EditorLine>, index: Int, timeMs: Long): List<EditorLine> {
        if (index !in lines.indices) return lines
        val out = lines.toMutableList()
        out[index] = out[index].copy(begin = timeMs, end = null)
        if (index > 0) {
            val prevBegin = out[index - 1].begin
            val prevEnd = out[index - 1].end
            if (prevBegin != null && timeMs >= prevBegin && (prevEnd == null || prevEnd > timeMs))
                out[index - 1] = out[index - 1].copy(end = minOf(timeMs, prevBegin + MAX_LINE_GAP_MS))
        }
        return out
    }

    fun clearWordsFrom(lines: List<EditorLine>, flatIndex: Int): List<EditorLine> {
        val flat = flatWords(lines)
        var out = lines
        for (i in flatIndex.coerceAtLeast(0) until flat.size)
            out = out.updateWord(flat[i]) { it.copy(begin = null, end = null) }
        if (flatIndex in 1..flat.size)
            out = out.updateWord(flat[flatIndex - 1]) { it.copy(end = null) }
        return out
    }

    fun clearLinesFrom(lines: List<EditorLine>, index: Int): List<EditorLine> =
        lines.mapIndexed { i, l ->
            when {
                i >= index -> l.copy(begin = null, end = null)
                i == index - 1 -> l.copy(end = null)
                else -> l
            }
        }

    /** Shifts the start of word [flatIndex] (and the previous word's end if it was glued to it). */
    fun nudgeWord(lines: List<EditorLine>, flatIndex: Int, deltaMs: Long): List<EditorLine> {
        val flat = flatWords(lines)
        if (flatIndex !in flat.indices) return lines
        val pos = flat[flatIndex]
        val oldBegin = lines[pos.first].words[pos.second].begin ?: return lines
        val newBegin = (oldBegin + deltaMs).coerceAtLeast(0)
        var out = lines.updateWord(pos) { it.copy(begin = newBegin) }
        if (flatIndex > 0) {
            val prev = flat[flatIndex - 1]
            if (out[prev.first].words[prev.second].end == oldBegin)
                out = out.updateWord(prev) { it.copy(end = newBegin) }
        }
        return out
    }

    fun nudgeLine(lines: List<EditorLine>, index: Int, deltaMs: Long): List<EditorLine> {
        if (index !in lines.indices) return lines
        val oldBegin = lines[index].begin ?: return lines
        val newBegin = (oldBegin + deltaMs).coerceAtLeast(0)
        val out = lines.toMutableList()
        out[index] = out[index].copy(begin = newBegin)
        if (index > 0 && out[index - 1].end == oldBegin)
            out[index - 1] = out[index - 1].copy(end = newBegin)
        return out
    }

    fun toggleBackground(lines: List<EditorLine>, index: Int): List<EditorLine> =
        lines.mapIndexed { i, l -> if (i == index) l.copy(background = !l.background) else l }

    fun isSynced(lines: List<EditorLine>, mode: SyncMode): Boolean {
        val real = lines.filter { !it.instrumental }
        return real.isNotEmpty() && real.all { l ->
            if (mode == SyncMode.WORD) l.words.isNotEmpty() && l.words.all { it.begin != null }
            else l.begin != null
        }
    }

    /** Whether a line has every timestamp the writer needs (begin and end). */
    fun isFullyTimed(line: EditorLine, mode: SyncMode) =
        if (mode == SyncMode.WORD) line.words.isNotEmpty() && line.words.all { it.begin != null && it.end != null }
        else line.begin != null && line.end != null
}

object TtmlWriter {
    private const val LAST_WORD_MS = 1_000L

    private fun esc(s: String) = buildString {
        for (c in s) when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            else -> append(c)
        }
    }

    fun formatTime(ms: Long): String {
        val t = ms.coerceAtLeast(0)
        return "%02d:%02d:%02d.%03d".format(Locale.ROOT, t / 3_600_000, t / 60_000 % 60, t / 1000 % 60, t % 1000)
    }

    /** Returns null if any line is still unsynced for [mode]. Open ends are resolved, never written empty. */
    /** `MM:SS.mmm`, or `HH:MM:SS.mmm` from one hour on (Apple Music / AMLL style). */
    fun ttmlTime(ms: Long): String {
        val t = ms.coerceAtLeast(0)
        val h = t / 3_600_000
        val rest = "%02d:%02d.%03d".format(Locale.ROOT, t / 60_000 % 60, t / 1000 % 60, t % 1000)
        return if (h > 0) "%02d:%s".format(Locale.ROOT, h, rest) else rest
    }

    private fun lineBegin(l: EditorLine, mode: SyncMode) =
        if (mode == SyncMode.WORD) l.words.first().begin!! else l.begin!!

    private fun lineEnd(l: EditorLine, mode: SyncMode) =
        if (mode == SyncMode.WORD) l.words.last().end!! else l.end!!

    private fun StringBuilder.appendWords(line: EditorLine, mode: SyncMode) {
        if (mode != SyncMode.WORD) {
            append(esc(line.text))
            return
        }
        line.words.forEachIndexed { i, w ->
            append("<span begin=\"${ttmlTime(w.begin!!)}\" end=\"${ttmlTime(w.end!!)}\">${esc(w.text)}</span>")
            if (w.spaceAfter && i != line.words.lastIndex) append(' ')
        }
    }

    private fun StringBuilder.appendBackground(line: EditorLine, mode: SyncMode) {
        append("<span ttm:role=\"x-bg\" ttm:agent=\"v${line.agent.coerceIn(1, 2)}\" ")
        append("begin=\"${ttmlTime(lineBegin(line, mode))}\" end=\"${ttmlTime(lineEnd(line, mode))}\">")
        appendWords(line, mode)
        append("</span>")
    }

    /**
     * Returns null if any line is still unsynced for [mode]. Open ends are resolved, never written empty.
     * Output follows the Apple Music / AMLL schema: one `<div>`, `MM:SS.mmm` times, `itunes:key` per `<p>`,
     * background vocals nested as `<span ttm:role="x-bg">` and section names as comments.
     */
    fun write(
        allLines: List<EditorLine>, mode: SyncMode, language: String = "en",
        title: String = "", artist: String = ""
    ): String? {
        // Instrumental rows without complete timing are dropped rather than blocking the export
        val lines = allLines.filter { !it.instrumental || TapSync.isFullyTimed(it, mode) }
        if (!TapSync.isSynced(lines, mode)) return null
        val resolved = if (mode == SyncMode.WORD) resolveWordEnds(lines) else resolveLineEnds(lines)
        val total = resolved.maxOf { lineEnd(it, mode) }
        val start = resolved.minOf { lineBegin(it, mode) }
        val hasV2 = resolved.any { it.agent == 2 }
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<tt xmlns=\"http://www.w3.org/ns/ttml\" ")
            append("xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\" ")
            append("xmlns:tts=\"http://www.w3.org/ns/ttml#styling\" ")
            append("xmlns:amll=\"http://www.example.com/ns/amll\" ")
            append("xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\" ")
            append("itunes:timing=\"${if (mode == SyncMode.WORD) "Word" else "Line"}\" xml:lang=\"${esc(language)}\">\n")
            append("  <head>\n    <metadata>\n")
            append("      <ttm:agent type=\"person\" xml:id=\"v1\"/>\n")
            if (hasV2) append("      <ttm:agent type=\"person\" xml:id=\"v2\"/>\n")
            if (title.isNotBlank()) append("      <amll:meta key=\"musicName\" value=\"${esc(title)}\"/>\n")
            if (artist.isNotBlank()) append("      <amll:meta key=\"artists\" value=\"${esc(artist)}\"/>\n")
            append("    </metadata>\n  </head>\n")
            append("  <body dur=\"${ttmlTime(total)}\">\n")
            append("    <div begin=\"${ttmlTime(start)}\" end=\"${ttmlTime(total)}\">\n")
            var key = 0
            var i = 0
            while (i < resolved.size) {
                val line = resolved[i]
                val sections = mutableListOf<String>()
                line.section?.let { sections += it }
                // every BG line right after a main line nests into that preceding <p>, any performer
                val bgs = mutableListOf<EditorLine>()
                if (!line.background) {
                    while (resolved.getOrNull(i + 1)?.background == true) {
                        bgs += resolved[++i]
                        bgs.last().section?.let { sections += it }
                    }
                }
                sections.forEach { append("      <!-- [${it.replace("--", "- -")}] -->\n") }
                val pBegin = minOf(lineBegin(line, mode), bgs.minOfOrNull { lineBegin(it, mode) } ?: Long.MAX_VALUE)
                val pEnd = maxOf(lineEnd(line, mode), bgs.maxOfOrNull { lineEnd(it, mode) } ?: 0L)
                key++
                append("      <p begin=\"${ttmlTime(pBegin)}\" end=\"${ttmlTime(pEnd)}\" ")
                append("ttm:agent=\"v${line.agent.coerceIn(1, 2)}\" itunes:key=\"L$key\"")
                if (line.background) append(" ttm:role=\"x-bg\"")
                append(">")
                appendWords(line, mode)
                bgs.forEach {
                    append(' ')
                    appendBackground(it, mode)
                }
                append("</p>\n")
                i++
            }
            append("    </div>\n  </body>\n</tt>\n")
        }
    }

    private fun resolveWordEnds(lines: List<EditorLine>): List<EditorLine> {
        val flat = TapSync.flatWords(lines)
        var out = lines
        flat.forEachIndexed { i, (li, wi) ->
            val w = out[li].words[wi]
            if (w.end != null) return@forEachIndexed
            val next = flat.getOrNull(i + 1)?.let { (nl, nw) -> out[nl].words[nw].begin }
            val begin = w.begin!!
            val end = if (next != null && next >= begin) minOf(next, begin + 2_000L) else begin + LAST_WORD_MS
            out = out.mapIndexed { l, line ->
                if (l != li) line else line.copy(words = line.words.mapIndexed { x, word ->
                    if (x == wi) word.copy(end = end) else word
                })
            }
        }
        return out
    }

    private fun resolveLineEnds(lines: List<EditorLine>): List<EditorLine> =
        lines.mapIndexed { i, l ->
            if (l.end != null) l else {
                val next = lines.getOrNull(i + 1)?.begin
                val begin = l.begin!!
                l.copy(end = if (next != null && next >= begin) minOf(next, begin + 6_000L) else begin + 3_000L)
            }
        }
}

object LyricsImporter {
    fun from(lyrics: SemanticLyrics?): List<EditorLine> = when (lyrics) {
        null -> emptyList()
        is SemanticLyrics.UnsyncedLyrics -> lyrics.unsyncedText.flatMap { (text, speaker) ->
            WordSplitter.splitLines(text).map { it.copy(background = it.background || speaker?.isBackground == true) }
        }
        is SemanticLyrics.SyncedLyrics -> lyrics.text.filter { !it.isTranslated && it.text.isNotBlank() }
            .map { line ->
                val bg = line.speaker?.isBackground == true
                val agent = if (line.speaker?.isVoice2 == true) 2 else 1
                val words = line.words?.takeIf { it.isNotEmpty() }?.mapNotNull { w ->
                    val range = w.charRange
                    if (range.isEmpty() || range.first < 0 || range.last >= line.text.length)
                        return@mapNotNull null
                    val text = line.text.substring(range)
                    if (text.isBlank()) null else EditorWord(
                        text.trim(), w.begin.toLong(), w.endInclusive?.toLong(),
                        spaceAfter = line.text.getOrNull(range.last + 1)?.isWhitespace() == true
                    )
                }
                if (!words.isNullOrEmpty()) EditorLine(words, bg, words.first().begin, words.last().end, agent = agent)
                else EditorLine(
                    WordSplitter.splitWords(line.text), bg, line.start.toLong(),
                    line.end.takeIf { !line.endIsImplicit }?.toLong(), agent = agent
                )
            }
    }
}
