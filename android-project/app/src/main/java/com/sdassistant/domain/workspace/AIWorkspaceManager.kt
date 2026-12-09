package com.sdassistant.domain.workspace

import com.sdassistant.data.memory.GeneratedContentEntity
import com.sdassistant.data.workspace.GeneratedContentRepository
import com.sdassistant.workspace.FileGenerationEngine
import com.sdassistant.workspace.FileSharingManager
import com.sdassistant.workspace.ImageGenerationProvider
import com.sdassistant.workspace.ShareOutcome
import com.sdassistant.workspace.WorkspaceFileType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

data class WorkspaceOperationResult(
    val success: Boolean,
    val message: String,
    val item: GeneratedContentEntity? = null
)

/**
 * Orchestrates AI Workspace: content creation, real file writing, editing, renaming,
 * reopening, deleting, modular image generation, and native Android sharing.
 */
class AIWorkspaceManager(
    private val repository: GeneratedContentRepository,
    private val fileEngine: FileGenerationEngine,
    private val sharingManager: FileSharingManager,
    private val imageProvider: ImageGenerationProvider
) {
    val allItems: Flow<List<GeneratedContentEntity>> = repository.observeAll()

    private val _activeItem = MutableStateFlow<GeneratedContentEntity?>(null)
    val activeItem: StateFlow<GeneratedContentEntity?> = _activeItem.asStateFlow()

    suspend fun createAndSaveContent(
        title: String,
        content: String,
        fileTypeRaw: String,
        description: String = ""
    ): WorkspaceOperationResult {
        val fileType = WorkspaceFileType.fromRaw(fileTypeRaw)
        val id = "ws_${UUID.randomUUID().toString().take(12)}"
        val safeTitle = title.trim().ifEmpty { "SD ${fileType.id.uppercase()} Output" }

        val created = fileEngine.createTextOrDocumentFile(id, safeTitle, fileType, content)
            .getOrElse { err ->
                return WorkspaceOperationResult(false, "File creation failed: ${err.message}")
            }

        val now = System.currentTimeMillis()
        val entity = GeneratedContentEntity(
            id = id,
            title = safeTitle,
            content = content,
            fileType = fileType.id,
            mimeType = created.mimeType,
            description = description.ifBlank { "Created ${created.file.name}" },
            filePath = created.file.absolutePath,
            createdAtMs = now,
            updatedAtMs = now
        )
        repository.save(entity)
        _activeItem.value = entity
        return WorkspaceOperationResult(
            success = true,
            message = "Created real file ${created.file.name} and opened it in AI Workspace.",
            item = entity
        )
    }

    suspend fun updateItemContent(
        id: String,
        newTitle: String,
        newContent: String
    ): WorkspaceOperationResult {
        val existing = repository.getById(id)
            ?: return WorkspaceOperationResult(false, "Workspace item not found.")

        val fileType = WorkspaceFileType.fromRaw(existing.fileType)
        fileEngine.deleteFileIfExists(existing.filePath)
        val rewritten = fileEngine.createTextOrDocumentFile(id, newTitle, fileType, newContent)
            .getOrElse { err ->
                return WorkspaceOperationResult(false, "Could not update file: ${err.message}")
            }

        val updated = existing.copy(
            title = newTitle.trim().ifEmpty { existing.title },
            content = newContent,
            filePath = rewritten.file.absolutePath,
            mimeType = rewritten.mimeType,
            updatedAtMs = System.currentTimeMillis()
        )
        repository.save(updated)
        if (_activeItem.value?.id == id) _activeItem.value = updated
        return WorkspaceOperationResult(true, "Updated '${updated.title}'.", updated)
    }

    suspend fun openItem(query: String = ""): WorkspaceOperationResult {
        val found = repository.findMatching(query)
            ?: return WorkspaceOperationResult(false, "No generated files found in AI Workspace yet.")
        _activeItem.value = found
        return WorkspaceOperationResult(true, "Opened '${found.title}' in AI Workspace.", found)
    }

    suspend fun deleteItem(id: String): Boolean {
        val existing = repository.getById(id) ?: return false
        fileEngine.deleteFileIfExists(existing.filePath)
        val removed = repository.deleteById(id)
        if (removed && _activeItem.value?.id == id) {
            _activeItem.value = repository.getLatest()
        }
        return removed
    }

    suspend fun shareItem(query: String = ""): ShareOutcome {
        val target = if (query.isBlank()) {
            _activeItem.value ?: repository.getLatest()
        } else {
            repository.findMatching(query)
        } ?: return ShareOutcome(false, "No generated file available to share.")

        val path = target.filePath
        return if (!path.isNullOrBlank()) {
            sharingManager.shareFile(path, target.mimeType, target.title)
        } else {
            sharingManager.shareText(target.title, target.content)
        }
    }

    suspend fun requestImageGeneration(promptRequest: String): WorkspaceOperationResult {
        val response = imageProvider.generateImage(promptRequest)
        if (!response.configured || response.imageBytes == null) {
            return WorkspaceOperationResult(
                success = false,
                message = response.message
            )
        }
        val id = "img_${UUID.randomUUID().toString().take(12)}"
        val title = promptRequest.trim().take(48).ifEmpty { "Generated Image" }
        val created = fileEngine.saveBinaryImageFile(id, title, response.imageBytes, response.mimeType)
            .getOrElse { err ->
                return WorkspaceOperationResult(false, "Failed to save image: ${err.message}")
            }

        val now = System.currentTimeMillis()
        val entity = GeneratedContentEntity(
            id = id,
            title = title,
            content = response.refinedPrompt,
            fileType = WorkspaceFileType.IMAGE.id,
            mimeType = created.mimeType,
            description = "Generated via ${response.providerName}",
            filePath = created.file.absolutePath,
            createdAtMs = now,
            updatedAtMs = now
        )
        repository.save(entity)
        _activeItem.value = entity
        return WorkspaceOperationResult(
            success = true,
            message = "Generated and saved image ${created.file.name} in AI Workspace.",
            item = entity
        )
    }
}
