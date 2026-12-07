package app.catdisk

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.io.File
import java.io.InputStream

const val LOCAL_DOCUMENTS_AUTHORITY = "com.android.externalstorage.documents"

class AndroidServices(private val context: Context) : JvmServices(context.noBackupFilesDir) {
    override val storageDescription =
        "Only the selected local folder is visible. Android can hide protected folders and restrict root selection."

    override fun tree(source: Source): TreeAccess =
        SafTree(context, Uri.parse(source.locator), File(context.cacheDir, "photo-cache"))
}

private class SafTree(
    private val context: Context,
    private val tree: Uri,
    scratch: File,
) : JvmTree(scratch) {
    private val resolver: ContentResolver = context.contentResolver
    private val rootId = DocumentsContract.getTreeDocumentId(tree)
    private val visitedRootIdentity = "document:$rootId"

    init {
        check(tree.authority == LOCAL_DOCUMENTS_AUTHORITY &&
            resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission }) {
            "The local folder permission is unavailable. Select the folder again."
        }
    }

    override fun children(folder: Entry?): Children {
        val parent = folder?.id?.removePrefix("document:") ?: rootId
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
        val found = mutableListOf<Child>()
        val gaps = mutableListOf<Gap>()
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
        resolver.query(uri, columns, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getString(0)
                val name = cursor.getString(1) ?: id.substringAfterLast('/')
                val identity = "document:$id"
                val directory = cursor.getString(2) == Document.MIME_TYPE_DIR
                val path = folder?.let { "${it.path}/$name" } ?: name
                if (identity == visitedRootIdentity || cursor.getInt(5) and Document.FLAG_VIRTUAL_DOCUMENT != 0) {
                    gaps += Gap(path, "Virtual or recursive entry skipped")
                    continue
                }
                val bytes = cursor.getLong(3).takeIf { !directory && !cursor.isNull(3) && it >= 0 }
                val modified = cursor.getLong(4).takeIf { !cursor.isNull(4) && it > 0 }
                found += Child(identity, name, directory, bytes, modified)
            }
        } ?: error("Android could not list the folder")
        return Children(found, gaps.sortedBy(Gap::path))
    }

    override fun volume(): Volume = try {
        val name = rootId.substringBefore(':')
        val manager = context.getSystemService(StorageManager::class.java)
        val location = manager.storageVolumes.firstOrNull {
            if (name == "primary") it.isPrimary else it.uuid.equals(name, ignoreCase = true)
        }?.directory
        if (location == null) Volume(null, null)
        else StatFs(location.path).let { Volume(it.totalBytes - it.freeBytes, it.freeBytes) }
    } catch (_: Exception) {
        Volume(null, null)
    }

    override fun open(entry: Entry): InputStream {
        val uri = DocumentsContract.buildDocumentUriUsingTree(tree, entry.id.removePrefix("document:"))
        return resolver.openInputStream(uri) ?: error("Android could not open the file")
    }

    override fun decode(file: File, longestEdge: Int): Pair<ByteArray, Long?> = decodeAndroidPhoto(file, longestEdge)
}
