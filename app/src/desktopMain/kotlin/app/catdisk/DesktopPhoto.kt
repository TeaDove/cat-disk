package app.catdisk

import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifSubIFDDirectory
import java.awt.color.ColorSpace
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.max

internal fun decodeDesktopPhoto(file: File, longestEdge: Int): Pair<ByteArray, Long?> {
    val image = readImage(file, longestEdge)
    val metadata = ImageMetadataReader.readMetadata(file)
    val orientation = metadata.getFirstDirectoryOfType(ExifIFD0Directory::class.java)
        ?.getInteger(ExifIFD0Directory.TAG_ORIENTATION) ?: 1
    val exif = metadata.getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)
    val captured = captureTime(exif?.getString(0x9003), exif?.getString(0x9011))
    val oriented = orient(image, orientation)
    return ByteArrayOutputStream().use { output ->
        check(ImageIO.write(oriented, "PNG", output)) { "Could not encode photo preview" }
        output.toByteArray() to captured
    }
}

private fun readImage(file: File, longestEdge: Int): BufferedImage = ImageIO.createImageInputStream(file).use { stream ->
    val readers = ImageIO.getImageReaders(requireNotNull(stream) { "Image stream unavailable" })
    check(readers.hasNext()) { "Image data is damaged or unsupported" }
    val reader = readers.next()
    try {
        reader.setInput(stream, true, true)
        val largest = max(reader.getWidth(0), reader.getHeight(0))
        val scale = ((largest - 1) / longestEdge + 1).coerceAtLeast(1)
        val options = reader.defaultReadParam
        options.setSourceSubsampling(scale, scale, 0, 0)
        reader.read(0, options)
    } finally {
        reader.dispose()
    }
}

private fun orient(image: BufferedImage, orientation: Int): BufferedImage {
    if (orientation !in 2..8 && image.colorModel.colorSpace.type != ColorSpace.TYPE_CMYK) return image
    val w = image.width
    val h = image.height
    val output = if (orientation in 5..8) BufferedImage(h, w, BufferedImage.TYPE_INT_ARGB)
    else BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)

    for (y in 0 until h) {
        for (x in 0 until w) {
            val (targetX, targetY) = when (orientation) {
                2 -> w - 1 - x to y
                3 -> w - 1 - x to h - 1 - y
                4 -> x to h - 1 - y
                5 -> y to x
                6 -> h - 1 - y to x
                7 -> h - 1 - y to w - 1 - x
                8 -> y to w - 1 - x
                else -> x to y
            }
            output.setRGB(targetX, targetY, image.getRGB(x, y))
        }
    }
    return output
}
