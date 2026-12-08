package app.catdisk

data class FolderSelection(val locator: String, val name: String)

interface PlatformServices {
    val catalogPath: String
    val storageDescription: String
    val model: LocalModel
    fun tree(source: Source): TreeAccess
    fun newId(): String
    fun formatCaptureTime(epochMs: Long): String
}

interface LocalModel {
    val installed: Boolean
    fun download(progress: (Long) -> Unit, cancelled: () -> Boolean)
    fun open(): Embedder
}

interface Embedder : AutoCloseable {
    fun text(prompt: String): FloatArray
    fun image(png: ByteArray): FloatArray
}

const val MODEL_REVISION = "effcd73adbfc2c8c3bcb7f971447df35d297fefa"
const val MODEL_BYTES = 387710976L
const val CACHE_REVISION = "$MODEL_REVISION/labels-$LABEL_VERSION/exif-time-2/png-orientation-1"
