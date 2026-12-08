package app.catdisk

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RulesTest {
    @Test
    fun scanDeduplicatesAndReportsUnknownSizesAndMissingFolders() = runBlocking {
        val tree = object : TreeAccess {
            override fun children(folder: Entry?) = when (folder?.id) {
                null -> Children(listOf(
                    Child("z", "z duplicate", false, 3, null),
                    Child("folder", "folder", true, null, null),
                    Child("missing", "missing", true, null, null),
                ))
                "folder" -> Children(listOf(
                    Child("z", "original", false, 3, null),
                    Child("u", "unknown", false, null, null),
                    Child("0", "empty", false, 0, null),
                ))
                else -> error("Folder access denied")
            }

            override fun volume() = Volume(null, null)
            override fun imageCandidate(entry: Entry) = ImageCandidate.NOT_IMAGE
            override fun image(entry: Entry, longestEdge: Int): DecodedPhoto = error("No photo")
        }

        val updates = mutableListOf<Inventory>()
        val inventory = scan(tree, publish = updates::add)
        assertEquals(inventory, updates.last())
        assertFalse(inventory.complete)
        assertTrue(inventory.traversalFinished)
        assertEquals(listOf("missing"), inventory.gaps.map(Gap::path))
        assertEquals("folder/original", inventory.entries.single { it.id == "z" }.path)
        val index = DiskIndex(inventory, mapOf("z" to Review(FileStatus.PROTECTED, "person", listOf("car"))))
        assertEquals(Totals(3, 3, 1), index.totals(null))
        assertEquals(index.totals(null), index.statusTotals.values.reduce(Totals::plus))
        assertEquals(Totals(3, 1, 0), index.statusTotals[FileStatus.PROTECTED])
        assertTrue(index.children("folder").any { it.entry.name == "empty" })

        var checks = 0
        val cancelled = scan(tree, cancelled = { checks++ >= 1 }) {}
        assertFalse(cancelled.traversalFinished)
        assertEquals(listOf("folder"), cancelled.entries.map(Entry::id))
    }

    @Test
    fun tagFloorAndTiesAreDeterministic() {
        val top = normalize(floatArrayOf(.6f, .8f))
        val below = normalize(floatArrayOf(.18f, .984f))
        val image = floatArrayOf(1f, 0f)
        val result = proposeTags(image, mapOf("water" to top, "car" to top, "building" to below))
        assertEquals(TagProposal("car", listOf("car", "water")), result)
        assertEquals(TagProposal("other", emptyList(), true), proposeTags(image, mapOf("car" to below)))
    }

    @Test
    fun groupsRespectElapsedTimeSimilarityAndMetadataExclusions() {
        val a = floatArrayOf(1f, 0f)
        val b = floatArrayOf(0f, 1f)
        val minute = 60_000L
        fun photo(id: String, time: Long?, vector: FloatArray = a, tag: String = "car") =
            SeriesPhoto(id, time?.times(minute), vector, tag, listOf(tag))

        val actual = proposeSeries(listOf(
            photo("missing", null), photo("a", 0), photo("b", 10), photo("c", 20),
            photo("d", 30), photo("e", 31), photo("f", 32, b, "water"),
            photo("g", 42, b, "water"), photo("h", 44, b, "screenshot"), photo("i", 53, b, "water"),
        )) { "time $it" }

        assertEquals(listOf(
            GroupProposal(listOf("a", "b", "c", "d"), "Car"),
            GroupProposal(listOf("f", "g"), "Water"),
        ), actual)
        val noMajority = proposeSeries(listOf(photo("car", 0), photo("sun", 2, tag = "sunset"))) { "2026-01-02 12:00" }
        assertEquals("Photo series - 2026-01-02 12:00", noMajority.single().title)
    }

    @Test
    fun reviewUsesScopeAliasesAndSkipsUnreadableEarlierPaths() = runBlocking {
        val tree = object : TreeAccess {
            override fun children(folder: Entry?) = Children(when (folder?.id) {
                null -> listOf(Child("a", "A", true, null, null), Child("b", "B", true, null, null))
                else -> listOf(Child("photo", "photo.jpg", false, 10, null))
            })

            override fun volume() = Volume(null, null)
            override fun imageCandidate(entry: Entry): ImageCandidate {
                check(entry.path.startsWith("B/")) { "First alias unavailable" }
                return ImageCandidate.SUPPORTED
            }

            override fun image(entry: Entry, longestEdge: Int): DecodedPhoto = error("No image")
        }
        val inventory = scan(tree) {}
        val index = DiskIndex(inventory, emptyMap())
        assertEquals(1, index.totals(null).files)
        assertEquals(1, index.statusTotals.getValue(FileStatus.REVIEW).files)
        assertEquals(listOf("A/photo.jpg"), inventory.entries.filterNot(Entry::folder).map(Entry::path))
        assertEquals(listOf("B/photo.jpg"), inventory.fileAliases.map(Entry::path))
        assertEquals("B/photo.jpg", manualPhotos(tree, index.files("b")).single().entry.path)
        assertEquals("B/photo.jpg", manualPhotos(tree, index.files(null)).single().entry.path)
        assertEquals(AnalysisState.UNREADABLE, manualPhotos(tree, index.files("a")).single().analysis?.state)
    }

    @Test
    fun groupEditsPreserveExcludedOriginalAssignments() {
        val saved = SavedSeries("old", "Old series", setOf("a", "b", "c"))
        val draft = PhotoReviewDraft(
            listOf("a", "b", "c", "d", "e").map(::reviewPhoto),
            listOf(SeriesDraft("old", "Old series", setOf("a", "b", "c")), SeriesDraft("new", "New", setOf("d", "e"))),
            mapOf(saved.id to saved),
        )
        val moved = draft.move(setOf("a"), "new").move(setOf("b"), null)
        assertEquals(mapOf("a" to "new", "b" to null, "d" to "new", "e" to "new"), moved.batch().assignments)
        val excluded = moved.edit(moved.groups.first().copy(include = false))
        assertEquals(mapOf("d" to "new", "e" to "new"), excluded.batch().assignments)
    }

    @Test
    fun excludingADestinationRestoresBothSavedSeriesMembers() {
        val saved = SavedSeries("old", "Old series", setOf("a", "b"))
        val draft = PhotoReviewDraft(
            listOf("a", "b", "c", "d").map(::reviewPhoto),
            listOf(SeriesDraft("old", "Old series", saved.members), SeriesDraft("new", "New", setOf("c", "d"))),
            mapOf(saved.id to saved),
        )
        val moved = draft.move(setOf("a"), "new")
        assertEquals(mapOf("a" to "new", "c" to "new", "d" to "new"), moved.batch().assignments)
        val excluded = moved.edit(moved.groups.last().copy(include = false))
        assertEquals(ReviewBatch(), excluded.batch())
    }

    @Test
    fun excludingASourceRestoresMovesIntoAnInvalidNewSeries() {
        val saved = listOf(
            SavedSeries("a", "A", setOf("a1", "a2", "a3")),
            SavedSeries("b", "B", setOf("b1", "b2", "b3")),
        )
        val draft = seriesReview(saved).newSeries("c", "C", setOf("a1", "b1"))
        val editedPhoto = draft.photos.single { it.id == "a1" }.copy(category = "water", include = true)
        val edited = draft.edit(editedPhoto).edit(draft.groups.single { it.id == "b" }.copy(include = false))

        assertEquals(ReviewBatch(metadata = mapOf("a1" to editedPhoto.metadata)), edited.batch())
        assertEquals(mapOf("a1" to "a", "b1" to "b"), edited.preview().heldMemberships)
    }

    @Test
    fun rollsBackInvalidDestinationsAndKeepsIndependentMovesFromTheSameSeries() {
        val saved = listOf(
            SavedSeries("a", "A", setOf("a1", "a2", "a3")),
            SavedSeries("b", "B", setOf("b1", "b2", "b3")),
            SavedSeries("d", "D", setOf("d1", "d2")),
        )
        val draft = seriesReview(saved, listOf("u", "v", "w"))
            .newSeries("c", "C", setOf("a1", "b1"))
            .newSeries("x", "X", setOf("a2", "d1"))
            .newSeries("y", "Y", setOf("d2", "b2"))
            .newSeries("kept", "Kept", setOf("u", "v"))
            .move(setOf("a3", "w"), null)
        val edited = draft.edit(draft.groups.single { it.id == "b" }.copy(include = false))
            .edit(draft.groups.single { it.id == "a" }.copy(title = "Renamed"))
        val expected = ReviewBatch(
            assignments = mapOf("a2" to "x", "d1" to "x", "a3" to null, "u" to "kept", "v" to "kept", "w" to null),
            titles = mapOf("a" to "Renamed", "x" to "X", "kept" to "Kept"),
        )

        val preview = edited.preview()
        assertEquals(expected, preview.batch)
        assertEquals(mapOf("a1" to "a", "b1" to "b", "b2" to "b", "d2" to "d"), preview.heldMemberships)
        assertEquals(mapOf(
            "a" to setOf("a1"), "b" to setOf("b1", "b2", "b3"), "d" to setOf("d2"),
            "x" to setOf("a2", "d1"), "kept" to setOf("u", "v"),
        ), preview.membersBySeries.mapValues { it.value.toSet() })
        assertEquals(expected, edited.copy(groups = edited.groups.reversed()).batch())

        val includedAgain = edited.edit(edited.groups.single { it.id == "b" }.copy(include = true)).preview()
        assertEquals(draft.batch().assignments, includedAgain.batch.assignments)
        assertEquals(0, includedAgain.heldMembershipChanges)
    }

    @Test
    fun acceptsMovesIntoAnExistingSeriesWithOneRemainingPhoto() {
        val saved = listOf(
            SavedSeries("a", "A", setOf("a1")),
            SavedSeries("b", "B", setOf("b1", "b2")),
        )
        val preview = seriesReview(saved).move(setOf("a1"), "b").move(setOf("b1"), "a").preview()

        assertEquals(ReviewBatch(assignments = mapOf("a1" to "b", "b1" to "a")), preview.batch)
        assertEquals(listOf("b1"), preview.membersBySeries.getValue("a"))
        assertEquals(0, preview.heldMembershipChanges)
    }

    private fun seriesReview(saved: List<SavedSeries>, ungrouped: List<String> = emptyList()) = PhotoReviewDraft(
        (saved.flatMap(SavedSeries::members) + ungrouped).map(::reviewPhoto),
        saved.map { SeriesDraft(it.id, it.title, it.members) },
        saved.associateBy(SavedSeries::id),
    )

    @Test
    fun seriesWithUnreviewedMembersCannotBeEditedOrTargeted() {
        val saved = SavedSeries("saved", "Saved", setOf("visible", "missing"))
        val locked = SeriesDraft(saved.id, saved.title, saved.members)
        val editable = SeriesDraft("proposed", "Proposed", setOf("a", "b"))
        val draft = PhotoReviewDraft(
            listOf("visible", "a", "b").map(::reviewPhoto),
            listOf(locked, editable),
            mapOf(saved.id to saved),
        )

        assertEquals(setOf(saved.id), draft.readOnlySeriesIds)
        assertEquals(draft, draft.edit(locked.copy(title = "New name", include = false)))
        assertEquals(draft, draft.move(locked.members, null))
        assertEquals(draft, draft.move(setOf("visible"), null))
        assertEquals(draft, draft.move(locked.members, editable.id))
        assertEquals(draft, draft.move(editable.members, locked.id))
        assertEquals(draft, draft.newSeries("split", "Split", setOf("visible", "a")))

        val editedPhoto = draft.photos.first().copy(category = "water", include = true)
        val direct = draft.edit(editedPhoto).copy(
            groups = listOf(locked.copy(title = "Changed"), editable.copy(members = editable.members + "missing")),
            standalone = locked.members,
        )
        assertEquals(
            ReviewBatch(
                metadata = mapOf("visible" to editedPhoto.metadata),
                assignments = editable.members.associateWith { editable.id },
                titles = mapOf(editable.id to editable.title),
            ),
            direct.batch(),
        )
        assertEquals(editable.members, direct.preview().membersBySeries.getValue(editable.id).toSet())
    }

    private fun reviewPhoto(id: String) = PhotoDraft(
        PhotoResult(Entry(id, null, "$id.jpg", false, 1, null)),
        null, "", false, null,
    )
}
