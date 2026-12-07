package app.catdisk

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val platform = AndroidServices(applicationContext)
        setContent {
            CatDiskApp(platform) { onFolder ->
                var pickerOpen by rememberSaveable { mutableStateOf(false) }
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                    pickerOpen = false
                    if (uri != null) onFolder(selectFolder(uri))
                }
                val choose: () -> Unit = {
                    if (!pickerOpen) {
                        pickerOpen = true
                        try {
                            picker.launch(null)
                        } catch (_: ActivityNotFoundException) {
                            pickerOpen = false
                            onFolder(FolderSelection("", "The system folder picker is unavailable"))
                        }
                    }
                }
                choose
            }
        }
    }

    private fun selectFolder(uri: Uri): FolderSelection = try {
        check(uri.authority == LOCAL_DOCUMENTS_AUTHORITY) { "Choose an on-device folder" }
        val id = DocumentsContract.getTreeDocumentId(uri)
        contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val name = id.substringAfter(':').substringAfterLast('/').ifBlank { "Local storage" }
        FolderSelection(uri.toString(), name)
    } catch (error: Exception) {
        FolderSelection("", error.message ?: "Could not keep read access to that folder")
    }
}
