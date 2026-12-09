package com.siw.plug.logic.utils.beatgrid

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes a whole track with MediaExtractor + MediaCodec and streams mono 32-bit float PCM to a sink
 * in fixed-size chunks. Peak memory is one codec buffer plus one chunk regardless of track length or
 * bit depth, so 24-bit lossless files are safe. Runs on [Dispatchers.IO] and honours cancellation.
 */
class StreamingPcmDecoder(
    private val context: Context,
    private val targetSampleRate: Int = DEFAULT_SAMPLE_RATE,
    private val chunkFrames: Int = DEFAULT_CHUNK_FRAMES,
) {
    data class Result(
        val sourceSampleRate: Int,
        val sourceChannels: Int,
        val outputSampleRate: Int,
        val outputFrames: Long,
        val startOffsetMs: Long = 0L,
    ) {
        val durationMs: Long get() = outputFrames * 1000L / outputSampleRate
    }

    init {
        require(targetSampleRate in 8_000..96_000 && chunkFrames > 0)
    }

    /**
     * [sink] receives (buffer, validFrames); the buffer is reused after the call returns, so it must
     * copy or consume the samples immediately.
     */
    suspend fun decode(
        uri: Uri,
        startMs: Long = 0L,
        endMs: Long = Long.MAX_VALUE,
        sink: (FloatArray, Int) -> Unit,
    ): Result = withContext(Dispatchers.IO) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("No audio track in $uri")
            extractor.selectTrack(trackIndex)
            if (startMs > 0) extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = checkNotNull(format.getString(MediaFormat.KEY_MIME))
            // Float output is not requested: some vendor FLAC decoders return mis-scaled float samples
            // (observed +7.7 LUFS on real tracks). 16-bit PCM is exact enough for beat/loudness analysis.
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()
            pump(extractor, codec, sink, if (endMs == Long.MAX_VALUE) Long.MAX_VALUE else endMs * 1000L)
        } finally {
            try { codec?.stop() } catch (_: IllegalStateException) { }
            codec?.release()
            extractor.release()
        }
    }

    private suspend fun pump(
        extractor: MediaExtractor,
        codec: MediaCodec,
        sink: (FloatArray, Int) -> Unit,
        endUs: Long,
    ): Result {
        var firstPtsUs = -1L
        val writer = ChunkWriter(chunkFrames, sink)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var sampleRate = 0
        var channels = 0
        var encoding = ENCODING_16BIT
        var resampler: StreamingMonoResampler? = null
        var firstRate = 0
        var firstChannels = 0
        var idleRounds = 0

        fun adopt(format: MediaFormat) {
            sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            encoding = if (Build.VERSION.SDK_INT >= 24 && format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else ENCODING_16BIT
            require(sampleRate > 0 && channels > 0) { "Invalid decoder output format" }
            android.util.Log.d("BeatGridDecoder", "output rate=$sampleRate ch=$channels enc=$encoding")
            if (firstRate == 0) {
                firstRate = sampleRate
                firstChannels = channels
            }
            resampler = StreamingMonoResampler(sampleRate, targetSampleRate)
        }

        while (!outputDone) {
            currentCoroutineContext().ensureActive()
            var progressed = false

            if (!inputDone) {
                val index = codec.dequeueInputBuffer(TIMEOUT_US)
                if (index >= 0) {
                    val buffer = checkNotNull(codec.getInputBuffer(index))
                    val size = extractor.readSampleData(buffer, 0)
                    if (size < 0 || extractor.sampleTime > endUs) {
                        codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                    progressed = true
                }
            }

            when (val out = codec.dequeueOutputBuffer(info, TIMEOUT_US)) {
                MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    adopt(codec.outputFormat)
                    progressed = true
                }
                MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> progressed = true
                else -> if (out >= 0) {
                    progressed = true
                    if (resampler == null) adopt(codec.outputFormat)
                    if (info.size > 0) {
                        if (firstPtsUs < 0) firstPtsUs = info.presentationTimeUs
                        val buffer = checkNotNull(codec.getOutputBuffer(out))
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        consume(buffer, channels, encoding, checkNotNull(resampler), writer)
                    }
                    codec.releaseOutputBuffer(out, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }

            idleRounds = if (progressed) 0 else idleRounds + 1
            if (idleRounds > MAX_IDLE_ROUNDS) throw IOException("Decoder stalled")
        }
        writer.flush()
        return Result(firstRate, firstChannels, targetSampleRate, writer.totalFrames, firstPtsUs.coerceAtLeast(0L) / 1000L)
    }

    private fun consume(
        buffer: ByteBuffer,
        channels: Int,
        encoding: Int,
        resampler: StreamingMonoResampler,
        writer: ChunkWriter,
    ) {
        buffer.order(ByteOrder.nativeOrder())
        val bytesPerSample = when (encoding) {
            ENCODING_16BIT -> 2
            ENCODING_FLOAT, ENCODING_32BIT -> 4
            ENCODING_24BIT_PACKED -> 3
            ENCODING_8BIT -> 1
            else -> throw IOException("Unsupported PCM encoding $encoding")
        }
        val frames = buffer.remaining() / (bytesPerSample * channels)
        val emit: (Float) -> Unit = writer::push
        repeat(frames) {
            var sum = 0f
            repeat(channels) {
                sum += when (encoding) {
                    ENCODING_16BIT -> buffer.short / 32768f
                    ENCODING_FLOAT -> buffer.float
                    ENCODING_32BIT -> buffer.int / 2147483648f
                    ENCODING_8BIT -> ((buffer.get().toInt() and 0xFF) - 128) / 128f
                    else -> {
                        val b0 = buffer.get().toInt() and 0xFF
                        val b1 = buffer.get().toInt() and 0xFF
                        val b2 = buffer.get().toInt()
                        ((b2 shl 16) or (b1 shl 8) or b0) / 8388608f
                    }
                }
            }
            resampler.push(sum / channels, emit)
        }
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 44_100
        const val DEFAULT_CHUNK_FRAMES = 32_768
        private const val TIMEOUT_US = 10_000L
        private const val MAX_IDLE_ROUNDS = 500

        // android.media.AudioFormat encodings, as literals to stay valid below API 31.
        private const val ENCODING_16BIT = 2
        private const val ENCODING_8BIT = 3
        private const val ENCODING_FLOAT = 4
        private const val ENCODING_24BIT_PACKED = 21
        private const val ENCODING_32BIT = 22
    }
}
