package app.catdisk

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

internal fun decodeAndroidPhoto(file: File, longestEdge: Int): Pair<ByteArray, Long?> {
    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val (width, height) = info.size.let { it.width to it.height }
        val scale = longestEdge.toDouble() / max(width, height)
        if (scale < 1.0) {
            decoder.setTargetSize((width * scale).roundToInt().coerceAtLeast(1),
                (height * scale).roundToInt().coerceAtLeast(1))
        }
    }
    try {
        val exif = ExifInterface(file)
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
