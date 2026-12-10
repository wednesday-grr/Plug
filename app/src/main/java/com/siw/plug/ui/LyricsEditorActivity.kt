/*
 *     Copyright (C) 2026 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 */

package com.siw.plug.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.os.BundleCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import androidx.preference.PreferenceManager
import com.google.common.util.concurrent.ListenableFuture
import com.siw.plug.R
import com.siw.plug.logic.PlugPlaybackService
import com.siw.plug.logic.lyricseditor.BatchTiming
import com.siw.plug.logic.lyricseditor.EditorLine
import com.siw.plug.logic.lyricseditor.InstrumentalBreaks
import com.siw.plug.logic.lyricseditor.LyricsImporter
import com.siw.plug.logic.lyricseditor.LyricsSubmissionClient
import com.siw.plug.logic.lyricseditor.SectionTiming
import com.siw.plug.logic.lyricseditor.SubmissionResult
import com.siw.plug.logic.lyricseditor.SyncButtons
import com.siw.plug.logic.lyricseditor.SyncHistory
import com.siw.plug.logic.lyricseditor.SyncMode
import com.siw.plug.logic.lyricseditor.SyncState
import com.siw.plug.logic.lyricseditor.TapSync
import com.siw.plug.logic.lyricseditor.TtmlValidator
import com.siw.plug.logic.lyricseditor.TtmlWriter
import com.siw.plug.logic.lyricseditor.ValidationIssue
import com.siw.plug.logic.lyricseditor.WordSplitter
import com.siw.plug.logic.utils.SemanticLyrics
import com.siw.plug.logic.utils.parseTtml
import com.siw.plug.ui.components.NewLyricsView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Touch-first TTML editor locked to the currently playing track. */
class LyricsEditorActivity : BaseComposeActivity() {
    companion object {
        fun start(context: Context) =
            context.startActivity(Intent(context, LyricsEditorActivity::class.java))

        private val SPEEDS = listOf(0.5f, 0.75f, 1f)
        private const val NUDGE_MS = 50L
        private val SECTION_PRESETS = listOf("Intro", "Verse", "Pre-Chorus", "Chorus", "Bridge", "Outro")
    }

    private var controller by mutableStateOf<MediaController?>(null)
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var originalSpeed = 1f
    private var artist by mutableStateOf("")
    private var title by mutableStateOf("")
    private var isrc by mutableStateOf<String?>(null)
    private var lines by mutableStateOf<List<EditorLine>>(emptyList())
    private var rawText by mutableStateOf("")
    private var syncMode by mutableStateOf(SyncMode.WORD)
    private var cursor by mutableIntStateOf(0)
    private var loading by mutableStateOf(true)
    private var speed by mutableStateOf(1f)
    private var tab by mutableIntStateOf(0)
    private var selectedWord by mutableStateOf<Pair<Int, Int>?>(null)
    private var syncSel by mutableStateOf<Pair<Int, Int>?>(null)
    private var sectionDialogLine by mutableStateOf<Int?>(null)
    private var sectionClipboard by mutableStateOf<SectionTiming?>(null)
    private var showTools by mutableStateOf(false)
    private var maker by mutableStateOf("")
    private var submitting by mutableStateOf(false)
    private var status by mutableStateOf<String?>(null)
    private val positionMs = mutableLongStateOf(0L)
    private val durationMs = mutableLongStateOf(0L)
    private val playing = mutableStateOf(false)
    private val history = SyncHistory()

    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        maker = prefs.getString("lyrics_maker", "").orEmpty()
        setContent { PlugTheme { EditorScreen() } }
        connect()
    }

    override fun onStart() {
        super.onStart()
        controller?.let(::setEditorMode)
    }

    override fun onStop() {
        controller?.let { c ->
            c.sendCustomCommand(editorModeCommand(false), Bundle.EMPTY)
            c.setPlaybackSpeed(originalSpeed)
        }
        super.onStop()
    }

    private fun editorModeCommand(active: Boolean) =
        SessionCommand(PlugPlaybackService.SERVICE_EDITOR_MODE, Bundle().apply { putBoolean("active", active) })

    private fun setEditorMode(c: MediaController) {
        c.sendCustomCommand(editorModeCommand(true), Bundle.EMPTY)
        c.setPlaybackSpeed(speed)
    }

    override fun onDestroy() {
        controller?.let {
            it.sendCustomCommand(editorModeCommand(false), Bundle.EMPTY)
            it.setPlaybackSpeed(originalSpeed)
            it.release()
        }
        controllerFuture?.cancel(false)
        super.onDestroy()
    }

    private fun connect() {
        val token = SessionToken(this, ComponentName(this, PlugPlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val c = try {
                future.get()
            } catch (e: Exception) {
                loading = false
                return@addListener
            }
            if (isDestroyed) {
                c.release()
                return@addListener
            }
            controller = c
            originalSpeed = c.playbackParameters.speed
            speed = originalSpeed.takeIf { it in SPEEDS } ?: 1f
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) setEditorMode(c)
            val item = c.currentMediaItem
            artist = item?.mediaMetadata?.artist?.toString().orEmpty()
            title = item?.mediaMetadata?.title?.toString().orEmpty()
            isrc = extractIsrc(c)
            lifecycleScope.launch {
                val lyrics = try {
                    val result = c.sendCustomCommand(
                        SessionCommand(PlugPlaybackService.SERVICE_GET_LYRICS, Bundle.EMPTY), Bundle.EMPTY
                    ).await()
                    BundleCompat.getParcelable(result.extras, "lyrics", SemanticLyrics::class.java)
                } catch (e: Exception) {
                    null
                }
                lines = LyricsImporter.from(lyrics)
                rawText = linesToText(lines)
                loading = false
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun extractIsrc(c: MediaController): String? {
        val group = c.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
            ?: return null
        val metadata = (0 until group.length).firstOrNull { group.isTrackSelected(it) }
            ?.let { group.getTrackFormat(it).metadata } ?: return null
        for (i in 0 until metadata.length()) {
            when (val entry = metadata[i]) {
                is TextInformationFrame -> if (entry.id == "TSRC")
                    entry.values.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
                is VorbisComment -> if (entry.key.equals("ISRC", ignoreCase = true))
                    entry.value.trim().takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        return null
    }

    private fun linesToText(list: List<EditorLine>) = list.joinToString("\n") { l ->
        val body = if (l.background) "(${l.text})" else l.text
        if (l.section != null) "[${l.section}]\n$body" else body
    }

    private fun totalSteps() = SyncButtons.stepCount(lines, syncMode)

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun EditorScreen() {
        val c = controller
        LaunchedEffect(c) {
            while (c != null) {
                positionMs.longValue = c.currentPosition
                durationMs.longValue = c.duration.takeIf { it > 0 } ?: 0L
                playing.value = c.isPlaying
                delay(40)
            }
        }
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Edit Lyrics")
                            if (title.isNotEmpty()) Text(
                                "$artist – $title", style = MaterialTheme.typography.bodySmall, maxLines = 1
                            )
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = { finish() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                )
            },
            contentWindowInsets = WindowInsets.safeDrawing
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                TabRow(selectedTabIndex = tab) {
                    listOf("Prepare", "Sync", "Preview").forEachIndexed { i, label ->
                        Tab(selected = tab == i, onClick = { tab = i; history.clear() }, text = { Text(label) })
                    }
                }
                when {
                    loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                    c == null -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                        Text("Start playing a track first", modifier = Modifier.padding(24.dp))
                    }
                    tab == 0 -> PrepareTab()
                    tab == 1 -> SyncTab(c)
                    else -> PreviewTab(c)
                }
            }
        }
        sectionDialogLine?.let { SectionDialog(it) }
        if (showTools) ToolsSheet()
    }

    // ---------------------------------------------------------------- Prepare

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun PrepareTab() {
        LazyColumn(
            Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                OutlinedTextField(
                    value = rawText, onValueChange = { rawText = it },
                    label = { Text("Lyrics (one line per row, (brackets) = background, [Verse] = section)") },
                    modifier = Modifier.fillMaxWidth(), minLines = 5, maxLines = 12
                )
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    lines = WordSplitter.splitLinesKeepingTiming(rawText, lines)
                    selectedWord = null
                    syncSel = null
                    cursor = 0
                    history.clear()
                }, modifier = Modifier.fillMaxWidth()) { Text("Split text into words (keeps timing)") }
                OutlinedButton(
                    enabled = lines.isNotEmpty(),
                    onClick = {
                        lines = WordSplitter.autoSegment(lines)
                        selectedWord = null
                        history.clear()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Auto-segment all lines (words & syllables)") }
                Text(
                    "Auto-segment keeps your spaces, sections and agents. Thai and CJK use dictionary " +
                        "boundaries, Latin words are split into syllables. Tap a word to split it between " +
                        "letters, merge it, or edit its text. Tap ␣ / | between words to toggle the space.",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp)
                )
            }
            itemsIndexed(lines) { li, line ->
                val bgOwner = if (line.background) lines.subList(0, li).indexOfLast { !it.background && !it.instrumental } else -1
                Card(Modifier.fillMaxWidth().padding(start = if (bgOwner >= 0) 28.dp else 0.dp)) {
                    Column(Modifier.padding(8.dp)) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                if (bgOwner >= 0) "↳ ${li + 1}" else "${li + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                modifier = Modifier.padding(top = 12.dp)
                            )
                            AssistChip(
                                onClick = { sectionDialogLine = li },
                                label = { Text(line.section?.let { "[$it]" } ?: "+ Section") }
                            )
                            if (!line.instrumental) AssistChip(
                                onClick = {
                                    lines = WordSplitter.autoSegment(lines, li)
                                    selectedWord = null
                                },
                                label = { Text("Segment") }
                            )
                            FilterChip(
                                selected = line.agent == 2,
                                onClick = { lines = TapSync.setAgent(lines, li, if (line.agent == 2) 1 else 2) },
                                label = { Text("Performer ${line.agent}") }
                            )
                            FilterChip(
                                selected = line.background,
                                onClick = { lines = TapSync.toggleBackground(lines, li) },
                                label = { Text(if (bgOwner >= 0) "BG Lyrics of line ${bgOwner + 1}" else "BG Lyrics") }
                            )
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            line.words.forEachIndexed { wi, w ->
                                FilterChip(
                                    selected = selectedWord == li to wi,
                                    onClick = {
                                        selectedWord = if (selectedWord == li to wi) null else li to wi
                                    },
                                    label = { Text(w.text) }
                                )
                                if (wi != line.words.lastIndex) Text(
                                    if (w.spaceAfter) "␣" else "|",
                                    modifier = Modifier.clickable {
                                        lines = TapSync.setSpaceAfter(lines, li, wi, !w.spaceAfter)
                                    }.padding(horizontal = 6.dp, vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                )
                            }
                        }
                        if (selectedWord?.first == li) WordEditor(li, selectedWord!!.second)
                    }
                }
            }
        }
    }

    @Composable
    private fun WordEditor(li: Int, wi: Int) {
        val word = lines.getOrNull(li)?.words?.getOrNull(wi) ?: return
        var text by remember(li, wi, word.text) { mutableStateOf(word.text) }
        fun update(words: List<com.siw.plug.logic.lyricseditor.EditorWord>, select: Int?) {
            lines = lines.mapIndexed { i, l -> if (i == li) l.copy(words = words) else l }
            selectedWord = select?.let { li to it }
        }
        Column(Modifier.padding(top = 8.dp)) {
            Text("Tap between letters to split", style = MaterialTheme.typography.labelSmall)
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                word.text.forEachIndexed { i, ch ->
                    if (i > 0) Box(
                        Modifier.width(24.dp).height(44.dp)
                            .clickable { update(WordSplitter.splitAt(lines[li].words, wi, i), wi + 1) },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.width(2.dp).height(26.dp).background(MaterialTheme.colorScheme.primary))
                    }
                    Text(ch.toString(), fontSize = 24.sp)
                }
            }
            OutlinedTextField(
                value = text, onValueChange = { text = it }, singleLine = true,
                label = { Text("Word (space = split)") }, modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { update(WordSplitter.replace(lines[li].words, wi, text), null) }) { Text("Apply") }
                TextButton(
                    enabled = wi < lines[li].words.lastIndex,
                    onClick = { update(WordSplitter.merge(lines[li].words, wi), wi) }
                ) { Text("Merge next") }
                TextButton(
                    enabled = wi > 0,
                    onClick = { update(WordSplitter.merge(lines[li].words, wi - 1), wi - 1) }
                ) { Text("Merge prev") }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun SectionDialog(li: Int) {
        var text by remember(li) { mutableStateOf(lines.getOrNull(li)?.section.orEmpty()) }
        AlertDialog(
            onDismissRequest = { sectionDialogLine = null },
            title = { Text("Section header") },
            text = {
                Column {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        SECTION_PRESETS.forEach { p -> AssistChip(onClick = { text = p }, label = { Text(p) }) }
                    }
                    OutlinedTextField(
                        value = text, onValueChange = { text = it }, singleLine = true,
                        label = { Text("Custom name") }, modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    lines = TapSync.setSection(lines, li, text)
                    sectionDialogLine = null
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = {
                    lines = TapSync.setSection(lines, li, null)
                    sectionDialogLine = null
                }) { Text("Remove") }
            }
        )
    }

    // ------------------------------------------------------------------- Sync

    private fun badge(begin: Long?, end: Long?) = "[${begin ?: "—"} → ${end ?: "…"}]"

    private fun selectWord(li: Int, wi: Int) {
        val step = if (wi >= 0) TapSync.flatWords(lines).indexOf(li to wi)
        else SyncButtons.stepOf(lines, SyncMode.LINE, li) ?: -1
        if (step < 0) return
        syncSel = li to wi
        cursor = step
    }

    @OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
    @Composable
    private fun SyncTab(c: MediaController) {
        val flat = TapSync.flatWords(lines)
        val cursorLine = SyncButtons.lineOf(lines, syncMode, cursor) ?: lines.lastIndex
        val sections = BatchTiming.sections(lines)
        val showHeaders = sections.size > 1 || lines.firstOrNull()?.section != null
        val listState = rememberLazyListState()
        LaunchedEffect(cursorLine) {
            if (cursorLine >= 0) listState.animateScrollToItem((cursorLine - 1).coerceAtLeast(0))
        }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(syncMode == SyncMode.WORD, { syncMode = SyncMode.WORD; cursor = 0; syncSel = null; history.clear() }, { Text("Word") })
                FilterChip(syncMode == SyncMode.LINE, { syncMode = SyncMode.LINE; cursor = 0; syncSel = null; history.clear() }, { Text("Line") })
                Spacer(Modifier.weight(1f))
                SPEEDS.forEach { s ->
                    FilterChip(speed == s, { speed = s; c.setPlaybackSpeed(s) }, { Text("${s}x") })
                }
            }
            Row(
                Modifier.padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    enabled = lines.isNotEmpty(), onClick = ::clearSelectedLine,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                ) { Text("Clear Line", fontSize = 12.sp) }
                Text(
                    "Line ${cursorLine.coerceAtLeast(0) + 1}".let { if (syncSel != null) "Line ${syncSel!!.first + 1}" else it },
                    style = MaterialTheme.typography.labelSmall
                )
            }
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp)
            ) {
                itemsIndexed(lines) { li, line ->
                    val range = sections.firstOrNull { it.second.first == li }
                    if (showHeaders && range != null) SectionHeader(li, range.first, range.second, c)
                    if (line.instrumental) {
                        val b = line.begin ?: line.words.firstOrNull()?.begin
                        val e = line.end ?: line.words.lastOrNull()?.end
                        Text(
                            "♪ ${line.text}  ${if (b != null) badge(b, e) else ""}  · skipped",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                            modifier = Modifier.padding(vertical = 6.dp, horizontal = 8.dp)
                        )
                        return@itemsIndexed
                    }
                    val isCurrent = li == cursorLine
                    val bgOwner = if (line.background) lines.subList(0, li).indexOfLast { !it.background && !it.instrumental } else -1
                    Column(
                        Modifier.fillMaxWidth().padding(start = if (bgOwner >= 0) 28.dp else 0.dp, top = 4.dp, bottom = 4.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (isCurrent) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                            .combinedClickable(
                                onClick = { SyncButtons.stepOf(lines, syncMode, li)?.let { cursor = it } },
                                onLongClick = { lines = TapSync.toggleBackground(lines, li) }
                            ).padding(8.dp)
                    ) {
                        if (line.background || line.agent == 2) Text(
                            listOfNotNull(
                                if (line.agent == 2) "Performer 2" else null,
                                if (line.background) (if (bgOwner >= 0) "↳ BG Lyrics of line ${bgOwner + 1}" else "BG Lyrics") else null
                            )
                                .joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            line.words.forEachIndexed { wi, w ->
                                val isCursor = syncMode == SyncMode.WORD && flat.getOrNull(cursor) == li to wi
                                val synced = if (syncMode == SyncMode.WORD) w.begin != null else line.begin != null
                                val selected = syncMode == SyncMode.WORD && syncSel == li to wi
                                Column(
                                    Modifier.clip(RoundedCornerShape(8.dp))
                                        .background(
                                            if (selected) MaterialTheme.colorScheme.tertiaryContainer else Color.Transparent
                                        )
                                        .clickable(enabled = syncMode == SyncMode.WORD) { selectWord(li, wi) }
                                        .padding(horizontal = 3.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Text(
                                        w.text,
                                        fontSize = if (line.background) 16.sp else 20.sp,
                                        fontWeight = if (isCursor) FontWeight.Bold else FontWeight.Normal,
                                        color = when {
                                            isCursor -> MaterialTheme.colorScheme.primary
                                            synced -> MaterialTheme.colorScheme.onSurface
                                            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                        }
                                    )
                                    if (syncMode == SyncMode.WORD) Text(
                                        badge(w.begin, w.end), fontSize = 9.sp,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                    )
                                }
                            }
                        }
                        if (syncMode == SyncMode.LINE) Text(
                            badge(line.begin, line.end), fontSize = 10.sp,
                            modifier = Modifier.clickable { selectWord(li, -1) }.padding(top = 2.dp),
                            color = if (syncSel == li to -1) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                }
            }
            if (syncSel != null) TimeEditor(c)
            PlayerBar(c)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = { stepBack() }) {
                    Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Undo step")
                }
                OutlinedButton(onClick = { nudge(-NUDGE_MS) }, modifier = Modifier.weight(1f)) { Text("−50 ms") }
                OutlinedButton(onClick = { nudge(NUDGE_MS) }, modifier = Modifier.weight(1f)) { Text("+50 ms") }
            }
            val done = cursor >= totalSteps()
            Row(
                Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SyncButton("Start Word", !done, Modifier.weight(1f), MaterialTheme.colorScheme.primary) {
                    syncAction(c, SyncButtons::start)
                }
                SyncButton("Next Word", !done, Modifier.weight(1f), MaterialTheme.colorScheme.tertiary) {
                    syncAction(c, SyncButtons::next)
                }
                SyncButton("End Word", !done, Modifier.weight(1f), MaterialTheme.colorScheme.secondary) {
                    syncAction(c, SyncButtons::end)
                }
            }
        }
    }

    @Composable
    private fun SyncButton(
        label: String, enabled: Boolean, modifier: Modifier, color: Color, onClick: () -> Unit
    ) {
        Button(
            onClick = onClick, enabled = enabled, modifier = modifier.height(88.dp),
            shape = RoundedCornerShape(20.dp), contentPadding = PaddingValues(4.dp),
            colors = ButtonDefaults.buttonColors(containerColor = color)
        ) {
            Text(label, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        }
    }

    @Composable
    private fun SectionHeader(li: Int, name: String?, range: IntRange, c: MediaController) {
        var menu by remember { mutableStateOf(false) }
        Box {
            Text(
                "[${name ?: "Untitled"}]  ⋮ long-press",
                style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp)
                    .combinedClickable(onClick = {}, onLongClick = { menu = true })
            )
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Copy timings") }, onClick = {
                    menu = false
                    val copied = BatchTiming.copy(lines, range)
                    if (copied == null) toast("Sync this section first") else {
                        sectionClipboard = copied
                        toast("Copied ${range.count()} line(s)")
                    }
                })
                DropdownMenuItem(
                    text = { Text("Paste timings here (at playhead)") },
                    enabled = sectionClipboard != null,
                    onClick = {
                        menu = false
                        val clip = sectionClipboard ?: return@DropdownMenuItem
                        val pasted = BatchTiming.paste(lines, range, clip, c.currentPosition)
                        if (pasted == null) toast("This section needs ${clip.lines.size} lines") else {
                            lines = pasted
                            toast("Timings pasted")
                        }
                    }
                )
            }
        }
        if (li < 0) Spacer(Modifier.height(0.dp))
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    @Composable
    private fun TimeEditor(c: MediaController) {
        val (li, wi) = syncSel ?: return
        val line = lines.getOrNull(li) ?: return
        val word = if (wi >= 0) line.words.getOrNull(wi) else null
        if (wi >= 0 && word == null) return
        val begin = word?.begin ?: if (wi < 0) line.begin else null
        val end = word?.end ?: if (wi < 0) line.end else null
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (word != null) "\"${word.text}\"" else "Line ${li + 1}",
                        style = MaterialTheme.typography.labelLarge
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { syncSel = null }) { Text("Close") }
                }
                TimeRow("Start", begin, false, c)
                TimeRow("End", end, true, c)
            }
        }
    }

    @Composable
    private fun TimeRow(label: String, value: Long?, isEnd: Boolean, c: MediaController) {
        Text("$label ${value ?: "—"} ms", style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            listOf(-50L, -10L, 10L, 50L).forEach { d ->
                TextButton(
                    onClick = { adjust(isEnd, d, null) }, modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(0.dp)
                ) { Text(if (d > 0) "+$d" else "−${-d}", fontSize = 13.sp) }
            }
            OutlinedButton(
                onClick = { adjust(isEnd, 0, c.currentPosition) }, modifier = Modifier.weight(1.4f),
                contentPadding = PaddingValues(0.dp)
            ) { Text("Snap", fontSize = 13.sp) }
        }
    }

    /** Moves the selected word/line start or end by [delta], or snaps it to [snapTo] (the playhead). */
    private fun adjust(isEnd: Boolean, delta: Long, snapTo: Long?) {
        val before = lines
        adjustTimes(isEnd, delta, snapTo)
        if (lines != before) history.push(SyncState(before, cursor))
    }

    private fun adjustTimes(isEnd: Boolean, delta: Long, snapTo: Long?) {
        val (li, wi) = syncSel ?: return
        if (wi >= 0 && syncMode == SyncMode.WORD) {
            val fi = TapSync.flatWords(lines).indexOf(li to wi)
            val w = lines.getOrNull(li)?.words?.getOrNull(wi) ?: return
            lines = if (!isEnd) {
                val cur = w.begin
                when {
                    cur == null -> TapSync.setWordTimes(lines, fi, snapTo ?: return, w.end)
                    else -> TapSync.nudgeWord(lines, fi, if (snapTo != null) snapTo - cur else delta)
                }
            } else {
                val target = snapTo ?: ((w.end ?: w.begin ?: return) + delta)
                TapSync.setWordTimes(lines, fi, w.begin, target)
            }
        } else {
            val l = lines.getOrNull(li) ?: return
            lines = if (!isEnd) {
                val cur = l.begin
                if (cur == null) TapSync.setLineTimes(lines, li, snapTo ?: return, l.end)
                else TapSync.nudgeLine(lines, li, if (snapTo != null) snapTo - cur else delta)
            } else {
                val target = snapTo ?: ((l.end ?: l.begin ?: return) + delta)
                TapSync.setLineTimes(lines, li, l.begin, target)
            }
        }
    }

    private fun syncAction(c: MediaController, action: (SyncState, SyncMode, Long) -> SyncState) {
        val before = SyncState(lines, cursor)
        val after = action(before, syncMode, c.currentPosition.coerceAtLeast(0L))
        if (after == before) return
        history.push(before)
        lines = after.lines
        cursor = after.cursor
    }

    /** Clear Line: resets the selected (else current) line to untimed; recoverable with Undo Step. */
    private fun clearSelectedLine() {
        val li = syncSel?.first ?: SyncButtons.lineOf(lines, syncMode, cursor) ?: lines.lastIndex
        if (li !in lines.indices) return
        val after = TapSync.clearLineTiming(lines, li)
        if (after == lines) return
        history.push(SyncState(lines, cursor))
        val firstStep = if (syncMode == SyncMode.WORD)
            TapSync.flatWords(lines).indexOfFirst { it.first == li }
        else TapSync.lineSteps(lines).indexOf(li)
        lines = after
        if (firstStep >= 0) cursor = minOf(cursor, firstStep)
        syncSel = null
    }

    private fun clearAllTimings() {
        val after = TapSync.clearAllTimings(lines)
        if (after == lines) return
        history.push(SyncState(lines, cursor))
        lines = after
        cursor = 0
        syncSel = null
        selectedWord = null
    }

    /** Undo Step: reverts the last sync action (including its cursor move). */
    private fun stepBack() {
        val previous = history.pop()
        if (previous == null) {
            toast("Nothing to undo")
            return
        }
        lines = previous.lines
        cursor = previous.cursor
    }

    /** Nudges the start of the step being timed: the cursor step if already started, else the previous one. */
    private fun nudge(deltaMs: Long) {
        val target = if (hasStart(cursor)) cursor else cursor - 1
        if (target < 0) return
        val before = lines
        lines = if (syncMode == SyncMode.WORD) TapSync.nudgeWord(lines, target, deltaMs)
        else TapSync.lineSteps(lines).getOrNull(target)?.let { TapSync.nudgeLine(lines, it, deltaMs) } ?: lines
        if (lines != before) history.push(SyncState(before, cursor))
    }

    private fun hasStart(step: Int): Boolean =
        if (syncMode == SyncMode.WORD) TapSync.flatWords(lines).getOrNull(step)
            ?.let { (li, wi) -> lines[li].words[wi].begin != null } == true
        else TapSync.lineSteps(lines).getOrNull(step)?.let { lines[it].begin != null } == true

    @Composable
    private fun PlayerBar(c: MediaController) {
        val duration = durationMs.longValue.coerceAtLeast(1L)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { if (c.isPlaying) c.pause() else c.play() }) {
                Icon(
                    if (playing.value) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = "Play/Pause"
                )
            }
            Slider(
                value = positionMs.longValue.coerceIn(0L, duration).toFloat(),
                onValueChange = { positionMs.longValue = it.toLong(); c.seekTo(it.toLong()) },
                valueRange = 0f..duration.toFloat(), modifier = Modifier.weight(1f)
            )
            Text(
                TtmlWriter.formatTime(positionMs.longValue).substring(3, 9),
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(end = 12.dp)
            )
        }
    }

    // ---------------------------------------------------------------- Preview

    private fun jumpTo(issue: ValidationIssue) {
        tab = 1
        history.clear()
        if (syncMode == SyncMode.WORD) selectWord(issue.line, issue.word ?: 0)
        else selectWord(issue.line, -1)
    }

    @Composable
    private fun PreviewTab(c: MediaController) {
        val ttml = remember(lines, syncMode, title, artist) { TtmlWriter.write(lines, syncMode, title = title, artist = artist) }
        val issues = remember(lines, syncMode) { TtmlValidator.validate(lines, syncMode) }
        val parsed = remember(ttml) {
            ttml?.let { try { parseTtml(null, it) } catch (e: Exception) { null } }
        }
        val exportLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/ttml+xml")
        ) { uri: Uri? -> if (uri != null && ttml != null) export(uri, ttml) }
        val wide = LocalConfiguration.current.screenWidthDp >= 600
        val controls: @Composable () -> Unit = { PreviewControls(c, ttml, issues) { exportLauncher.launch("$artist - $title.ttml") } }
        if (wide) Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxSize()) { LivePreview(c, parsed) }
            Column(Modifier.weight(0.8f).verticalScroll(rememberScrollState())) { PlayerBar(c); controls() }
        } else Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) { LivePreview(c, parsed) }
            PlayerBar(c)
            Column(Modifier.heightIn(max = 300.dp).verticalScroll(rememberScrollState())) { controls() }
        }
    }

    @Composable
    private fun LivePreview(c: MediaController, parsed: SemanticLyrics?) {
        Box(Modifier.fillMaxSize().background(Color(0xFF121212))) {
            if (parsed == null) Text(
                "Finish syncing every word (or line) to see the live preview.",
                color = Color.White.copy(alpha = 0.7f), modifier = Modifier.padding(24.dp)
            ) else AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    val holder = FrameLayout(ctx)
                    LayoutInflater.from(ctx).inflate(R.layout.lyric_view_v2, holder, true)
                    val view = holder.findViewById<NewLyricsView>(R.id.lyric_view)
                    view.instance = object : NewLyricsView.Callbacks {
                        override fun getCurrentPosition() = c.currentPosition.coerceAtLeast(0L).toULong()
                        override fun isPlaying() = c.isPlaying
                        override fun speed() = c.playbackParameters.speed
                        override fun seekTo(positionMs: Long) {
                            c.seekTo(positionMs)
                            view.updateLyricPositionFromPlaybackPos()
                        }
                        override fun destroy() {}
                    }
                    view.updateTextColor(0x80FFFFFF.toInt(), 0xFFFFD54F.toInt(), 0xFFFFFFFF.toInt())
                    view.setCustomActiveColor(0xFFFFD54F.toInt())
                    val ticker = object : Runnable {
                        override fun run() {
                            view.updateLyricPositionFromPlaybackPos()
                            holder.postOnAnimation(this)
                        }
                    }
                    holder.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) {
                            holder.removeCallbacks(ticker)
                            holder.postOnAnimation(ticker)
                        }
                        override fun onViewDetachedFromWindow(v: View) { holder.removeCallbacks(ticker) }
                    })
                    holder
                },
                update = { holder ->
                    val view = holder.findViewById<NewLyricsView>(R.id.lyric_view)
                    if (holder.tag !== parsed) {
                        holder.tag = parsed
                        view.updateLyrics(parsed)
                        view.updateLyricPositionFromPlaybackPos()
                    }
                }
            )
        }
    }

    @Composable
    private fun PreviewControls(
        c: MediaController, ttml: String?, issues: List<ValidationIssue>, onExport: () -> Unit
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (issues.isEmpty()) Text("✓ Ready to submit", color = MaterialTheme.colorScheme.primary)
            else {
                Text("${issues.size} issue(s) found — tap to jump", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.labelLarge)
                issues.take(4).forEach { issue ->
                    Text(
                        issue.message, style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.fillMaxWidth().clickable { jumpTo(issue) }.padding(vertical = 4.dp)
                    )
                }
                if (issues.size > 4) Text("+${issues.size - 4} more", style = MaterialTheme.typography.bodySmall)
            }
            OutlinedTextField(
                value = maker, onValueChange = { maker = it }, singleLine = true,
                label = { Text("Maker (lyrics sync creator)") }, modifier = Modifier.fillMaxWidth()
            )
            status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { showTools = true }, modifier = Modifier.weight(1f)) { Text("Timing tools") }
                OutlinedButton(
                    enabled = ttml != null, onClick = onExport, modifier = Modifier.weight(1f)
                ) { Text("Export .ttml") }
            }
            Button(
                enabled = ttml != null && issues.isEmpty() && !submitting && artist.isNotBlank() && title.isNotBlank(),
                onClick = { submit(ttml!!) }, modifier = Modifier.fillMaxWidth()
            ) { Text(if (submitting) "Submitting…" else "Submit to Plug Community") }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun ToolsSheet() {
        var stretchText by remember { mutableStateOf(durationMs.longValue.takeIf { it > 0 }?.toString().orEmpty()) }
        var confirmClearAll by remember { mutableStateOf(false) }
        ModalBottomSheet(onDismissRequest = { showTools = false }) {
            Column(
                Modifier.padding(16.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Global shift", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(-500L, -100L, -10L, 10L, 100L, 500L).forEach { d ->
                        OutlinedButton(
                            onClick = { lines = BatchTiming.shift(lines, d) }, modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(0.dp)
                        ) { Text(if (d > 0) "+$d" else "−${-d}", fontSize = 12.sp) }
                    }
                }
                Text("Time stretch", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Scales all timestamps so the last one ends at the target time (ms).",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = stretchText, onValueChange = { stretchText = it.filter(Char::isDigit) },
                    singleLine = true, label = { Text("Target end (ms)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { stretchText = durationMs.longValue.toString() }) { Text("Use song length") }
                    Button(
                        enabled = stretchText.toLongOrNull() != null,
                        onClick = { lines = BatchTiming.stretch(lines, stretchText.toLong()) }
                    ) { Text("Apply stretch") }
                }
                Text("Instrumental breaks", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Adds a timed ... row wherever there is a gap of 5 seconds or more (intro, solo, interlude). " +
                        "Existing ... rows are reused, never duplicated.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    onClick = {
                        val updated = InstrumentalBreaks.insert(lines, syncMode)
                        toast(
                            if (updated == lines) "No new instrumental gaps found"
                            else "Inserted ${updated.count { it.instrumental } - lines.count { it.instrumental }} break(s)"
                        )
                        lines = updated
                        history.clear()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Auto-insert ... breaks") }
                Text(
                    "Copy / paste section timings: long-press a section header in the Sync tab.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(
                    enabled = lines.isNotEmpty(), onClick = { confirmClearAll = true },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Clear All Timings") }
                if (confirmClearAll) AlertDialog(
                    onDismissRequest = { confirmClearAll = false },
                    title = { Text("Clear all timestamps?") },
                    text = {
                        Text("All lines and words will keep their text and structure, but their timings will be reset.")
                    },
                    confirmButton = {
                        TextButton(onClick = { confirmClearAll = false; clearAllTimings() }) { Text("Clear all") }
                    },
                    dismissButton = { TextButton(onClick = { confirmClearAll = false }) { Text("Cancel") } }
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    private fun export(uri: Uri, ttml: String) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try {
                    contentResolver.openOutputStream(uri)?.use { it.write(ttml.toByteArray(Charsets.UTF_8)) } != null
                } catch (e: java.io.IOException) {
                    false
                }
            }
            toast(if (ok) "Exported .ttml" else "Export failed")
        }
    }

    private fun submit(ttml: String) {
        submitting = true
        status = null
        prefs.edit().putString("lyrics_maker", maker.trim()).apply()
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                LyricsSubmissionClient().submit(artist, title, isrc, maker, ttml)
            }
            submitting = false
            status = when (result) {
                SubmissionResult.Success -> "Submitted! Your lyrics are queued for Discord moderator review."
                is SubmissionResult.Failure -> "Submission failed: ${result.message}"
            }
        }
    }
}
