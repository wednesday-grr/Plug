package com.siw.plug

import android.app.Application
import com.siw.plug.logic.lyricseditor.BatchTiming
import com.siw.plug.logic.lyricseditor.InstrumentalBreaks
import com.siw.plug.logic.lyricseditor.SyncButtons
import com.siw.plug.logic.lyricseditor.SyncHistory
import com.siw.plug.logic.lyricseditor.SyncState
import com.siw.plug.logic.lyricseditor.EditorLine
import com.siw.plug.logic.lyricseditor.EditorWord
import com.siw.plug.logic.lyricseditor.LyricsImporter
import com.siw.plug.logic.lyricseditor.LyricsSubmissionClient
import com.siw.plug.logic.lyricseditor.SubmissionResult
import com.siw.plug.logic.lyricseditor.SyncMode
import com.siw.plug.logic.lyricseditor.TapSync
import com.siw.plug.logic.lyricseditor.TtmlValidator
import com.siw.plug.logic.lyricseditor.TtmlWriter
import com.siw.plug.logic.lyricseditor.WordSplitter
import com.siw.plug.logic.utils.SemanticLyrics
import com.siw.plug.logic.utils.parseTtml
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29])
class LyricsEditorTest {
    @Test
    fun splitsEnglishCjkAndThai() {
        assertEquals(listOf("Hello", "world,"), WordSplitter.splitWords("Hello   world,").map { it.text })
        val cjk = WordSplitter.splitWords("夜に駆ける、")
        assertEquals(listOf("夜", "に", "駆", "け", "る、"), cjk.map { it.text })
        assertTrue(cjk.dropLast(1).none { it.spaceAfter })
        val thai = WordSplitter.splitWords("ฉันรักเธอ")
        assertTrue(thai.size > 1)
        assertEquals("ฉันรักเธอ", thai.joinToString("") { it.text })
    }

    @Test
    fun parenthesisLinesBecomeBackground() {
        val lines = WordSplitter.splitLines("Main line\n\n(ooh yeah)")
        assertEquals(2, lines.size)
        assertFalse(lines[0].background)
        assertTrue(lines[1].background)
        assertEquals("ooh yeah", lines[1].text)
    }

    @Test
    fun mergeAndSplitWords() {
        val words = WordSplitter.splitWords("ab cd ef")
        assertEquals(listOf("abcd", "ef"), WordSplitter.merge(words, 0).map { it.text })
        assertEquals(listOf("a", "b", "cd", "ef"), WordSplitter.replace(words, 0, "a b").map { it.text })
    }

    @Test
    fun tapSyncSetsBeginsAndEnds() {
        var lines = WordSplitter.splitLines("one two\nthree")
        lines = TapSync.tapWord(lines, 0, 1000)
        lines = TapSync.tapWord(lines, 1, 1500)
        lines = TapSync.tapWord(lines, 2, 9000)
        assertEquals(1500L, lines[0].words[0].end)
        assertEquals(3500L, lines[0].words[1].end) // capped across lines
        lines = TapSync.nudgeWord(lines, 1, 50)
        assertEquals(1550L, lines[0].words[1].begin)
        assertEquals(1550L, lines[0].words[0].end)
        lines = TapSync.clearWordsFrom(lines, 1)
        assertNull(lines[0].words[1].begin)
        assertNull(lines[0].words[0].end)
        assertFalse(TapSync.isSynced(lines, SyncMode.WORD))
    }

    @Test
    fun ttmlRoundTripsThroughAppParser() {
        val lines = listOf(
            EditorLine(listOf(EditorWord("Hello", 1000, 1500), EditorWord("a&b", 1500, 2200, spaceAfter = false))),
            EditorLine(listOf(EditorWord("ooh", 2500, 3000)), background = true)
        )
        val ttml = TtmlWriter.write(lines, SyncMode.WORD)!!
        assertTrue(ttml.contains("a&amp;b"))
        val parsed = parseTtml(null, ttml)
        assertTrue(parsed is SemanticLyrics.SyncedLyrics)
        val synced = parsed as SemanticLyrics.SyncedLyrics
        assertEquals(2, synced.text.size)
        assertEquals(1000uL, synced.text[0].start)
        assertEquals(2, synced.text[0].words!!.size)
        assertTrue(synced.text[1].speaker?.isBackground == true)

        val lineTtml = TtmlWriter.write(
            listOf(EditorLine(listOf(EditorWord("Hi")), begin = 500), EditorLine(listOf(EditorWord("There")), begin = 2000)),
            SyncMode.LINE
        )!!
        assertEquals(2, (parseTtml(null, lineTtml) as SemanticLyrics.SyncedLyrics).text.size)
    }

    @Test
    fun holdKeepsStretchedEndAndNextTapDoesNotOverwriteIt() {
        var lines = WordSplitter.splitLines("one two")
        lines = TapSync.tapWord(lines, 0, 1000)
        lines = TapSync.holdWord(lines, 0, 2500)
        lines = TapSync.tapWord(lines, 1, 3000)
        assertEquals(2500L, lines[0].words[0].end)
        lines = TapSync.tapWord(lines, 1, 2000)
        assertEquals(2000L, lines[0].words[0].end)
    }

    @Test
    fun splitAtDividesTimingAndTextAtCharacter() {
        val words = listOf(EditorWord("hello", 1000, 2000))
        val out = WordSplitter.splitAt(words, 0, 2)
        assertEquals(listOf("he", "llo"), out.map { it.text })
        assertEquals(1400L, out[0].end)
        assertEquals(1400L, out[1].begin)
        assertFalse(out[0].spaceAfter)
    }

    @Test
    fun sectionsAndAgentsSurviveTtmlRoundTrip() {
        var lines = WordSplitter.splitLines("[Verse]\nHello there\n[Chorus]\nLa la")
        assertEquals(listOf("Verse", "Chorus"), lines.mapNotNull { it.section })
        lines = TapSync.setAgent(lines, 1, 2)
        lines = lines.mapIndexed { i, l ->
            l.copy(words = l.words.mapIndexed { wi, w -> w.copy(begin = i * 2000L + wi * 500L, end = i * 2000L + wi * 500L + 400) })
        }
        val ttml = TtmlWriter.write(lines, SyncMode.WORD)!!
        assertTrue(ttml.contains("<!-- [Chorus] -->"))
        assertFalse(ttml.contains("ttm:desc"))
        assertTrue(ttml.contains("ttm:agent=\"v2\""))
        assertTrue(ttml.contains("xml:id=\"v2\""))
        assertEquals(2, (parseTtml(null, ttml) as SemanticLyrics.SyncedLyrics).text.size)
    }

    @Test
    fun bgLyricsNestInPrecedingLineAcrossPerformersAndParseBack() {
        val lines = listOf(
            EditorLine(listOf(EditorWord("main", 0, 1000), EditorWord("one", 1000, 2000))),
            EditorLine(listOf(EditorWord("echo", 1500, 3000)), background = true, agent = 2),
            EditorLine(listOf(EditorWord("main", 4000, 5000), EditorWord("two", 5000, 6000)))
        )
        val ttml = TtmlWriter.write(lines, SyncMode.WORD)!!
        val ps = Regex("<p [^>]*>.*?</p>").findAll(ttml).map { it.value }.toList()
        assertEquals(2, ps.size)
        assertTrue(ps[0].contains("<span ttm:role=\"x-bg\" ttm:agent=\"v2\" begin=\"00:01.500\" end=\"00:03.000\">"))
        assertTrue(ps[0].contains("end=\"00:03.000\" ttm:agent=\"v1\"")) // parent <p> end expanded
        assertFalse(ps[1].contains("x-bg"))

        val synced = parseTtml(null, ttml) as SemanticLyrics.SyncedLyrics
        assertEquals(listOf("main one", "echo", "main two"), synced.text.map { it.text })
        val bg = synced.text[1]
        assertTrue(bg.speaker?.isBackground == true)
        assertTrue(bg.speaker?.isVoice2 == true) // keeps its own performer
        assertFalse(synced.text[0].speaker?.isVoice2 == true)
        assertNotNull(bg.backgroundGroupId)
        assertEquals(0uL, bg.backgroundGroupStart) // grouped with the preceding line, not the next
        assertNull(synced.text[2].backgroundGroupId)

        val back = LyricsImporter.from(synced)
        assertEquals(listOf(false, true, false), back.map { it.background })
        assertEquals(2, back[1].agent)
    }

    @Test
    fun leadingBgIsStandaloneAndAttachesToPrecedingMainWhenStandalone() {
        val lines = listOf(
            EditorLine(listOf(EditorWord("intro", 0, 500)), background = true),
            EditorLine(listOf(EditorWord("main", 1000, 2000)))
        )
        val ttml = TtmlWriter.write(lines, SyncMode.WORD)!!
        assertTrue(ttml.contains("ttm:role=\"x-bg\">"))
        val synced = parseTtml(null, ttml) as SemanticLyrics.SyncedLyrics
        assertTrue(synced.text[0].speaker?.isBackground == true)
        assertNull(synced.text[0].backgroundGroupId) // nothing precedes it
        assertNull(synced.text[1].backgroundGroupId)

        val standalone = """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata"><body><div>
            <p begin="00:00:01.000" end="00:00:02.000"><span begin="00:00:01.000" end="00:00:02.000">a</span></p>
            <p begin="00:00:03.000" end="00:00:04.000" ttm:role="x-bg"><span begin="00:00:03.000" end="00:00:04.000">b</span></p>
            <p begin="00:00:05.000" end="00:00:06.000"><span begin="00:00:05.000" end="00:00:06.000">c</span></p>
            </div></body></tt>"""
        val s2 = parseTtml(null, standalone) as SemanticLyrics.SyncedLyrics
        assertTrue(s2.text[1].speaker?.isBackground == true)
        assertEquals(1000uL, s2.text[1].backgroundGroupStart)
    }

    @Test
    fun ttmlMatchesAppleAmllSchemaAndRoundTrips() {
        val lines = listOf(
            EditorLine(
                listOf(EditorWord("You're", 0, 340), EditorWord("just", 340, 746)),
                section = "Verse"
            ),
            EditorLine(listOf(EditorWord("ooh", 800, 1200)), background = true),
            EditorLine(listOf(EditorWord("Late", 3_700_000, 3_701_000)), agent = 2)
        )
        val ttml = TtmlWriter.write(lines, SyncMode.WORD, title = "Song & Co", artist = "Me")!!
        assertTrue(ttml.contains("xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\""))
        assertTrue(ttml.contains("itunes:timing=\"Word\""))
        assertTrue(ttml.contains("<amll:meta key=\"musicName\" value=\"Song &amp; Co\"/>"))
        assertTrue(ttml.contains("<amll:meta key=\"artists\" value=\"Me\"/>"))
        assertEquals(1, Regex("<div ").findAll(ttml).count())
        assertTrue(ttml.contains("<body dur=\"61:41.000\">") || ttml.contains("<body dur=\"01:01:41.000\">"))
        assertTrue(ttml.contains("<span begin=\"00:00.000\" end=\"00:00.340\">You're</span> <span begin=\"00:00.340\" end=\"00:00.746\">just</span>"))
        assertTrue(ttml.contains("<span ttm:role=\"x-bg\" ttm:agent=\"v1\" begin=\"00:00.800\" end=\"00:01.200\">"))
        assertTrue(ttml.contains("itunes:key=\"L1\"") && ttml.contains("itunes:key=\"L2\""))
        assertFalse(ttml.contains("itunes:key=\"L3\""))
        assertTrue(ttml.contains("begin=\"01:01:40.000\""))

        val synced = parseTtml(null, ttml) as SemanticLyrics.SyncedLyrics
        assertEquals(3, synced.text.size)
        assertEquals(0uL, synced.text[0].start)
        assertEquals(746uL, synced.text[0].end)
        assertEquals(listOf(0uL, 340uL), synced.text[0].words!!.map { it.begin })
        assertEquals("You're just", synced.text[0].text)
        assertTrue(synced.text[1].speaker?.isBackground == true)
        assertEquals(800uL, synced.text[1].start)
        assertEquals(3_700_000uL, synced.text[2].start)
        assertTrue(synced.text[2].speaker?.isVoice2 == true)

        val lineTtml = TtmlWriter.write(
            listOf(EditorLine(listOf(EditorWord("Hi")), begin = 500, end = 900)), SyncMode.LINE
        )!!
        assertTrue(lineTtml.contains("itunes:timing=\"Line\""))
        val lineParsed = parseTtml(null, lineTtml) as SemanticLyrics.SyncedLyrics
        assertEquals(500uL, lineParsed.text[0].start)
        assertEquals(900uL, lineParsed.text[0].end)
    }

    @Test
    fun shiftAndStretchScaleTimings() {
        val lines = listOf(EditorLine(listOf(EditorWord("a", 1000, 1500), EditorWord("b", 2000, 3000))))
        val shifted = BatchTiming.shift(lines, 500)
        assertEquals(1500L, shifted[0].words[0].begin)
        assertEquals(0L, BatchTiming.shift(lines, -5000)[0].words[0].begin)
        val stretched = BatchTiming.stretch(lines, 5000)
        assertEquals(1000L, stretched[0].words[0].begin)
        assertEquals(5000L, stretched[0].words[1].end)
        assertEquals(3000L, stretched[0].words[1].begin)
    }

    @Test
    fun copyAndPasteSectionTimings() {
        val base = WordSplitter.splitLines("[Chorus]\nla la\nlo\n[Chorus]\nna na\nno")
        val timed = base.take(2).mapIndexed { i, l ->
            l.copy(begin = 1000L + i * 2000, end = 2500L + i * 2000, words = l.words.mapIndexed { wi, w ->
                w.copy(begin = 1000L + i * 2000 + wi * 500, end = 1000L + i * 2000 + wi * 500 + 400)
            })
        } + base.drop(2)
        val sections = BatchTiming.sections(timed)
        assertEquals(2, sections.size)
        val copied = BatchTiming.copy(timed, sections[0].second)!!
        assertNull(BatchTiming.paste(timed, 2..2, copied, 0))
        val pasted = BatchTiming.paste(timed, sections[1].second, copied, 20_000)!!
        assertEquals(20_000L, pasted[2].words[0].begin)
        assertEquals(20_500L, pasted[2].words[1].begin)
        assertEquals(22_000L, pasted[3].words[0].begin)
    }

    @Test
    fun validatorFlagsUntimedButAllowsOverlaps() {
        val lines = listOf(
            EditorLine(listOf(EditorWord("a", 1000, 2000), EditorWord("b", 1500, 2500), EditorWord("c"))),
            EditorLine(listOf(EditorWord("d", 1200, 1800)), agent = 2)
        )
        val issues = TtmlValidator.validate(lines, SyncMode.WORD)
        assertEquals(listOf(2), issues.map { it.word })
        assertEquals(1, issues.size)
        val backwards = listOf(EditorLine(listOf(EditorWord("a", 2000, 1000))))
        assertEquals(1, TtmlValidator.validate(backwards, SyncMode.WORD).size)
        assertTrue(TtmlValidator.validate(
            listOf(EditorLine(listOf(EditorWord("a", 0, 500)))), SyncMode.WORD
        ).isEmpty())
    }

    @Test
    fun threeButtonFlowStartNextEnd() {
        val mode = SyncMode.WORD
        var s = SyncState(WordSplitter.splitLines("one two three"), 0)
        s = SyncButtons.start(s, mode, 1000)
        assertEquals(0, s.cursor)
        assertEquals(1000L, s.lines[0].words[0].begin)
        assertNull(s.lines[0].words[0].end)
        s = SyncButtons.next(s, mode, 1500)
        assertEquals(1, s.cursor)
        assertEquals(1500L, s.lines[0].words[0].end)
        assertEquals(1500L, s.lines[0].words[1].begin)
        s = SyncButtons.end(s, mode, 1900)
        assertEquals(2, s.cursor)
        assertEquals(1900L, s.lines[0].words[1].end)
        assertNull(s.lines[0].words[2].begin)
        s = SyncButtons.start(s, mode, 2500)
        assertEquals(1900L, s.lines[0].words[1].end)
        assertEquals(2500L, s.lines[0].words[2].begin)
        assertEquals(2, s.cursor)
    }

    @Test
    fun nextOnUnstartedWordActsAsStartAndEndNeedsStart() {
        val s0 = SyncState(WordSplitter.splitLines("a b"), 0)
        assertEquals(s0, SyncButtons.end(s0, SyncMode.WORD, 500))
        val s1 = SyncButtons.next(s0, SyncMode.WORD, 500)
        assertEquals(0, s1.cursor)
        assertEquals(500L, s1.lines[0].words[0].begin)
    }

    @Test
    fun lineModeButtonsAndUndoHistory() {
        val history = SyncHistory()
        var s = SyncState(WordSplitter.splitLines("l1\nl2"), 0)
        history.push(s)
        s = SyncButtons.start(s, SyncMode.LINE, 100)
        history.push(s)
        s = SyncButtons.next(s, SyncMode.LINE, 900)
        assertEquals(900L, s.lines[1].begin)
        assertEquals(1, s.cursor)
        assertEquals(0, history.pop()!!.cursor)
        assertEquals(0, history.pop()!!.cursor)
        assertNull(history.pop())
    }

    @Test
    fun syncCursorSkipsInstrumentalRows() {
        val lines = WordSplitter.splitLines("hi\n...\n•••\nyo")
        assertTrue(lines[1].instrumental && lines[2].instrumental && !lines[0].instrumental)
        assertEquals(2, SyncButtons.stepCount(lines, SyncMode.WORD))
        var s = SyncState(lines, 0)
        s = SyncButtons.next(SyncButtons.start(s, SyncMode.WORD, 100), SyncMode.WORD, 600)
        assertEquals(1, s.cursor)
        assertEquals(3, SyncButtons.lineOf(s.lines, SyncMode.WORD, s.cursor))
        assertEquals(600L, s.lines[3].words[0].begin)
        assertNull(s.lines[1].words[0].begin)
        assertEquals(3, SyncButtons.lineOf(lines, SyncMode.LINE, 1))
        assertNull(SyncButtons.stepOf(lines, SyncMode.LINE, 1))
    }

    @Test
    fun validatorAndWriterIgnoreUntimedInstrumentalRows() {
        val lines = WordSplitter.splitLines("hi\n...\nyo").mapIndexed { i, l ->
            if (l.instrumental) l else l.copy(words = l.words.map { it.copy(begin = i * 1000L, end = i * 1000L + 500) })
        }
        assertTrue(TtmlValidator.validate(lines, SyncMode.WORD).isEmpty())
        val ttml = TtmlWriter.write(lines, SyncMode.WORD)!!
        assertFalse(ttml.contains("..."))
        val all = WordSplitter.splitLines("...")
        assertEquals(1, TtmlValidator.validate(all, SyncMode.WORD).size)
    }

    @Test
    fun autoInsertBreaksForGapsOfFiveSecondsOrMore() {
        fun line(text: String, b: Long, e: Long) = WordSplitter.splitLines(text)[0].let {
            it.copy(begin = b, end = e, words = it.words.map { w -> w.copy(begin = b, end = e) })
        }
        val lines = listOf(line("intro", 6000, 7000), line("close", 8000, 9000), line("solo", 15_000, 16_000))
        val out = InstrumentalBreaks.insert(lines, SyncMode.WORD)
        assertEquals(listOf("...", "intro", "close", "...", "solo"), out.map { it.text })
        assertEquals(0L, out[0].words[0].begin)
        assertEquals(6000L, out[0].words[0].end)
        assertEquals(9000L, out[3].begin)
        assertEquals(15_000L, out[3].end)
        assertEquals(out, InstrumentalBreaks.insert(out, SyncMode.WORD))
        assertEquals(lines.size + 0, InstrumentalBreaks.insert(lines, SyncMode.WORD, 100_000).size)
    }

    @Test
    fun autoInsertReusesAndTimesExistingUntimedBreak() {
        val timed = WordSplitter.splitLines("a").map { it.copy(words = it.words.map { w -> w.copy(begin = 0, end = 500) }) }
        val next = WordSplitter.splitLines("b").map { it.copy(words = it.words.map { w -> w.copy(begin = 8000, end = 9000) }) }
        val out = InstrumentalBreaks.insert(timed + WordSplitter.splitLines("...") + next, SyncMode.WORD)
        assertEquals(3, out.size)
        assertEquals(500L, out[1].words[0].begin)
        assertEquals(8000L, out[1].words[0].end)
    }

    @Test
    fun autoSegmentPreservesSpacesAndSections() {
        val base = WordSplitter.splitLines("[Verse]\nbeautiful sunshine\n[Chorus]\nhello world")
        val out = WordSplitter.autoSegment(base)
        assertEquals(listOf("Verse", "Chorus"), out.mapNotNull { it.section })
        assertEquals(base.map { it.text }, out.map { it.text })
        assertEquals(listOf("beau", "ti", "ful", "sun", "shine"), out[0].words.map { it.text })
        val spaces = out[0].words.map { it.spaceAfter }
        assertEquals(listOf(false, false, true, false, true), spaces)
        // a second pass changes nothing
        assertEquals(out, WordSplitter.autoSegment(out))
    }

    @Test
    fun autoSegmentSingleLineAndSkipsInstrumental() {
        val base = WordSplitter.splitLines("music box\n...\nmusic box")
        val out = WordSplitter.autoSegment(base, 2)
        assertEquals(base[0], out[0])
        assertEquals(base[1], out[1])
        assertEquals(listOf("mu", "sic", "box"), out[2].words.map { it.text })
        assertEquals(base[1], WordSplitter.autoSegment(base)[1])
    }

    @Test
    fun segmentationHandlesThaiCjkAndKeepsAllCharacters() {
        for (text in listOf("สวัสดีครับ", "我爱你中国", "こんにちは", "don't-stop", "Hello,")) {
            val pieces = WordSplitter.segmentText(text)
            assertEquals(text, pieces.joinToString(""))
            assertTrue(pieces.none { it.isEmpty() })
        }
        assertEquals(listOf("pock", "et"), WordSplitter.segmentText("pocket"))
        assertEquals(listOf("love"), WordSplitter.segmentText("love"))
        assertEquals(listOf("star-", "light"), WordSplitter.segmentText("star-light"))
    }

    @Test
    fun segmentingTimedWordSplitsTimingProportionally() {
        val out = WordSplitter.segmentWords(listOf(EditorWord("sunshine", 1000, 2000, spaceAfter = true)))
        assertEquals(listOf("sun", "shine"), out.map { it.text })
        assertEquals(1000L, out[0].begin)
        assertEquals(out[0].end, out[1].begin)
        assertEquals(2000L, out[1].end)
        assertTrue(out[1].spaceAfter && !out[0].spaceAfter)
    }

    @Test
    fun writerRefusesUnsyncedLyrics() {
        assertNull(TtmlWriter.write(WordSplitter.splitLines("a b"), SyncMode.WORD))
    }

    @Test
    fun submissionPostsJsonPayload() {
        var request = ""
        java.net.ServerSocket(0).use { server ->
            val thread = Thread {
                server.accept().use { s ->
                    val input = s.getInputStream()
                    val buf = StringBuilder()
                    val bytes = ByteArray(8192)
                    while (!buf.contains("\"ttml\"") || !buf.trimEnd().endsWith("}")) {
                        val n = input.read(bytes)
                        if (n < 0) break
                        buf.append(String(bytes, 0, n))
                    }
                    request = buf.toString()
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }.also { it.start() }
            val result = LyricsSubmissionClient("http://127.0.0.1:${server.localPort}/api/submit")
                .submit("Artist", "Title", "ISRC1", "mk", "<tt/>")
            thread.join()
            assertEquals(SubmissionResult.Success, result)
        }
        assertTrue(request.startsWith("POST /api/submit"))
        val json = JSONObject(request.substring(request.indexOf('{')))
        assertEquals("Artist", json.getString("artist"))
        assertEquals("ISRC1", json.getString("isrc"))
        assertEquals("mk", json.getString("maker"))
        assertFalse(json.has("uploader") || json.has("submitter"))
        assertEquals("<tt/>", json.getString("ttml"))
        assertEquals(
            "https://siw-hp-notebook.tail65dc05.ts.net/api/submit", LyricsSubmissionClient.SUBMIT_URL
        )
    }

    @Test
    fun submissionReportsServerErrors() {
        java.net.ServerSocket(0).use { server ->
            val thread = Thread {
                server.accept().use { s ->
                    s.getInputStream().read(ByteArray(8192))
                    s.getOutputStream().write("HTTP/1.1 500 Oops\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
            }.also { it.start() }
            val result = LyricsSubmissionClient("http://127.0.0.1:${server.localPort}/x")
                .submit("A", "T", null, null, "<tt/>")
            thread.join()
            assertNotNull(result as? SubmissionResult.Failure)
        }
    }

    @Test
    fun parenthesesAreExtractedIntoBgLinesBelowMain() {
        val lines = WordSplitter.splitLines("[Verse]\nI'm listening to your voice (dancing through it all)")
        assertEquals(2, lines.size)
        assertEquals("I'm listening to your voice", lines[0].text)
        assertFalse(lines[0].background)
        assertEquals("Verse", lines[0].section)
        assertEquals("dancing through it all", lines[1].text)
        assertTrue(lines[1].background)
        assertNull(lines[1].section)
    }

    @Test
    fun multipleAndInlineParenthesesBecomeOrderedBgLines() {
        val lines = WordSplitter.splitLines("hold (oh) me (yeah yeah) tight")
        assertEquals(listOf("hold me tight", "oh", "yeah yeah"), lines.map { it.text })
        assertEquals(listOf(false, true, true), lines.map { it.background })
        val whole = WordSplitter.splitLines("(ooh)")
        assertEquals(1, whole.size)
        assertTrue(whole[0].background)
        assertEquals("ooh", whole[0].text)
        assertEquals("unclosed (paren", WordSplitter.splitLines("unclosed (paren")[0].text)
    }

    @Test
    fun parentParagraphEnclosesEarlyAndTrailingBgSpans() {
        val main = EditorLine(listOf(EditorWord("main", 2000, 3000)))
        val early = EditorLine(listOf(EditorWord("ooh", 1000, 1800)), background = true)
        val trailing = EditorLine(listOf(EditorWord("yeah", 3500, 4500)), background = true)
        val ttml = TtmlWriter.write(listOf(main, early, trailing), SyncMode.WORD)!!
        assertTrue(ttml.contains("<p begin=\"00:01.000\" end=\"00:04.500\""))
        assertTrue(ttml.contains("<span ttm:role=\"x-bg\" ttm:agent=\"v1\" begin=\"00:01.000\" end=\"00:01.800\">"))
        val parsed = parseTtml(null, ttml) as SemanticLyrics.SyncedLyrics
        val bgs = parsed.text.filter { it.speaker?.isBackground == true }
        assertEquals(listOf(1000uL, 3500uL), bgs.map { it.start })
        assertTrue(bgs.all { it.backgroundGroupStart == 2000uL })
    }

    @Test
    fun clearLineTimingResetsOnlyTargetLine() {
        val lines = listOf(
            EditorLine(listOf(EditorWord("a", 0, 100), EditorWord("b", 100, 200)), begin = 0, end = 200, section = "Verse", agent = 2),
            EditorLine(listOf(EditorWord("c", 300, 400)), background = true, begin = 300, end = 400)
        )
        val out = TapSync.clearLineTiming(lines, 0)
        assertEquals(listOf("a", "b"), out[0].words.map { it.text })
        assertTrue(out[0].words.all { it.begin == null && it.end == null })
        assertNull(out[0].begin)
        assertNull(out[0].end)
        assertEquals("Verse", out[0].section)
        assertEquals(2, out[0].agent)
        assertEquals(lines[1], out[1])
    }

    @Test
    fun clearAllTimingsKeepsStructureAndIsUndoable() {
        val lines = listOf(
            EditorLine(listOf(EditorWord("a", 0, 100, spaceAfter = false), EditorWord("b", 100, 200)), begin = 0, end = 200, section = "Chorus", agent = 2),
            EditorLine(listOf(EditorWord("c", 300, 400)), background = true, begin = 300, end = 400)
        )
        val out = TapSync.clearAllTimings(lines)
        assertTrue(out.all { l -> l.begin == null && l.end == null && l.words.all { it.begin == null && it.end == null } })
        assertEquals(lines.map { it.text }, out.map { it.text })
        assertEquals(listOf("Chorus", null), out.map { it.section })
        assertEquals(listOf(2, 1), out.map { it.agent })
        assertEquals(listOf(false, true), out.map { it.background })
        assertFalse(out[0].words[0].spaceAfter)
        val history = SyncHistory()
        history.push(SyncState(lines, 1))
        assertEquals(lines, history.pop()!!.lines)
    }

    @Test
    fun hyphensStayAttachedToPrecedingPiece() {
        fun seg(s: String) = WordSplitter.segmentWords(WordSplitter.splitWords(s)).map { it.text }
        assertEquals(listOf("24-", "7"), seg("24-7"))
        assertEquals(listOf("la-", "la-", "la"), seg("la-la-la"))
        assertEquals(listOf("word-"), seg("word-"))
        assertTrue(seg("self-control").first() == "self-")
        val spaced = WordSplitter.splitWords("word - next")
        assertEquals(listOf("word-", "next"), spaced.map { it.text })
        assertTrue(spaced[0].spaceAfter)
    }

    @Test
    fun splitIntoWordsKeepsAndDistributesTimingFromImportedLrcLine() {
        val lrc = listOf(
            EditorLine(WordSplitter.splitWords("hello big world"), begin = 1000, end = 2600),
            EditorLine(WordSplitter.splitWords("next line"), begin = 3000)
        )
        val out = WordSplitter.splitLinesKeepingTiming("hello big world\nnext line", lrc)
        assertEquals(listOf("hello", "big", "world"), out[0].words.map { it.text })
        assertEquals(1000L, out[0].words.first().begin)
        assertEquals(2600L, out[0].words.last().end)
        assertTrue(out[0].words.all { it.begin != null && it.end != null })
        assertEquals(out[0].words[0].end, out[0].words[1].begin)
        assertEquals(1000L, out[0].begin)
        assertEquals(3000L, out[1].words.first().begin)
        assertNotNull(out[1].words.last().end)
    }

    @Test
    fun splitIntoWordsKeepsWordTimingsAndFallsBackToPosition() {
        val timed = listOf(
            EditorLine(listOf(EditorWord("one", 0, 400), EditorWord("two", 400, 900)), agent = 2)
        )
        val same = WordSplitter.splitLinesKeepingTiming("one two", timed)
        assertEquals(listOf(0L to 400L, 400L to 900L), same[0].words.map { it.begin!! to it.end!! })
        assertEquals(2, same[0].agent)
        val edited = WordSplitter.splitLinesKeepingTiming("one two three", timed)
        assertEquals(0L, edited[0].words.first().begin)
        assertEquals(900L, edited[0].words.last().end)
        assertNull(WordSplitter.splitLinesKeepingTiming("brand new", emptyList())[0].words[0].begin)
    }

    @Test
    fun autoSegmentPreservesWordAndLineTimings() {
        val lines = listOf(
            EditorLine(listOf(EditorWord("beautiful", 1000, 1900)), begin = 1000, end = 1900),
            EditorLine(WordSplitter.splitWords("la la"), begin = 3000, end = 3500),
            EditorLine(WordSplitter.splitWords("plain"))
        )
        for (out in listOf(
            WordSplitter.autoSegment(lines),
            lines.indices.fold(lines) { acc, i -> WordSplitter.autoSegment(acc, i) }
        )) {
            val w0 = out[0].words
            assertTrue(w0.size > 1)
            assertEquals("beautiful", w0.joinToString("") { it.text })
            assertEquals(1000L, w0.first().begin)
            assertEquals(1900L, w0.last().end)
            assertTrue(w0.zipWithNext().all { (a, b) -> a.end == b.begin })
            val w1 = out[1].words
            assertEquals(3000L, w1.first().begin)
            assertEquals(3500L, w1.last().end)
            assertEquals(3500L, out[1].end)
            assertNull(out[2].words[0].begin)
        }
        assertEquals(lines[0], WordSplitter.autoSegment(lines, 1)[0])
    }
}
