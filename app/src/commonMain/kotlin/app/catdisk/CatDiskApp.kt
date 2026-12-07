package app.catdisk

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val colors = lightColorScheme(
    primary = Color(0xFF1B6556), onPrimary = Color.White, primaryContainer = Color(0xFFD6EBE4),
    background = Color(0xFFF4F6F2), surface = Color(0xFFFCFDF9), surfaceVariant = Color(0xFFE7ECE6),
    onSurface = Color(0xFF192723), onSurfaceVariant = Color(0xFF4C5F58), outline = Color(0xFF697E74),
)

private val folderSelectionSaver = listSaver<FolderSelection?, String>(
    save = { result -> result?.let { listOf(it.locator, it.name) }.orEmpty() },
    restore = { (locator, name) -> FolderSelection(locator, name) },
)

@Composable
fun CatDiskApp(
    platform: PlatformServices,
    folderPicker: @Composable ((FolderSelection) -> Unit) -> (() -> Unit),
) {
    val scope = rememberCoroutineScope()
    val disk = remember(platform, scope) { DiskController(platform, scope) }
    var folder by rememberSaveable(stateSaver = folderSelectionSaver) { mutableStateOf<FolderSelection?>(null) }
    var confirmDownload by remember { mutableStateOf(false) }
    val choose = folderPicker { selection ->
        if (selection.locator.isEmpty()) disk.showMessage(selection.name)
        else folder = selection
    }

    MaterialTheme(colorScheme = colors) {
        Surface(color = colors.background, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                AppHeader(disk, choose)
                WorkStrip(disk)
                val source = disk.source
                val draft = disk.draft
                when {
                    source == null -> EmptyMap(disk.work == null, choose, platform.storageDescription)
                    draft == null -> key(source.id) { DiskMap(disk, source) { confirmDownload = true } }
                    else -> key(source.id) { AnalysisReviewScreen(disk, draft) }
                }
            }
        }
        folder?.let { selection ->
            CollectionName(selection.name, disk.work == null, { folder = null }) { name ->
                folder = null
                disk.bind(selection, name)
            }
        }
        if (confirmDownload) AlertDialog(
            onDismissRequest = { confirmDownload = false },
            title = { Text("Download local photo model?") },
            text = { Text("EmbeddingGemma 2 requires 388 MB. After download, your photos are analyzed on this device.") },
            dismissButton = { TextButton({ confirmDownload = false }) { Text("Cancel") } },
            confirmButton = {
                Button({
                    confirmDownload = false
                    disk.downloadModel()
                }) { Text("Download") }
            },
        )
    }
}

@Composable
private fun AppHeader(disk: DiskController, choose: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    FlowRow(
        Modifier.fillMaxWidth().padding(bottom = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Cat Disk", style = MaterialTheme.typography.headlineSmall)
        if (disk.source != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box {
                    OutlinedButton({ menu = true }, enabled = disk.work == null && disk.draft == null) {
                        Text(disk.source?.name.orEmpty())
                    }
                    DropdownMenu(menu, { menu = false }) {
                        disk.sources.forEach { source ->
                            DropdownMenuItem(text = { Text(source.name) }, onClick = {
                                menu = false
                                disk.select(source)
                            })
                        }
                    }
                }
                TextButton(choose, enabled = disk.work == null && disk.draft == null) { Text("Add folder") }
            }
        }
    }
}

@Composable
private fun WorkStrip(disk: DiskController) {
    disk.work?.let { work ->
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(if (disk.cancelling) "Stopping…" else work.label)
                if (work.canCancel) TextButton(disk::cancel, enabled = !disk.cancelling) { Text("Cancel") }
            }
            val fraction = work.fraction
            if (fraction == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else LinearProgressIndicator({ fraction }, Modifier.fillMaxWidth())
        }
    }
    disk.notice?.let { notice ->
        Surface(color = colors.primaryContainer, shape = MaterialTheme.shapes.medium) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(notice, Modifier.weight(1f))
                TextButton(disk::hideMessage) { Text("Dismiss") }
            }
        }
    }
}

@Composable
private fun EmptyMap(enabled: Boolean, choose: () -> Unit, storageDescription: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Select a folder to map", style = MaterialTheme.typography.headlineSmall)
            Text(storageDescription, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(choose, enabled = enabled) { Text("Choose folder") }
        }
    }
}

@Composable
private fun CollectionName(suggested: String, enabled: Boolean, onClose: () -> Unit, bind: (String) -> Unit) {
    var name by rememberSaveable(suggested) { mutableStateOf(suggested) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Name this collection") },
        text = { OutlinedTextField(name, { name = it }, label = { Text("Collection name") }, singleLine = true) },
        dismissButton = { TextButton(onClose) { Text("Cancel") } },
        confirmButton = { Button({ bind(name) }, enabled = enabled && name.isNotBlank()) { Text("Open folder") } },
    )
}
