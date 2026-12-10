/*
 *     Copyright (C) 2026 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 */

package com.siw.plug.logic.lyricseditor

/** Timing of one copied section, relative to the section's first timestamp. */
data class SectionTiming(val lines: List<LineTiming>) {
    data class LineTiming(val begin: Long?, val end: Long?, val words: List<Pair<Long?, Long?>>)
}

object BatchTiming {
    private fun List<EditorLine>.mapTimes(f: (Long) -> Long): List<EditorLine> = map { l ->
        l.copy(
            begin = l.begin?.let(f), end = l.end?.let(f),
            words = l.words.map { w -> w.copy(begin = w.begin?.let(f), end = w.end?.let(f)) }
        )
    }

    private fun allTimes(lines: List<EditorLine>) = lines.flatMap { l ->
        listOfNotNull(l.begin, l.end) + l.words.flatMap { listOfNotNull(it.begin, it.end) }
    }

    /** Shifts every timestamp; the shift is clamped so nothing goes below zero. */
    fun shift(lines: List<EditorLine>, deltaMs: Long): List<EditorLine> {
        val min = allTimes(lines).minOrNull() ?: return lines
        val delta = maxOf(deltaMs, -min)
        return lines.mapTimes { it + delta }
    }

    /** Scales all timestamps proportionally so the last timestamp lands on [targetEndMs]. */
    fun stretch(lines: List<EditorLine>, targetEndMs: Long): List<EditorLine> {
        val times = allTimes(lines)
        val first = times.minOrNull() ?: return lines
        val last = times.max()
        if (last <= first || targetEndMs <= first) return lines
        val factor = (targetEndMs - first).toDouble() / (last - first)
        return lines.mapTimes { first + Math.round((it - first) * factor) }
    }

    /** Line ranges of each section; lines before the first header form an unnamed section. */
    fun sections(lines: List<EditorLine>): List<Pair<String?, IntRange>> {
        if (lines.isEmpty()) return emptyList()
        val starts = lines.indices.filter { it == 0 || lines[it].section != null }
        return starts.mapIndexed { i, s ->
            lines[s].section to (s until (starts.getOrNull(i + 1) ?: lines.size))
        }
    }

    fun copy(lines: List<EditorLine>, range: IntRange): SectionTiming? {
        val slice = lines.slice(range)
        val origin = allTimes(slice).minOrNull() ?: return null
        fun rel(v: Long?) = v?.minus(origin)
        return SectionTiming(slice.map { l ->
            SectionTiming.LineTiming(rel(l.begin), rel(l.end), l.words.map { rel(it.begin) to rel(it.end) })
        })
    }

    /** Applies [timing] to the section at [range], starting at [anchorMs]. Needs the same number of lines. */
    fun paste(lines: List<EditorLine>, range: IntRange, timing: SectionTiming, anchorMs: Long): List<EditorLine>? {
        if (range.count() != timing.lines.size) return null
        fun abs(v: Long?) = v?.plus(anchorMs)
        return lines.mapIndexed { i, line ->
            if (i !in range) return@mapIndexed line
            val t = timing.lines[i - range.first]
            val words = if (t.words.size == line.words.size) {
                line.words.mapIndexed { wi, w -> w.copy(begin = abs(t.words[wi].first), end = abs(t.words[wi].second)) }
            } else spreadWords(line.words, abs(t.begin), abs(t.end) ?: abs(t.words.lastOrNull()?.second))
            line.copy(begin = abs(t.begin), end = abs(t.end), words = words)
        }
    }

    private fun spreadWords(words: List<EditorWord>, begin: Long?, end: Long?): List<EditorWord> {
        if (begin == null || end == null || end <= begin || words.isEmpty()) return words
        val step = (end - begin).toDouble() / words.size
        return words.mapIndexed { i, w ->
            w.copy(begin = begin + Math.round(step * i), end = begin + Math.round(step * (i + 1)))
        }
    }
}

/** Sync cursor: the step (word, or line in line mode) that the next button press acts on. */
data class SyncState(val lines: List<EditorLine>, val cursor: Int)

/** Undo stack for [SyncButtons] actions. */
class SyncHistory(private val limit: Int = 200) {
    private val stack = ArrayDeque<SyncState>()
    fun push(state: SyncState) {
        stack.addLast(state)
        if (stack.size > limit) stack.removeFirst()
    }
    fun pop(): SyncState? = stack.removeLastOrNull()
    fun clear() = stack.clear()
}

/**
 * The three sync buttons. All of them work on the step at `cursor`; instrumental `...` rows never count as
 * steps, so the cursor jumps straight to the next vocal word (or line).
 */
object SyncButtons {
    fun stepCount(lines: List<EditorLine>, mode: SyncMode) =
        if (mode == SyncMode.WORD) TapSync.flatWords(lines).size else TapSync.lineSteps(lines).size

    /** Line index of the step at [cursor]. */
    fun lineOf(lines: List<EditorLine>, mode: SyncMode, cursor: Int): Int? =
        if (mode == SyncMode.WORD) TapSync.flatWords(lines).getOrNull(cursor)?.first
        else TapSync.lineSteps(lines).getOrNull(cursor)

    /** Cursor value pointing at the first step of line [li]; null for instrumental rows. */
    fun stepOf(lines: List<EditorLine>, mode: SyncMode, li: Int): Int? =
        (if (mode == SyncMode.WORD) TapSync.flatWords(lines).indexOf(li to 0) else TapSync.lineSteps(lines).indexOf(li))
            .takeIf { it >= 0 }

    private fun timesOf(lines: List<EditorLine>, mode: SyncMode, step: Int): Pair<Long?, Long?>? =
        if (mode == SyncMode.WORD) TapSync.flatWords(lines).getOrNull(step)
            ?.let { (li, wi) -> lines[li].words[wi].let { it.begin to it.end } }
        else TapSync.lineSteps(lines).getOrNull(step)?.let { lines[it].begin to lines[it].end }

    private fun setTimes(lines: List<EditorLine>, mode: SyncMode, step: Int, begin: Long?, end: Long?) =
        if (mode == SyncMode.WORD) TapSync.setWordTimes(lines, step, begin, end)
        else TapSync.lineSteps(lines).getOrNull(step)?.let { TapSync.setLineTimes(lines, it, begin, end) } ?: lines

    /** Start Word: stamps the start of the current step; the cursor stays. */
    fun start(s: SyncState, mode: SyncMode, t: Long): SyncState {
        val (_, end) = timesOf(s.lines, mode, s.cursor) ?: return s
        return s.copy(lines = setTimes(s.lines, mode, s.cursor, t, end?.takeIf { it > t }))
    }

    /**
     * Next Word: closes the current step at [t], starts the next one at the same instant and advances.
     * If the current step has no start yet, it acts like [start] so nothing is skipped silently.
     */
    fun next(s: SyncState, mode: SyncMode, t: Long): SyncState {
        val (begin, end) = timesOf(s.lines, mode, s.cursor) ?: return s
        if (begin == null) return start(s, mode, t)
        var lines = setTimes(s.lines, mode, s.cursor, begin, if (t > begin) t else end)
        val nextTimes = timesOf(lines, mode, s.cursor + 1)
        if (nextTimes != null)
            lines = setTimes(lines, mode, s.cursor + 1, t, nextTimes.second?.takeIf { it > t })
        return SyncState(lines, s.cursor + 1)
    }

    /** End Word: closes the current step at [t] (leaving a pause) and moves on to the next one. */
    fun end(s: SyncState, mode: SyncMode, t: Long): SyncState {
        val (begin, _) = timesOf(s.lines, mode, s.cursor) ?: return s
        if (begin == null || t <= begin) return s
        return SyncState(setTimes(s.lines, mode, s.cursor, begin, t), s.cursor + 1)
    }
}

/** Inserts timed `...` rows for long instrumental gaps. */
object InstrumentalBreaks {
    const val MIN_GAP_MS = 5_000L

    private const val OPEN_END_MS = 2_000L

    private fun span(line: EditorLine, mode: SyncMode): Pair<Long, Long>? =
        if (mode == SyncMode.WORD) {
            val begins = line.words.mapNotNull { it.begin }
            if (begins.isEmpty() || line.words.any { it.begin == null }) null else {
                val last = line.words.last()
                begins.min() to maxOf(
                    line.words.mapNotNull { it.end }.maxOrNull() ?: 0L,
                    (last.end ?: (last.begin!! + OPEN_END_MS))
                )
            }
        } else line.begin?.let { it to (line.end ?: (it + OPEN_END_MS)) }

    private fun breakRow(begin: Long, end: Long) = EditorLine(
        words = listOf(EditorWord("...", begin, end)), begin = begin, end = end
    )

    /**
     * Adds a `...` row for every gap of at least [minGapMs] before the first vocal line or between two lines.
     * An existing (even untimed) `...` row inside the gap is reused instead of adding a duplicate.
     */
    fun insert(lines: List<EditorLine>, mode: SyncMode, minGapMs: Long = MIN_GAP_MS): List<EditorLine> {
        val out = mutableListOf<EditorLine>()
        var prevEnd: Long? = 0L
        var existing = -1
        for (line in lines) {
            if (line.instrumental) {
                if (existing < 0) existing = out.size
                out += line
                continue
            }
            val span = span(line, mode)
            if (span == null) {
                prevEnd = null
                existing = -1
                out += line
                continue
            }
            val from = prevEnd
            if (from != null && span.first - from >= minGapMs) {
                if (existing < 0) out += breakRow(from, span.first)
                else if (!TapSync.isFullyTimed(out[existing], mode)) out[existing] = breakRow(from, span.first)
            }
            prevEnd = if (from == null) span.second else maxOf(from, span.second)
            existing = -1
            out += line
        }
        return out
    }
}

data class ValidationIssue(val line: Int, val word: Int?, val message: String)

object TtmlValidator {
    fun validate(lines: List<EditorLine>, mode: SyncMode): List<ValidationIssue> {
        val issues = mutableListOf<ValidationIssue>()
        if (lines.isEmpty() || lines.all { it.instrumental })
            return listOf(ValidationIssue(0, null, "No lyrics to submit"))
        lines.forEachIndexed { li, line ->
            // Instrumental `...` rows may stay untimed; they're dropped on export
            if (line.instrumental && !TapSync.isFullyTimed(line, mode)) return@forEachIndexed
            if (mode == SyncMode.WORD) {
                line.words.forEachIndexed { wi, w ->
                    when {
                        w.begin == null -> issues += ValidationIssue(li, wi, "Line ${li + 1}: \"${w.text}\" has no timing")
                        w.end != null && w.end < w.begin ->
                            issues += ValidationIssue(li, wi, "Line ${li + 1}: \"${w.text}\" ends before it starts")
                    }
                }
            } else {
                when {
                    line.begin == null -> issues += ValidationIssue(li, null, "Line ${li + 1} has no timing")
                    line.end != null && line.end < line.begin ->
                        issues += ValidationIssue(li, null, "Line ${li + 1} ends before it starts")
                }
            }
        }
        return issues
    }
}
