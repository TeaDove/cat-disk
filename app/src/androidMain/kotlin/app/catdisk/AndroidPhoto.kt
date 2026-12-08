package app.catdisk

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

internal fun decodeAndroidPhoto(file: File, longestEdge: Int): Pair<ByteArray, Long?> {
    val exif = ExifInterface(file)
    val bitmap = if ((exif.isFlipped || exif.rotationDegrees != 0) && hasPngSignature(file)) {
        decodeOrientedPng(file, longestEdge, exif)
    } else {
        decodeWithImageDecoder(file, longestEdge)
    }
    try {
        val captured = captureTime(
            exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
            exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
        )
        return ByteArrayOutputStream().use { output ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) { "Could not encode photo preview" }
            output.toByteArray() to captured
        }
    } finally {
        bitmap.recycle()
    }
}

private fun decodeWithImageDecoder(file: File, longestEdge: Int): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (width, height) = info.size.let { it.width to it.height }
        val scale = longestEdge.toDouble() / max(width, height)
        if (scale < 1.0) {
            decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1),
                (height * scale).roundToInt().coerceAtLeast(1))
        }
    }

private fun decodeOrientedPng(file: File, longestEdge: Int, exif: ExifInterface): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, bounds)
    check(bounds.outWidth > 0 && bounds.outHeight > 0) { "Could not read PNG dimensions" }
    val largest = max(bounds.outWidth, bounds.outHeight)
    val options = BitmapFactory.Options().apply {
        inSampleSize = Integer.highestOneBit((largest / longestEdge).coerceAtLeast(1))
        inPreferredConfig = Bitmap.Config.ARGB_8888
    }
    val pixels = checkNotNull(BitmapFactory.decodeFile(file.path, options)) { "Could not decode PNG pixels" }
    var corrected: Bitmap? = null
    try {
        val scale = (longestEdge.toFloat() / max(pixels.width, pixels.height)).coerceAtMost(1f)
        val transform = Matrix().apply {
            if (exif.isFlipped) setScale(-1f, 1f)
            postRotate(exif.rotationDegrees.toFloat())
            postScale(scale, scale)
        }
        corrected = Bitmap.createBitmap(pixels, 0, 0, pixels.width, pixels.height, transform, true)
        return corrected
    } finally {
        if (corrected !== pixels) pixels.recycle()
    }
}

private val pngSignature = intArrayOf(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)

private fun hasPngSignature(file: File): Boolean = file.inputStream().buffered().use { input ->
    pngSignature.all { input.read() == it }
}
