package app.catdisk

import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

abstract class JvmServices(private val directory: File) : PlatformServices {
    init {
        check(directory.isDirectory || directory.mkdirs()) { "Cat Disk data folder is unavailable" }
    }

    override val catalogPath = File(directory, "catalog.db").absolutePath
    override val model: LocalModel = LiteRtModel(File(directory, "models"))

    override fun newId(): String = UUID.randomUUID().toString()

    override fun formatCaptureTime(epochMs: Long): String =
        DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(epochMs))
}

internal fun captureTime(date: String?, offset: String?): Long? {
    if (date.isNullOrBlank()) return null
    val time = LocalDateTime.parse(date.trim(), DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss"))
    val instant = if (offset.isNullOrBlank()) time.atZone(ZoneId.systemDefault()).toInstant()
    else time.toInstant(ZoneOffset.of(offset.trim()))
    return instant.toEpochMilli()
}
