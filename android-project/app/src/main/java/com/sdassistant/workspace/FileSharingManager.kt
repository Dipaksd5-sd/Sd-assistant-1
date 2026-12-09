package com.sdassistant.workspace

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

data class ShareOutcome(
    val success: Boolean,
    val message: String
)

/**
 * Native Android FileSharingManager using FileProvider content:// URIs and Android Sharesheet.
 * Supports WhatsApp, Gmail, Bluetooth, Nearby Share / Quick Share, and any compatible app.
 * Verifies file existence and NEVER exposes raw private internal file paths.
 */
class FileSharingManager(private val context: Context) {

    private val authority: String
        get() = "${context.packageName}.fileprovider"

    fun shareFile(
        filePath: String,
        mimeType: String,
        subject: String
    ): ShareOutcome {
        val file = File(filePath)
        if (!file.exists() || !file.isFile) {
            return ShareOutcome(false, "Cannot share: generated file does not exist on disk.")
        }

        return try {
            val contentUri = FileProvider.getUriForFile(context, authority, file)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = mimeType.ifBlank { "*/*" }
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, subject)
                clipData = ClipData.newUri(context.contentResolver, subject, contentUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(sendIntent, "Share via SD Assistant").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            ShareOutcome(true, "Opened Android Sharesheet for ${file.name}.")
        } catch (e: Exception) {
            ShareOutcome(false, "Share failed: ${e.message ?: "unable to launch sharesheet"}")
        }
    }

    fun shareText(title: String, content: String): ShareOutcome {
        if (content.isBlank()) {
            return ShareOutcome(false, "Cannot share empty text.")
        }
        return try {
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, title)
                putExtra(Intent.EXTRA_TEXT, content)
            }
            val chooser = Intent.createChooser(sendIntent, "Share $title").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            ShareOutcome(true, "Opened Android Sharesheet for '$title'.")
        } catch (e: Exception) {
            ShareOutcome(false, "Share failed: ${e.message ?: "unable to share text"}")
        }
    }
}
