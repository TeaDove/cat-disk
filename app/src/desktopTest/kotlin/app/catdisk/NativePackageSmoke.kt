package app.catdisk

import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.awt.image.BufferedImage
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

private const val smokeTitle = "Native smoke series"
private val primary = 0xff1b6556.toInt()
private val outline = 0xff697e74.toInt()

fun main(args: Array<String>) = runBlocking {
    val action = args.first()
    val platform = DesktopServices()
    val fixture = File(requiredEnvironment("CAT_DISK_TEST_FIXTURE_DIR")).canonicalFile
    val logs = File(requiredEnvironment("CAT_DISK_CI_OUTPUT"))
    val source = Source("native-fixture", fixture.path, "Synthetic fixture")
    val catalog = Catalog(platform.catalogPath)
    if (action == "seed") {
        seedCatalog(platform, catalog, source, fixture, logs)
        return@runBlocking
    }

    val (x, y, width, height) = args.drop(1).map(String::toInt)
    val ui = SmokeUi(Rectangle(x, y, width, height), logs)
    try {
        awaitScan(catalog, source)
        when (action) {
            "exercise" -> exercise(ui, catalog, source)
            "verify-restart" -> {
                ui.analyzeButton()
                verifySaved(catalog, source)
                check(sourceHashes(fixture) == File(logs, "source-hashes.before").readText()) { "Source images changed" }
                ui.save("restarted-map")
                println("The original installed application reopened the collection with confirmed metadata intact")
            }
            else -> error("Unknown smoke action $action")
        }
    } catch (error: Throwable) {
        runCatching { ui.save("$action-failure") }
        throw error
    }
}

private fun seedCatalog(platform: DesktopServices, catalog: Catalog, source: Source, fixture: File, logs: File) {
    val model = File(requiredEnvironment("CAT_DISK_TEST_APP_DIR"), "models").listFiles().orEmpty()
        .single { it.name.startsWith(MODEL_REVISION) && it.extension == "litertlm" }
    val localModel = File(File(platform.catalogPath).parentFile, "models/" + model.name)
    model.copyTo(localModel, overwrite = true)
    check(platform.model.installed) { "The pinned model could not be installed in the synthetic app data directory" }
    check(catalog.sources().isEmpty()) { "Expected a fresh synthetic catalog" }
    catalog.saveSource(source)
    File(logs, "source-hashes.before").writeText(sourceHashes(fixture))
    println("Seeded one synthetic collection and the verified model")
}

private suspend fun awaitScan(catalog: Catalog, source: Source) {
    await("the installed application to scan seven fixture files", 90) {
        val scanned = catalog.inventory(source.id)
        scanned.takeIf { it.complete && DiskIndex(it, emptyMap()).totals(null).files == 7 }
    }
}

private suspend fun exercise(ui: SmokeUi, catalog: Catalog, source: Source) {
    val inventory = catalog.inventory(source.id)
    check(inventory.entries.all { catalog.analysis(source.id, it.id, CACHE_REVISION) == null })
    check(catalog.reviews(source.id).isEmpty() && catalog.series(source.id).isEmpty())
    ui.press(ui.analyzeButton(), "Analyze photos")
    await("the Analyze photos action to write seven analysis rows", 180) {
        val states = inventory.entries.mapNotNull { catalog.analysis(source.id, it.id, CACHE_REVISION) }
        states.takeIf { it.size == 7 }
    }
    verifyAnalysis(catalog, source)
    ui.renameFirstSeries()
    ui.save("analysis-review")
    val applySelected = ui.awaitButton("Apply selected") {
        it.centerX in ui.width * .19..ui.width * .62 && it.centerY < ui.height * .25
    }
    ui.press(applySelected, "Apply selected")
    val confirm = ui.awaitButton("Apply changes") {
        it.centerX > ui.width * .5 && it.centerY in ui.height * .25..ui.height * .8
    }
    ui.save("confirm-changes")
    ui.press(confirm, "Apply changes")
    await("the Apply changes action to confirm two series", 30) {
        catalog.series(source.id).takeIf { it.size == 2 }
    }
    verifySaved(catalog, source)
    println("Installed app inferred five 768-element embeddings and saved two series and five photo records")
}

private fun verifyAnalysis(catalog: Catalog, source: Source) {
    val states = catalog.inventory(source.id).entries.associate { it.name to catalog.analysis(source.id, it.id, CACHE_REVISION) }
    check(states.size == 7)
    check(states["damaged.jpg"]?.state == AnalysisState.UNREADABLE)
    check(states["unsupported.gif"]?.state == AnalysisState.UNSUPPORTED)
    check(states.values.count { it?.embedding?.size == 768 && it.proposal != null } == 5) { "Incomplete inference results" }
}

private fun verifySaved(catalog: Catalog, source: Source) {
    check(catalog.sources() == listOf(source))
    verifyAnalysis(catalog, source)
    val entries = catalog.inventory(source.id).entries
    val membersByName = entries.associate { it.id to it.name }
    val series = catalog.series(source.id)
    val expectedGroups = setOf(setOf("street-1.jpg", "street-2.jpg"), setOf("water-1.jpg", "water-2.jpg"))
    check(series.map { group -> group.members.map(membersByName::getValue).toSet() }.toSet() == expectedGroups)
    check(series.count { it.title == smokeTitle } == 1) { "Series title edit was not saved" }
    val reviews = catalog.reviews(source.id)
    val confirmed = entries.filter { reviews[it.id]?.metadataConfirmed == true }
    val expected = expectedGroups.flatten().toSet() + "standalone.jpg"
    check(confirmed.map(Entry::name).toSet() == expected) { "Expected five confirmed photo records" }
    for (entry in confirmed) {
        val proposed = requireNotNull(catalog.analysis(source.id, entry.id, CACHE_REVISION)?.proposal)
        val review = reviews.getValue(entry.id)
        check(review.category == proposed.category && review.tags == proposed.tags)
    }
    val standalone = entries.single { it.name == "standalone.jpg" }
    check(reviews.getValue(standalone.id).seriesId == null)
}

private class SmokeUi(private val window: Rectangle, private val logs: File) {
    private val robot = Robot().apply { autoDelay = 80 }
    val width get() = window.width
    val height get() = window.height

    suspend fun analyzeButton(): Rectangle = awaitButton("Analyze photos") {
        it.centerX < width * .35 && it.centerY > height * .32
    }

    suspend fun awaitButton(name: String, accepts: (Rectangle) -> Boolean): Rectangle = await(name, 60) {
        paintedRegions(robot.createScreenCapture(window), primary).singleOrNull {
            it.width >= 70 && it.height >= 23 && accepts(it)
        }
    }

    suspend fun renameFirstSeries() {
        val field = await("the first series title field", 30) {
            paintedRegions(robot.createScreenCapture(window), outline)
                .filter { it.x < width * .06 && it.width > width * .65 }.minByOrNull(Rectangle::y)
        }
        val textY = if (field.height < 24) field.y - 24 else field.centerY.toInt()
        click(field.x + field.width / 4, textY)
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(smokeTitle), null)
        control(KeyEvent.VK_A)
        control(KeyEvent.VK_V)
        delay(300)
    }

    fun press(button: Rectangle, name: String) {
        println("Clicking $name at " + button.centerX.toInt() + "," + button.centerY.toInt())
        click(button.centerX.toInt(), button.centerY.toInt())
    }

    fun save(name: String) {
        ImageIO.write(robot.createScreenCapture(window), "png", File(logs, "$name.png"))
    }

    private fun click(x: Int, y: Int) {
        robot.mouseMove(window.x + x, window.y + y)
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK)
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK)
    }

    private fun control(key: Int) {
        robot.keyPress(KeyEvent.VK_CONTROL)
        robot.keyPress(key)
        robot.keyRelease(key)
        robot.keyRelease(KeyEvent.VK_CONTROL)
    }
}

private fun paintedRegions(image: BufferedImage, color: Int): List<Rectangle> = buildList {
    val width = image.width
    val height = image.height
    val pixels = image.getRGB(0, 0, width, height, null, 0, width)
    val pending = IntArray(pixels.size)
    for (start in pixels.indices) {
        if (pixels[start] != color) continue
        var filled = 0
        fun enqueue(index: Int) {
            if (pixels[index] == color) {
                pixels[index] = 0
                pending[filled++] = index
            }
        }
        enqueue(start)
        var at = 0
        val region = Rectangle(start % width, start / width, 1, 1)
        while (at < filled) {
            val index = pending[at++]
            val x = index % width
            val y = index / width
            region.add(x, y)
            if (x > 0) enqueue(index - 1)
            if (x + 1 < width) enqueue(index + 1)
            if (y > 0) enqueue(index - width)
            if (y + 1 < height) enqueue(index + width)
        }
        add(region)
    }
}

private suspend fun <T> await(label: String, seconds: Int, find: () -> T?): T {
    repeat(seconds * 4) {
        find()?.let { return it }
        delay(250)
    }
    error("Timed out waiting for $label")
}

private fun sourceHashes(folder: File): String =
    folder.listFiles().orEmpty().sortedBy(File::getName).joinToString("\n") {
        val hash = MessageDigest.getInstance("SHA-256").digest(it.readBytes()).hex()
        it.name + " " + hash
    }

private fun requiredEnvironment(name: String): String = requireNotNull(System.getenv(name)) { "$name is required" }
