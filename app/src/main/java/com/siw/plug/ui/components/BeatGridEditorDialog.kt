package com.siw.plug.ui.components

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import com.siw.plug.logic.utils.beatgrid.DragOffsetAccumulator
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaBrowser
import com.siw.plug.R
import com.siw.plug.logic.utils.beatgrid.BeatGridAnalysis
import com.siw.plug.logic.utils.beatgrid.EditableBeatGrid
import com.siw.plug.logic.utils.beatgrid.TapTempo
import com.siw.plug.logic.utils.beatgrid.WaveformPeakExtractor
import com.siw.plug.logic.utils.beatgrid.WaveformPeaks
import com.siw.plug.logic.utils.beatgrid.store.BeatGridMemoryStore
import com.siw.plug.logic.utils.beatgrid.store.BeatGridRepository
import com.siw.plug.ui.PlugTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.roundToInt

/** Resolves the file URI of a browser-side item, which may not carry its local configuration. */
internal fun resolveBeatGridUri(item: MediaItem): Uri? {
    item.localConfiguration?.uri?.let { return it }
    item.requestMetadata.mediaUri?.let { return it }
    val id = item.mediaId.toLongOrNull() ?: return null
    return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, id)
}

/** Full-screen Compose editor for correcting a track's beat grid by eye and by ear. */
internal class BeatGridEditorDialog(
    context: Context,
    private val browser: MediaBrowser,
    ) : ComponentDialog(context, com.google.android.material.R.style.Theme_Material3_DayNight_NoActionBar) {
    init {
        val item = browser.currentMediaItem
        val uri = item?.let(::resolveBeatGridUri)
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindowOrReleasedFromPool)
            setContent {
                PlugTheme(pureDark = false) {
                    if (item == null || uri == null) {
                        Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.statusBarsPadding().padding(24.dp)) {
                                Text(stringResource(R.string.beat_grid_unavailable))
                                TextButton(onClick = { dismiss() }) { Text(stringResource(R.string.beat_grid_cancel)) }
                            }
                        }
                    } else {
                        BeatGridEditorScreen(
                            browser, item, uri, context.applicationContext,
                            onCancel = { dismiss() }, onSaved = { dismiss() },
                        )
                    }
                }
            }
        }
        setContentView(composeView, ViewGroup.LayoutParams(-1, -1))
        window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
    }
}

@Composable
private fun BeatGridEditorScreen(
    browser: MediaBrowser,
    item: MediaItem,
    uri: Uri,
    appContext: Context,
    onCancel: () -> Unit,
    onSaved: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var base by remember { mutableStateOf<BeatGridAnalysis?>(null) }
    var grid by remember { mutableStateOf<EditableBeatGrid?>(null) }
    var peaks by remember { mutableStateOf<WaveformPeaks?>(null) }
    var peaksFailed by remember { mutableStateOf(false) }
    var positionMs by remember { mutableLongStateOf(browser.currentPosition) }
    var isPlaying by remember { mutableStateOf(browser.isPlaying) }
    var metronome by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var resetting by remember { mutableStateOf(false) }
    val tapTempo = remember { TapTempo() }
    val clicker = remember { MetronomeClicker() }
    val repository = remember { BeatGridRepository(appContext) }
    val durationMs = browser.duration.takeIf { it > 0 } ?: base?.durationMs ?: 0L

    LaunchedEffect(uri) {
        val loaded = BeatGridMemoryStore.analysisFor(uri) ?: runCatching { repository.cached(item.mediaId, uri) }.getOrNull()
        base = loaded
        grid = EditableBeatGrid.from(loaded)
    }
    LaunchedEffect(uri) {
        while (isActive) {
            val current = peaks
            if (current == null || current.needsReload(positionMs, durationMs, WAVEFORM_MARGIN_MS)) {
                val loaded = try {
                    WaveformPeakExtractor.peaksAround(appContext, uri, positionMs)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (loaded == null) { peaksFailed = true; break }
                peaks = loaded
            }
            delay(250)
        }
    }
    LaunchedEffect(Unit) {
        var last = browser.currentPosition
        while (isActive) {
            val now = browser.currentPosition
            positionMs = now
            isPlaying = browser.isPlaying
            val current = grid
            if (metronome && isPlaying && current != null && now > last && now - last < 250) {
                current.beatsBetween(last.toDouble() + 0.001, now.toDouble()).forEach { clicker.click(it.isDownbeat) }
            }
            last = now
            delay(16)
        }
    }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { clicker.release() } }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.beat_grid_editor_title), style = MaterialTheme.typography.titleLarge)
            Text(
                item.mediaMetadata.title?.toString().orEmpty(),
                style = MaterialTheme.typography.bodyMedium, maxLines = 1,
            )
            WaveformCanvas(
                peaks, grid, positionMs, loading = peaks == null && !peaksFailed,
                onDragMs = { delta -> grid = grid?.nudge(delta) },
            )

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton(onClick = { if (browser.isPlaying) browser.pause() else browser.play() }) {
                    Text(if (isPlaying) "❚❚" else "▶")
                }
                Slider(
                    value = positionMs.toFloat().coerceIn(0f, durationMs.coerceAtLeast(1).toFloat()),
                    onValueChange = { browser.seekTo(it.toLong()); positionMs = it.toLong() },
                    valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(),
                    modifier = Modifier.weight(1f),
                )
            }

            val current = grid
            if (current == null) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            } else {
                Text(
                    stringResource(R.string.beat_grid_bpm) + ": " + String.format(Locale.US, "%.2f", current.bpm),
                    style = MaterialTheme.typography.headlineSmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ grid = current.adjustBpm(-0.05) }) { Text("-0.05") }
                    OutlinedButton({ grid = current.adjustBpm(0.05) }) { Text("+0.05") }
                    OutlinedButton({ grid = current.halved() }) { Text("÷2") }
                    OutlinedButton({ grid = current.doubled() }) { Text("×2") }
                }
                FilledTonalButton({
                    tapTempo.tap(System.nanoTime() / 1_000_000)?.let { grid = current.copy(bpm = it.coerceIn(EditableBeatGrid.MIN_BPM, EditableBeatGrid.MAX_BPM)) }
                }) { Text(stringResource(R.string.beat_grid_tap_tempo)) }

                Text(
                    stringResource(R.string.beat_grid_offset, current.firstBeatMs.roundToInt()),
                    style = MaterialTheme.typography.titleMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({ grid = current.nudge(-10.0) }) { Text("-10 ms") }
                    OutlinedButton({ grid = current.nudge(10.0) }) { Text("+10 ms") }
                }
                FilledTonalButton({ grid = current.setFirstBeat(browser.currentPosition.toDouble()) }) {
                    Text(stringResource(R.string.beat_grid_set_first_beat))
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.beat_grid_metronome), Modifier.weight(1f))
                Switch(checked = metronome, onCheckedChange = { metronome = it })
            }

            OutlinedButton(
                enabled = !resetting && !saving && repository.canAnalyze,
                onClick = {
                    resetting = true
                    scope.launch {
                        try {
                            val restored = repository.resetToAuto(item.mediaId, uri)
                            BeatGridMemoryStore.put(uri, restored)
                            base = restored
                            grid = EditableBeatGrid.from(restored)
                            Toast.makeText(appContext, R.string.beat_grid_reset_done, Toast.LENGTH_SHORT).show()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Toast.makeText(appContext, R.string.beat_grid_reset_failed, Toast.LENGTH_LONG).show()
                        } finally {
                            resetting = false
                        }
                    }
                },
            ) { Text(stringResource(if (resetting) R.string.beat_grid_resetting else R.string.beat_grid_reset_auto)) }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                TextButton(onCancel) { Text(stringResource(R.string.beat_grid_cancel)) }
                Button(
                    enabled = grid != null && !saving,
                    onClick = {
                        val edited = grid ?: return@Button
                        saving = true
                        scope.launch {
                            val result = runCatching {
                                val source = base ?: EditableBeatGrid.emptyAnalysis(durationMs)
                                val manual = edited.toAnalysis(source.takeIf { it.durationMs > 0 }
                                    ?: EditableBeatGrid.emptyAnalysis(durationMs))
                                repository.saveManual(item.mediaId, uri, manual)
                            }
                            result.onSuccess {
                                BeatGridMemoryStore.put(uri, it)
                                Toast.makeText(appContext, R.string.beat_grid_saved, Toast.LENGTH_SHORT).show()
                                onSaved()
                            }.onFailure {
                                saving = false
                                Toast.makeText(appContext, R.string.beat_grid_save_failed, Toast.LENGTH_LONG).show()
                            }
                        }
                    },
                ) { Text(stringResource(R.string.beat_grid_save)) }
            }
        }
    }
}

@Composable
private fun WaveformCanvas(
    peaks: WaveformPeaks?,
    grid: EditableBeatGrid?,
    positionMs: Long,
    loading: Boolean,
    onDragMs: (Double) -> Unit,
) {
    val latestOnDrag by androidx.compose.runtime.rememberUpdatedState(onDragMs)
    val accumulator = remember { DragOffsetAccumulator() }
    val widthPx = remember { floatArrayOf(1f) }
    val bar = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)
    val beatColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
    val downbeatColor = MaterialTheme.colorScheme.tertiary
    val playhead = MaterialTheme.colorScheme.error
    Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { accumulator.reset() },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val whole = accumulator.add(dragAmount, WINDOW_MS / widthPx[0])
                        if (whole != 0.0) latestOnDrag(whole)
                    },
                )
            },
        ) {
            widthPx[0] = size.width
            val windowMs = WINDOW_MS
            val msPerPx = windowMs / size.width
            val startMs = positionMs - windowMs / 2
            val mid = size.height / 2
            if (peaks != null) {
                var x = 0f
                while (x < size.width) {
                    val amp = peaks.amplitudeAt(startMs + x * msPerPx) ?: 0f
                    if (amp > 0f) {
                        val h = amp * mid * 0.95f
                        drawLine(bar, Offset(x, mid - h), Offset(x, mid + h), strokeWidth = 2f)
                    }
                    x += 2f
                }
            }
            grid?.beatsBetween(startMs.toDouble(), (startMs + windowMs).toDouble())?.forEach { beat ->
                val x = ((beat.timeMs - startMs) / msPerPx).toFloat()
                drawLine(
                    if (beat.isDownbeat) downbeatColor else beatColor, Offset(x, 0f), Offset(x, size.height),
                    strokeWidth = if (beat.isDownbeat) 5f else 2f,
                )
            }
            drawLine(playhead, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), strokeWidth = 3f)
        }
        if (loading) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircularProgressIndicator()
                Text(stringResource(R.string.beat_grid_waveform_loading), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

private const val WINDOW_MS = 8_000f
private const val WAVEFORM_MARGIN_MS = 6_000L
