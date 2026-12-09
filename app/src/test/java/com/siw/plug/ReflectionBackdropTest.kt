package com.siw.plug

import com.siw.plug.ui.components.ReflectionBackdrop
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReflectionBackdropTest {
    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun uniformImageIsUnchangedIncludingBorders() {
        val color = argb(255, 40, 90, 200)
        val pixels = IntArray(16 * 12) { color }
        ReflectionBackdrop.boxBlur(pixels, 16, 12, radius = 5, passes = 3)
        assertTrue(pixels.all { it == color })
    }

    @Test
    fun brightPixelSpreadsToNeighboursAndStaysOpaque() {
        val w = 15
        val h = 15
        val pixels = IntArray(w * h) { argb(255, 0, 0, 0) }
        pixels[7 * w + 7] = argb(255, 255, 255, 255)
        ReflectionBackdrop.boxBlur(pixels, w, h, radius = 2, passes = 2)
        val center = pixels[7 * w + 7] and 0xFF
        val neighbour = pixels[7 * w + 8] and 0xFF
        assertTrue(center in 1..254)
        assertTrue(neighbour > 0)
        assertTrue(pixels.all { (it ushr 24) == 255 })
    }

    @Test
    fun blurNeverBrightensBeyondInputRange() {
        val pixels = IntArray(10 * 10) { if (it % 2 == 0) argb(255, 10, 20, 30) else argb(255, 200, 210, 220) }
        ReflectionBackdrop.boxBlur(pixels, 10, 10, radius = 3, passes = 3)
        pixels.forEach {
            assertTrue((it shr 16 and 0xFF) in 10..200)
            assertTrue((it and 0xFF) in 30..220)
        }
    }

    @Test
    fun zeroRadiusOrPassesLeavesPixelsAlone() {
        val pixels = intArrayOf(argb(255, 1, 2, 3), argb(255, 9, 8, 7), argb(255, 5, 5, 5), argb(255, 0, 0, 0))
        val copy = pixels.copyOf()
        ReflectionBackdrop.boxBlur(pixels, 2, 2, radius = 0, passes = 3)
        assertEquals(copy.toList(), pixels.toList())
        ReflectionBackdrop.boxBlur(pixels, 2, 2, radius = 3, passes = 0)
        assertEquals(copy.toList(), pixels.toList())
    }
}
