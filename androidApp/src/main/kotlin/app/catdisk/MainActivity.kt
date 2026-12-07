package app.catdisk

import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {
    private var onFolder: ((FolderSelection) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val picker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            val callback = onFolder
            onFolder = null
            if (uri == null) return@registerForActivityResult
            val result = try {
                check(uri.authority == LOCAL_DOCUMENTS_AUTHORITY) { "Choose an on-device folder" }
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val id = DocumentsContract.getTreeDocumentId(uri)
                val name = id.substringAfter(':').substringAfterLast('/').ifBlank { "Local storage" }
                FolderSelection(uri.toString(), name)
            } catch (error: Exception) {
                FolderSelection("", error.message ?: "Could not keep read access to that folder")
            }
            callback?.invoke(result)
        }
        val platform = AndroidServices(applicationContext)
        setContent {
            CatDiskApp(platform) { callback ->
                onFolder = callback
                picker.launch(null)
            }
        }
    }
}
