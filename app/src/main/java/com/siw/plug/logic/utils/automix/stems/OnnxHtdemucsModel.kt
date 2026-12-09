package com.siw.plug.logic.utils.automix.stems

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * ONNX Runtime backend for the single-file 4-stem HTDemucs network (input `mix` [1,2,N], output `stems` [1,4,2,N]).
 * Uses XNNPACK when the runtime offers it, full graph optimisation and 2-4 CPU threads at background priority.
 * NNAPI is deliberately not enabled: it cannot run this transformer graph reliably and a native crash is uncatchable.
 * Inference is expensive: only ever call from a background dispatcher, never from the playback or UI thread.
 */
class OnnxHtdemucsModel(modelFile: File, threads: Int = defaultThreads()) : StemSeparationModel {
    private val env = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        // EXTENDED_OPT skips the layout transforms of ALL_OPT, which duplicate the 316 MB weights; arena and memory
        // pattern are off so activation memory is returned to the OS after each window instead of being pooled.
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.EXTENDED_OPT)
        runCatching { setCPUArenaAllocator(false) }
        runCatching { setMemoryPatternOptimization(false) }
        val xnnpack = runCatching { addXnnpack(mapOf("intra_op_num_threads" to threads.toString())) }.isSuccess
        // With XNNPACK the thread pool lives in the provider; keep the CPU pool at one to avoid oversubscription.
        setIntraOpNumThreads(if (xnnpack) 1 else threads)
        setInterOpNumThreads(1)
    }
    private val session = env.createSession(modelFile.absolutePath, options)
    private val shape = longArrayOf(1, 2, HtdemucsSeparator.SEGMENT_FRAMES.toLong())

    override fun infer(left: FloatArray, right: FloatArray, out: Array<StemChannels>) {
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
        val n = HtdemucsSeparator.SEGMENT_FRAMES
        val direct = ByteBuffer.allocateDirect(2 * n * 4).order(ByteOrder.nativeOrder())
        direct.asFloatBuffer().apply { put(left, 0, n); put(right, 0, n) }
        // Tensors and results are closed as soon as the chunk has been copied out.
        OnnxTensor.createTensor(env, direct.asFloatBuffer(), shape).use { input ->
            session.run(mapOf(session.inputNames.first() to input)).use { result ->
                val buffer = (result[0] as OnnxTensor).floatBuffer
                for (stem in out.indices) {
                    buffer.get(out[stem].left, 0, n)
                    buffer.get(out[stem].right, 0, n)
                }
            }
        }
    }

    override fun close() {
        session.close()
        options.close()
    }

    companion object {
        fun defaultThreads(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
    }
}
