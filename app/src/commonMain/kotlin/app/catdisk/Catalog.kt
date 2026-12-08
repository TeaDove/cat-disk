package app.catdisk

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.serialization.json.Json

data class SavedSeries(val id: String, val title: String, val members: Set<String>)
data class InventoryMigration(val entries: Int, val conflicts: Int)
data class Metadata(val category: String?, val tags: List<String>)
data class ReviewBatch(
    val metadata: Map<String, Metadata> = emptyMap(),
    val assignments: Map<String, String?> = emptyMap(),
    val titles: Map<String, String> = emptyMap(),
)

enum class AnalysisState(val label: String) {
    READY("Ready"),
    UNCERTAIN("Uncertain prediction"),
    UNSUPPORTED("Unsupported image format"),
    UNREADABLE("Image could not be read"),
    FAILED("Local inference failed"),
}

data class Analysis(
    val state: AnalysisState,
    val fingerprint: String? = null,
    val embedding: FloatArray? = null,
    val proposal: TagProposal? = null,
    val detail: String? = null,
)

class Catalog(private val path: String) {
    private val driver = BundledSQLiteDriver()

    init {
        db { connection ->
            connection.execSQL("PRAGMA journal_mode=WAL")
            schema.forEach(connection::execSQL)
        }
    }

    fun saveSource(source: Source) = db {
        it.execute(
            "INSERT INTO sources VALUES (?,?,?) ON CONFLICT(locator) DO UPDATE SET display_name=excluded.display_name",
            source.id, source.locator, source.name,
        )
    }

    fun sources(): List<Source> = db {
        it.rows("SELECT id,locator,display_name FROM sources ORDER BY display_name,id") {
            Source(getText(0), getText(1), getText(2))
        }
    }

    fun inventory(source: String): Inventory = db { connection ->
        val entries = connection.rows(
            """
            SELECT id,parent_id,relative_path,kind,bytes,modified_ms,captured_ms
            FROM entries WHERE source_id=? AND present=1 ORDER BY relative_path,id
            """.trimIndent(),
            source,
        ) {
            Entry(getText(0), textOrNull(1), getText(2), getText(3) == "folder",
                longOrNull(4), longOrNull(5), longOrNull(6))
        }
        val state = connection.rows("SELECT complete,gaps_json FROM scan_state WHERE source_id=?", source) {
            val gaps = Json.decodeFromString<List<List<String>>>(getText(1)).map { Gap(it[0], it[1]) }
            (getLong(0) == 1L) to gaps
        }.singleOrNull()
        Inventory(entries, state?.second.orEmpty(), state?.first ?: false)
    }

    fun saveInventory(source: String, scan: Inventory) = transaction { connection ->
        connection.execute("UPDATE entries SET present=0 WHERE source_id=?", source)
        connection.prepare(
            """
            INSERT INTO entries VALUES (?,?,?,?,?,?,?,?,1)
            ON CONFLICT(source_id,id) DO UPDATE SET
                parent_id=excluded.parent_id, relative_path=excluded.relative_path, kind=excluded.kind,
                bytes=excluded.bytes, modified_ms=excluded.modified_ms, present=1
            """.trimIndent(),
        ).use { statement ->
            for (entry in scan.entries) {
                statement.bind(source, entry.id, entry.parentId, entry.path,
                    if (entry.folder) "folder" else "file", entry.bytes, entry.modifiedMs, entry.capturedMs)
                statement.step()
                statement.reset()
            }
        }
        val migration = connection.migratePathEntries(source, scan)
        connection.execute(
            """
            INSERT INTO scan_state VALUES (?,?,?)
            ON CONFLICT(source_id) DO UPDATE SET complete=excluded.complete,gaps_json=excluded.gaps_json
            """.trimIndent(),
            source, if (scan.traversalFinished) 1L else 0L,
            Json.encodeToString(scan.gaps.map { listOf(it.path, it.reason) }),
        )
        migration
    }

    fun reviews(source: String): Map<String, Review> = db {
        it.rows(
            """
            SELECT review.entry_id,manual_status,category_id,tags_json,series_id,standalone.entry_id
            FROM review LEFT JOIN series_standalone AS standalone USING(source_id,entry_id) WHERE review.source_id=?
            """.trimIndent(),
            source,
        ) {
            val category = textOrNull(2)
            val tags = Json.decodeFromString<List<String>>(getText(3))
            getText(0) to Review(
                manualStatus = textOrNull(1)?.let(FileStatus::fromId),
                category = category?.takeIf(String::isNotEmpty),
                tags = tags,
                seriesId = textOrNull(4),
                standalone = !isNull(5),
                metadataConfirmed = category != null || tags.isNotEmpty(),
            )
        }.toMap()
    }

    fun series(source: String): List<SavedSeries> = db { connection ->
        val members = connection.rows(
            "SELECT series_id,entry_id FROM review WHERE source_id=? AND series_id IS NOT NULL", source,
        ) { getText(0) to getText(1) }.groupBy({ it.first }, { it.second })
        connection.rows("SELECT id,title FROM series WHERE source_id=? ORDER BY title,id", source) {
            SavedSeries(getText(0), getText(1), members[getText(0)].orEmpty().toSet())
        }
    }

    fun setStatus(source: String, entry: String, status: FileStatus?) = db {
        require(status != FileStatus.REVIEW)
        it.execute(
            """
            INSERT INTO review(source_id,entry_id,manual_status) VALUES (?,?,?)
            ON CONFLICT(source_id,entry_id) DO UPDATE SET manual_status=excluded.manual_status
            """.trimIndent(),
            source, entry, status?.id,
        )
    }

    fun apply(source: String, batch: ReviewBatch) = transaction { connection ->
        for ((entry, metadata) in batch.metadata) {
            connection.execute(
                """
                INSERT INTO review(source_id,entry_id,category_id,tags_json) VALUES (?,?,?,?)
                ON CONFLICT(source_id,entry_id) DO UPDATE SET
                    category_id=excluded.category_id,tags_json=excluded.tags_json
                """.trimIndent(),
                source, entry, metadata.category.orEmpty(), Json.encodeToString(metadata.tags.distinct()),
            )
        }
        for ((id, title) in batch.titles) {
            require(title.isNotBlank()) { "Enter a title for every selected series" }
            connection.execute(
                "INSERT INTO series VALUES (?,?,?) ON CONFLICT(source_id,id) DO UPDATE SET title=excluded.title",
                source, id, title.trim(),
            )
        }
        for ((entry, series) in batch.assignments) {
            connection.execute(
                """
                INSERT INTO review(source_id,entry_id,series_id) VALUES (?,?,?)
                ON CONFLICT(source_id,entry_id) DO UPDATE SET series_id=excluded.series_id
                """.trimIndent(),
                source, entry, series,
            )
            if (series == null) {
                connection.execute("INSERT OR IGNORE INTO series_standalone VALUES (?,?)", source, entry)
            } else {
                connection.execute("DELETE FROM series_standalone WHERE source_id=? AND entry_id=?", source, entry)
            }
        }
        connection.deleteEmptySeries(source)
    }

    fun analysis(source: String, entry: String, revision: String): Analysis? = db {
        it.rows(
            """
            SELECT state,fingerprint,embedding,proposal_json FROM analysis
            WHERE source_id=? AND entry_id=? AND model_revision=?
            """.trimIndent(),
            source, entry, revision,
        ) {
            val state = AnalysisState.valueOf(getText(0))
            val values = textOrNull(3)?.let { Json.decodeFromString<List<String>>(it) }.orEmpty()
            val proposal = if (state == AnalysisState.READY || state == AnalysisState.UNCERTAIN) {
                TagProposal(values.first(), values.drop(1), state == AnalysisState.UNCERTAIN)
            } else null
            Analysis(state, textOrNull(1), if (isNull(2)) null else decodeVector(getBlob(2)),
                proposal, if (proposal == null) values.firstOrNull() else null)
        }.singleOrNull()
    }

    fun saveAnalysis(source: String, entry: String, revision: String, result: Analysis, capturedMs: Long?) =
        transaction { connection ->
            val values = result.proposal?.let { listOf(it.category) + it.tags } ?: listOfNotNull(result.detail)
            connection.execute(
                """
                INSERT INTO analysis VALUES (?,?,?,?,?,?,?)
                ON CONFLICT(source_id,entry_id,model_revision) DO UPDATE SET state=excluded.state,
                    fingerprint=excluded.fingerprint,embedding=excluded.embedding,proposal_json=excluded.proposal_json
                """.trimIndent(),
                source, entry, revision, result.state.name, result.fingerprint,
                result.embedding?.let(::encodeVector), Json.encodeToString(values),
            )
            if (result.embedding != null) {
                connection.execute(
                    "UPDATE entries SET captured_ms=? WHERE source_id=? AND id=?", capturedMs, source, entry,
                )
            }
        }

    private fun <T> db(action: (SQLiteConnection) -> T): T = driver.open(path).use {
        it.execSQL("PRAGMA foreign_keys=ON")
        it.execSQL("PRAGMA busy_timeout=5000")
        action(it)
    }

    private fun <T> transaction(action: (SQLiteConnection) -> T): T = db { connection ->
        connection.execSQL("BEGIN IMMEDIATE")
        try {
            action(connection).also { connection.execSQL("COMMIT") }
        } catch (error: Throwable) {
            connection.execSQL("ROLLBACK")
            throw error
        }
    }
}

private fun SQLiteConnection.migratePathEntries(source: String, inventory: Inventory): InventoryMigration {
    if (inventory.entries.none { it.id.startsWith(WINDOWS_FILE_ID_PREFIX) }) return InventoryMigration(0, 0)
    val previous = rows("SELECT id,kind FROM entries WHERE source_id=? AND id GLOB 'path:*'", source) {
        getText(0) to getText(1)
    }.toMap()
    if (previous.isEmpty()) return InventoryMigration(0, 0)

    var migrated = 0
    var conflicts = 0
    for (entry in inventory.entries.asSequence() + inventory.fileAliases.asSequence()) {
        val oldId = "path:${entry.path}"
        val kind = if (entry.folder) "folder" else "file"
        if (!entry.id.startsWith(WINDOWS_FILE_ID_PREFIX) || previous[oldId] != kind) continue
        if (migratePathReview(source, oldId, entry.id)) conflicts++
        movePathCache(source, oldId, entry.id)
        execute("DELETE FROM entries WHERE source_id=? AND id=?", source, oldId)
        migrated++
    }
    if (migrated > 0) deleteEmptySeries(source)
    return InventoryMigration(migrated, conflicts)
}

private data class StoredReview(
    val status: String?,
    val category: String?,
    val tags: List<String>,
    val series: String?,
    val standalone: Boolean,
) {
    val hasMetadata get() = category != null || tags.isNotEmpty()
    val hasMembership get() = series != null || standalone

    fun conflictsWith(other: StoredReview): Boolean =
        (status != null && other.status != null && status != other.status) ||
            (hasMetadata && other.hasMetadata && (category != other.category || tags != other.tags)) ||
            (hasMembership && other.hasMembership && (series != other.series || standalone != other.standalone))
}

private fun SQLiteConnection.migratePathReview(source: String, oldId: String, stableId: String): Boolean {
    val legacy = storedReview(source, oldId) ?: return false
    val current = storedReview(source, stableId)
    val conflict = current?.conflictsWith(legacy) == true
    val metadata = current?.takeIf(StoredReview::hasMetadata) ?: legacy
    val membership = current?.takeIf(StoredReview::hasMembership) ?: legacy
    val protection = FileStatus.PROTECTED.id
    val status = if (current?.status == protection || legacy.status == protection) protection else current?.status ?: legacy.status
    if (conflict) {
        archivePathReview(source, oldId, stableId, legacy)
        if (current != null && current.status != null && current.status != status) {
            archivePathReview(source, stableId, stableId, current)
        }
    }
    execute(
        """
        INSERT INTO review(source_id,entry_id,manual_status,category_id,tags_json,series_id) VALUES (?,?,?,?,?,?)
        ON CONFLICT(source_id,entry_id) DO UPDATE SET manual_status=excluded.manual_status,
            category_id=excluded.category_id,tags_json=excluded.tags_json,series_id=excluded.series_id
        """.trimIndent(),
        source, stableId, status, metadata.category, Json.encodeToString(metadata.tags), membership.series,
    )
    if (membership.standalone) execute("INSERT OR IGNORE INTO series_standalone VALUES (?,?)", source, stableId)
    execute("DELETE FROM series_standalone WHERE source_id=? AND entry_id=?", source, oldId)
    execute("DELETE FROM review WHERE source_id=? AND entry_id=?", source, oldId)
    return conflict
}

private fun SQLiteConnection.storedReview(source: String, id: String): StoredReview? =
    rows(
        """
        SELECT review.manual_status, review.category_id, COALESCE(review.tags_json,'[]'), review.series_id, standalone.entry_id
        FROM entries
        LEFT JOIN review ON review.source_id=entries.source_id AND review.entry_id=entries.id
        LEFT JOIN series_standalone AS standalone ON standalone.source_id=entries.source_id AND standalone.entry_id=entries.id
        WHERE entries.source_id=? AND entries.id=? AND (review.entry_id IS NOT NULL OR standalone.entry_id IS NOT NULL)
        """.trimIndent(),
        source, id,
    ) {
        StoredReview(textOrNull(0), textOrNull(1), Json.decodeFromString<List<String>>(getText(2)), textOrNull(3), !isNull(4))
    }.singleOrNull()

private fun SQLiteConnection.archivePathReview(source: String, oldId: String, stableId: String, review: StoredReview) =
    execute(
        """
        INSERT INTO identity_review_archive(
            source_id,original_entry_id,stable_entry_id,manual_status,category_id,tags_json,series_id,series_title,standalone
        ) VALUES (?,?,?,?,?,?,?,(SELECT title FROM series WHERE source_id=? AND id=?),?)
        """.trimIndent(),
        source, oldId, stableId, review.status, review.category, Json.encodeToString(review.tags), review.series,
        source, review.series, if (review.standalone) 1L else 0L,
    )

private fun SQLiteConnection.movePathCache(source: String, oldId: String, stableId: String) {
    execute(
        """
        UPDATE entries SET captured_ms=COALESCE(captured_ms,(SELECT captured_ms FROM entries WHERE source_id=? AND id=?))
        WHERE source_id=? AND id=?
        """.trimIndent(),
        source, oldId, source, stableId,
    )
    execute(
        """
        INSERT INTO analysis
            SELECT source_id,?,model_revision,state,fingerprint,embedding,proposal_json
            FROM analysis WHERE source_id=? AND entry_id=?
        ON CONFLICT(source_id,entry_id,model_revision) DO NOTHING
        """.trimIndent(),
        stableId, source, oldId,
    )
    execute("DELETE FROM analysis WHERE source_id=? AND entry_id=?", source, oldId)
}

private fun SQLiteConnection.deleteEmptySeries(source: String) = execute(
    """
    DELETE FROM series WHERE source_id=? AND
        NOT EXISTS (SELECT 1 FROM review WHERE review.source_id=series.source_id AND review.series_id=series.id)
    """.trimIndent(),
    source,
)

private fun SQLiteConnection.execute(sql: String, vararg args: Any?) = prepare(sql).use {
    it.bind(*args)
    it.step()
    Unit
}

private fun <T> SQLiteConnection.rows(sql: String, vararg args: Any?, row: SQLiteStatement.() -> T): List<T> =
    prepare(sql).use {
        it.bind(*args)
        buildList { while (it.step()) add(it.row()) }
    }

private fun SQLiteStatement.bind(vararg args: Any?) = args.forEachIndexed { index, value ->
    val column = index + 1
    when (value) {
        null -> bindNull(column)
        is String -> bindText(column, value)
        is Long -> bindLong(column, value)
        is ByteArray -> bindBlob(column, value)
        else -> error("Invalid SQLite argument")
    }
}

private fun SQLiteStatement.textOrNull(index: Int) = if (isNull(index)) null else getText(index)
private fun SQLiteStatement.longOrNull(index: Int) = if (isNull(index)) null else getLong(index)

private fun encodeVector(vector: FloatArray) = ByteArray(vector.size * 4) { offset ->
    (vector[offset / 4].toBits() ushr (8 * (offset % 4))).toByte()
}

private fun decodeVector(blob: ByteArray): FloatArray {
    require(blob.size % 4 == 0) { "Invalid stored embedding" }
    return FloatArray(blob.size / 4) { index ->
        var bits = 0
        repeat(4) { byte -> bits = bits or ((blob[index * 4 + byte].toInt() and 255) shl (byte * 8)) }
        Float.fromBits(bits)
    }
}
