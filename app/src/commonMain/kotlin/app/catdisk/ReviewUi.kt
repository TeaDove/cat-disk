package app.catdisk

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap

@Composable
internal fun FileReviewDialog(disk: DiskController, entry: Entry, close: () -> Unit) {
    val confirmed = disk.reviews[entry.id] ?: Review()
    var category by remember(entry.id, confirmed.category) { mutableStateOf(confirmed.category) }
    var tags by remember(entry.id, confirmed.tags) { mutableStateOf(confirmed.tags.joinToString(", ")) }
    val enabled = disk.work == null
    AlertDialog(
        onDismissRequest = close,
        title = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                Modifier.heightIn(max = 490.dp).verticalScroll(rememberScrollState()),
                Arrangement.spacedBy(8.dp),
            ) {
                Text(entry.path)
                Text(entry.bytes?.let(::formatBytes) ?: "Unknown size")
                if (entry.name.substringAfterLast('.', "").lowercase() in setOf("jpeg", "jpg", "png", "webp")) {
                    Thumbnail(disk.access, entry, Modifier.fillMaxWidth().heightIn(min = 132.dp, max = 180.dp))
                }
                Text("Organization status: ${confirmed.status.label}")
                val marks = listOf(null to "Automatic") + FileStatus.entries.filter { it != FileStatus.REVIEW }
                    .map { it to it.label }
                OptionMenu("Set status", marks, enabled) { disk.setStatus(entry, it) }
                HorizontalDivider()
                CategoryPicker(category, enabled) { category = it }
                OutlinedTextField(tags, { tags = it }, label = { Text("Tags, separated by commas") }, enabled = enabled)
            }
        },
        dismissButton = { TextButton(close) { Text("Close") } },
        confirmButton = {
            val changed = category != confirmed.category || parseTags(tags) != confirmed.tags
            Button({ disk.saveMetadata(entry, Metadata(category, parseTags(tags))) }, enabled = enabled && changed) {
                Text("Save tags")
            }
        },
    )
}

@Composable
internal fun AnalysisReviewScreen(disk: DiskController, draft: PhotoReviewDraft) {
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var confirmation by remember { mutableStateOf<ReviewPreview?>(null) }
    val enabled = disk.work == null
    val preview = remember(draft) { draft.preview() }
    val entries = remember(draft.photos) { draft.photos.associate { it.id to it.result.entry } }
    val batch = preview.batch
    val hasChanges = batch.metadata.isNotEmpty() || batch.titles.isNotEmpty() || batch.assignments.isNotEmpty()
    val heldNotice = membershipNotice(preview)

    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            TextButton(disk::closeDraft, enabled = enabled) { Text("Back to map") }
            Text("Photo review", style = MaterialTheme.typography.titleLarge)
            Button({ confirmation = preview }, enabled = enabled && hasChanges) { Text("Apply selected") }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                ReviewCounts(draft)
                heldNotice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                if (picked.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({
                        disk.updateDraft(draft.newSeries(disk.platform.newId(), "Photo series", picked))
                        picked = emptySet()
                    }, enabled = enabled && picked.size >= 2) { Text("Group ${picked.size} selected") }
                    TextButton({
                        disk.updateDraft(draft.move(picked, null))
                        picked = emptySet()
                    }, enabled = enabled) { Text("Keep selected standalone") }
                }
            }

            val visibleGroups = draft.groups.filter { it.members.isNotEmpty() || it.id in draft.saved }
            if (visibleGroups.isNotEmpty()) item {
                Text("Photo series", style = MaterialTheme.typography.titleMedium)
            }
            items(visibleGroups, key = { "group:${it.id}" }) { group ->
                SeriesCard(disk, draft, group, preview, entries, picked, enabled) { member ->
                    picked = if (member in picked) picked - member else picked + member
                }
            }

            item { Text("Individual photos", style = MaterialTheme.typography.titleMedium) }
            items(draft.photos, key = { "photo:${it.id}" }) { photo ->
                PhotoCard(disk, draft, photo, preview, photo.id in picked, enabled) {
                    picked = if (photo.id in picked) picked - photo.id else picked + photo.id
                }
            }
        }
    }

    confirmation?.let { approved ->
        ReviewConfirmation(approved, draft.saved, entries, enabled, { confirmation = null }) {
            confirmation = null
            disk.applyDraft(approved.batch)
        }
    }
}

@Composable
private fun ReviewConfirmation(
    preview: ReviewPreview,
    saved: Map<String, SavedSeries>,
    entries: Map<String, Entry>,
    enabled: Boolean,
    close: () -> Unit,
    apply: () -> Unit,
) {
    val changes = preview.batch
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Apply changes to the catalog?") },
        text = {
            LazyColumn(Modifier.heightIn(max = 280.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Text("${changes.metadata.size} photo metadata changes · ${changes.titles.size} series titles · ${changes.assignments.size} memberships")
                    membershipNotice(preview)?.let { Text(it) }
                }
                items(changes.assignments.entries.toList(), key = { it.key }) { (member, target) ->
                    val name = entries.getValue(member).name
                    val title = target?.let { seriesTitle(it, preview, saved) }
                    Text(if (title == null) "$name becomes standalone" else "$name joins $title")
                }
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
        confirmButton = { Button(apply, enabled = enabled) { Text("Apply changes") } },
    )
}

private fun seriesTitle(id: String, preview: ReviewPreview, saved: Map<String, SavedSeries>): String =
    preview.batch.titles[id] ?: saved.getValue(id).title

private fun membershipNotice(preview: ReviewPreview): String? =
    preview.heldMembershipChanges.takeIf { it > 0 }?.let { count ->
        "$count requested membership changes will be skipped. They involve an excluded series " +
            "or a new series with fewer than two photos."
    }

@Composable
private fun ReviewCounts(draft: PhotoReviewDraft) {
    val results = remember(draft.photos) { draft.photos.groupingBy { it.result.analysis?.state }.eachCount() }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("${draft.photos.size} photo entries", style = MaterialTheme.typography.labelLarge)
        results.entries.sortedBy { it.key?.ordinal ?: -1 }.forEach { (state, count) ->
            Text("$count ${state?.label?.lowercase() ?: "manual review"}")
        }
    }
}

@Composable
private fun SeriesCard(
    disk: DiskController,
    draft: PhotoReviewDraft,
    group: SeriesDraft,
    preview: ReviewPreview,
    entries: Map<String, Entry>,
    picked: Set<String>,
    enabled: Boolean,
    togglePick: (String) -> Unit,
) {
    val members = group.members
    val selected = picked.intersect(members)
    val readOnly = group.id in draft.readOnlySeriesIds
    Surface(shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp), Arrangement.spacedBy(6.dp)) {
            if (readOnly) {
                Text(group.title, style = MaterialTheme.typography.titleMedium)
                Text("This series is read-only until all members are available. " +
                    "Go back to the collection root and review all photos. Restore access and rescan if any are missing.")
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(group.include, { disk.updateDraft(draft.edit(group.copy(include = it))) }, enabled = enabled)
                    Text(if (group.id in draft.saved) "Include series changes" else "Include suggested series")
                }
                OutlinedTextField(group.title, { disk.updateDraft(draft.edit(group.copy(title = it))) },
                    Modifier.fillMaxWidth(), label = { Text("Series title") }, singleLine = true, enabled = enabled)
            }
            val groupStatus = when (members.size) {
                0 -> "No photos in draft"
                1 -> "One photo in draft"
                else -> "${members.size} photos"
            }
            Text(groupStatus, style = MaterialTheme.typography.labelLarge)
            val afterApply = preview.membersBySeries[group.id].orEmpty()
            if (afterApply.size != members.size || !members.containsAll(afterApply)) {
                val count = afterApply.size
                val caption = if (count == 1) "One photo after applying" else "$count photos after applying"
                Text(caption, style = MaterialTheme.typography.bodySmall)
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(members.filter { it in entries }, key = { it }) { id ->
                    val entry = entries.getValue(id)
                    Column(Modifier.width(100.dp)) {
                        Thumbnail(disk.access, entry, Modifier.size(width = 100.dp, height = 68.dp))
                        Text(entry.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!readOnly) Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(id in picked, { togglePick(id) }, enabled = enabled)
                            Text("Pick", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            val missing = members.size - members.count { it in entries }
            if (missing > 0) Text("$missing photos outside this view")
            if (!readOnly) SeriesActions(disk, draft, group, selected, enabled)
        }
    }
}

@Composable
private fun SeriesActions(
    disk: DiskController,
    draft: PhotoReviewDraft,
    group: SeriesDraft,
    selected: Set<String>,
    enabled: Boolean,
) {
    val targets = draft.groups.filter {
        it.id != group.id && it.members.isNotEmpty() && it.id !in draft.readOnlySeriesIds
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (group.members.isEmpty()) return@FlowRow
        TextButton({
            val split = if (selected.size == 1) draft.move(selected, null)
            else draft.newSeries(disk.platform.newId(), "${group.title} (split)", selected)
            disk.updateDraft(split)
        }, enabled = enabled && selected.isNotEmpty() && selected.size < group.members.size) { Text("Split picked") }
        if (targets.isNotEmpty()) OptionMenu("Merge into", targets.map { it.id to it.title }, enabled = enabled) {
            disk.updateDraft(draft.move(group.members, it))
        }
        TextButton({ disk.updateDraft(draft.move(group.members, null)) }, enabled = enabled) { Text("Dissolve series") }
    }
}

@Composable
private fun PhotoCard(
    disk: DiskController,
    draft: PhotoReviewDraft,
    photo: PhotoDraft,
    preview: ReviewPreview,
    picked: Boolean,
    enabled: Boolean,
    togglePick: () -> Unit,
) {
    val entry = photo.result.entry
    val result = photo.result.analysis
    val series = draft.groupByMember[entry.id]
    Surface(shape = MaterialTheme.shapes.medium) {
        Column(Modifier.fillMaxWidth().padding(12.dp), Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Thumbnail(disk.access, entry, Modifier.size(72.dp))
                Column(Modifier.weight(1f)) {
                    Text(entry.name, style = MaterialTheme.typography.titleSmall)
                    Text(result?.state?.label ?: "Manual review")
                    result?.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    val proposal = result?.proposal
                    if (photo.confirmed != null && proposal != null) {
                        Text("Confirmed tags retained · suggestion: ${proposal.tags.ifEmpty { listOf(proposal.category) }
                            .joinToString(", ")}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(photo.include, { disk.updateDraft(draft.edit(photo.copy(include = it))) }, enabled = enabled)
                Text("Apply photo metadata")
            }
            CategoryPicker(photo.category, enabled) { disk.updateDraft(draft.edit(photo.copy(category = it, include = true))) }
            OutlinedTextField(
                photo.tagsText, { disk.updateDraft(draft.edit(photo.copy(tagsText = it, include = true))) },
                Modifier.fillMaxWidth(), label = { Text("Tags, separated by commas") }, enabled = enabled,
            )
            FlowRow(itemVerticalAlignment = Alignment.CenterVertically) {
                val canEditMembership = enabled && draft.canEditMembership(entry.id)
                Checkbox(picked, { togglePick() }, enabled = canEditMembership)
                Text("Pick for a series")
                val targets = listOf(null to "Standalone") + draft.groups
                    .filter { it.members.isNotEmpty() && it.id !in draft.readOnlySeriesIds }
                    .map { it.id to it.title }
                OptionMenu(series?.title ?: "Standalone", targets, canEditMembership && targets.size > 1) {
                    disk.updateDraft(draft.move(setOf(entry.id), it))
                }
            }
            if (entry.id in preview.heldMemberships) {
                val title = preview.heldMemberships[entry.id]?.let { seriesTitle(it, preview, draft.saved) }
                Text(if (title == null) "Stays outside any series after applying" else "Stays in $title after applying",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun CategoryPicker(category: String?, enabled: Boolean, change: (String?) -> Unit) {
    val categories = listOf(null to "No category") + (labelIds + "other").map { it to it.replaceFirstChar(Char::titlecase) }
    OptionMenu("Category: ${category?.replaceFirstChar(Char::titlecase) ?: "None"}", categories, enabled, change)
}

@Composable
private fun <T> OptionMenu(label: String, choices: List<Pair<T, String>>, enabled: Boolean, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }, enabled = enabled) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        DropdownMenu(open, { open = false }) {
            for ((value, name) in choices) DropdownMenuItem(text = { Text(name) }, onClick = {
                open = false
                choose(value)
            })
        }
    }
}

@Composable
private fun Thumbnail(tree: TreeAccess?, entry: Entry, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, tree, entry) {
        value = null
        if (tree != null) value = withContext(Dispatchers.Default) {
            try {
                tree.image(entry, 192).png.decodeToImageBitmap()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                null
            }
        }
    }
    Surface(modifier, shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.surfaceVariant) {
        val bitmap = image
        if (bitmap == null) Box(contentAlignment = Alignment.Center) {
            Text("No preview", style = MaterialTheme.typography.labelSmall)
        } else Image(bitmap, "Preview of ${entry.name}", contentScale = ContentScale.Crop)
    }
}

private fun parseTags(tags: String) = tags.split(',').map(String::trim).filter(String::isNotBlank).distinct()
