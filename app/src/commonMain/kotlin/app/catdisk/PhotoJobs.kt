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
        for ((index, entry) in files.withIndex()) {
            currentCoroutineContext().ensureActive()
            if (cancelled()) break
            analyzePhoto(tree, embedder, labels, catalog, source, entry)?.let(::add)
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
    val kind = try {
        tree.imageCandidate(entry)
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        return storeResult(catalog, source, entry, Analysis(AnalysisState.UNREADABLE, detail = error.message))
    }
    when (kind) {
        ImageCandidate.NOT_IMAGE -> return null
        ImageCandidate.UNSUPPORTED -> return storeResult(catalog, source, entry, Analysis(AnalysisState.UNSUPPORTED))
        ImageCandidate.SUPPORTED -> Unit
    }

    val cached = catalog.analysis(source.id, entry.id, CACHE_REVISION)
    val decoded = try {
        if (cached?.embedding != null && cached.fingerprint == tree.fingerprint(entry)) {
            return PhotoResult(entry.copy(capturedMs = catalog.capturedTime(source.id, entry.id)), cached)
        }
        tree.image(entry, 512)
    } catch (error: Exception) {
        if (error is CancellationException) throw error
        return storeResult(catalog, source, entry, Analysis(AnalysisState.UNREADABLE, detail = error.message))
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
    return storeResult(catalog, source, entry.copy(capturedMs = decoded.capturedMs), result)
}

private fun storeResult(catalog: Catalog, source: Source, entry: Entry, result: Analysis): PhotoResult {
    catalog.saveAnalysis(source.id, entry.id, CACHE_REVISION, result, entry.capturedMs)
    return PhotoResult(entry, result)
}

internal fun manualPhotos(tree: TreeAccess, files: List<Entry>): List<PhotoResult> = files.mapNotNull { entry ->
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
}
