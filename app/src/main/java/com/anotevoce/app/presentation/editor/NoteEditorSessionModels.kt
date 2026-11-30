package com.anotevoce.app.presentation.editor

import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.model.RecoverableDraftItem

/**
 * Metadados imutáveis capturados na abertura da sessão de edição.
 * Preservam pasta de origem, estilo inicial e timestamp base da nota
 * para detecção segura de conflitos e fallback quando a pasta é removida.
 */
data class SessionOpeningMetadata(
    val initialFolderId: String? = null,
    val fallbackSourceFolderId: String? = initialFolderId,
    val initialPaperTone: PaperTone = PaperTone.MINIMALIST_PRO,
    val initialPaperPattern: PaperPattern = PaperPattern.LINHAS,
    val initialFontSize: FontSize = FontSize.NORMAL,
    val baseNoteUpdatedAt: Long? = null
)

data class EditorDraftSnapshot(
    val sessionId: String,
    val noteId: String,
    val revision: Long,
    val title: String,
    val content: String,
    val folderId: String?,
    val paperTone: PaperTone,
    val paperPattern: PaperPattern,
    val fontSize: FontSize,
    val isPinned: Boolean,
    val createdAt: Long,
    val isNewNote: Boolean,
    val isEffectivelyEmpty: Boolean,
    val draftId: String = "",
    val openingMetadata: SessionOpeningMetadata = SessionOpeningMetadata(
        initialFolderId = folderId,
        fallbackSourceFolderId = folderId,
        initialPaperTone = paperTone,
        initialPaperPattern = paperPattern,
        initialFontSize = fontSize
    ),
    val draftCreatedAt: Long = createdAt
) {
    fun toNote(updatedAt: Long = System.currentTimeMillis()): Note = Note(
        id = noteId,
        folderId = folderId,
        title = title,
        content = content,
        paperTone = paperTone,
        paperPattern = paperPattern,
        fontSize = fontSize,
        isPinned = isPinned,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = null,
        deletedWithFolder = false
    )

    fun toDraftCheckpoint(updatedAt: Long = System.currentTimeMillis()): DraftCheckpoint = DraftCheckpoint(
        draftId = draftId,
        sessionId = sessionId,
        targetNoteId = noteId,
        isNewNote = isNewNote,
        title = title,
        content = content,
        folderId = folderId,
        paperTone = paperTone,
        paperPattern = paperPattern,
        fontSize = fontSize,
        isPinned = isPinned,
        initialFolderId = openingMetadata.initialFolderId,
        fallbackSourceFolderId = openingMetadata.fallbackSourceFolderId,
        initialPaperTone = openingMetadata.initialPaperTone,
        initialPaperPattern = openingMetadata.initialPaperPattern,
        initialFontSize = openingMetadata.initialFontSize,
        baseNoteUpdatedAt = openingMetadata.baseNoteUpdatedAt,
        noteCreatedAt = createdAt,
        checkpointRevision = revision,
        createdAt = draftCreatedAt,
        updatedAt = updatedAt
    )
}

sealed interface EditorPersistenceStatus {
    data object Idle : EditorPersistenceStatus
    data object Pending : EditorPersistenceStatus
    data object Saving : EditorPersistenceStatus
    data class Saved(val revision: Long, val timestampMs: Long) : EditorPersistenceStatus
    data class Error(val revision: Long, val message: String) : EditorPersistenceStatus
    data object Closing : EditorPersistenceStatus
    data object Trashed : EditorPersistenceStatus
}

data class EditorSessionState(
    val sessionId: String,
    val noteId: String,
    val draftId: String = "",
    val noteLoaded: Boolean = false,
    val isNewNote: Boolean = true,
    val isTrashed: Boolean = false,
    val isDiscarded: Boolean = false,
    val latestRevision: Long = 0L,
    val inFlightRevision: Long? = null,
    val checkpointedRevision: Long = 0L,
    val persistedRevision: Long = 0L,
    val status: EditorPersistenceStatus = EditorPersistenceStatus.Idle,
    val loadedNote: Note? = null,
    val openingMetadata: SessionOpeningMetadata = SessionOpeningMetadata()
) {
    val hasPendingChanges: Boolean
        get() = latestRevision > persistedRevision && !isTrashed && !isDiscarded

    val isSavingOrPending: Boolean
        get() = status is EditorPersistenceStatus.Pending ||
            status is EditorPersistenceStatus.Saving ||
            status is EditorPersistenceStatus.Closing ||
            inFlightRevision != null
}

sealed interface EditorCommand {
    val sessionId: String

    data class PersistCheckpoint(
        override val sessionId: String,
        val snapshot: EditorDraftSnapshot
    ) : EditorCommand

    data class PersistSnapshot(
        override val sessionId: String,
        val snapshot: EditorDraftSnapshot
    ) : EditorCommand

    data class FlushAndClose(
        override val sessionId: String,
        val snapshot: EditorDraftSnapshot?
    ) : EditorCommand

    data class MoveToTrash(
        override val sessionId: String,
        val noteId: String,
        val draftId: String = ""
    ) : EditorCommand

    data class DiscardDraft(
        override val sessionId: String,
        val draftId: String
    ) : EditorCommand
}

sealed interface CheckpointOutcome {
    val sessionId: String
    val revision: Long

    data class Saved(
        override val sessionId: String,
        val draftId: String,
        override val revision: Long
    ) : CheckpointOutcome

    data class SkippedEmptyNewNote(
        override val sessionId: String,
        override val revision: Long
    ) : CheckpointOutcome

    data class IgnoredStaleOrDiscarded(
        override val sessionId: String,
        override val revision: Long
    ) : CheckpointOutcome

    data class Failed(
        override val sessionId: String,
        override val revision: Long,
        val message: String,
        val cause: Throwable? = null
    ) : CheckpointOutcome
}

sealed interface PersistenceOutcome {
    val sessionId: String
    val revision: Long

    data class Saved(
        override val sessionId: String,
        override val revision: Long,
        val note: Note,
        val timestampMs: Long = System.currentTimeMillis()
    ) : PersistenceOutcome

    data class SkippedEmptyNewNote(
        override val sessionId: String,
        override val revision: Long
    ) : PersistenceOutcome

    data class IgnoredStaleOrTrashed(
        override val sessionId: String,
        override val revision: Long
    ) : PersistenceOutcome

    data class Failed(
        override val sessionId: String,
        override val revision: Long,
        val message: String,
        val cause: Throwable? = null
    ) : PersistenceOutcome
}

sealed interface CloseFlushResult {
    data object Success : CloseFlushResult
    data class Failed(val message: String, val revision: Long) : CloseFlushResult
}

/**
 * Contrato de persistência desacoplado do ViewModel/Ator, integrando
 * notas definitivas e checkpoints de rascunho da Etapa 3 no mesmo pipeline.
 */
interface NotePersistenceGateway {
    suspend fun loadNote(noteId: String): Note?
    suspend fun saveNote(note: Note): Result<Note>
    suspend fun moveToTrash(noteId: String): Result<Unit>

    suspend fun loadDraftCheckpoint(draftId: String): DraftCheckpoint? = null
    suspend fun loadRecoverableDraftItem(draftId: String): RecoverableDraftItem? = null
    suspend fun saveDraftCheckpoint(checkpoint: DraftCheckpoint): Result<Boolean> = Result.success(true)
    suspend fun consolidateNoteAndCleanupDraft(
        note: Note,
        draftId: String,
        sessionId: String,
        revision: Long
    ): Result<Note> = saveNote(note)

    suspend fun moveToTrashAndCleanupDraft(
        noteId: String,
        draftId: String,
        sessionId: String
    ): Result<Unit> = moveToTrash(noteId)

    suspend fun discardDraftCheckpoint(draftId: String, sessionId: String): Result<Unit> = Result.success(Unit)

    suspend fun claimDraftSession(
        draftId: String,
        oldSessionId: String,
        newSessionId: String
    ): Result<Unit> = Result.success(Unit)
}
