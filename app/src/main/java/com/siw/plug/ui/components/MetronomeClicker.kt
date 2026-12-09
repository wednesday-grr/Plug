package com.siw.plug.ui.components

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Short, quiet synthesized tick played through a static AudioTrack. Latency is approximate (tens of ms). */
internal class MetronomeClicker {
    private val sampleRate = 44_100
    private val track: AudioTrack? = runCatching {
        val frames = sampleRate * 25 / 1000
        val pcm = ShortArray(frames) { i ->
            val t = i.toDouble() / sampleRate
            (sin(2 * PI * 1600 * t) * exp(-t * 180) * 0.35 * Short.MAX_VALUE).toInt().toShort()
        }
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(pcm.size * 2)
            .build().also { it.write(pcm, 0, pcm.size) }
    }.getOrNull()

    fun click(accent: Boolean) {
        val t = track ?: return
        runCatching {
            t.stop()
            t.setVolume(if (accent) 1f else 0.6f)
            t.reloadStaticData()
            t.play()
        }
    }

    fun release() {
        runCatching { track?.release() }
    }
}
