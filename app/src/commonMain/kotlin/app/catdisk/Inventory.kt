package app.catdisk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.time.TimeSource

internal const val WINDOWS_FILE_ID_PREFIX = "win-file:"

data class Source(val id: String, val locator: String, val name: String)

data class Entry(
    val id: String,
    val parentId: String?,
    val path: String,
    val folder: Boolean,
    val bytes: Long?,
    val modifiedMs: Long?,
    val capturedMs: Long? = null,
) {
    val name: String get() = path.substringAfterLast('/')
}

data class Gap(val path: String, val reason: String)
data class Inventory(
    val entries: List<Entry> = emptyList(),
    val gaps: List<Gap> = emptyList(),
    val traversalFinished: Boolean = false,
    val fileAliases: List<Entry> = emptyList(),
) {
    val complete get() = traversalFinished && gaps.isEmpty()
}
data class Volume(val used: Long?, val free: Long?)
data class Child(val identity: String, val name: String, val folder: Boolean, val bytes: Long?, val modifiedMs: Long?)
data class Children(val entries: List<Child>, val gaps: List<Gap> = emptyList())

interface TreeAccess {
    fun children(folder: Entry?): Children
    fun volume(): Volume
    fun imageCandidate(entry: Entry): ImageCandidate
    fun image(entry: Entry, longestEdge: Int): DecodedPhoto
}

enum class ImageCandidate { SUPPORTED, UNSUPPORTED, NOT_IMAGE }

data class DecodedPhoto(val png: ByteArray, val capturedMs: Long?, val fingerprint: String)

suspend fun scan(
    tree: TreeAccess,
    cancelled: () -> Boolean = { false },
    publish: (Inventory) -> Unit,
): Inventory {
    data class Pending(val parent: Entry?, val child: Child)

    val gaps = mutableListOf<Gap>()
    val entries = mutableListOf<Entry>()
    val aliases = mutableListOf<Entry>()
    val visited = hashSetOf<String>()
    val pending = ArrayDeque<Pending>()
    val snapshot = { finished: Boolean -> Inventory(entries.toList(), gaps.toList(), finished, aliases.toList()) }
    fun enqueue(parent: Entry?) {
        val batch = try {
            tree.children(parent)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            gaps += Gap(parent?.path.orEmpty(), error.message ?: "Folder could not be read")
            return
        }
        gaps += batch.gaps
        batch.entries.sortedWith(compareBy(Child::name, Child::identity)).asReversed().forEach {
            pending.addLast(Pending(parent, it))
        }
    }

    var lastPublish = TimeSource.Monotonic.markNow()
    try {
        enqueue(null)
        while (pending.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            if (cancelled()) return snapshot(false)
            val (parent, child) = pending.removeLast()
            val path = parent?.let { "${it.path}/${child.name}" } ?: child.name
            val entry = Entry(child.identity, parent?.id, path, child.folder, child.bytes, child.modifiedMs)
            if (visited.add(child.identity)) {
                entries += entry
                if (entry.folder) enqueue(entry)
            } else if (!entry.folder) {
                aliases += entry
            }
            if (lastPublish.elapsedNow().inWholeMilliseconds >= 200) {
                publish(snapshot(false))
                lastPublish = TimeSource.Monotonic.markNow()
            }
        }
        return snapshot(gaps.none { it.path.isEmpty() }).also(publish)
    } finally {
        if (pending.isNotEmpty()) publish(snapshot(false))
    }
}

enum class FileStatus(val id: String, val label: String) {
    PROTECTED("protected", "Protected"),
    CLEANUP("cleanup_candidate", "Cleanup candidates"),
    ORGANIZED("organized", "Organized"),
    REVIEW("to_review", "To review");

    companion object {
        fun fromId(id: String): FileStatus = entries.single { it.id == id }
    }
}

data class Review(
    val manualStatus: FileStatus? = null,
    val category: String? = null,
    val tags: List<String> = emptyList(),
    val seriesId: String? = null,
    val standalone: Boolean = false,
    val metadataConfirmed: Boolean = category != null || tags.isNotEmpty(),
) {
    val status get() = manualStatus ?: if (metadataConfirmed || seriesId != null) {
        FileStatus.ORGANIZED
    } else {
        FileStatus.REVIEW
    }
}

data class Totals(val bytes: Long = 0, val files: Int = 0, val unknown: Int = 0) {
    operator fun plus(other: Totals) = Totals(bytes + other.bytes, files + other.files, unknown + other.unknown)
}

data class MapEntry(val entry: Entry, val totals: Totals)

class DiskIndex(inventory: Inventory, reviews: Map<String, Review>) {
    private val byParent = inventory.entries.groupBy(Entry::parentId)
    private val aliasesByParent = inventory.fileAliases.groupBy(Entry::parentId)
    private val byId = inventory.entries.associateBy(Entry::id)
    private val sizes = mutableMapOf<String?, Totals>()
    val statusEntries = inventory.entries.asSequence().filterNot(Entry::folder)
        .groupBy { reviews[it.id]?.status ?: FileStatus.REVIEW }
    val statusTotals: Map<FileStatus, Totals>

    init {
        val traversal = ArrayDeque<Entry>()
        byParent[null].orEmpty().forEach(traversal::addLast)
        val ordered = mutableListOf<Entry>()
        while (traversal.isNotEmpty()) {
            val entry = traversal.removeLast()
            ordered += entry
            byParent[entry.id].orEmpty().forEach(traversal::addLast)
        }
        for (entry in ordered.asReversed()) {
            if (!entry.folder) sizes[entry.id] = fileTotals(entry)
            sizes[entry.parentId] = totals(entry.parentId) + totals(entry.id)
        }
        statusTotals = FileStatus.entries.associateWith { status ->
            statusEntries[status].orEmpty().fold(Totals()) { total, entry -> total + fileTotals(entry) }
        }
    }

    fun totals(id: String?) = sizes[id] ?: Totals()

    fun children(id: String?): List<MapEntry> = sorted(byParent[id].orEmpty())

    fun sorted(entries: List<Entry>): List<MapEntry> =
        entries.map { MapEntry(it, totals(it.id)) }.sortedWith(
            compareByDescending<MapEntry> { it.totals.bytes }.thenBy { it.entry.name }.thenBy { it.entry.id },
        )

    fun ancestors(id: String?): List<Entry> =
        generateSequence(id?.let(byId::get)) { it.parentId?.let(byId::get) }.toList().asReversed()

    fun files(folder: String?): List<Entry> {
        val pending = ArrayDeque<Entry>()
        val files = mutableListOf<Entry>()
        fun enqueue(id: String?) {
            aliasesByParent[id].orEmpty().asReversed().forEach(pending::addLast)
            byParent[id].orEmpty().asReversed().forEach(pending::addLast)
        }
        enqueue(folder)
        while (pending.isNotEmpty()) {
            val entry = pending.removeLast()
            if (entry.folder) enqueue(entry.id) else files += entry
        }
        return files
    }

    private fun fileTotals(entry: Entry) = Totals(entry.bytes ?: 0, 1, if (entry.bytes == null) 1 else 0)
}
