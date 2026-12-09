package com.siw.plug.logic.utils.automix.stems

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CancellationException

data class StemModelFile(val name: String, val url: String, val sizeBytes: Long, val sha256: String)

/**
 * A distributable separation model. Never bundled in the APK: it is downloaded only after explicit
 * user opt-in and every file is checked against a pinned SHA-256 before use.
 */
data class StemModelSpec(
    val id: String,
    val version: String,
    val license: String,
    val provenance: String,
    val files: List<StemModelFile>,
) {
    val totalBytes: Long get() = files.sumOf { it.sizeBytes }

    companion object {
        private const val HF_REVISION = "d54ed9eb60e258ea82131c6ee14578628816456a"
        private const val HF_BASE = "https://huggingface.co/StemSplitio/htdemucs-onnx/resolve/$HF_REVISION/"

        const val MODEL_FILE = "htdemucs.onnx"

        /**
         * HTDemucs 4-stem (drums, bass, other, vocals), fp32 ONNX export published by StemSplit.io under the MIT
         * licence (Meta/Facebook Research Demucs weights are MIT as well). Input `mix` [1,2,343980], output
         * `stems` [1,4,2,343980] at 44.1 kHz.
         */
        val HTDEMUCS_4STEMS_FP32 = StemModelSpec(
            id = "htdemucs-4stems",
            version = "fp32-$HF_REVISION",
            license = "MIT (Meta Demucs weights; StemSplit.io ONNX export)",
            provenance = "huggingface.co/StemSplitio/htdemucs-onnx@$HF_REVISION",
            files = listOf(
                StemModelFile(MODEL_FILE, HF_BASE + MODEL_FILE, 316_446_953L,
                    "68d0bf16428ef66e692cdff8a9ccf28f1ef3f69440d57e58605a4cc55fcc5e74"),
            ),
        )
    }
}
class StemModelIntegrityException(message: String) : Exception(message)

/** Stores model files under [dir]. Downloads are staged as `.part` files and published only after hash verification. */
class StemModelStore(
    private val dir: File,
    val spec: StemModelSpec = StemModelSpec.HTDEMUCS_4STEMS_FP32,
    private val open: (String) -> InputStream = ::openHttps,
) {
    fun file(name: String) = File(dir, name)

    /** Cheap presence check (sizes). Use [verifyInstalled] for a full checksum. */
    fun isInstalled(): Boolean = spec.files.all { file(it.name).let { f -> f.isFile && f.length() == it.sizeBytes } }

    fun verifyInstalled(): Boolean = spec.files.all { file(it.name).let { f -> f.isFile && sha256Hex(f) == it.sha256 } }

    fun delete() { spec.files.forEach { file(it.name).delete(); File(dir, it.name + ".part").delete() } }

    /**
     * Downloads missing or corrupt files. Blocking; call from a background dispatcher. Throws
     * [StemModelIntegrityException] if a downloaded file does not match its pinned hash (the file is discarded).
     */
    fun download(isCancelled: () -> Boolean = { false }, onProgress: (done: Long, total: Long) -> Unit = { _, _ -> }) {
        dir.mkdirs()
        var done = 0L
        val total = spec.totalBytes
        for (model in spec.files) {
            val target = file(model.name)
            if (target.isFile && target.length() == model.sizeBytes && sha256Hex(target) == model.sha256) {
                done += model.sizeBytes
                onProgress(done, total)
                continue
            }
            target.delete()
            val part = File(dir, model.name + ".part")
            part.delete()
            try {
                open(model.url).use { input ->
                    part.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (isCancelled()) throw CancellationException("Model download cancelled")
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            done += n
                            onProgress(done, total)
                        }
                    }
                }
                if (part.length() != model.sizeBytes || sha256Hex(part) != model.sha256) {
                    throw StemModelIntegrityException("${model.name} failed size/SHA-256 verification")
                }
                check(part.renameTo(target)) { "Cannot publish ${model.name}" }
            } catch (t: Throwable) {
                part.delete()
                throw t
            }
        }
    }

    private companion object {
        fun openHttps(url: String): InputStream {
            require(url.startsWith("https://")) { "Model downloads must use HTTPS" }
            val connection = URL(url).openConnection() as HttpURLConnection
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.instanceFollowRedirects = true
            check(connection.responseCode == 200) { "HTTP ${connection.responseCode} for model download" }
            return connection.inputStream
        }
    }
}
