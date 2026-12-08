package app.catdisk

import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.DigestInputStream
import java.security.MessageDigest

abstract class JvmTree(private val scratch: File) : TreeAccess {
    protected abstract fun open(entry: Entry): InputStream
    protected abstract fun decode(file: File, longestEdge: Int): Pair<ByteArray, Long?>

    override fun imageCandidate(entry: Entry): ImageCandidate {
        val extension = entry.name.substringAfterLast('.', "").lowercase()
        val header = open(entry).use { input ->
            val bytes = ByteArray(18)
            var length = 0
            while (length < bytes.size) {
                val count = input.read(bytes, length, bytes.size - length)
                if (count < 0) break
                length += count
            }
            bytes.copyOf(length)
        }
        return when {
            supportedSignature(header) -> ImageCandidate.SUPPORTED
            extension in unsupportedExtensions || unsupportedSignature(header) -> ImageCandidate.UNSUPPORTED
            extension in supportedExtensions -> ImageCandidate.SUPPORTED
            else -> ImageCandidate.NOT_IMAGE
        }
    }

    override fun image(entry: Entry, longestEdge: Int): DecodedPhoto {
        check(scratch.isDirectory || scratch.mkdirs()) { "Photo cache folder is unavailable" }
        val copy = File.createTempFile("photo-", ".image", scratch)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            open(entry).use { input ->
                DigestInputStream(input, digest).use { hashed ->
                    copy.outputStream().use { hashed.copyTo(it) }
                }
            }
            val (png, capturedMs) = decode(copy, longestEdge)
            return DecodedPhoto(png, capturedMs, digest.digest().hex())
        } finally {
            copy.delete()
        }
    }
}

private val supportedExtensions = setOf("jpeg", "jpg", "jpe", "jfif", "png", "webp")
private val unsupportedExtensions = setOf(
    "apng", "avif", "bmp", "cr2", "cr3", "dng", "gif", "heic", "heif", "ico",
    "j2c", "j2k", "jp2", "jpc", "jpf", "jph", "jpm", "jpx", "jxl", "nef", "orf",
    "pam", "pbm", "pfm", "pgm", "pnm", "ppm", "psb", "psd", "raf", "raw", "svg", "tga", "tif", "tiff",
)
private val netpbmHeader = Regex("""^(?:P[1-6]\s+[0-9#]|P7[ \t]*\r?\n|P[Ff]\s+[0-9])""")

private fun supportedSignature(header: ByteArray): Boolean {
    val fields = header.toString(Charsets.ISO_8859_1)
    return header.size >= 3 && header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() ||
        header.size >= 8 && header[0] == 0x89.toByte() && fields.drop(1).startsWith("PNG") ||
        fields.startsWith("RIFF") && fields.drop(8).startsWith("WEBP")
}

private fun unsupportedSignature(header: ByteArray): Boolean {
    val fields = header.toString(Charsets.ISO_8859_1)
    return fields.startsWith("GIF8") || fields.startsWith("BM") && bitmapHeader(header) || fields.startsWith("8BPS") ||
        fields.startsWith("II*\u0000") || fields.startsWith("MM\u0000*") ||
        fields.startsWith("\u0000\u0000\u0000\u000CjP  \r\n\u0087\n") ||
        fields.startsWith("\u00ffO\u00ffQ") || netpbmHeader.containsMatchIn(fields) ||
        header.size >= 16 && fields.drop(4).startsWith("ftyp") &&
        fields.substring(8).take(4) in setOf("avif", "heic", "heix", "hevc", "mif1")
}

private val bitmapHeaderSizes = setOf(12, 16, 40, 52, 56, 64, 108, 124)

private fun bitmapHeader(header: ByteArray): Boolean {
    if (header.size < 18) return false
    val bytes = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
    val fileSize = bytes.getInt(2).toUInt().toLong()
    val pixelOffset = bytes.getInt(10).toUInt().toLong()
    val dibSize = bytes.getInt(14)
    return bytes.getInt(6) == 0 && dibSize in bitmapHeaderSizes &&
        pixelOffset >= 14 + dibSize && pixelOffset < fileSize
}

internal fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
