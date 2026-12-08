package app.catdisk

import java.io.File
import java.io.InputStream
import java.nio.channels.Channels
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes

internal class DesktopServices(directory: File = desktopDataDirectory()) : JvmServices(directory) {
    private val scratch = File(directory, "photo-cache")
    override val storageDescription = "Coverage is limited to the selected folder."
    override fun tree(source: Source): TreeAccess = DesktopTree(Path.of(source.locator), scratch)
}

internal fun desktopDataDirectory(): File {
    val home = File(System.getProperty("user.home"))
    val os = System.getProperty("os.name").lowercase()
    return when {
        "mac" in os -> File(home, "Library/Application Support/Cat Disk")
        "windows" in os -> File(System.getenv("LOCALAPPDATA")?.let(::File) ?: File(home, "AppData/Local"), "Cat Disk")
        else -> File(System.getenv("XDG_DATA_HOME")?.let(::File) ?: File(home, ".local/share"), "cat-disk")
    }
}

internal class DesktopTree(selected: Path, scratch: File) : JvmTree(scratch) {
    private val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
    private val root = selected.toAbsolutePath().normalize().let { path ->
        val parent = path.parent?.toRealPath()
        (parent?.resolve(path.fileName) ?: path).toRealPath(NOFOLLOW_LINKS)
    }

    override fun children(folder: Entry?): Children {
        val path = folder?.let(::pathFor) ?: root
        val entries = mutableListOf<Child>()
        val gaps = mutableListOf<Gap>()
        try {
            check(path == path.toRealPath()) { "Folder was moved or is a link" }
            Files.newDirectoryStream(path).use { items ->
                for (child in items) {
                    val relative = root.relativize(child).joinToString("/")
                    try {
                        val attrs = attributes(child)
                        check(!attrs.isSymbolicLink && (attrs.isDirectory || attrs.isRegularFile) &&
                            child.toRealPath() == child) { "Link, junction, or special entry skipped" }
                        entries += Child(
                            identity(child, attrs), child.fileName.toString(), attrs.isDirectory,
                            attrs.size().takeIf { attrs.isRegularFile }, attrs.lastModifiedTime().toMillis(),
                        )
                    } catch (error: Exception) {
                        gaps += Gap(relative, error.message ?: "Entry unavailable")
                    }
                }
            }
        } catch (error: Exception) {
            gaps += Gap(folder?.path.orEmpty(), error.message ?: "Folder could not be enumerated")
        }
        return Children(entries, gaps.sortedBy(Gap::path))
    }

    override fun volume(): Volume = try {
        check(root == root.toRealPath()) { "Folder moved" }
        val store = Files.getFileStore(root)
        val free = store.unallocatedSpace
        Volume(store.totalSpace - free, free)
    } catch (_: Exception) {
        Volume(null, null)
    }

    override fun open(entry: Entry): InputStream =
        Channels.newInputStream(Files.newByteChannel(pathFor(entry), setOf(READ, NOFOLLOW_LINKS)))

    override fun decode(file: File, longestEdge: Int): Pair<ByteArray, Long?> = decodeDesktopPhoto(file, longestEdge)

    private fun pathFor(entry: Entry): Path {
        val path = root.resolve(entry.path).normalize()
        check(path.startsWith(root) && path == path.toRealPath()) { "Entry points outside the selected folder or is a link" }
        val attrs = attributes(path)
        val observedId = if (entry.id.startsWith("path:")) pathIdentity(path) else identity(path, attrs)
        check(observedId == entry.id && !attrs.isSymbolicLink &&
            if (entry.folder) attrs.isDirectory else attrs.isRegularFile) { "Entry changed since the scan" }
        return path
    }

    private fun attributes(path: Path): BasicFileAttributes =
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)

    private fun identity(path: Path, attrs: BasicFileAttributes): String {
        if (windows) WindowsFileIdentity.read(path.toString())?.let { return it }
        return attrs.fileKey()?.let { "file:$it" } ?: pathIdentity(path)
    }

    private fun pathIdentity(path: Path) = "path:${root.relativize(path).joinToString("/")}"
}
