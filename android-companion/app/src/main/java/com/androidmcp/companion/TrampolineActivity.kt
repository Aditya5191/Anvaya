package com.androidmcp.companion

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.androidmcp.companion.handlers.AuthorizedUriStore
import com.androidmcp.companion.models.DocumentInfoDto
import com.androidmcp.companion.models.PickDocumentResponse
import kotlinx.coroutines.CompletableDeferred
import java.util.concurrent.atomic.AtomicReference

/**
 * Lightweight trampoline Activity for Storage Access Framework document picking.
 */
class TrampolineActivity : AppCompatActivity() {

    private var allowMultiple: Boolean = false

    private val openSingleLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            handlePickedUris(listOfNotNull(uri))
        }

    private val openMultipleLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            handlePickedUris(uris)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mimeTypes = intent.getStringArrayExtra(EXTRA_MIME_TYPES) ?: arrayOf("*/*")
        allowMultiple = intent.getBooleanExtra(EXTRA_ALLOW_MULTIPLE, false)

        if (allowMultiple) {
            openMultipleLauncher.launch(mimeTypes)
        } else {
            openSingleLauncher.launch(mimeTypes)
        }
    }

    private fun handlePickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) {
            pendingPick.getAndSet(null)?.complete(
                PickDocumentResponse(
                    ok = false,
                    cancelled = true,
                    message = "Document selection was cancelled by the user.",
                    documents = emptyList(),
                )
            )
            finish()
            return
        }

        val docs = uris.map { uri ->
            runCatching {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            val meta = readDocumentMetadata(uri)
            AuthorizedUriStore.register(meta)
            meta
        }

        pendingPick.getAndSet(null)?.complete(
            PickDocumentResponse(
                ok = true,
                cancelled = false,
                message = "Selected ${docs.size} document(s).",
                documents = docs,
            )
        )
        finish()
    }

    private fun readDocumentMetadata(uri: Uri): DocumentInfoDto {
        var displayName: String? = null
        var sizeBytes: Long? = null
        val mime = contentResolver.getType(uri)
        runCatching {
            contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0) displayName = cursor.getString(nameIdx)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) sizeBytes = cursor.getLong(sizeIdx)
                }
            }
        }
        return DocumentInfoDto(
            uri = uri.toString(),
            displayName = displayName,
            mimeType = mime,
            sizeBytes = sizeBytes,
        )
    }

    companion object {
        const val EXTRA_MIME_TYPES = "mime_types"
        const val EXTRA_ALLOW_MULTIPLE = "allow_multiple"
        val pendingPick = AtomicReference<CompletableDeferred<PickDocumentResponse>?>(null)
    }
}
