package app.catdisk

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private data class MapLocation(
    val folder: String? = null,
    val byStatus: Boolean = false,
    val status: FileStatus? = null,
    val overflow: MapTarget.Other? = null,
)

@Composable
internal fun DiskMap(disk: DiskController, source: Source, onDownload: () -> Unit) {
    var location by remember { mutableStateOf(MapLocation()) }
    var selected by remember { mutableStateOf<Entry?>(null) }
    var showGaps by remember { mutableStateOf(false) }
    val inventory = disk.inventory
    val index = remember(inventory.entries, disk.reviews) { DiskIndex(inventory.entries, disk.reviews) }
    val trail = index.ancestors(location.folder)
    val map = remember(index, location) { slices(index, location) }
    val chart = remember(index, location) {
        if (location.overflow == null) map else slices(index, location.copy(overflow = null))
    }
    val totals = remember(map) { map.fold(Totals()) { total, part -> total + part.totals } }
    val canGoUp = location.overflow != null || location.status != null || trail.isNotEmpty()
    val onUp: (() -> Unit)? = if (canGoUp) {
        {
            location = when {
                location.overflow != null -> location.copy(overflow = null)
                location.status != null -> location.copy(status = null)
                else -> location.copy(folder = trail.dropLast(1).lastOrNull()?.id)
            }
        }
    } else null

    fun choose(target: MapTarget) {
        when (target) {
            is MapTarget.FileOrFolder -> {
                if (target.entry.folder) location = MapLocation(folder = target.entry.id)
                else selected = target.entry
            }
            is MapTarget.Status -> location = MapLocation(byStatus = true, status = target.status)
            is MapTarget.Other -> location = MapLocation(target.folder, target.status != null, target.status, target)
        }
    }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (location.byStatus) OutlinedButton({ location = MapLocation() }) { Text("Folders") }
                else Button({ location = MapLocation() }) { Text("Folders") }
                if (location.byStatus) Button({ location = MapLocation(byStatus = true) }) { Text("Status") }
                else OutlinedButton({ location = MapLocation(byStatus = true) }) { Text("Status") }
                OutlinedButton({
                    location = MapLocation(byStatus = location.byStatus)
                    disk.rescan()
                }, enabled = disk.work == null) { Text("Rescan") }
            }
            Breadcrumbs(source.name, location, trail) { location = it }
        }
        item {
            Surface(shape = MaterialTheme.shapes.large) {
                BoxWithConstraints(Modifier.fillMaxWidth().padding(16.dp)) {
                    if (maxWidth >= 690.dp) {
                        Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) {
                            Sunburst(chart, { descendants(it, index) }, ::choose, onUp, Modifier.weight(.46f))
                            MapSummary(disk, totals, Modifier.weight(.54f)) { showGaps = true }
                        }
                    } else {
                        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                            Sunburst(chart, { descendants(it, index) }, ::choose, onUp, Modifier.widthIn(max = 320.dp))
                            MapSummary(disk, totals, Modifier.fillMaxWidth()) { showGaps = true }
                        }
                    }
                }
            }
        }
        item {
            MapActions(disk, location, index, onDownload)
            Text(
                when {
                    location.overflow != null -> "Other entries"
                    location.byStatus && location.status == null -> "By organization status"
                    else -> "Largest entries"
                },
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 5.dp),
            )
        }
        if (map.isEmpty()) item { Text("No entries in this view.") }
        items(map, key = { stableKey(it.target) }) { part -> SliceRow(part) { choose(part.target) } }
    }

    selected?.let { entry ->
        FileReviewDialog(disk, entry) { selected = null }
    }

    if (showGaps) CoverageDialog(inventory.gaps) { showGaps = false }
}

@Composable
private fun Breadcrumbs(
    name: String,
    location: MapLocation,
    trail: List<Entry>,
    navigate: (MapLocation) -> Unit,
) {
    FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
        TextButton({ navigate(MapLocation(byStatus = location.byStatus)) }) {
            Text(if (location.byStatus) "All statuses" else name)
        }
        for (entry in trail) {
            Text("›")
            TextButton({ navigate(MapLocation(entry.id)) }) { Text(entry.name) }
        }
        location.status?.let {
            Text("›")
            TextButton({ navigate(MapLocation(byStatus = true, status = it)) }) { Text(it.label) }
        }
        if (location.overflow != null) Text("›  Other entries")
    }
}

@Composable
private fun MapSummary(disk: DiskController, totals: Totals, modifier: Modifier, onGaps: () -> Unit) {
    Column(modifier, Arrangement.spacedBy(5.dp)) {
        Text("Scanned in this view", style = MaterialTheme.typography.labelLarge)
        Text(formatBytes(totals.bytes), style = MaterialTheme.typography.headlineMedium)
        Text("${totals.files} files${if (totals.unknown > 0) " · ${totals.unknown} unknown sizes" else ""}")
        HorizontalDivider(Modifier.padding(vertical = 4.dp))
        Text("Selected volume", style = MaterialTheme.typography.labelLarge)
        Text("Used ${disk.volume.used?.let(::formatBytes) ?: "Unavailable"}")
        Text("Free ${disk.volume.free?.let(::formatBytes) ?: "Unavailable"}")
        Text(disk.platform.storageDescription, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            when {
                disk.work?.label?.startsWith("Scanning") == true -> "Scan in progress"
                disk.inventory.complete -> "Scan complete"
                disk.inventory.traversalFinished -> "Scan finished with coverage gaps"
                else -> "Scan incomplete"
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val gaps = disk.inventory.gaps.size
        if (gaps > 0) TextButton(onGaps) { Text("Coverage gaps ($gaps)") }
    }
}

@Composable
private fun MapActions(disk: DiskController, location: MapLocation, index: DiskIndex, onDownload: () -> Unit) {
    if (location.byStatus || location.overflow != null) return
    val enabled = disk.work == null && disk.access != null
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (disk.modelReady) {
            Button({ disk.analyze(index.files(location.folder)) }, enabled = enabled && disk.inventory.traversalFinished) {
                Text("Analyze photos")
            }
        } else {
            Button(onDownload, enabled = disk.work == null) { Text("Download model") }
        }
        OutlinedButton({ disk.reviewPhotos(index.files(location.folder)) }, enabled = enabled) { Text("Review photos") }
    }
    if (disk.modelReady && disk.work == null && !disk.inventory.traversalFinished) {
        Text("Rescan to finish the inventory before analyzing photos.", style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun SliceRow(part: MapSlice, select: () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = select).padding(vertical = 10.dp, horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(Modifier.size(12.dp).background(part.color, CircleShape))
            val title = when (val target = part.target) {
                is MapTarget.FileOrFolder -> target.entry.name
                is MapTarget.Status -> target.status.label
                is MapTarget.Other -> "Other"
            }
            Column(Modifier.weight(1f)) {
                Text(title)
                Text(
                    when (val target = part.target) {
                        is MapTarget.FileOrFolder -> if (target.entry.folder) "${part.totals.files} files" else "Review file"
                        else -> "${part.totals.files} files"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                if (part.totals.bytes == 0L && part.totals.unknown > 0) "Unknown size"
                else formatBytes(part.totals.bytes),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun CoverageDialog(gaps: List<Gap>, close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Coverage gaps") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(gaps) { gap ->
                    Column {
                        Text(gap.path.ifEmpty { "Selected folder" }, style = MaterialTheme.typography.labelLarge)
                        Text(gap.reason)
                    }
                }
            }
        },
        confirmButton = { TextButton(close) { Text("Close") } },
    )
}

private fun slices(index: DiskIndex, location: MapLocation): List<MapSlice> {
    val overflow = location.overflow
    if (overflow != null) {
        val entries = if (overflow.status == null) index.children(overflow.folder)
        else index.sorted(index.statusEntries[overflow.status].orEmpty())
        return fileSlices(entries.drop(SIBLING_LIMIT), overflow, limit = Int.MAX_VALUE)
    }
    val status = location.status
    if (status != null) return fileSlices(index.sorted(index.statusEntries[status].orEmpty()),
        MapTarget.Other(status = status), statusColor(status))
    if (location.byStatus) return FileStatus.entries.map {
        MapSlice(MapTarget.Status(it), index.statusTotals.getValue(it), statusColor(it))
    }
    return fileSlices(index.children(location.folder), MapTarget.Other(location.folder))
}

private fun descendants(slice: MapSlice, index: DiskIndex): List<MapSlice> = when (val target = slice.target) {
    is MapTarget.FileOrFolder -> if (target.entry.folder) {
        fileSlices(index.children(target.entry.id), MapTarget.Other(target.entry.id), slice.color)
    } else emptyList()
    is MapTarget.Status -> fileSlices(index.sorted(index.statusEntries[target.status].orEmpty()),
        MapTarget.Other(status = target.status), slice.color)
    is MapTarget.Other -> emptyList()
}

private fun stableKey(target: MapTarget): String = when (target) {
    is MapTarget.FileOrFolder -> "entry:${target.entry.id}"
    is MapTarget.Status -> "status:${target.status.id}"
    is MapTarget.Other -> "other:${target.folder}:${target.status}"
}

internal fun formatBytes(bytes: Long): String {
    val units = listOf("B", "KiB", "MiB", "GiB", "TiB", "PiB", "EiB")
    var unit = 0
    var value = bytes.toDouble()
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    if (unit == 0) return "$bytes B"
    val tenths = (value * 10 + .5).toInt()
    return "${tenths / 10}.${tenths % 10} ${units[unit]}"
}
