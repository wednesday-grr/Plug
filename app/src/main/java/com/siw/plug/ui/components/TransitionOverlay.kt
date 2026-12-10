package com.siw.plug.ui.components

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.siw.plug.R
import com.siw.plug.logic.utils.automix.AutomationLevels
import com.siw.plug.logic.utils.automix.OverlayBeatGrid
import com.siw.plug.logic.utils.automix.OverlayDeck
import com.siw.plug.logic.utils.automix.OverlayTiming
import com.siw.plug.logic.utils.automix.TransitionOverlayBus
import com.siw.plug.logic.utils.automix.TransitionOverlayState
import com.siw.plug.logic.utils.beatgrid.WaveformBandExtractor
import com.siw.plug.logic.utils.beatgrid.WaveformBands
import java.util.Locale

private val LowColor = Color(0xFF3D7BFF)
private val MidColor = Color(0xFFC98A3A)
private val HighColor = Color(0xFFE9E9EE)
private val HighsCurve = Color(0xFF00E5FF)
private val MidsCurve = Color(0xFFFF4081)
private val BassCurve = Color(0xFFFFD600)
private val TimeCurve = Color(0xFFF5F5F5)
private val Playhead = Color(0xFF39FF6A)
private val Panel = Color(0xFF15161A)

/** Dual-waveform DJ view that fades in only while [TransitionOverlayBus] reports a running transition. */
@Composable
internal fun TransitionOverlay(appContext: Context, modifier: Modifier = Modifier) {
    val state by TransitionOverlayBus.state.collectAsState()
    // Keep the last state while fading out so the content does not collapse mid-animation.
    var shown by remember { mutableStateOf<TransitionOverlayState?>(null) }
    if (state != null) shown = state
    AnimatedVisibility(visible = state != null, enter = fadeIn(), exit = fadeOut(), modifier = modifier) {
        shown?.let { OverlayContent(appContext, it) }
    }
}

@Composable
private fun OverlayContent(appContext: Context, s: TransitionOverlayState) {
    val generation = s.generation
    var outBands by remember(generation) { mutableStateOf<WaveformBands?>(null) }
    var inBands by remember(generation) { mutableStateOf<WaveformBands?>(null) }
    val timing = remember(generation) { s.timing }
    LaunchedEffect(generation) {
        val t = timing ?: return@LaunchedEffect
        outBands = s.outgoing.uri?.let {
            runCatching {
                WaveformBandExtractor.bandsFrom(appContext, it, t.outgoingStartMs, t.outgoingEndMs - t.outgoingStartMs)
            }.getOrNull()
        }
        inBands = s.incoming.uri?.let {
            runCatching {
                WaveformBandExtractor.bandsFrom(appContext, it, t.incomingStartMs, t.incomingSpanMs)
            }.getOrNull()
        }
    }
    Column(
        Modifier.fillMaxSize().background(Color(0xFF0B0B0E)).padding(horizontal = 16.dp, vertical = 20.dp),
    ) {
        DeckRow(s.outgoing, showRemaining = true, remainingMs = (s.outgoing.durationMs - s.outgoing.positionMs))
        Box(
            Modifier.weight(1f).fillMaxWidth().padding(vertical = 14.dp)
                .clip(RoundedCornerShape(20.dp)).background(Panel),
        ) {
            WaveformCanvas(s, timing, outBands, inBands)
            if (s.bars > 0) {
                Text(
                    stringResource(R.string.transition_bars, s.bars),
                    color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 10.dp)
                        .clip(RoundedCornerShape(50)).background(Color(0xCC2A2B31))
                        .padding(horizontal = 14.dp, vertical = 5.dp),
                )
            }
        }
        DeckRow(s.incoming, showRemaining = false, remainingMs = s.incoming.durationMs)
    }
}

@Composable
private fun DeckRow(deck: OverlayDeck, showRemaining: Boolean, remainingMs: Long) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(
            model = deck.artworkUri, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)).background(Panel),
        )
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(deck.title.orEmpty(), color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(deck.artist.orEmpty(), color = Color(0xFFB0B0B8), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        deck.bpm?.let {
            Text(stringResource(R.string.transition_bpm, it.toInt()), color = Color.White, fontSize = 13.sp)
            Spacer(Modifier.width(8.dp))
        }
        deck.camelotKey?.let {
            Text(
                it, color = if (showRemaining) Color(0xFF04222A) else Color(0xFF1B1B1F), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(RoundedCornerShape(50))
                    .background(if (showRemaining) Color(0xFF29E3FF) else Color(0xFFE9E9EE))
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(formatTime(remainingMs), color = Color(0xFFB0B0B8), fontSize = 13.sp)
    }
}

@Composable
private fun WaveformCanvas(
    s: TransitionOverlayState,
    timing: OverlayTiming?,
    outBands: WaveformBands?,
    inBands: WaveformBands?,
) {
    // Frame-driven clock: extrapolate the last published progress between telemetry ticks.
    var frameMs by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit) {
        while (true) withFrameNanos { frameMs = SystemClock.elapsedRealtime() }
    }
    val totalMs = (timing?.let { it.outgoingEndMs - it.outgoingStartMs } ?: s.transitionMs).coerceAtLeast(1L)
    val sinceMs = if (timing != null && timing.playing) {
        (frameMs - timing.publishedAtMs).coerceIn(0L, MAX_EXTRAPOLATION_MS)
    } else 0L
    val progress = (s.progress + sinceMs.toFloat() / totalMs).coerceIn(0f, 1f)
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        val half = h / 2f
        if (timing != null) {
            drawBeatGrid(
                timing.outgoingGrid, timing.outgoingStartMs, timing.outgoingEndMs - timing.outgoingStartMs, 0f, half,
            )
            drawBeatGrid(timing.incomingGrid, timing.incomingStartMs, timing.incomingSpanMs, half, half)
        }
        val outWindow = timing?.let { it.outgoingEndMs - it.outgoingStartMs } ?: totalMs
        drawBands(outBands, timing?.outgoingStartMs ?: 0L, outWindow, 0f, half)
        drawBands(inBands, timing?.incomingStartMs ?: 0L, timing?.incomingSpanMs ?: totalMs, half, half)
        fun yOut(level: Float) = half * (1f - level) * 0.9f + 6f
        fun yIn(level: Float) = half + half * (1f - level) * 0.9f
        fun curve(color: Color, pick: (AutomationLevels) -> Pair<Float, Float>, live: Pair<Float, Float>?) {
            val points = s.curve
            if (points.size >= 2) {
                val p = Path()
                val q = Path()
                points.forEachIndexed { i, l ->
                    val x = i / (points.size - 1f) * w
                    val (o, n) = pick(l)
                    if (i == 0) { p.moveTo(x, yOut(o)); q.moveTo(x, yIn(n)) } else { p.lineTo(x, yOut(o)); q.lineTo(x, yIn(n)) }
                }
                drawPath(p, color.copy(alpha = 0.9f), style = Stroke(3f))
                drawPath(q, color.copy(alpha = 0.9f), style = Stroke(3f))
            }
            live?.let {
                drawCircle(color, 7f, Offset(progress * w, yOut(it.first)))
                drawCircle(color, 7f, Offset(progress * w, yIn(it.second)))
            }
        }
        val live = s.liveLevels
        curve(HighsCurve, { it.highsOut to it.highsIn }, live?.let { it.highsOut to it.highsIn })
        curve(MidsCurve, { it.midsOut to it.midsIn }, live?.let { it.midsOut to it.midsIn })
        curve(BassCurve, { it.bassOut to it.bassIn }, live?.let { it.bassOut to it.bassIn })
        if (s.curve.any { it.timeOut > 0f || it.timeIn > 0f }) {
            curve(TimeCurve, { it.timeOut to it.timeIn }, live?.let { it.timeOut to it.timeIn })
        }
        val px = progress * w
        drawLine(Playhead, Offset(px, 0f), Offset(px, h), strokeWidth = 3f)
    }
}

private const val MAX_EXTRAPOLATION_MS = 250L

/** Beat lines anchored on the deck's real first-beat offset; every fourth beat is a bar line. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBeatGrid(
    grid: OverlayBeatGrid?, startMs: Long, spanMs: Long, top: Float, height: Float,
) {
    grid ?: return
    if (spanMs <= 0L) return
    var k = kotlin.math.ceil((startMs - grid.firstBeatMs) / grid.periodMs).toLong()
    while (true) {
        val t = grid.firstBeatMs + k * grid.periodMs
        if (t > startMs + spanMs) break
        val x = ((t - startMs) / spanMs).toFloat() * size.width
        val bar = Math.floorMod(k, 4L) == 0L
        drawLine(
            Color.White.copy(alpha = if (bar) 0.2f else 0.08f),
            Offset(x, top), Offset(x, top + height), strokeWidth = if (bar) 2f else 1f,
        )
        k++
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBands(
    bands: WaveformBands?, startMs: Long, windowMs: Long, top: Float, height: Float,
) {
    bands ?: return
    val w = size.width
    val columns = (w / 3f).toInt().coerceAtLeast(1)
    for (c in 0 until columns) {
        val timeMs = c.toFloat() / columns * windowMs + startMs
        val bin = ((timeMs - bands.startMs) * WaveformBands.BINS_PER_SECOND / 1000f).toInt()
        if (bin !in 0 until bands.size) continue
        val x = (c + 0.5f) * (w / columns)
        val scale = height * 0.42f
        val lowH = bands.low[bin] * scale
        val midH = bands.mid[bin] * scale
        val highH = bands.high[bin] * scale
        val top0 = top + height / 2f
        // Centered, stacked bands: lows widest, then mids, then highs on top.
        drawLine(LowColor, Offset(x, top0 - lowH), Offset(x, top0 + lowH), strokeWidth = w / columns * 0.8f)
        drawLine(MidColor, Offset(x, top0 - midH), Offset(x, top0 + midH), strokeWidth = w / columns * 0.8f)
        drawLine(HighColor, Offset(x, top0 - highH), Offset(x, top0 + highH), strokeWidth = w / columns * 0.8f)
    }
}

private fun formatTime(ms: Long): String {
    val total = (ms.coerceAtLeast(0L) / 1000L).toInt()
    return String.format(Locale.US, "%02d:%02d", total / 60, total % 60)
}
