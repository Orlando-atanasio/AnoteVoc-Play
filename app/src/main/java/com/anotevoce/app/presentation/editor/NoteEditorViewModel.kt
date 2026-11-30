package com.anotevoce.app.presentation.editor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.model.RecoverableDraftItem
import com.anotevoce.app.domain.repository.NotesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

class NotesRepositoryPersistenceGateway(
    private val repository: NotesRepository
) : NotePersistenceGateway {
    override suspend fun loadNote(noteId: String): Note? = repository.getNote(noteId)
    override suspend fun saveNote(note: Note): Result<Note> = repository.persistEditorNote(note)
    override suspend fun moveToTrash(noteId: String): Result<Unit> = repository.moveToTrashSafely(noteId)

    override suspend fun loadDraftCheckpoint(draftId: String): DraftCheckpoint? =
        repository.getDraftCheckpoint(draftId)

    override suspend fun loadRecoverableDraftItem(draftId: String): RecoverableDraftItem? =
        repository.getRecoverableDraftItem(draftId)

    override suspend fun saveDraftCheckpoint(checkpoint: DraftCheckpoint): Result<Boolean> =
        repository.saveDraftCheckpoint(checkpoint)

    override suspend fun consolidateNoteAndCleanupDraft(
        note: Note,
        draftId: String,
        sessionId: String,
        revision: Long
    ): Result<Note> = repository.consolidateEditorNoteAndCleanupDraft(
        note = note,
        draftId = draftId,
        sessionId = sessionId,
        savedRevision = revision
    )

    override suspend fun moveToTrashAndCleanupDraft(
        noteId: String,
        draftId: String,
        sessionId: String
    ): Result<Unit> = repository.moveToTrashAndCleanupDraft(noteId, draftId, sessionId)

    override suspend fun discardDraftCheckpoint(draftId: String, sessionId: String): Result<Unit> =
        repository.discardDraftCheckpoint(draftId, sessionId)

    override suspend fun claimDraftSession(
        draftId: String,
        oldSessionId: String,
        newSessionId: String
    ): Result<Unit> = repository.claimDraftSession(draftId, oldSessionId, newSessionId)
}

/**
 * ViewModel de sessão do editor.
 * Mantém a identidade isolada por abertura do editor (sessionNonce/sessionId) e por rascunho (draftId),
 * gerencia o SessionCommandActor, coordena checkpoints e consolidação no Room e sobrevive a rotações.
 */
class NoteEditorViewModel(
    private val gateway: NotePersistenceGateway,
    private val persistenceScope: CoroutineScope,
    private val debounceMs: Long = 500L,
    private val checkpointDebounceMs: Long = 200L
) : ViewModel() {

    private val executor = SingleFlightRoomPersistenceExecutor(gateway)

    private var activeSessionNonce: String? = null
    private var activeActor: SessionCommandActor? = null
    private var latestDraftSnapshot: EditorDraftSnapshot? = null
    private var loadedDisplayNote: Note? = null
    private var stateRelayJob: Job? = null
    private var loadJob: Job? = null

    private val _sessionState = MutableStateFlow(
        EditorSessionState(sessionId = "", noteId = "")
    )
    val sessionState: StateFlow<EditorSessionState> = _sessionState.asStateFlow()

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    fun ensureSession(
        sessionNonce: String,
        requestedNoteId: String?,
        initialHasUnsavedContent: Boolean,
        onLoaded: (Note?) -> Unit
    ) {
        ensureSession(
            sessionNonce = sessionNonce,
            requestedNoteId = requestedNoteId,
            initialFolderId = null,
            initialHasUnsavedContent = initialHasUnsavedContent,
            recoveryDraftId = null,
            recoveryAsCopy = false,
            onLoaded = onLoaded
        )
    }

    fun ensureSession(
        sessionNonce: String,
        requestedNoteId: String?,
        initialFolderId: String?,
        initialHasUnsavedContent: Boolean,
        recoveryDraftId: String? = null,
        recoveryAsCopy: Boolean = false,
        onLoaded: (Note?) -> Unit
    ) {
        if (activeSessionNonce == sessionNonce && activeActor != null) {
            val currentActor = activeActor!!
            val snapshotToRestore = latestDraftSnapshot?.toNote() ?: loadedDisplayNote ?: currentActor.state.value.loadedNote
            if (currentActor.state.value.noteLoaded) {
                onLoaded(snapshotToRestore)
            } else {
                loadJob?.invokeOnCompletion {
                    if (activeActor === currentActor) {
                        onLoaded(latestDraftSnapshot?.toNote() ?: loadedDisplayNote ?: currentActor.state.value.loadedNote)
                    }
                }
            }
            return
        }

        // Encerra com segurança qualquer sessão anterior antes de iniciar uma nova
        val previousActor = activeActor
        stateRelayJob?.cancel()
        loadJob?.cancel()
        latestDraftSnapshot = null
        loadedDisplayNote = null
        previousActor?.flushAndTerminateAsync()

        val newSessionId = UUID.randomUUID().toString()
        val resolvedDraftId = recoveryDraftId?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        val provisionalNoteId = if (recoveryAsCopy) {
            UUID.randomUUID().toString()
        } else {
            requestedNoteId ?: UUID.randomUUID().toString()
        }

        val actor = SessionCommandActor(
            sessionId = newSessionId,
            noteId = provisionalNoteId,
            persistenceScope = persistenceScope,
            executor = executor,
            debounceMs = debounceMs,
            draftId = resolvedDraftId,
            checkpointDebounceMs = checkpointDebounceMs
        )

        activeSessionNonce = sessionNonce
        activeActor = actor
        _activeSessionId.value = newSessionId
        _sessionState.value = actor.state.value

        stateRelayJob = viewModelScope.launch {
            actor.state.collect { state ->
                if (activeActor === actor) {
                    _sessionState.value = state
                }
            }
        }

        loadJob = viewModelScope.launch {
            val recoverable = if (!recoveryDraftId.isNullOrBlank()) {
                gateway.loadRecoverableDraftItem(recoveryDraftId)
            } else {
                null
            }
            val recoveredCheckpoint = recoverable?.checkpoint

            if (recoveredCheckpoint != null) {
                val effectiveRecoveryAsCopy = recoveryAsCopy || recoverable.requiresCopyRecovery
                val existingTargetNote = if (!effectiveRecoveryAsCopy && !recoveredCheckpoint.isNewNote && recoveredCheckpoint.targetNoteId != null) {
                    gateway.loadNote(recoveredCheckpoint.targetNoteId)?.takeIf { it.deletedAt == null }
                } else {
                    null
                }
                val finalNoteId = if (effectiveRecoveryAsCopy) {
                    if (recoveryAsCopy) provisionalNoteId else UUID.randomUUID().toString()
                } else {
                    recoveredCheckpoint.targetNoteId ?: provisionalNoteId
                }

                // Se recuperando nota existente ou como cópia, cria SessionCommandActor ligado ao noteId definitivo se diferente
                if (finalNoteId != actor.noteId) {
                    val reboundActor = SessionCommandActor(
                        sessionId = newSessionId,
                        noteId = finalNoteId,
                        persistenceScope = persistenceScope,
                        executor = executor,
                        debounceMs = debounceMs,
                        draftId = recoveredCheckpoint.draftId,
                        checkpointDebounceMs = checkpointDebounceMs
                    )
                    if (activeActor !== actor) {
                        reboundActor.terminate()
                        return@launch
                    }
                    activeActor = reboundActor
                    stateRelayJob?.cancel()
                    stateRelayJob = viewModelScope.launch {
                        reboundActor.state.collect { state ->
                            if (activeActor === reboundActor) {
                                _sessionState.value = state
                            }
                        }
                    }
                    actor.terminate()
                }

                val targetActor = activeActor ?: return@launch
                gateway.claimDraftSession(
                    draftId = recoveredCheckpoint.draftId,
                    oldSessionId = recoveredCheckpoint.sessionId,
                    newSessionId = newSessionId
                )

                val resolvedFolderId = recoverable.resolvedFolderId
                val openingMetadata = SessionOpeningMetadata(
                    initialFolderId = resolvedFolderId,
                    fallbackSourceFolderId = recoveredCheckpoint.fallbackSourceFolderId,
                    initialPaperTone = recoveredCheckpoint.initialPaperTone,
                    initialPaperPattern = recoveredCheckpoint.initialPaperPattern,
                    initialFontSize = recoveredCheckpoint.initialFontSize,
                    baseNoteUpdatedAt = if (effectiveRecoveryAsCopy) null else (existingTargetNote?.updatedAt ?: recoveredCheckpoint.baseNoteUpdatedAt)
                )
                val restoredDisplay = Note(
                    id = finalNoteId,
                    folderId = resolvedFolderId,
                    title = recoveredCheckpoint.title,
                    content = recoveredCheckpoint.content,
                    paperTone = recoveredCheckpoint.paperTone,
                    paperPattern = recoveredCheckpoint.paperPattern,
                    fontSize = recoveredCheckpoint.fontSize,
                    isPinned = recoveredCheckpoint.isPinned,
                    createdAt = recoveredCheckpoint.noteCreatedAt,
                    updatedAt = recoveredCheckpoint.updatedAt,
                    deletedAt = null,
                    deletedWithFolder = false
                )

                if (activeActor === targetActor) {
                    loadedDisplayNote = restoredDisplay
                    targetActor.markLoaded(
                        loadedNote = if (effectiveRecoveryAsCopy) null else existingTargetNote,
                        initialHasUnsavedContent = true,
                        openingMetadata = openingMetadata,
                        recoveredDraft = recoveredCheckpoint,
                        recoveredFolderId = resolvedFolderId,
                        useRecoveredFolderOverride = true
                    )
                    onLoaded(restoredDisplay)
                }
            } else {
                val loaded = if (requestedNoteId != null) {
                    gateway.loadNote(requestedNoteId)
                } else {
                    null
                }
                val openingMetadata = if (loaded != null) {
                    SessionOpeningMetadata(
                        initialFolderId = loaded.folderId,
                        fallbackSourceFolderId = loaded.folderId,
                        initialPaperTone = loaded.paperTone,
                        initialPaperPattern = loaded.paperPattern,
                        initialFontSize = loaded.fontSize,
                        baseNoteUpdatedAt = loaded.updatedAt
                    )
                } else {
                    SessionOpeningMetadata(
                        initialFolderId = initialFolderId,
                        fallbackSourceFolderId = initialFolderId,
                        initialPaperTone = PaperTone.MINIMALIST_PRO,
                        initialPaperPattern = PaperPattern.LINHAS,
                        initialFontSize = FontSize.NORMAL,
                        baseNoteUpdatedAt = null
                    )
                }
                if (activeActor === actor) {
                    loadedDisplayNote = loaded
                    actor.markLoaded(
                        loadedNote = loaded,
                        initialHasUnsavedContent = loaded == null && initialHasUnsavedContent,
                        openingMetadata = openingMetadata,
                        recoveredDraft = null
                    )
                    onLoaded(loaded)
                }
            }
        }
    }

    fun onDraftChanged(
        sessionNonce: String,
        title: String,
        content: String,
        folderId: String?,
        paperTone: PaperTone,
        paperPattern: PaperPattern,
        fontSize: FontSize,
        isPinned: Boolean,
        createdAt: Long,
        isEffectivelyEmpty: Boolean,
        immediate: Boolean = false
    ) {
        if (activeSessionNonce != sessionNonce) return
        val actor = activeActor ?: return
        actor.onDraftChanged(
            snapshotProvider = { sid, rev, isNew ->
                EditorDraftSnapshot(
                    sessionId = sid,
                    noteId = actor.noteId,
                    revision = rev,
                    title = title,
                    content = content,
                    folderId = folderId,
                    paperTone = paperTone,
                    paperPattern = paperPattern,
                    fontSize = fontSize,
                    isPinned = isPinned,
                    createdAt = createdAt,
                    isNewNote = isNew,
                    isEffectivelyEmpty = isEffectivelyEmpty,
                    draftId = actor.draftId,
                    openingMetadata = actor.state.value.openingMetadata
                ).also { latestDraftSnapshot = it }
            },
            immediate = immediate
        )
    }

    fun closeSession(
        sessionNonce: String,
        title: String,
        content: String,
        folderId: String?,
        paperTone: PaperTone,
        paperPattern: PaperPattern,
        fontSize: FontSize,
        isPinned: Boolean,
        createdAt: Long,
        isEffectivelyEmpty: Boolean,
        onResult: (CloseFlushResult) -> Unit
    ) {
        if (activeSessionNonce != sessionNonce) {
            onResult(CloseFlushResult.Success)
            return
        }
        val actor = activeActor
        if (actor == null) {
            onResult(CloseFlushResult.Success)
            return
        }

        viewModelScope.launch {
            val result = actor.closeSession { sid, rev, isNew ->
                EditorDraftSnapshot(
                    sessionId = sid,
                    noteId = actor.noteId,
                    revision = rev,
                    title = title,
                    content = content,
                    folderId = folderId,
                    paperTone = paperTone,
                    paperPattern = paperPattern,
                    fontSize = fontSize,
                    isPinned = isPinned,
                    createdAt = createdAt,
                    isNewNote = isNew,
                    isEffectivelyEmpty = isEffectivelyEmpty,
                    draftId = actor.draftId,
                    openingMetadata = actor.state.value.openingMetadata
                )
            }
            if (result is CloseFlushResult.Success && activeActor === actor) {
                activeSessionNonce = null
                activeActor = null
                _activeSessionId.value = null
                latestDraftSnapshot = null
                loadedDisplayNote = null
                stateRelayJob?.cancel()
                actor.terminate()
            }
            onResult(result)
        }
    }

    fun moveToTrash(
        sessionNonce: String,
        onResult: (Result<Unit>) -> Unit
    ) {
        if (activeSessionNonce != sessionNonce) {
            onResult(Result.success(Unit))
            return
        }
        val actor = activeActor
        if (actor == null) {
            onResult(Result.success(Unit))
            return
        }

        viewModelScope.launch {
            val result = actor.moveToTrash()
            if (result.isSuccess && activeActor === actor) {
                activeSessionNonce = null
                activeActor = null
                _activeSessionId.value = null
                latestDraftSnapshot = null
                loadedDisplayNote = null
                stateRelayJob?.cancel()
                actor.terminate()
            }
            onResult(result)
        }
    }

    fun discardCurrentDraft(
        sessionNonce: String,
        onResult: (Result<Unit>) -> Unit = {}
    ) {
        if (activeSessionNonce != sessionNonce) {
            onResult(Result.success(Unit))
            return
        }
        val actor = activeActor
        if (actor == null) {
            onResult(Result.success(Unit))
            return
        }

        viewModelScope.launch {
            val result = actor.discardDraft()
            if (activeActor === actor) {
                activeSessionNonce = null
                activeActor = null
                _activeSessionId.value = null
                latestDraftSnapshot = null
                loadedDisplayNote = null
                stateRelayJob?.cancel()
                actor.terminate()
            }
            onResult(result)
        }
    }

    fun onEditorDisposed(sessionNonce: String) {
        if (activeSessionNonce == sessionNonce) {
            val actor = activeActor
            activeSessionNonce = null
            activeActor = null
            _activeSessionId.value = null
            latestDraftSnapshot = null
            loadedDisplayNote = null
            stateRelayJob?.cancel()
            loadJob?.cancel()
            actor?.flushAndTerminateAsync()
        }
    }

    override fun onCleared() {
        super.onCleared()
        val actor = activeActor
        activeSessionNonce = null
        activeActor = null
        _activeSessionId.value = null
        latestDraftSnapshot = null
        loadedDisplayNote = null
        stateRelayJob?.cancel()
        loadJob?.cancel()
        actor?.flushAndTerminateAsync()
    }

    companion object {
        fun factory(
            notesRepository: NotesRepository,
            persistenceScope: CoroutineScope
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                return NoteEditorViewModel(
                    gateway = NotesRepositoryPersistenceGateway(notesRepository),
                    persistenceScope = persistenceScope
                ) as T
            }
        }
    }
}
