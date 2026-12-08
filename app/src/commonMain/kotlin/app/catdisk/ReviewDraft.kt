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

internal data class ReviewPreview(
    val batch: ReviewBatch,
    val heldMemberships: Map<String, String?>,
    val membersBySeries: Map<String, List<String>>,
) {
    val heldMembershipChanges get() = heldMemberships.size
}

data class PhotoReviewDraft(
    val photos: List<PhotoDraft>,
    val groups: List<SeriesDraft>,
    val saved: Map<String, SavedSeries>,
    val standalone: Set<String> = emptySet(),
) {
    val groupByMember: Map<String, SeriesDraft> = groups.flatMap { group ->
        group.members.map { it to group }
    }.toMap()

    private val photoIds = photos.mapTo(hashSetOf(), PhotoDraft::id)
    private val previewableIds = photos.mapNotNullTo(hashSetOf()) { photo ->
        when (photo.result.analysis?.state) {
            AnalysisState.UNREADABLE, AnalysisState.UNSUPPORTED -> null
            else -> photo.id
        }
    }
    val readOnlySeriesIds: Set<String> = saved.values.filterNot { previewableIds.containsAll(it.members) }
        .mapTo(hashSetOf(), SavedSeries::id)
    private val readOnlyMembers = saved.values.filter { it.id in readOnlySeriesIds }
        .flatMapTo(hashSetOf(), SavedSeries::members)

    fun canEditMembership(id: String) = id in photoIds && id !in readOnlyMembers

    fun edit(photo: PhotoDraft) = copy(photos = photos.map { if (it.id == photo.id) photo else it })

    fun edit(group: SeriesDraft): PhotoReviewDraft {
        if (group.id in readOnlySeriesIds) return this
        return copy(groups = groups.map {
            if (it.id == group.id) it.copy(title = group.title, include = group.include) else it
        })
    }

    fun move(members: Set<String>, target: String?): PhotoReviewDraft {
        if (!members.all(::canEditMembership)) return this
        if (target != null && (target in readOnlySeriesIds || groups.none { it.id == target })) return this
        return copy(
            groups = groups.map { group ->
                group.copy(members = if (group.id == target) group.members + members else group.members - members)
            },
            standalone = if (target == null) standalone + members else standalone - members,
        )
    }

    fun newSeries(id: String, title: String, members: Set<String>): PhotoReviewDraft {
        require(members.size >= 2)
        if (!members.all(::canEditMembership) || id in saved || groups.any { it.id == id }) return this
        return copy(groups = groups + SeriesDraft(id, title, emptySet())).move(members, id)
    }

    fun batch(): ReviewBatch = preview().batch

    internal fun preview(): ReviewPreview {
        val metadata = photos.filter(PhotoDraft::include).mapNotNull { photo ->
            val edited = photo.metadata
            (photo.id to edited).takeIf { edited != photo.confirmed }
        }.toMap()
        val editableGroups = groups.filter { it.include && it.id !in readOnlySeriesIds }
        val allowedGroups = editableGroups.mapTo(hashSetOf(), SeriesDraft::id)
        val originalGroups = saved.values.flatMap { group -> group.members.map { it to group.id } }.toMap()
        val requested = membershipRequests(originalGroups)
        val selected = requested.filter { (member, target) ->
            val original = originalGroups[member]
            (original == null || original in allowedGroups) && (target == null || target in allowedGroups)
        }
        val selectedCounts = selected.values.filterNotNull().groupingBy { it }.eachCount()
        val assignments = selected.filterValues { target ->
            target == null || target in saved || selectedCounts.getValue(target) >= 2
        }
        val members = (originalGroups + assignments).entries.filter { it.value != null }
            .groupBy({ requireNotNull(it.value) }, Map.Entry<String, String?>::key)
        val titles = editableGroups.mapNotNull { group ->
            val title = group.title.trim()
            (group.id to title).takeIf { group.id in members && saved[group.id]?.title != title }
        }.toMap()
        val held = (requested.keys - assignments.keys).associateWith(originalGroups::get)
        return ReviewPreview(ReviewBatch(metadata, assignments, titles), held, members)
    }

    private fun membershipRequests(originalGroups: Map<String, String>): Map<String, String?> =
        photos.mapNotNull { photo ->
            val id = photo.id
            if (!canEditMembership(id)) return@mapNotNull null
            if (id in standalone) return@mapNotNull id to null
            val target = groupByMember[id]?.id
            if (target != null && target != originalGroups[id]) id to target else null
        }.toMap()
}

internal fun buildDraft(
    results: List<PhotoResult>,
    reviews: Map<String, Review>,
    saved: List<SavedSeries>,
    platform: PlatformServices,
): PhotoReviewDraft {
    val photos = results.map { result ->
        val review = reviews[result.entry.id]
        val confirmed = review?.takeIf(Review::metadataConfirmed)?.let {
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
