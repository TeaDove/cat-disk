package app.catdisk

data class PhotoDraft(
    val result: PhotoResult,
    val category: String?,
    val tagsText: String,
    val include: Boolean,
    val confirmed: Metadata?,
) {
    val id get() = result.entry.id
    val metadata get() = Metadata(category, tagsText.split(',').map(String::trim).filter(String::isNotBlank).distinct())
}

data class SeriesDraft(
    val id: String,
    val title: String,
    val members: Set<String>,
    val include: Boolean = true,
)

data class PhotoReviewDraft(
    val photos: List<PhotoDraft>,
    val groups: List<SeriesDraft>,
    val saved: Map<String, SavedSeries>,
    val standalone: Set<String> = emptySet(),
) {
    val groupByMember: Map<String, SeriesDraft> = groups.flatMap { group ->
        group.members.map { it to group }
    }.toMap()

    fun edit(photo: PhotoDraft) = copy(photos = photos.map { if (it.id == photo.id) photo else it })

    fun edit(group: SeriesDraft) = copy(groups = groups.map { if (it.id == group.id) group else it })

    fun move(members: Set<String>, target: String?): PhotoReviewDraft = copy(
        groups = groups.map { group ->
            group.copy(members = if (group.id == target) group.members + members else group.members - members)
        },
        standalone = if (target == null) standalone + members else standalone - members,
    )

    fun newSeries(id: String, title: String, members: Set<String>): PhotoReviewDraft {
        require(members.size >= 2)
        return copy(groups = groups + SeriesDraft(id, title, emptySet())).move(members, id)
    }

    fun batch(): ReviewBatch {
        val metadata = photos.filter(PhotoDraft::include).associate { it.id to it.metadata }
        val excludedGroups = groups.filterNot(SeriesDraft::include).mapTo(hashSetOf(), SeriesDraft::id)
        val excludedMembers = saved.values.filter { it.id in excludedGroups }.flatMapTo(hashSetOf()) { it.members }
        val assignments = (standalone - excludedMembers).associateWith<String, String?> { null }.toMutableMap()
        val titles = mutableMapOf<String, String>()

        for (group in groups.filter(SeriesDraft::include)) {
            val original = saved[group.id]
            if (original?.members == group.members && original.title == group.title) continue
            val members = if (group.members.size >= 2) group.members else emptySet()
            for (removed in original?.members.orEmpty() - members) {
                val destination = groupByMember[removed]
                if (destination?.include != false) assignments[removed] = null
            }
        }

        for (group in groups.filter { it.include && it.members.size >= 2 }) {
            val original = saved[group.id]
            val allowed = group.members - excludedMembers
            if (allowed.size < 2) continue
            if (original?.title != group.title) titles[group.id] = group.title
            for (member in allowed) {
                if (member !in original?.members.orEmpty()) assignments[member] = group.id
            }
        }
        return ReviewBatch(metadata, assignments, titles)
    }
}

internal fun buildDraft(
    results: List<PhotoResult>,
    reviews: Map<String, Review>,
    saved: List<SavedSeries>,
    platform: PlatformServices,
): PhotoReviewDraft {
    val photos = results.map { result ->
        val review = reviews[result.entry.id]
        val confirmed = review?.takeIf { it.category != null || it.tags.isNotEmpty() }?.let {
            Metadata(it.category, it.tags)
        }
        val proposal = result.analysis?.proposal
        PhotoDraft(
            result,
            if (confirmed != null) confirmed.category else proposal?.category,
            (confirmed?.tags ?: proposal?.tags.orEmpty()).joinToString(", "),
            proposal != null && confirmed == null,
            confirmed,
        )
    }

    val subjects = photos.mapNotNull { photo ->
        val embedding = photo.result.analysis?.embedding ?: return@mapNotNull null
        val entry = photo.result.entry
        val review = reviews[entry.id]
        if (review?.seriesId != null || review?.standalone == true) return@mapNotNull null
        val primary = review?.category ?: photo.result.analysis.proposal?.category.orEmpty()
        SeriesPhoto(entry.id, entry.capturedMs, embedding, primary, photo.metadata.tags)
    }
    val memberIds = photos.mapTo(hashSetOf(), PhotoDraft::id)
    val confirmedGroups = saved.filter { group -> group.members.any { it in memberIds } }
    val proposed = proposeSeries(subjects, platform::formatCaptureTime)
        .map { SeriesDraft(platform.newId(), it.title, it.members.toSet()) }
    return PhotoReviewDraft(
        photos,
        confirmedGroups.map { SeriesDraft(it.id, it.title, it.members) } + proposed,
        confirmedGroups.associateBy(SavedSeries::id),
    )
}
