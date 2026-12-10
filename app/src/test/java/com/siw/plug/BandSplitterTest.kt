package com.siw.plug

import com.siw.plug.logic.utils.beatgrid.BandSplitter
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

class BandSplitterTest {
    private fun dominantBand(freq: Float): Int {
        val rate = 11_025
        val splitter = BandSplitter(rate)
        val out = FloatArray(3)
        val sums = FloatArray(3)
        for (n in 0 until rate) {
            splitter.process(sin(2 * PI * freq * n / rate).toFloat(), out)
            if (n > rate / 2) for (b in 0..2) sums[b] += out[b]
        }
        return sums.indices.maxBy { sums[it] }
    }

    @Test
    fun routesToneToItsBand() {
        assertTrue(dominantBand(60f) == 0)
        assertTrue(dominantBand(800f) == 1)
        assertTrue(dominantBand(4_500f) == 2)
    }
}
