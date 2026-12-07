package app.catdisk

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext

data class PhotoResult(val entry: Entry, val analysis: Analysis? = null)

internal suspend fun analyzePhotos(
    tree: TreeAccess,
    model: LocalModel,
    catalog: Catalog,
    source: Source,
    files: List<Entry>,
    cancelled: () -> Boolean,
    progress: (Int) -> Unit,
): List<PhotoResult> = model.open().use { embedder ->
    val labels = labelPrompts.mapValues { (_, prompt) -> embedder.text(prompt) }
    buildList {
        val identities = files.groupBy(Entry::id)
        for ((index, aliases) in identities.values.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (cancelled()) break
            val result = firstPhoto(aliases) { entry ->
                analyzePhoto(tree, embedder, labels, catalog, source, entry)
            }
            if (result != null) {
                catalog.saveAnalysis(source.id, result.entry.id, CACHE_REVISION,
                    requireNotNull(result.analysis), result.entry.capturedMs)
                add(result)
            }
            progress(index + 1)
        }
    }
}

private fun analyzePhoto(
    tree: TreeAccess,
    embedder: Embedder,
    labels: Map<String, FloatArray>,
    catalog: Catalog,
    source: Source,
    entry: Entry,
): PhotoResult? {
    val candidate = photoCandidate(tree, entry) ?: return null
    if (candidate.analysis != null) return candidate

    val cached = catalog.analysis(source.id, entry.id, CACHE_REVISION)
    val decoded = try {
        tree.image(entry, 512)
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        return PhotoResult(entry, Analysis(AnalysisState.UNREADABLE, detail = error.message))
    }

    if (cached?.embedding != null && cached.fingerprint == decoded.fingerprint) {
        return PhotoResult(entry.copy(capturedMs = decoded.capturedMs), cached)
    }

    val result = try {
        val embedding = embedder.image(decoded.png)
        val proposal = proposeTags(embedding, labels)
        val state = if (proposal.uncertain) AnalysisState.UNCERTAIN else AnalysisState.READY
        Analysis(state, decoded.fingerprint, embedding, proposal)
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        Analysis(AnalysisState.FAILED, decoded.fingerprint, detail = error.message)
    }
    return PhotoResult(entry.copy(capturedMs = decoded.capturedMs), result)
}

internal fun manualPhotos(tree: TreeAccess, files: List<Entry>): List<PhotoResult> =
    files.groupBy(Entry::id).values.mapNotNull { aliases -> firstPhoto(aliases) { photoCandidate(tree, it) } }

private inline fun firstPhoto(aliases: List<Entry>, inspect: (Entry) -> PhotoResult?): PhotoResult? {
    var unreadable: PhotoResult? = null
    for (entry in aliases) {
        val result = inspect(entry) ?: continue
        if (result.analysis?.state != AnalysisState.UNREADABLE) return result
        if (unreadable == null) unreadable = result
    }
    return unreadable
}

private fun photoCandidate(tree: TreeAccess, entry: Entry): PhotoResult? =
    try {
        when (tree.imageCandidate(entry)) {
            ImageCandidate.SUPPORTED -> PhotoResult(entry)
            ImageCandidate.UNSUPPORTED -> PhotoResult(entry, Analysis(AnalysisState.UNSUPPORTED))
            ImageCandidate.NOT_IMAGE -> null
        }
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        PhotoResult(entry, Analysis(AnalysisState.UNREADABLE, detail = error.message))
    }
