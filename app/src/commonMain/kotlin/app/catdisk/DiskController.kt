package app.catdisk

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class Work(val label: String, val canCancel: Boolean = false, val fraction: Float? = null)

internal class DiskController(
    val platform: PlatformServices,
    private val scope: CoroutineScope,
) {
    var sources by mutableStateOf(emptyList<Source>())
        private set
    var source by mutableStateOf<Source?>(null)
        private set
    var inventory by mutableStateOf(Inventory())
        private set
    var volume by mutableStateOf(Volume(null, null))
        private set
    var reviews by mutableStateOf(emptyMap<String, Review>())
        private set
    var access by mutableStateOf<TreeAccess?>(null)
        private set
    var draft by mutableStateOf<PhotoReviewDraft?>(null)
        private set
    var work by mutableStateOf<Work?>(null)
        private set
    var notice by mutableStateOf<String?>(null)
        private set
    var modelReady by mutableStateOf(platform.model.installed)
        private set
    var cancelling by mutableStateOf(false)
        private set

    private lateinit var catalog: Catalog

    init {
        run(Work("Opening catalog")) {
            catalog = background { Catalog(platform.catalogPath) }
            sources = background { catalog.sources() }
            sources.firstOrNull()?.let { open(it) }
        }
    }

    fun bind(selection: FolderSelection, name: String) = run(Work("Saving collection")) {
        val existing = Source(platform.newId(), selection.locator, name.trim())
        sources = background {
            catalog.saveSource(existing)
            catalog.sources()
        }
        open(sources.single { it.locator == existing.locator })
    }

    fun select(next: Source) = run(Work("Opening collection")) { open(next) }

    fun rescan() {
        source?.let { current -> run(Work("Scanning", true)) { refresh(current) } }
    }

    fun cancel() {
        if (work?.canCancel == true) cancelling = true
    }

    fun showMessage(message: String) {
        notice = message
    }

    fun hideMessage() {
        notice = null
    }

    fun downloadModel() = run(Work("Downloading local model", true, 0f)) {
        background {
            var last = -1
            platform.model.download({ bytes ->
                val percent = (100 * bytes / MODEL_BYTES).toInt()
                if (percent != last) {
                    work = Work("Downloading local model · $percent%", true, bytes.toFloat() / MODEL_BYTES)
                    last = percent
                }
            }, { cancelling })
        }
        modelReady = platform.model.installed
    }

    fun setStatus(entry: Entry, status: FileStatus?) = run(Work("Updating file status")) {
        val current = requireNotNull(source)
        reviews = background {
            catalog.setStatus(current.id, entry.id, status)
            catalog.reviews(current.id)
        }
    }

    fun saveMetadata(entry: Entry, metadata: Metadata) = run(Work("Saving file metadata")) {
        val current = requireNotNull(source)
        reviews = background {
            catalog.apply(current.id, ReviewBatch(metadata = mapOf(entry.id to metadata)))
            catalog.reviews(current.id)
        }
    }

    fun reviewPhotos(files: List<Entry>) = run(Work("Preparing photo review")) {
        val current = requireNotNull(source)
        val tree = requireNotNull(access) { "Select an accessible folder before reviewing photos" }
        draft = background { buildDraft(manualPhotos(tree, files), reviews, catalog.series(current.id), platform) }
    }

    fun analyze(files: List<Entry>) = run(Work("Preparing local inference", true)) {
        check(inventory.traversalFinished) { "Rescan to finish the inventory before analyzing photos." }
        val current = requireNotNull(source)
        val tree = requireNotNull(access) { "Select an accessible folder before analyzing photos" }
        val fileCount = files.asSequence().map(Entry::id).distinct().count()
        val results = background {
            analyzePhotos(tree, platform.model, catalog, current, files, { cancelling }) { count ->
                work = Work("Analyzing photos · $count of $fileCount files", true,
                    count.toFloat() / fileCount.coerceAtLeast(1))
            }
        }
        draft = background { buildDraft(results, reviews, catalog.series(current.id), platform) }
        if (cancelling) notice = "Analysis stopped. Completed results are ready for review."
    }

    fun updateDraft(updated: PhotoReviewDraft) {
        draft = updated
    }

    fun closeDraft() {
        draft = null
    }

    fun applyDraft(batch: ReviewBatch) = run(Work("Applying selected changes")) {
        val current = requireNotNull(source)
        reviews = background {
            catalog.apply(current.id, batch)
            catalog.reviews(current.id)
        }
        draft = null
        notice = "Selected changes saved to the catalog."
    }

    private suspend fun open(current: Source) {
        source = current
        access = null
        draft = null
        val saved = background { catalog.inventory(current.id) to catalog.reviews(current.id) }
        inventory = saved.first
        reviews = saved.second
        refresh(current)
    }

    private suspend fun refresh(current: Source) {
        work = Work("Scanning", true)
        volume = Volume(null, null)
        var latest = Inventory()
        inventory = latest
        try {
            val tree = background { platform.tree(current) }
            access = tree
            volume = background { tree.volume() }
            background {
                scan(tree, { cancelling }) { state ->
                    latest = state
                    inventory = state
                    work = Work("Scanning · ${state.entries.size} entries", true)
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            access = null
            latest = latest.copy(gaps = latest.gaps + Gap("", error.message ?: "Folder could not be scanned"))
            inventory = latest
        } finally {
            val migrated = withContext(NonCancellable + Dispatchers.Default) {
                val result = catalog.saveInventory(current.id, latest)
                if (result.entries > 0) catalog.reviews(current.id) to result.conflicts else null
            }
            migrated?.let { (updated, conflicts) ->
                reviews = updated
                if (conflicts > 0) notice = "Conflicting saved choices for $conflicts old paths were archived in the local catalog."
            }
        }
    }

    private fun run(initialWork: Work, action: suspend () -> Unit) {
        if (work != null) return
        work = initialWork
        notice = null
        cancelling = false
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                if (!cancelling) throw error
            } catch (error: Exception) {
                notice = error.message ?: "The action could not be completed."
            } catch (error: LinkageError) {
                notice = error.message ?: "The local runtime could not be loaded."
            } finally {
                cancelling = false
                work = null
            }
        }
    }
}

private suspend fun <T> background(result: suspend () -> T): T = withContext(Dispatchers.Default) { result() }
