package com.siw.plug.logic.utils.automix

import kotlin.math.max
import kotlin.math.min

/**
 * Band envelopes (0..1) of a transition slice. Index 0 is the first sample of the slice, in that track's own time,
 * so the incoming envelope spans `durationMs * incomingSpeed` of source audio.
 */
class SliceEnvelope(val low: FloatArray, val mid: FloatArray, val high: FloatArray, val binsPerSecond: Int = 50) {
    val size: Int get() = min(low.size, min(mid.size, high.size))

    internal fun mean(band: FloatArray, fromMs: Double, toMs: Double, speed: Float): Float {
        val from = (fromMs * speed * binsPerSecond / 1000.0).toInt().coerceIn(0, size)
        val to = (toMs * speed * binsPerSecond / 1000.0).toInt().coerceIn(from, size)
        if (to <= from) return 0f
        var sum = 0f
        for (i in from until to) sum += band[i]
        return sum / (to - from)
    }
}

/** Lookahead timing for pre-computing adaptive curves before a transition begins. */
object AdaptiveLookahead {
    const val LOOKAHEAD_MS = 3000L
    const val MIN_LEAD_MS = 2500L
    const val TOLERANCE_MS = 300L

    /** True while the scheduled start is still ahead but within the lookahead window. */
    fun shouldTrigger(untilStartMs: Long): Boolean = untilStartMs in 1..LOOKAHEAD_MS
}

data class AdaptiveKey(val outgoingId: String, val incomingId: String, val transitionStartMs: Long)

class PrecomputedAdaptive(
    val key: AdaptiveKey,
    val design: TransitionDesign,
    val durationMs: Long,
    val incomingStartMs: Long,
    val adaptationLines: List<String>,
)

/** Holds shaped designs computed ahead of time, keyed by (outgoingId, incomingId, transitionStartMs). */
class AdaptiveDesignCache(private val capacity: Int = 4) {
    private val entries = LinkedHashMap<AdaptiveKey, PrecomputedAdaptive>()

    fun put(entry: PrecomputedAdaptive) {
        entries.remove(entry.key)
        entries[entry.key] = entry
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }

    fun contains(outgoingId: String, incomingId: String, startMs: Long): Boolean =
        find(outgoingId, incomingId, startMs) != null

    private fun find(outgoingId: String, incomingId: String, startMs: Long) =
        entries.values.filter {
            it.key.outgoingId == outgoingId && it.key.incomingId == incomingId &&
                kotlin.math.abs(it.key.transitionStartMs - startMs) <= AdaptiveLookahead.TOLERANCE_MS
        }.minByOrNull { kotlin.math.abs(it.key.transitionStartMs - startMs) }

    fun clear() = entries.clear()

    /**
     * Rebases the cached shape onto the [fresh] plan computed at the real start (so the beat clock is exact).
     * Returns null when nothing usable is cached, so the caller falls back to the immediate async analysis.
     */
    fun take(
        outgoingId: String, incomingId: String, startMs: Long, durationMs: Long, incomingStartMs: Long,
        fresh: TransitionDesign,
    ): TransitionDesign? {
        val hit = find(outgoingId, incomingId, startMs) ?: return null
        entries.remove(hit.key)
        val cached = hit.design
        val shape = cached.adaptive ?: return null
        if (kotlin.math.abs(hit.durationMs - durationMs) > AdaptiveLookahead.TOLERANCE_MS ||
            kotlin.math.abs(hit.incomingStartMs - incomingStartMs) > AdaptiveLookahead.TOLERANCE_MS ||
            cached.volume != fresh.volume || cached.eq != fresh.eq || cached.filter != fresh.filter
        ) return null
        val clock = fresh.clock
        val anchor = shape.bassAnchor?.let { p ->
            val d = durationMs.toDouble()
            clock?.barBoundaries(d)?.minByOrNull { kotlin.math.abs(it / d - p) }
                ?.takeIf { kotlin.math.abs(it / d - p) < 0.5 * clock.barMs / d }?.let { (it / d).toFloat() } ?: p
        }
        return fresh.copy(
            time = cached.time, adaptive = shape.copy(bassAnchor = anchor),
            reasons = fresh.reasons + hit.adaptationLines,
        )
    }
}

/** Deforms an [TransitionDesign] from the decoded outgoing/incoming envelopes (the "Adaptive" curve mode). */
object AdaptiveCurves {
    private const val STEPS = 40
    private const val ENTER_FRACTION = 0.5f
    private const val MIN_PRESENCE = 0.2f
    private const val EARLY_ENTRY = 0.6f
    private const val MIN_BASS_JUMP = 0.12f
    private const val ECHO_TAIL_SCALE = 0.6f

    private fun presence(env: SliceEnvelope, fromMs: Double, toMs: Double, speed: Float): Float =
        max(0f, env.mean(env.mid, fromMs, toMs, speed) - 0.5f * env.mean(env.low, fromMs, toMs, speed))

    private fun brightness(env: SliceEnvelope, durationMs: Double, speed: Float): Float {
        val high = env.mean(env.high, 0.0, durationMs, speed)
        val mid = env.mean(env.mid, 0.0, durationMs, speed)
        return high / (high + mid + 1e-3f)
    }

    fun adapt(
        design: TransitionDesign, outgoing: SliceEnvelope, incoming: SliceEnvelope,
        durationMs: Long, incomingSpeed: Float,
    ): TransitionDesign {
        val d = durationMs.coerceAtLeast(1L).toDouble()
        val speed = incomingSpeed.coerceAtLeast(0.1f)
        val lines = ArrayList<String>()
        var time = design.time
        var echoScale = 1f

        // Vocal ducking: first point where the incoming mid-high presence reaches half of its peak.
        val window = d / STEPS * 2
        val presences = FloatArray(STEPS) { presence(incoming, it * d / STEPS, it * d / STEPS + window, speed) }
        val peak = presences.max()
        var duckStart: Float? = null
        var duckDepth = 0f
        if (peak >= MIN_PRESENCE) {
            val index = presences.indexOfFirst { it >= peak * ENTER_FRACTION && it >= MIN_PRESENCE }
            val enter = index / STEPS.toFloat()
            val outPresence = presence(outgoing, enter * d, min(d, (enter + 0.25) * d), 1f)
            if (enter <= EARLY_ENTRY && outPresence >= 0.15f) {
                duckStart = (enter - 0.05f).coerceAtLeast(0f)
                duckDepth = (0.3f + 0.4f * (1f - enter / EARLY_ENTRY)).coerceIn(0.3f, 0.7f)
                if (time == TimeMode.NONE && design.bpm != null) {
                    time = TimeMode.ECHO_HALF_OUT
                    echoScale = ECHO_TAIL_SCALE
                }
                lines += "Incoming vocal enters at ${(enter * 100).toInt()}% → outgoing volume ducks " +
                    "${(duckDepth * 100).toInt()}%" + if (echoScale < 1f) " with a subtle echo tail." else "."
            }
        }

        // Bass anchor: the bar boundary where the incoming low band jumps the most.
        var anchor: Float? = null
        val clock = design.clock
        if (design.eq == EqMode.CENTER_SWAP && clock != null) {
            var best = MIN_BASS_JUMP
            for (bar in clock.barBoundaries(d)) {
                val p = (bar / d).toFloat()
                if (p < 0.2f || p > 0.85f) continue
                val after = incoming.mean(incoming.low, bar, min(d, bar + clock.barMs), speed)
                val before = incoming.mean(incoming.low, max(0.0, bar - clock.barMs), bar, speed)
                if (after - before > best) {
                    best = after - before
                    anchor = p
                }
            }
            anchor?.let { lines += "Incoming bass kicks in at the bar at ${(it * 100).toInt()}% → bass swap locks to that downbeat." }
        }

        // Filter slope from the spectral brightness difference.
        var slope = 1f
        if (design.filter != FilterMode.NONE) {
            val diff = brightness(incoming, d, speed) - brightness(outgoing, d, 1f)
            slope = (1f - 0.7f * diff).coerceIn(0.6f, 1.6f)
            if (kotlin.math.abs(slope - 1f) > 0.03f) {
                lines += "Incoming is ${if (diff > 0) "brighter" else "darker"} than the outro → filter sweep slope ×${"%.2f".format(slope)}."
            }
        }
        if (lines.isEmpty()) lines += "Adaptive curves: slices need no reshaping."
        val shape = AdaptiveShape(duckStart, duckDepth, anchor, slope, echoScale)
        return design.copy(time = time, adaptive = shape, reasons = design.reasons + lines)
    }
}
