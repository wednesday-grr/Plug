/*
 *     Copyright (C) 2026 The Plug Contributors
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.siw.plug.ui.components

import android.graphics.Bitmap
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.widget.ImageView
import androidx.annotation.RequiresApi

/**
 * Soft, blurred artwork reflections for the portrait Now Playing backdrop.
 *
 * The caller loads one tiny (about 128 px) software bitmap per track. On Android 12+ the views
 * blur it on the GPU with [RenderEffect]; below that the same bitmap is blurred once on the CPU
 * here. The bitmap is small enough that either path is cheap and the extra memory is negligible.
 */
object ReflectionBackdrop {
    const val GPU_BLUR_RADIUS_PX = 80f
    const val SOURCE_SIZE_PX = 128
    private const val CPU_BLUR_RADIUS_PX = 12
    private const val CPU_BLUR_PASSES = 3

    val usesRenderEffect: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** Enables the GPU blur on the given view. No-op below Android 12. */
    fun installBlur(view: ImageView) {
        if (usesRenderEffect) applyRenderEffect(view)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun applyRenderEffect(view: ImageView) {
        view.setRenderEffect(
            RenderEffect.createBlurEffect(
                GPU_BLUR_RADIUS_PX, GPU_BLUR_RADIUS_PX, Shader.TileMode.CLAMP
            )
        )
    }

    /** Returns the drawable both reflection views should show, or null if [source] is unusable. */
    fun prepare(source: Drawable?): Drawable? {
        val bitmap = (source as? BitmapDrawable)?.bitmap ?: return null
        if (bitmap.isRecycled || bitmap.config == Bitmap.Config.HARDWARE) return null
        if (usesRenderEffect) return source
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val pixels = IntArray(copy.width * copy.height)
        copy.getPixels(pixels, 0, copy.width, 0, 0, copy.width, copy.height)
        boxBlur(pixels, copy.width, copy.height, CPU_BLUR_RADIUS_PX, CPU_BLUR_PASSES)
        copy.setPixels(pixels, 0, copy.width, 0, 0, copy.width, copy.height)
        return BitmapDrawable(null as android.content.res.Resources?, copy)
    }

    /**
     * Separable box blur on ARGB pixels; repeated passes approximate a Gaussian. Edges are clamped
     * so borders do not fade to transparent. Operates in place.
     */
    fun boxBlur(pixels: IntArray, width: Int, height: Int, radius: Int, passes: Int) {
        require(pixels.size >= width * height) { "pixel buffer too small" }
        if (radius <= 0 || passes <= 0 || width == 0 || height == 0) return
        val scratch = IntArray(maxOf(width, height))
        repeat(passes) {
            for (y in 0 until height) {
                blurLine(pixels, y * width, 1, width, radius, scratch)
            }
            for (x in 0 until width) {
                blurLine(pixels, x, width, height, radius, scratch)
            }
        }
    }

    private fun blurLine(
        pixels: IntArray, offset: Int, stride: Int, length: Int, radius: Int, scratch: IntArray
    ) {
        val window = 2 * radius + 1
        var a = 0L
        var r = 0L
        var g = 0L
        var b = 0L
        fun at(i: Int) = pixels[offset + i.coerceIn(0, length - 1) * stride]
        fun add(pixel: Int, sign: Int) {
            a += sign * (pixel ushr 24 and 0xFF)
            r += sign * (pixel shr 16 and 0xFF)
            g += sign * (pixel shr 8 and 0xFF)
            b += sign * (pixel and 0xFF)
        }
        for (i in -radius..radius) add(at(i), 1)
        for (i in 0 until length) {
            scratch[i] = ((a / window).toInt() shl 24) or ((r / window).toInt() shl 16) or
                    ((g / window).toInt() shl 8) or (b / window).toInt()
            add(at(i - radius), -1)
            add(at(i + radius + 1), 1)
        }
        for (i in 0 until length) pixels[offset + i * stride] = scratch[i]
    }
}
