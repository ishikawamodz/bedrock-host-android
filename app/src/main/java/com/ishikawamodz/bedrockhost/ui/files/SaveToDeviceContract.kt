package com.ishikawamodz.bedrockhost.ui.files

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.content.FileProvider
import com.ishikawamodz.bedrockhost.runtime.ArchiveLimits
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID

data class SaveFileRequest(
    val suggestedFileName: String,
    val mimeType: String,
)

/**
 * Typed, cancel-safe SAF `ACTION_CREATE_DOCUMENT` contract allowing the user to pick
 * any destination folder and filename on device storage before any temp archive is created.
 */
class SaveToDeviceContract : ActivityResultContract<SaveFileRequest, Uri?>() {
    override fun createIntent(context: Context, input: SaveFileRequest): Intent {
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = input.mimeType
            putExtra(Intent.EXTRA_TITLE, input.suggestedFileName)
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
        return if (resultCode == Activity.RESULT_OK) intent?.data else null
    }
}

fun guessExportMimeType(fileName: String): String {
    val lower = fileName.lowercase()
    return when {
        lower.endsWith(".zip") ||
            lower.endsWith(".mcpack") ||
            lower.endsWith(".mcaddon") ||
            lower.endsWith(".mcworld") -> "application/zip"

        lower.endsWith(".tar.gz") || lower.endsWith(".tgz") -> "application/gzip"
        lower.endsWith(".json") || lower.endsWith(".mcmeta") -> "application/json"
        lower.endsWith(".js") || lower.endsWith(".mjs") -> "text/javascript"
        lower.endsWith(".txt") ||
            lower.endsWith(".properties") ||
            lower.endsWith(".mcfunction") ||
            lower.endsWith(".lang") ||
            lower.endsWith(".log") ||
            lower.endsWith(".md") ||
            lower.endsWith(".cfg") ||
            lower.endsWith(".ini") ||
            lower.endsWith(".toml") ||
            lower.endsWith(".csv") ||
            lower.endsWith(".yml") ||
            lower.endsWith(".yaml") ||
            lower.endsWith(".ts") -> "text/plain"

        else -> "application/octet-stream"
    }
}

fun shareStagedFile(
    context: Context,
    stagedFile: File,
    mimeType: String = guessExportMimeType(stagedFile.name),
): Boolean {
    return runCatching {
        val authority = "${context.packageName}.fileprovider"
        val contentUri = FileProvider.getUriForFile(context, authority, stagedFile)
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, contentUri)
            putExtra(Intent.EXTRA_SUBJECT, stagedFile.name)
            clipData = ClipData.newRawUri(stagedFile.name, contentUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, "Share ${stagedFile.name}").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        context.startActivity(chooser)
        true
    }.getOrDefault(false)
}

fun querySafDisplayName(context: Context, uri: Uri, fallback: String): String {
    val queried = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx)?.takeIf { it.isNotBlank() } else null
            } else {
                null
            }
        }
    }.getOrNull()
    if (!queried.isNullOrBlank()) return queried
    val segment = uri.lastPathSegment?.substringAfterLast('/')?.trim()
    return segment?.takeIf { it.isNotEmpty() } ?: fallback
}

fun copySafUriToTempFile(
    context: Context,
    uri: Uri,
    fallbackName: String = "import.zip",
): Result<Pair<File, String>> = runCatching {
    val resolver = context.contentResolver
    val displayName = querySafDisplayName(context, uri, fallbackName)
    val cacheStageDir = File(context.cacheDir, "imports").apply { mkdirs() }
    val tempFile = File(cacheStageDir, "import-${UUID.randomUUID()}.bin")
    val maxBytes = ArchiveLimits().maxTotalBytes

    try {
        resolver.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                val buf = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buf)
                    if (read < 0) break
                    if (read == 0) continue
                    total += read
                    if (total > maxBytes) {
                        throw IOException("Selected file exceeds maximum allowed size")
                    }
                    output.write(buf, 0, read)
                }
                output.flush()
            }
        } ?: throw IOException("Unable to open selected document stream")
        tempFile to displayName
    } catch (t: Throwable) {
        tempFile.delete()
        throw t
    }
}
