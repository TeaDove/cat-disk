package app.catdisk

import java.awt.Color
import java.awt.color.ColorSpace
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.time.Instant
import java.util.TimeZone
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeNoException
import org.junit.Assume.assumeTrue

class DesktopWorkflowTest {
    @Test
    fun photoFixtureSupportsBatchReviewAndRestartWithoutChangingSources() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media")).toFile()
            val state = Files.createDirectory(root.resolve("app")).toFile()
            val group = File(media, "nested").apply { mkdir() }
            jpeg(File(media, "water-1.jpg"), Color.BLUE, "2024:01:01 10:00:00")
            jpeg(File(group, "water-2.jpg"), Color.BLUE, "2024:01:01 10:04:00")
            jpeg(File(group, "car-1.jpg"), Color.RED, "2024:01:01 14:01:00")
            jpeg(File(media, "car-2.jpg"), Color.RED, "2024:01:01 14:09:00")
            jpeg(File(media, "isolated.jpg"), Color.GREEN, "2024:01:02 11:15:00")
            File(media, "damaged.jpg").writeBytes(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0x11))
            File(media, "unsupported.gif").writeText("GIF89a")
            File(media, "empty.txt").createNewFile()
            val before = hashes(media)

            val platform = DesktopServices(state)
            val source = Source("fixture", media.path, "Fixture")
            val catalog = Catalog(platform.catalogPath)
            catalog.saveSource(source)
            val tree = platform.tree(source)
            val inventory = scan(tree) {}
            catalog.saveInventory(source.id, inventory)
            val map = DiskIndex(inventory, emptyMap())
            assertEquals(8, map.totals(null).files, inventory.gaps.toString())
            assertEquals(media.walkTopDown().filter(File::isFile).sumOf(File::length), map.totals(null).bytes)

            val results = analyzePhotos(tree, PixelModel, catalog, source, map.files(null), { false }) {}
            assertEquals(7, results.size)
            assertEquals(1, results.count { it.analysis?.state == AnalysisState.UNREADABLE })
            assertEquals(1, results.count { it.analysis?.state == AnalysisState.UNSUPPORTED })
            val draft = buildDraft(results, emptyMap(), emptyList(), platform)
            assertEquals(2, draft.groups.size)
            assertEquals(1, results.count { it.entry.name == "isolated.jpg" && it.entry.id !in draft.groupByMember })
            val water = draft.groups.single { it.title == "Water" }
            val car = draft.groups.single { it.title == "Car" }
            val carPhoto = draft.photos.first { it.id in car.members }
            val isolated = draft.photos.single { it.result.entry.name == "isolated.jpg" }
            val edits = draft.move(setOf(carPhoto.id), null).edit(water.copy(title = "Lake trip"))
                .edit(carPhoto.copy(category = "other", tagsText = "vehicle, road"))
                .edit(isolated.copy(category = null, tagsText = ""))
            catalog.setStatus(source.id, carPhoto.id, FileStatus.PROTECTED)
            catalog.apply(source.id, edits.batch())

            val reopened = Catalog(platform.catalogPath)
            assertEquals(listOf(source), reopened.sources())
            assertEquals("Lake trip", reopened.series(source.id).single().title)
            val kept = reopened.reviews(source.id).getValue(carPhoto.id)
            assertEquals(null, kept.seriesId)
            assertTrue(kept.standalone)
            assertEquals(listOf("vehicle", "road"), kept.tags)
            assertEquals(FileStatus.PROTECTED, kept.status)
            val rerun = analyzePhotos(tree, PixelModel, reopened, source, map.files(null), { false }) {}
            val reviewedAgain = buildDraft(rerun, reopened.reviews(source.id), reopened.series(source.id), platform)
            val confirmed = reviewedAgain.photos.single { it.id == carPhoto.id }
            assertEquals("other", confirmed.category)
            assertFalse(confirmed.include)
            val explicitlyEmpty = reviewedAgain.photos.single { it.id == isolated.id }
            assertEquals(Metadata(null, emptyList()), explicitlyEmpty.confirmed)
            assertEquals(Metadata(null, emptyList()), explicitlyEmpty.metadata)
            assertFalse(explicitlyEmpty.include)
            assertEquals(FileStatus.ORGANIZED, reopened.reviews(source.id).getValue(isolated.id).status)
            assertEquals(before, hashes(media))

            assertFails {
                reopened.apply(source.id, ReviewBatch(
                    metadata = linkedMapOf(carPhoto.id to Metadata("food", emptyList()), "missing" to Metadata("car", emptyList())),
                ))
            }
            assertEquals(kept, reopened.reviews(source.id).getValue(carPhoto.id))
        }
    }

    @Test
    fun movingOnePhotoKeepsTheSavedSeriesAndItsUntouchedMember() = runBlocking {
        withTemporaryDirectory { root ->
            val platform = DesktopServices(root.resolve("app").toFile())
            val source = Source("fixture", root.toString(), "Fixture")
            val catalog = Catalog(platform.catalogPath)
            val entries = (1..4).map { Entry("p$it", null, "photo-$it.jpg", false, 1, null) }
            val photos = entries.map { PhotoResult(it) }
            catalog.saveSource(source)
            catalog.saveInventory(source.id, Inventory(entries, traversalFinished = true))
            catalog.apply(source.id, ReviewBatch(
                metadata = mapOf("p2" to Metadata("water", listOf("water"))),
                assignments = mapOf("p1" to "a", "p2" to "a", "p3" to "b", "p4" to "b"),
                titles = mapOf("a" to "A", "b" to "B"),
            ))
            val untouched = catalog.reviews(source.id).getValue("p2")

            fun review(db: Catalog) = buildDraft(photos, db.reviews(source.id), db.series(source.id), platform)

            val moved = review(catalog).move(setOf("p1"), "b")
            assertEquals(ReviewBatch(assignments = mapOf("p1" to "b")), moved.batch())
            catalog.apply(source.id, moved.batch())

            val reopened = Catalog(platform.catalogPath)
            assertEquals(untouched, reopened.reviews(source.id).getValue("p2"))
            assertFalse(untouched.standalone)
            assertEquals(listOf(SavedSeries("a", "A", setOf("p2")), SavedSeries("b", "B", setOf("p1", "p3", "p4"))),
                reopened.series(source.id))

            val remaining = review(reopened)
            val renamed = remaining.edit(remaining.groups.single { it.id == "a" }.copy(title = "Remaining"))
            assertEquals(ReviewBatch(titles = mapOf("a" to "Remaining")), renamed.batch())
            reopened.apply(source.id, renamed.batch())
            assertEquals(SavedSeries("a", "Remaining", setOf("p2")), reopened.series(source.id).single { it.id == "a" })
            assertEquals(untouched, reopened.reviews(source.id).getValue("p2"))

            val dissolved = review(reopened).move(setOf("p2"), null)
            assertEquals(ReviewBatch(assignments = mapOf("p2" to null)), dissolved.batch())
            reopened.apply(source.id, dissolved.batch())
            assertEquals("b", reopened.series(source.id).single().id)
            assertTrue(reopened.reviews(source.id).getValue("p2").standalone)
        }
    }

    @Test
    fun malformedExifTimeLeavesUsablePhotosStandalone() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media")).toFile()
            jpeg(File(media, "malformed.jpg"), Color.BLUE, "2024:02:30 10:00:00")
            jpeg(File(media, "dated.jpg"), Color.BLUE, "2024:02:29 10:04:00")
            val platform = DesktopServices(root.resolve("app").toFile())
            val source = Source("fixture", media.path, "Fixture")
            val catalog = Catalog(platform.catalogPath)
            val tree = platform.tree(source)
            val inventory = scan(tree) {}
            catalog.saveSource(source)
            catalog.saveInventory(source.id, inventory)

            val malformedEntry = inventory.entries.single { it.name == "malformed.jpg" }
            val legacyResult = Analysis(
                AnalysisState.READY, hashes(media).getValue(malformedEntry.path), floatArrayOf(1f, 0f, 0f, 0f),
                TagProposal("water", listOf("water")),
            )
            catalog.saveAnalysis(source.id, malformedEntry.id, "$MODEL_REVISION/labels-$LABEL_VERSION",
                legacyResult, captureTime("2024:02:29 10:00:00", "+00:00"))

            val results = analyzePhotos(tree, PixelModel, catalog, source, inventory.entries, { false }) {}
            assertEquals(2, results.size)
            val malformed = results.single { it.entry.name == "malformed.jpg" }
            assertEquals(AnalysisState.READY, malformed.analysis?.state)
            assertNull(malformed.entry.capturedMs)
            assertNull(captureTime("2024:02:29 10:00:00", "+99:00"))
            assertTrue(buildDraft(results, emptyMap(), emptyList(), platform).groups.isEmpty())
        }
    }

    @Test
    fun cachedEmbeddingsUseTheCurrentZoneForOffsetlessTimes() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media")).toFile()
            jpeg(File(media, "local.jpg"), Color.BLUE, "2024:02:29 10:00:00")
            jpeg(File(media, "fixed.jpg"), Color.BLUE, "2024:02:29 10:04:00", "+00:00")
            val platform = DesktopServices(root.resolve("app").toFile())
            val source = Source("fixture", media.path, "Fixture")
            val catalog = Catalog(platform.catalogPath)
            val tree = platform.tree(source)
            val inventory = scan(tree) {}
            catalog.saveSource(source)
            catalog.saveInventory(source.id, inventory)

            val zone = TimeZone.getDefault()
            try {
                TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
                val first = analyzePhotos(tree, PixelModel, catalog, source, inventory.entries, { false }) {}
                assertEquals(1, buildDraft(first, emptyMap(), emptyList(), platform).groups.size)

                TimeZone.setDefault(TimeZone.getTimeZone("GMT+03:00"))
                val cacheOnly = object : LocalModel by PixelModel {
                    override fun open(): Embedder = object : Embedder by PixelModel.open() {
                        override fun image(png: ByteArray): FloatArray = error("Expected a cached embedding")
                    }
                }
                val reopened = Catalog(platform.catalogPath)
                val rerun = analyzePhotos(tree, cacheOnly, reopened, source, inventory.entries, { false }) {}
                assertEquals(first.map { it.entry.id }, rerun.map { it.entry.id })
                for ((before, after) in first.zip(rerun)) {
                    assertContentEquals(assertNotNull(before.analysis?.embedding), assertNotNull(after.analysis?.embedding))
                }
                val captured = mapOf(
                    "local.jpg" to Instant.parse("2024-02-29T07:00:00Z").toEpochMilli(),
                    "fixed.jpg" to Instant.parse("2024-02-29T10:04:00Z").toEpochMilli(),
                )
                assertEquals(captured, rerun.associate { it.entry.name to it.entry.capturedMs })
                assertEquals(captured, reopened.inventory(source.id).entries.associate { it.name to it.capturedMs })
                assertTrue(buildDraft(rerun, emptyMap(), emptyList(), platform).groups.isEmpty())
            } finally {
                TimeZone.setDefault(zone)
            }
        }
    }

    @Test
    fun ignoresMatchingEmbeddingsFromThePreviousDecoderRevision() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media")).toFile()
            val image = BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB).apply { setRGB(0, 0, Color.BLUE.rgb) }
            check(ImageIO.write(image, "PNG", File(media, "photo.png")))
            val platform = DesktopServices(root.resolve("app").toFile())
            val source = Source("fixture", media.path, "Fixture")
            val catalog = Catalog(platform.catalogPath)
            val tree = platform.tree(source)
            val inventory = scan(tree) {}
            val entry = inventory.entries.single()
            catalog.saveSource(source)
            catalog.saveInventory(source.id, inventory)

            val oldRevision = "$MODEL_REVISION/labels-$LABEL_VERSION/exif-time-2"
            val old = Analysis(AnalysisState.READY, tree.image(entry, 512).fingerprint,
                floatArrayOf(0f, 1f, 0f, 0f), TagProposal("car", listOf("car")))
            catalog.saveAnalysis(source.id, entry.id, oldRevision, old, null)

            val refreshed = analyzePhotos(tree, PixelModel, catalog, source, listOf(entry), { false }) {}.single().analysis
            assertEquals(old.fingerprint, refreshed?.fingerprint)
            assertContentEquals(floatArrayOf(1f, 0f, 0f, 0f), refreshed?.embedding)
            assertContentEquals(floatArrayOf(1f, 0f, 0f, 0f), catalog.analysis(source.id, entry.id, CACHE_REVISION)?.embedding)
        }
    }

    @Test
    fun scopedAndPartialReviewsPreserveSavedSeriesUntilAllMembersAreAvailable() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media")).toFile()
            val nested = File(media, "nested").apply { mkdir() }
            jpeg(File(media, "outside.jpg"), Color.BLUE, "2024:02:29 10:00:00")
            jpeg(File(nested, "inside.jpg"), Color.BLUE, "2024:02:29 10:04:00")
            val platform = DesktopServices(root.resolve("app").toFile())
            val source = Source("fixture", media.path, "Fixture")
            val catalog = Catalog(platform.catalogPath)
            val tree = platform.tree(source)
            val inventory = scan(tree) {}
            val files = inventory.entries.filterNot(Entry::folder)
            val members = files.mapTo(hashSetOf(), Entry::id)
            val group = SavedSeries("series", "Saved series", members)
            catalog.saveSource(source)
            catalog.saveInventory(source.id, inventory)
            catalog.apply(source.id, ReviewBatch(
                assignments = members.associateWith { group.id }, titles = mapOf(group.id to group.title),
            ))

            fun review(entries: List<Entry>) = buildDraft(
                manualPhotos(tree, entries), catalog.reviews(source.id), catalog.series(source.id), platform,
            )

            val folder = inventory.entries.single(Entry::folder)
            val scoped = review(DiskIndex(inventory, emptyMap()).files(folder.id))
            assertEquals(setOf(group.id), scoped.readOnlySeriesIds)
            assertEquals(ReviewBatch(), scoped.move(members, null).batch())

            catalog.saveInventory(source.id, Inventory(listOf(folder, scoped.photos.single().result.entry)))
            val partialFiles = catalog.inventory(source.id).entries.filterNot(Entry::folder)
            val partial = review(partialFiles)
            assertEquals(setOf(group.id), partial.readOnlySeriesIds)
            val renamed = partial.edit(partial.groups.single().copy(title = "Changed"))
            catalog.apply(source.id, renamed.batch())
            assertEquals(group, catalog.series(source.id).single())

            catalog.saveInventory(source.id, inventory)
            val full = review(catalog.inventory(source.id).entries.filterNot(Entry::folder))
            assertTrue(full.readOnlySeriesIds.isEmpty())
            catalog.apply(source.id, full.edit(full.groups.single().copy(title = "Changed")).batch())
            assertEquals(group.copy(title = "Changed"), catalog.series(source.id).single())
        }
    }

    @Test
    fun childScopeAndRootReviewUseAnAccessibleHardLinkOnce() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media"))
            val first = Files.createDirectory(media.resolve("A")).resolve("photo.jpg")
            val second = Files.createDirectory(media.resolve("B")).resolve("photo.jpg")
            jpeg(first.toFile(), Color.BLUE, "2024:02:29 10:00:00")
            val windows = System.getProperty("os.name").startsWith("Windows")
            val ntfs = windows && Files.getFileStore(media).type().equals("NTFS", ignoreCase = true)
            if (windows && System.getenv("GITHUB_ACTIONS") == "true") assertTrue(ntfs, "Expected NTFS on Windows CI")
            try {
                Files.createLink(second, first)
            } catch (error: IOException) {
                if (!windows || ntfs) throw error
                assumeNoException(error)
            }

            val platform = DesktopServices(root.resolve("app").toFile())
            val source = Source("fixture", media.toString(), "Fixture")
            val tree = platform.tree(source)
            val inventory = scan(tree) {}
            if (ntfs) {
                assertTrue(inventory.entries.filterNot(Entry::folder).single().id.startsWith(WINDOWS_FILE_ID_PREFIX))
            } else if (windows) {
                assumeTrue(inventory.entries.filterNot(Entry::folder).none { it.id.startsWith("path:") })
            }
            assertEquals(1, inventory.fileAliases.size)
            val index = DiskIndex(inventory, emptyMap())
            assertEquals(1, index.totals(null).files)
            assertEquals(Files.size(first), index.totals(null).bytes)
            val folder = inventory.entries.single { it.path == "B" }
            val catalog = Catalog(platform.catalogPath)
            catalog.saveSource(source)
            catalog.saveInventory(source.id, inventory)

            val scoped = analyzePhotos(tree, PixelModel, catalog, source, index.files(folder.id), { false }) {}
            assertEquals("B/photo.jpg", scoped.single().entry.path)
            assertNotNull(scoped.single().analysis?.embedding)

            Files.delete(first)
            val progress = mutableListOf<Int>()
            val after = analyzePhotos(tree, PixelModel, catalog, source, index.files(null), { false }, progress::add)
            assertEquals(listOf(1), progress)
            assertEquals(scoped.single().entry.id, after.single().entry.id)
            assertEquals("B/photo.jpg", after.single().entry.path)
            assertNotNull(after.single().analysis?.embedding)
            assertEquals(1, catalog.inventory(source.id).entries.count { !it.folder })
        }
    }

    @Test
    fun windowsIdentityTransfersLegacyDataAndSurvivesALongPathRename() = runBlocking {
        assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media"))
            val ntfs = Files.getFileStore(media).type().equals("NTFS", ignoreCase = true)
            if (System.getenv("GITHUB_ACTIONS") == "true") assertTrue(ntfs, "Expected NTFS on Windows CI")
            assumeTrue(ntfs)
            val original = media.resolve("before.jpg")
            jpeg(original.toFile(), Color.BLUE, "2024:02:29 10:00:00")
            val selection = DesktopServices(root.resolve("app").toFile())
            val source = Source("fixture", media.toString(), "Fixture")
            val catalog = Catalog(selection.catalogPath)
            val tree = selection.tree(source)
            val previousId = "path:before.jpg"
            catalog.saveSource(source)
            catalog.saveInventory(source.id, Inventory(listOf(Entry(previousId, null, "before.jpg", false, Files.size(original), null))))
            catalog.apply(source.id, ReviewBatch(
                metadata = mapOf(previousId to Metadata("water", listOf("lake"))),
                assignments = mapOf(previousId to "saved"), titles = mapOf("saved" to "Saved"),
            ))

            val initial = scan(tree) {}
            val stable = initial.entries.single().id
            assertTrue(stable.startsWith(WINDOWS_FILE_ID_PREFIX))
            val oldReview = catalog.reviews(source.id).getValue(previousId)
            assertEquals(InventoryMigration(1, 0), catalog.saveInventory(source.id, initial))
            assertEquals(mapOf(stable to oldReview), catalog.reviews(source.id))
            val deep = (1..5).fold(media) { parent, index ->
                Files.createDirectory(parent.resolve("folder-$index-" + "x".repeat(55)))
            }
            val renamed = Files.move(original, deep.resolve("renamed.jpg"))
            assertTrue(renamed.toString().length > 260)
            val rescanned = scan(tree) {}
            assertEquals(stable, rescanned.entries.single { !it.folder }.id)
            assertEquals(InventoryMigration(0, 0), catalog.saveInventory(source.id, rescanned))

            val reopened = Catalog(selection.catalogPath)
            assertEquals(oldReview, reopened.reviews(source.id).getValue(stable))
            assertEquals(SavedSeries("saved", "Saved", setOf(stable)), reopened.series(source.id).single())
            assertEquals(AnalysisState.READY, analyzePhotos(
                tree, PixelModel, reopened, source, DiskIndex(rescanned, reopened.reviews(source.id)).files(null), { false },
            ) {}.single().analysis?.state)
        }
    }

    @Test
    fun normalizesACmykJpegBeforeWritingThePng() = runBlocking {
        withTemporaryDirectory { root ->
            val directory = Files.createDirectory(root.resolve("media"))
            val photo = directory.resolve("cmyk.jpg")
            javaClass.getResourceAsStream("/app/catdisk/cmyk.jpg").use { Files.copy(checkNotNull(it), photo) }
            assertEquals(ColorSpace.TYPE_CMYK, ImageIO.read(photo.toFile()).colorModel.colorSpace.type)
            val platform = DesktopServices(root.resolve("app").toFile())
            val source = Source("fixture", directory.toString(), "Fixture")
            val catalog = Catalog(platform.catalogPath)
            val tree = platform.tree(source)
            val inventory = scan(tree) {}
            val entry = inventory.entries.single()
            catalog.saveSource(source)
            catalog.saveInventory(source.id, inventory)

            val decoded = ImageIO.read(tree.image(entry, 8).png.inputStream())
            assertEquals(8, decoded.width)
            assertEquals(4, decoded.height)
            val left = Color(decoded.getRGB(1, 1))
            val right = Color(decoded.getRGB(6, 1))
            assertTrue(left.red > left.blue)
            assertTrue(right.blue > right.red)
            val result = analyzePhotos(tree, PixelModel, catalog, source, listOf(entry), { false }) {}.single()
            assertEquals(AnalysisState.READY, result.analysis?.state)
            assertNotNull(result.analysis?.embedding)
        }
    }

    @Test
    fun reportsAStandardTgaInPhotoReview() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media")).toFile()
            val image = ByteBuffer.allocate(47).order(ByteOrder.LITTLE_ENDIAN).apply {
                put(2, 2)
                putShort(12, 1)
                putShort(14, 1)
                put(16, 24)
                position(18)
                put(byteArrayOf(0, 0, 0x7f))
                putInt(0)
                putInt(0)
                put("TRUEVISION-XFILE.\u0000".encodeToByteArray())
            }.array()
            File(media, "photo.TGA").writeBytes(image)
            File(media, "notes.txt").writeText("TGA export instructions")
            val platform = DesktopServices(root.resolve("app").toFile())
            val tree = platform.tree(Source("fixture", media.path, "Fixture"))
            val result = manualPhotos(tree, scan(tree) {}.entries).single()

            assertEquals("photo.TGA", result.entry.name)
            assertEquals(AnalysisState.UNSUPPORTED, result.analysis?.state)
        }
    }

    @Test
    fun reportsRealAndNamedBitmapsWithoutConfusingTextWithImages() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media")).toFile()
            val image = BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB)
            check(ImageIO.write(image, "BMP", File(media, "extensionless")))
            File(media, "damaged.BMP").writeText("damaged image")
            File(media, "plain.txt").writeText("BMW notes from a meeting")
            File(media, "prefix").writeText("BM")
            val platform = DesktopServices(root.resolve("app").toFile())
            val tree = platform.tree(Source("fixture", media.path, "Fixture"))
            val results = manualPhotos(tree, scan(tree) {}.entries)

            assertEquals(setOf("extensionless", "damaged.BMP"), results.map { it.entry.name }.toSet())
            assertTrue(results.all { it.analysis?.state == AnalysisState.UNSUPPORTED })
        }
    }

    @Test
    fun reportsPhotoshopFilesByExtensionAndSignature() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media")).toFile()
            File(media, "small.PSD").createNewFile()
            File(media, "large.psb").createNewFile()
            for (version in 1..2) {
                File(media, "document-$version").writeBytes("8BPS".encodeToByteArray() + byteArrayOf(0, version.toByte()))
            }
            val platform = DesktopServices(root.resolve("app").toFile())
            val tree = platform.tree(Source("fixture", media.path, "Fixture"))
            val results = manualPhotos(tree, scan(tree) {}.entries)
            assertEquals(4, results.size)
            assertTrue(results.all { it.analysis?.state == AnalysisState.UNSUPPORTED })
        }
    }

    @Test
    fun reportsJpeg2000AndNetpbmAsUnsupportedImages() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media")).toFile()
            val boxed = byteArrayOf(0, 0, 0, 12, 0x6a, 0x50, 0x20, 0x20, 13, 10, 0x87.toByte(), 10)
            File(media, "boxed").writeBytes(boxed)
            File(media, "codestream.jpg").writeBytes(byteArrayOf(0xff.toByte(), 0x4f, 0xff.toByte(), 0x51))
            File(media, "gray").writeText("P5\n# comment\n2 2\n255\n")
            File(media, "bitmap").writeText("P1\n2 2\n0 1\n1 0\n")
            File(media, "anymap").writeText("P7\r\nWIDTH 2\r\n")
            File(media, "floatmap").writeText("Pf\n2 2\n-1.0\n")
            for (extension in listOf("JP2", "j2k", "j2c", "jpc", "jpf", "jpx", "jpm", "pbm", "pgm", "ppm", "pnm", "pam", "pfm")) {
                File(media, "extension.$extension").writeBytes(byteArrayOf())
            }
            File(media, "plain.txt").writeText("P1 planning notes")
            val platform = DesktopServices(root.resolve("app").toFile())
            val tree = platform.tree(Source("fixture", media.path, "Fixture"))
            val inventory = scan(tree) {}
            for (entry in inventory.entries) {
                val expected = if (entry.name == "plain.txt") ImageCandidate.NOT_IMAGE else ImageCandidate.UNSUPPORTED
                assertEquals(expected, tree.imageCandidate(entry), entry.name)
            }
            val review = manualPhotos(tree, inventory.entries)
            assertEquals(inventory.entries.size - 1, review.size)
            assertTrue(review.all { it.analysis?.state == AnalysisState.UNSUPPORTED })
        }
    }

    @Test
    fun recognizesExtensionlessWebpWithMultibyteLookingLength() = runBlocking {
        withTemporaryDirectory { root ->
            val media = Files.createDirectory(root.resolve("media"))
            val header = "RIFF".encodeToByteArray() + byteArrayOf(0xc2.toByte(), 0xa9.toByte(), 0, 0) +
                "WEBPVP8 ".encodeToByteArray()
            Files.write(media.resolve("photo"), header)
            val platform = DesktopServices(root.resolve("app").toFile())
            val tree = platform.tree(Source("fixture", media.toString(), "Fixture"))
            val inventory = scan(tree) {}
            assertEquals(ImageCandidate.SUPPORTED, tree.imageCandidate(inventory.entries.single()))
        }
    }

    @Test
    fun scanResolvesSelectedFolderAncestorsAndSkipsLinks() = runBlocking {
        withTemporaryDirectory { root ->
            val parent = Files.createDirectory(root.resolve("parent"))
            val media = Files.createDirectory(parent.resolve("media"))
            Files.writeString(media.resolve("photo.txt"), "fixture")
            val outside = Files.createDirectory(root.resolve("outside"))
            Files.writeString(outside.resolve("outside.txt"), "outside the source")
            val alias = root.resolve("alias")
            try {
                Files.createSymbolicLink(alias, parent)
                Files.createSymbolicLink(media.resolve("link"), outside)
            } catch (error: IOException) {
                if (!System.getProperty("os.name").startsWith("Windows")) throw error
                assumeNoException(error)
            }

            val platform = DesktopServices(root.resolve("app").toFile())
            val source = Source("fixture", alias.resolve("media").toString(), "Fixture")
            val inventory = scan(platform.tree(source)) {}
            assertEquals(listOf("photo.txt"), inventory.entries.map(Entry::path), inventory.gaps.toString())
            assertEquals(listOf("link"), inventory.gaps.map(Gap::path))

            val linkedSource = scan(platform.tree(source.copy(locator = alias.toString()))) {}
            assertEquals(emptyList(), linkedSource.entries)
            assertEquals(listOf(""), linkedSource.gaps.map(Gap::path))
        }
    }

    @Test
    fun realLiteRtProcessesSyntheticPhotosWhenFixtureIsConfigured() = runBlocking {
        val modelDirectory = System.getenv("CAT_DISK_TEST_APP_DIR")
        val media = System.getenv("CAT_DISK_TEST_FIXTURE_DIR")
        assumeTrue(!modelDirectory.isNullOrBlank() && !media.isNullOrBlank())
        withTemporaryDirectory { directory ->
            val platform = DesktopServices(File(requireNotNull(modelDirectory)))
            assertTrue(platform.model.installed, "The pinned model must be present in the test app data directory")
            val catalog = Catalog(directory.resolve("catalog.db").toString())
            val source = Source("real-fixture", requireNotNull(media), "Real inference fixture")
            val tree = platform.tree(source)
            val inventory = scan(tree) {}
            catalog.saveSource(source)
            catalog.saveInventory(source.id, inventory)
            val results = analyzePhotos(tree, platform.model, catalog, source, DiskIndex(inventory, emptyMap())
                .files(null), { false }) {}
            val valid = results.filter { it.analysis?.embedding != null }
            assertEquals(5, valid.size, results.joinToString { "${it.entry.name}: ${it.analysis?.detail ?: it.analysis?.state}" })
            assertTrue(valid.all { assertNotNull(it.analysis?.embedding).size == 768 })
            assertEquals(1, results.count { it.analysis?.state == AnalysisState.UNREADABLE })
            assertEquals(1, results.count { it.analysis?.state == AnalysisState.UNSUPPORTED })
            val draft = buildDraft(results, emptyMap(), emptyList(), platform)
            assertEquals(2, draft.groups.size)
            val standalone = valid.single { it.entry.name == "standalone.jpg" }
            assertTrue(standalone.entry.id !in draft.groupByMember)
            println("Inferred ${valid.size} embeddings; proposed ${draft.groups.size} series: ${draft.groups.map { it.title }}")
            for (photo in draft.photos) println("${photo.result.entry.name}: ${photo.category}, ${photo.tagsText}")
        }
    }

    private suspend fun withTemporaryDirectory(action: suspend (java.nio.file.Path) -> Unit) {
        val root = Files.createTempDirectory("cat-disk-test")
        try {
            action(root)
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}

private fun hashes(root: File): Map<String, String> = root.walkTopDown().filter(File::isFile).associate {
    it.relativeTo(root).path to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).hex()
}

private fun jpeg(file: File, color: Color, date: String, offset: String? = null) {
    val image = BufferedImage(24, 16, BufferedImage.TYPE_INT_RGB)
    val pencil = image.createGraphics()
    try {
        pencil.color = color
        pencil.fillRect(0, 0, image.width, image.height)
    } finally {
        pencil.dispose()
    }
    val raw = ByteArrayOutputStream().also { ImageIO.write(image, "JPEG", it) }.toByteArray()
    val fieldCount = if (offset == null) 1 else 2
    val datePosition = 26 + 2 + fieldCount * 12 + 4
    val offsetPosition = datePosition + 20
    val offsetLength = if (offset == null) 0 else offset.length + 1
    val tiff = ByteBuffer.allocate(offsetPosition + offsetLength).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(byteArrayOf(0x49, 0x49, 0x2a, 0x00))
        putInt(8)
        putShort(1)
        putShort(0x8769.toShort())
        putShort(4)
        putInt(1)
        putInt(26)
        putInt(0)
        putShort(fieldCount.toShort())
        putShort(0x9003.toShort())
        putShort(2)
        putInt(20)
        putInt(datePosition)
        if (offset != null) {
            putShort(0x9011.toShort())
            putShort(2)
            putInt(offsetLength)
            putInt(offsetPosition)
        }
        putInt(0)
        put(date.toByteArray())
        put(0)
        if (offset != null) {
            put(offset.toByteArray())
            put(0)
        }
    }.array()
    val exif = "Exif\u0000\u0000".toByteArray() + tiff
    val length = exif.size + 2
    file.writeBytes(raw.copyOfRange(0, 2) + byteArrayOf(0xff.toByte(), 0xe1.toByte(), 0, length.toByte()) +
        exif + raw.copyOfRange(2, raw.size))
}

private object PixelModel : LocalModel {
    override val installed = true
    override fun download(progress: (Long) -> Unit, cancelled: () -> Boolean) = Unit

    override fun open(): Embedder = object : Embedder {
        override fun text(prompt: String): FloatArray = when (prompt.substringAfterLast(' ')) {
            "water" -> floatArrayOf(1f, 0f, 0f, 0f)
            "car" -> floatArrayOf(0f, 1f, 0f, 0f)
            "landscape" -> floatArrayOf(0f, 0f, 1f, 0f)
            else -> floatArrayOf(0f, 0f, 0f, 1f)
        }

        override fun image(png: ByteArray): FloatArray {
            val color = Color(ImageIO.read(png.inputStream()).getRGB(0, 0))
            return normalize(floatArrayOf(color.blue.toFloat(), color.red.toFloat(), color.green.toFloat(), 0f))
        }

        override fun close() = Unit
    }
}
