package app.catdisk

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout.ADDRESS
import java.lang.foreign.ValueLayout.JAVA_BYTE
import java.lang.foreign.ValueLayout.JAVA_INT
import java.nio.charset.StandardCharsets.UTF_16LE

private const val FILE_READ_ATTRIBUTES = 0x80
private const val FILE_SHARE_READ_WRITE_DELETE = 0x7
private const val OPEN_EXISTING = 3
private const val FILE_FLAG_BACKUP_SEMANTICS = 0x02000000
private const val FILE_FLAG_OPEN_REPARSE_POINT = 0x00200000
private const val FILE_ATTRIBUTE_REPARSE_POINT = 0x400
private const val FILE_ATTRIBUTE_TAG_INFO = 9
private const val FILE_ID_INFO = 18

internal object WindowsFileIdentity {
    private val linker = Linker.nativeLinker()
    private val kernel = SymbolLookup.libraryLookup("kernel32.dll", Arena.global())
    private val open = downcall("CreateFileW",
        FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS))
    private val information = downcall("GetFileInformationByHandleEx",
        FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT))
    private val close = downcall("CloseHandle", FunctionDescriptor.of(JAVA_INT, ADDRESS))

    fun read(absolutePath: String): String? = Arena.ofConfined().use { arena ->
        val name = arena.allocateFrom(windowsExtendedPath(absolutePath), UTF_16LE)
        val handle = open.invoke(name, FILE_READ_ATTRIBUTES, FILE_SHARE_READ_WRITE_DELETE, MemorySegment.NULL,
            OPEN_EXISTING, FILE_FLAG_BACKUP_SEMANTICS or FILE_FLAG_OPEN_REPARSE_POINT, MemorySegment.NULL) as MemorySegment
        if (handle.address() == -1L || handle.address() == 0L) return@use null
        try {
            readIdentity(handle, arena)
        } finally {
            close.invoke(handle)
        }
    }

    private fun readIdentity(handle: MemorySegment, arena: Arena): String? {
        val attributes = arena.allocate(8, 4)
        if (information.invoke(handle, FILE_ATTRIBUTE_TAG_INFO, attributes, 8) as Int == 0) return null
        check(attributes.get(JAVA_INT, 0) and FILE_ATTRIBUTE_REPARSE_POINT == 0) { "Reparse point skipped" }
        val value = arena.allocate(24, 8)
        if (information.invoke(handle, FILE_ID_INFO, value, 24) as Int == 0) return null
        val id = value.asSlice(8).toArray(JAVA_BYTE)
        if (id.all { it == 0.toByte() }) return null
        return WINDOWS_FILE_ID_PREFIX + value.toArray(JAVA_BYTE).toHexString()
    }

    private fun downcall(name: String, descriptor: FunctionDescriptor) =
        linker.downcallHandle(kernel.find(name).orElseThrow(), descriptor)
}

internal fun windowsExtendedPath(path: String): String = when {
    path.startsWith("\\\\?\\") -> path
    path.startsWith("\\\\") -> "\\\\?\\UNC\\" + path.substring(2)
    else -> "\\\\?\\" + path
}
