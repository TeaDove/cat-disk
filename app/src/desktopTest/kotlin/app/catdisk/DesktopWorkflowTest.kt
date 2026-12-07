package app.catdisk

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.test.Test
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
            val map = DiskIndex(inventory.entries, emptyMap())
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
                AnalysisState.READY, tree.fingerprint(malformedEntry), floatArrayOf(1f, 0f, 0f, 0f),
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
            val results = analyzePhotos(tree, platform.model, catalog, source, DiskIndex(inventory.entries, emptyMap())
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

private fun jpeg(file: File, color: Color, date: String) {
    val image = BufferedImage(24, 16, BufferedImage.TYPE_INT_RGB)
    val pencil = image.createGraphics()
    try {
        pencil.color = color
        pencil.fillRect(0, 0, image.width, image.height)
    } finally {
        pencil.dispose()
    }
    val raw = ByteArrayOutputStream().also { ImageIO.write(image, "JPEG", it) }.toByteArray()
    val tiff = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN).apply {
        put(byteArrayOf(0x49, 0x49, 0x2a, 0x00))
        putInt(8)
        putShort(1)
        putShort(0x8769.toShort())
        putShort(4)
        putInt(1)
        putInt(26)
        putInt(0)
        putShort(1)
        putShort(0x9003.toShort())
        putShort(2)
        putInt(20)
        putInt(44)
        putInt(0)
        put(date.toByteArray())
        put(0)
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
