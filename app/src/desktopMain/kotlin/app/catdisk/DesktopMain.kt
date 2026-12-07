package app.catdisk

import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

fun main() = application {
    val platform = DesktopServices()
    Window(onCloseRequest = ::exitApplication, title = "Cat Disk",
        state = rememberWindowState(width = 1120.dp, height = 800.dp)) {
        CatDiskApp(platform) { callback ->
            {
                SwingUtilities.invokeLater {
                    val picker = JFileChooser().apply {
                        dialogTitle = "Choose a folder for Cat Disk"
                        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                        isAcceptAllFileFilterUsed = false
                    }
                    if (picker.showOpenDialog(window) == JFileChooser.APPROVE_OPTION) {
                        val path = picker.selectedFile.toPath().toAbsolutePath().normalize()
                        callback(FolderSelection(path.toString(), path.fileName?.toString() ?: path.toString()))
                    }
                }
            }
        }
    }
}
