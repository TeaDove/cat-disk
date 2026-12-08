package app.catdisk

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CatalogMigrationTest {
    @Test
    fun migratesAnIncompleteScanThenArchivesConflictingAliasDataWithoutDuplicatingMembers() = withCatalog { path, catalog ->
        val original = file("path:A/photo.jpg", "A/photo.jpg")
        val alias = file("path:B/photo.jpg", "B/photo.jpg")
        val unavailable = file("path:missing.jpg", "missing.jpg")
        val stable = original.copy(id = WINDOWS_FILE_ID_PREFIX + "01")
        catalog.saveInventory(source.id, Inventory(listOf(original, alias, unavailable), traversalFinished = true))
        catalog.setStatus(source.id, original.id, FileStatus.CLEANUP)
        catalog.setStatus(source.id, alias.id, FileStatus.PROTECTED)
        catalog.apply(source.id, ReviewBatch(
            metadata = mapOf(original.id to Metadata(null, emptyList()), alias.id to Metadata("car", listOf("car"))),
            assignments = mapOf(original.id to "chosen", alias.id to "alternate", unavailable.id to "missing"),
            titles = mapOf("chosen" to "Chosen", "alternate" to "Alternate", "missing" to "Missing"),
        ))
        val oldAnalysis = Analysis(AnalysisState.READY, "hash", floatArrayOf(1f, 0f), TagProposal("water", listOf("water")))
        catalog.saveAnalysis(source.id, original.id, "model", oldAnalysis, 42L)

        val partial = Inventory(listOf(stable))
        assertEquals(InventoryMigration(1, 0), catalog.saveInventory(source.id, partial))
        assertEquals(InventoryMigration(0, 0), catalog.saveInventory(source.id, partial))
        assertFalse(catalog.inventory(source.id).traversalFinished)
        assertEquals(42L, catalog.inventory(source.id).entries.single().capturedMs)
        assertContentEquals(oldAnalysis.embedding, catalog.analysis(source.id, stable.id, "model")?.embedding)
        assertNull(catalog.analysis(source.id, original.id, "model"))
        assertEquals("alternate", catalog.reviews(source.id).getValue(alias.id).seriesId)

        val full = partial.copy(traversalFinished = true, fileAliases = listOf(stable.copy(path = alias.path)))
        assertEquals(InventoryMigration(1, 1), catalog.saveInventory(source.id, full))
        assertEquals(InventoryMigration(0, 0), catalog.saveInventory(source.id, full))
        val recovered = Catalog(path.toString())
        val review = recovered.reviews(source.id).getValue(stable.id)
        assertEquals(FileStatus.PROTECTED, review.manualStatus)
        assertEquals("chosen", review.seriesId)
        assertTrue(review.metadataConfirmed)
        assertNull(review.category)
        assertEquals(emptyList(), review.tags)
        assertFalse(review.standalone)
        assertEquals(setOf(stable.id, unavailable.id), recovered.reviews(source.id).keys)
        assertEquals(listOf(
            SavedSeries("chosen", "Chosen", setOf(stable.id)),
            SavedSeries("missing", "Missing", setOf(unavailable.id)),
        ), recovered.series(source.id))
        assertEquals(listOf(
            listOf(alias.id, stable.id, "protected", "car", "[\"car\"]", "alternate", "Alternate"),
            listOf(stable.id, stable.id, "cleanup_candidate", "", "[]", "chosen", "Chosen"),
        ), archivedReviews(path))
    }

    @Test
    fun rollsBackTheInventoryAndEarlierRekeysWhenAMigrationFails() = withCatalog { path, catalog ->
        val first = file("path:a.jpg", "a.jpg")
        val second = file("path:b.jpg", "b.jpg")
        catalog.saveInventory(source.id, Inventory(listOf(first, second), traversalFinished = true))
        catalog.apply(source.id, ReviewBatch(metadata = mapOf(
            first.id to Metadata("water", listOf("water")), second.id to Metadata("car", listOf("car")),
        )))
        BundledSQLiteDriver().open(path.toString()).use {
            it.execSQL("UPDATE review SET tags_json='invalid' WHERE entry_id='path:b.jpg'")
        }
        val fresh = Inventory(listOf(
            first.copy(id = WINDOWS_FILE_ID_PREFIX + "01"), second.copy(id = WINDOWS_FILE_ID_PREFIX + "02"),
        ))

        assertFails { catalog.saveInventory(source.id, fresh) }
        assertEquals(listOf(first, second), catalog.inventory(source.id).entries)
        assertTrue(catalog.inventory(source.id).traversalFinished)
        assertEquals(emptyList(), archivedReviews(path))

        BundledSQLiteDriver().open(path.toString()).use {
            it.execSQL("UPDATE review SET tags_json='[\"car\"]' WHERE entry_id='path:b.jpg'")
        }
        assertEquals(InventoryMigration(2, 0), catalog.saveInventory(source.id, fresh))
        assertEquals(InventoryMigration(0, 0), catalog.saveInventory(source.id, fresh))
        assertEquals(listOf("water", "car"), fresh.entries.map { catalog.reviews(source.id).getValue(it.id).category })
    }

    @Test
    fun preparesExtendedWindowsPathsForDrivesAndNetworkShares() {
        assertEquals("""\\?\C:\folder\photo.jpg""", windowsExtendedPath("""C:\folder\photo.jpg"""))
        assertEquals("""\\?\UNC\server\share\photo.jpg""", windowsExtendedPath("""\\server\share\photo.jpg"""))
        assertEquals("""\\?\C:\folder\photo.jpg""", windowsExtendedPath("""\\?\C:\folder\photo.jpg"""))
    }

    private val source = Source("fixture", "fixture", "Fixture")

    private fun file(id: String, path: String) = Entry(id, null, path, false, 1, null)

    private inline fun withCatalog(action: (Path, Catalog) -> Unit) {
        val root = Files.createTempDirectory("cat-disk-migration")
        try {
            val path = root.resolve("catalog.db")
            val catalog = Catalog(path.toString())
            catalog.saveSource(source)
            action(path, catalog)
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    private fun archivedReviews(path: Path): List<List<String>> = BundledSQLiteDriver().open(path.toString()).use { db ->
        db.prepare(
            "SELECT original_entry_id,stable_entry_id,manual_status,category_id,tags_json,series_id,series_title " +
                "FROM identity_review_archive ORDER BY archive_id",
        ).use { rows ->
            buildList {
                while (rows.step()) add((0..6).map(rows::getText))
            }
        }
    }
}
