package com.sdassistant.workspace

import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

enum class WorkspaceFileType(
    val id: String,
    val extension: String,
    val mimeType: String
) {
    PROMPT("prompt", "txt", "text/plain"),
    SCRIPT("script", "txt", "text/plain"),
    HTML("html", "html", "text/html"),
    CSS("css", "css", "text/css"),
    JS("js", "js", "application/javascript"),
    PYTHON("python", "py", "text/x-python"),
    KOTLIN("kotlin", "kt", "text/x-kotlin"),
    TXT("txt", "txt", "text/plain"),
    MARKDOWN("markdown", "md", "text/markdown"),
    PDF("pdf", "pdf", "application/pdf"),
    JSON("json", "json", "application/json"),
    IMAGE("image", "png", "image/png");

    companion object {
        fun fromRaw(raw: String?): WorkspaceFileType {
            val v = raw?.lowercase()?.trim().orEmpty()
            return entries.firstOrNull { it.id == v || it.extension == v }
                ?: when (v) {
                    "javascript" -> JS
                    else -> TXT
                }
        }
    }
}

data class CreatedFileResult(
    val file: File,
    val mimeType: String,
    val sizeBytes: Long
)

/**
 * Real Android FileGenerationEngine.
 * Writes actual .html, .css, .js, .py, .kt, .txt, .md, .json, binary .pdf (via PdfDocument),
 * and binary image files into scoped app storage (filesDir/ai_workspace) and supports
 * Android Storage Access Framework (ACTION_CREATE_DOCUMENT) export to user-selected folders.
 */
class FileGenerationEngine(private val context: Context) {

    private val workspaceDir: File
        get() = File(context.filesDir, "ai_workspace").apply {
            if (!exists()) mkdirs()
        }

    suspend fun createTextOrDocumentFile(
        id: String,
        title: String,
        fileType: WorkspaceFileType,
        content: String
    ): Result<CreatedFileResult> = withContext(Dispatchers.IO) {
        runCatching {
            val slug = sanitizeSlug(title)
            val shortId = id.replace(Regex("[^a-zA-Z0-9_-]"), "").take(16).ifEmpty { "doc" }
            val file = File(workspaceDir, "${slug}_${shortId}.${fileType.extension}")

            if (fileType == WorkspaceFileType.PDF) {
                writeRealPdf(file, title, content)
            } else {
                file.writeText(content, Charsets.UTF_8)
            }

            CreatedFileResult(
                file = file,
                mimeType = fileType.mimeType,
                sizeBytes = file.length()
            )
        }
    }

    suspend fun saveBinaryImageFile(
        id: String,
        title: String,
        bytes: ByteArray,
        mimeType: String = "image/png"
    ): Result<CreatedFileResult> = withContext(Dispatchers.IO) {
        runCatching {
            val ext = if (mimeType.contains("jpeg") || mimeType.contains("jpg")) "jpg" else "png"
            val slug = sanitizeSlug(title)
            val file = File(workspaceDir, "${slug}_${id.take(16)}.$ext")
            FileOutputStream(file).use { it.write(bytes) }
            CreatedFileResult(
                file = file,
                mimeType = mimeType,
                sizeBytes = file.length()
            )
        }
    }

    /**
     * Copies an existing generated file to a user-selected Android Storage Access Framework URI.
     */
    suspend fun exportToSafUri(sourceFilePath: String, destinationUri: Uri): Result<Long> =
        withContext(Dispatchers.IO) {
            runCatching {
                val src = File(sourceFilePath)
                require(src.exists() && src.isFile) { "Source file does not exist." }
                context.contentResolver.openOutputStream(destinationUri)?.use { out ->
                    src.inputStream().use { input -> input.copyTo(out) }
                } ?: error("Unable to open SAF output stream.")
            }
        }

    fun buildSafCreateDocumentIntent(fileName: String, mimeType: String): Intent {
        return Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
    }

    fun deleteFileIfExists(filePath: String?): Boolean {
        if (filePath.isNullOrBlank()) return false
        val target = File(filePath)
        val canonicalDir = workspaceDir.canonicalPath
        if (!target.canonicalPath.startsWith(canonicalDir)) return false
        return target.exists() && target.delete()
    }

    private fun writeRealPdf(targetFile: File, title: String, body: String) {
        val pdf = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val marginX = 42f
        val lineHeight = 16f
        val maxChars = 76

        val titlePaint = Paint().apply { textSize = 16f; isFakeBoldText = true; isAntiAlias = true }
        val bodyPaint = Paint().apply { textSize = 11f; isAntiAlias = true }

        val wrappedLines = mutableListOf<String>()
        body.lines().forEach { raw ->
            if (raw.length <= maxChars) {
                wrappedLines.add(raw)
            } else {
                var rest = raw
                while (rest.length > maxChars) {
                    wrappedLines.add(rest.substring(0, maxChars))
                    rest = rest.substring(maxChars)
                }
                if (rest.isNotEmpty()) wrappedLines.add(rest)
            }
        }
        if (wrappedLines.isEmpty()) wrappedLines.add(title)

        val linesPerPage = 44
        var pageNum = 1
        var index = 0
        while (index < wrappedLines.size) {
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNum).create()
            val page = pdf.startPage(pageInfo)
            val canvas = page.canvas
            var y = 52f
            if (pageNum == 1) {
                canvas.drawText(title.take(60), marginX, y, titlePaint)
                y += 28f
            }
            var drawn = 0
            while (index < wrappedLines.size && drawn < linesPerPage) {
                canvas.drawText(wrappedLines[index], marginX, y, bodyPaint)
                y += lineHeight
                index++
                drawn++
            }
            pdf.finishPage(page)
            pageNum++
        }

        FileOutputStream(targetFile).use { out -> pdf.writeTo(out) }
        pdf.close()
    }

    private fun sanitizeSlug(raw: String): String {
        return raw.lowercase()
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
            .take(40)
            .ifEmpty { "sd-file" }
    }
}
