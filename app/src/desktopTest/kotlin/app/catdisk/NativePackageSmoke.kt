package app.catdisk

import java.io.File
import java.io.PrintWriter
import java.nio.file.Path
import java.security.MessageDigest
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

fun main(args: Array<String>) = runBlocking {
    val action = args.single()
    val platform = DesktopServices()
    val fixture = File(requiredEnvironment("CAT_DISK_TEST_FIXTURE_DIR")).canonicalFile
    val source = Source("native-fixture", fixture.path, "Synthetic fixture")
    val catalog = Catalog(platform.catalogPath)

    when (action) {
        "seed" -> seedCatalog(platform, catalog, source)
        "await-scan" -> awaitScan(catalog, source)
        "infer" -> File(requiredEnvironment("CAT_DISK_PACKAGE_RESULT")).printWriter().use { output ->
            try {
                verifyPackage(platform, catalog, source, fixture, output)
            } catch (error: Throwable) {
                error.printStackTrace(output)
                throw error
            }
        }
        else -> error("Unknown smoke action $action")
    }
}

private fun seedCatalog(platform: DesktopServices, catalog: Catalog, source: Source) {
    val model = File(requiredEnvironment("CAT_DISK_TEST_APP_DIR"), "models").listFiles().orEmpty()
        .single { it.name.startsWith(MODEL_REVISION) && it.extension == "litertlm" }
    val localModel = File(File(platform.catalogPath).parentFile, "models/${model.name}")
    model.copyTo(localModel, overwrite = true)
    check(platform.model.installed) { "The pinned model could not be installed in the synthetic app data directory" }
    catalog.saveSource(source)
    println("Seeded one synthetic collection and the verified model")
}

private suspend fun awaitScan(catalog: Catalog, source: Source) {
    repeat(90) {
        val scanned = catalog.inventory(source.id)
        if (scanned.complete && scanned.entries.count { !it.folder } == 7) {
            println("The original packaged launcher scanned all seven fixture files")
            return
        }
        delay(1_000)
    }
    val scanned = catalog.inventory(source.id)
    error("The packaged launcher did not complete the fixture scan: ${scanned.entries.size} entries, ${scanned.gaps}")
}

private suspend fun verifyPackage(
    platform: DesktopServices,
    catalog: Catalog,
    source: Source,
    fixture: File,
    output: PrintWriter,
) {
    val appRoot = Path.of(requiredEnvironment("CAT_DISK_PACKAGE_ROOT")).toRealPath()
    val runtime = Path.of(System.getProperty("java.home")).toRealPath()
    check(runtime.startsWith(appRoot)) { "The launcher did not use its bundled Java runtime" }
    check(Runtime.version().feature() == 25)
    output.println("Bundled Java ${Runtime.version()} on ${System.getProperty("os.arch")}")
    output.flush()

    val tree = platform.tree(source)
    val hashes = sourceHashes(fixture)
    val inventory = catalog.inventory(source.id)
    val index = DiskIndex(inventory.entries, emptyMap())
    check(index.totals(null).files == 7)
    val results = analyzePhotos(tree, platform.model, catalog, source, index.files(null), { false }) {}
    val embeddings = results.filter { it.analysis?.embedding != null }
    check(embeddings.size == 5 && embeddings.all { it.analysis?.embedding?.size == 768 }) {
        results.joinToString { "${it.entry.name}: ${it.analysis?.detail ?: it.analysis?.state}" }
    }
    check(results.count { it.analysis?.state == AnalysisState.UNREADABLE } == 1)
    check(results.count { it.analysis?.state == AnalysisState.UNSUPPORTED } == 1)
    val draft = buildDraft(results, emptyMap(), emptyList(), platform)
    check(draft.groups.size == 2) { "Expected two series, got ${draft.groups.size}" }
    val standalone = embeddings.single { it.entry.name == "standalone.jpg" }.entry
    check(standalone.id !in draft.groupByMember)
    val first = draft.groups.first()
    val edits = draft.edit(first.copy(title = "Native smoke series"))
    catalog.apply(source.id, edits.batch())
    val reopened = Catalog(platform.catalogPath)
    check(reopened.series(source.id).any { it.title == "Native smoke series" })
    check(reopened.reviews(source.id)[standalone.id]?.category != null)
    check(sourceHashes(fixture) == hashes) { "Source images changed" }

    output.println("Five embeddings, two series, one standalone photo, one damaged JPEG, one unsupported GIF")
    output.println("Packaged workflow passed")
}

private fun sourceHashes(folder: File): Map<String, String> = folder.listFiles().orEmpty().associate {
    it.name to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).hex()
}

private fun requiredEnvironment(name: String): String = requireNotNull(System.getenv(name)) { "$name is required" }
