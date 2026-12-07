package app.catdisk

import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.InputData
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.DigestInputStream
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException

private const val MODEL_NAME = "embeddinggemma-2-text-vision-440m.litertlm"
private const val MODEL_HASH = "92dcbea108899e5d6e30d919b0744f90d9967e80c67a4ab5503ac16d54f62eb0"
private const val MODEL_REPOSITORY = "https://huggingface.co/litert-community/embeddinggemma-2-text-vision-440m-litert-lm"

internal class LiteRtModel(private val directory: File) : LocalModel {
    private val file = File(directory, "$MODEL_REVISION-$MODEL_NAME")
    override val installed: Boolean get() = file.isFile && file.length() == MODEL_BYTES

    override fun download(progress: (Long) -> Unit, cancelled: () -> Boolean) {
        if (installed) return
        check(directory.isDirectory || directory.mkdirs()) { "Private model folder is unavailable" }

        val partial = File.createTempFile("download-", ".partial", directory)
        val digest = MessageDigest.getInstance("SHA-256")
        val url = URI("$MODEL_REPOSITORY/resolve/$MODEL_REVISION/$MODEL_NAME").toURL()
        val connection = url.openConnection() as HttpsURLConnection
        connection.connectTimeout = 20_000
        connection.readTimeout = 20_000
        try {
            check(connection.responseCode == 200) { "Model download returned HTTP ${connection.responseCode}" }
            var written = 0L
            DigestInputStream(connection.inputStream, digest).use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw CancellationException("Model download cancelled")
                        val count = input.read(buffer)
                        if (count < 0) break
                        written += count
                        check(written <= MODEL_BYTES) { "Model download exceeds the expected size" }
                        output.write(buffer, 0, count)
                        progress(written)
                    }
                }
            }
            check(written == MODEL_BYTES && digest.digest().hex() == MODEL_HASH) { "Model checksum verification failed" }
            Files.move(partial.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            connection.disconnect()
            partial.delete()
        }
    }

    override fun open(): Embedder {
        check(installed) { "Download the local model before analyzing photos" }
        return LiteRtEmbedder(file)
    }
}

private class LiteRtEmbedder(file: File) : Embedder {
    private val engine = EmbeddingEngine(
        EmbeddingEngineConfig(
            modelPath = file.absolutePath,
            backend = Backend.CPU(),
            visionBackend = Backend.CPU(),
        ),
    )

    init {
        try {
            engine.initialize()
        } catch (error: Throwable) {
            engine.close()
            throw error
        }
    }

    override fun text(prompt: String): FloatArray = embed(InputData.Text(prompt))

    override fun image(png: ByteArray): FloatArray = embed(InputData.Image(png))

    private fun embed(input: InputData): FloatArray = normalize(engine.computeEmbedding(listOf(input)).embedding)

    override fun close() = engine.close()
}
