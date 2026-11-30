package com.anotevoce.app.presentation.editor

import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.Note
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * Ator de comandos por sessão de edição.
 * Coordena debounce de digitação, checkpoints frequentes de rascunho, revisões monotônicas,
 * mailbox coalescente, executor single-flight no Room e fechamento seguro sem perda de alterações.
 */
class SessionCommandActor(
    val sessionId: String,
    val noteId: String,
    private val persistenceScope: CoroutineScope,
    private val executor: SingleFlightRoomPersistenceExecutor,
    private val debounceMs: Long = 500L,
    val draftId: String = UUID.randomUUID().toString(),
    private val checkpointDebounceMs: Long = 200L,
    private val maxCheckpointIntervalMs: Long = 800L
) {
    private val stateMutex = Mutex()
    private val mailbox = CoalescingCommandMailbox()

    private val _state = MutableStateFlow(
        EditorSessionState(
            sessionId = sessionId,
            noteId = noteId,
            draftId = draftId
        )
    )
    val state: StateFlow<EditorSessionState> = _state.asStateFlow()

    private var latestSnapshot: EditorDraftSnapshot? = null
    private var debounceJob: Job? = null
    private var checkpointDebounceJob: Job? = null
    private var uncheckpointedWindowStartMs: Long? = null
    private var draftCreatedAtMs: Long? = null
    private var terminated: Boolean = false

    private val actorJob: Job = persistenceScope.launch {
        runLoop()
    }

    suspend fun markLoaded(loadedNote: Note?, initialHasUnsavedContent: Boolean) {
        val metadata = if (loadedNote != null) {
            SessionOpeningMetadata(
                initialFolderId = loadedNote.folderId,
                fallbackSourceFolderId = loadedNote.folderId,
                initialPaperTone = loadedNote.paperTone,
                initialPaperPattern = loadedNote.paperPattern,
                initialFontSize = loadedNote.fontSize,
                baseNoteUpdatedAt = loadedNote.updatedAt
            )
        } else {
            SessionOpeningMetadata()
        }
        markLoaded(
            loadedNote = loadedNote,
            initialHasUnsavedContent = initialHasUnsavedContent,
            openingMetadata = metadata,
            recoveredDraft = null
        )
    }

    suspend fun markLoaded(
        loadedNote: Note?,
        initialHasUnsavedContent: Boolean,
        openingMetadata: SessionOpeningMetadata,
        recoveredDraft: DraftCheckpoint? = null,
        recoveredFolderId: String? = null,
        useRecoveredFolderOverride: Boolean = false
    ) {
        stateMutex.withLock {
            if (terminated) return
            if (recoveredDraft != null) {
                val restoredRev = maxOf(recoveredDraft.checkpointRevision + 1L, 1L)
                val restoredCreatedAt = recoveredDraft.createdAt
                draftCreatedAtMs = restoredCreatedAt
                val safeFolderId = if (useRecoveredFolderOverride) recoveredFolderId else (recoveredFolderId ?: recoveredDraft.folderId)
                val restoredSnapshot = EditorDraftSnapshot(
                    sessionId = sessionId,
                    noteId = noteId,
                    revision = restoredRev,
                    title = recoveredDraft.title,
                    content = recoveredDraft.content,
                    folderId = safeFolderId,
                    paperTone = recoveredDraft.paperTone,
                    paperPattern = recoveredDraft.paperPattern,
                    fontSize = recoveredDraft.fontSize,
                    isPinned = recoveredDraft.isPinned,
                    createdAt = recoveredDraft.noteCreatedAt,
                    isNewNote = loadedNote == null,
                    isEffectivelyEmpty = recoveredDraft.isEffectivelyEmpty,
                    draftId = draftId,
                    openingMetadata = openingMetadata,
                    draftCreatedAt = restoredCreatedAt
                )
                latestSnapshot = restoredSnapshot
                _state.value = _state.value.copy(
                    noteLoaded = true,
                    isNewNote = loadedNote == null,
                    latestRevision = restoredRev,
                    checkpointedRevision = recoveredDraft.checkpointRevision,
                    persistedRevision = 0L,
                    status = EditorPersistenceStatus.Pending,
                    loadedNote = loadedNote,
                    openingMetadata = openingMetadata
                )
            } else {
                val initialRev = if (initialHasUnsavedContent) 1L else 0L
                _state.value = _state.value.copy(
                    noteLoaded = true,
                    isNewNote = loadedNote == null,
                    latestRevision = initialRev,
                    checkpointedRevision = 0L,
                    persistedRevision = 0L,
                    status = if (initialHasUnsavedContent) EditorPersistenceStatus.Pending else EditorPersistenceStatus.Idle,
                    loadedNote = loadedNote,
                    openingMetadata = openingMetadata
                )
            }
        }
    }

    fun onDraftChanged(
        snapshotProvider: (sessionId: String, revision: Long, isNewNote: Boolean) -> EditorDraftSnapshot,
        immediate: Boolean = false
    ) {
        persistenceScope.launch {
            handleDraftChanged(snapshotProvider, immediate)
        }
    }

    suspend fun submitDraftAndEnqueue(
        snapshotProvider: (sessionId: String, revision: Long, isNewNote: Boolean) -> EditorDraftSnapshot,
        immediate: Boolean = false
    ): Long? {
        return handleDraftChanged(snapshotProvider, immediate)
    }

    private suspend fun handleDraftChanged(
        snapshotProvider: (sessionId: String, revision: Long, isNewNote: Boolean) -> EditorDraftSnapshot,
        immediate: Boolean
    ): Long? {
        var shouldForcePeriodicCheckpoint = false
        val snapshotToSchedule: EditorDraftSnapshot = stateMutex.withLock {
            val current = _state.value
            if (terminated || current.isTrashed || current.isDiscarded || !current.noteLoaded) {
                return null
            }
            val now = System.currentTimeMillis()
            if (draftCreatedAtMs == null) {
                draftCreatedAtMs = now
            }
            val nextRevision = current.latestRevision + 1L
            val rawSnapshot = snapshotProvider(sessionId, nextRevision, current.isNewNote)
            val snapshot = rawSnapshot.copy(
                draftId = draftId,
                openingMetadata = current.openingMetadata,
                draftCreatedAt = draftCreatedAtMs ?: now
            )
            latestSnapshot = snapshot
            val windowStart = uncheckpointedWindowStartMs ?: now.also { uncheckpointedWindowStartMs = it }
            if (!immediate && now - windowStart >= maxCheckpointIntervalMs) {
                shouldForcePeriodicCheckpoint = true
                uncheckpointedWindowStartMs = now
            }
            val nextStatus = if (current.inFlightRevision != null) {
                EditorPersistenceStatus.Saving
            } else {
                EditorPersistenceStatus.Pending
            }
            _state.value = current.copy(
                latestRevision = nextRevision,
                status = nextStatus
            )
            snapshot
        }

        debounceJob?.cancel()
        checkpointDebounceJob?.cancel()

        if (immediate) {
            uncheckpointedWindowStartMs = null
            mailbox.enqueuePersist(EditorCommand.PersistSnapshot(sessionId, snapshotToSchedule))
        } else {
            if (shouldForcePeriodicCheckpoint) {
                mailbox.enqueueCheckpoint(EditorCommand.PersistCheckpoint(sessionId, snapshotToSchedule))
            } else {
                checkpointDebounceJob = persistenceScope.launch {
                    delay(checkpointDebounceMs)
                    val checkpointCandidate = stateMutex.withLock {
                        if (terminated || _state.value.isTrashed || _state.value.isDiscarded) {
                            null
                        } else {
                            uncheckpointedWindowStartMs = null
                            latestSnapshot
                        }
                    }
                    if (checkpointCandidate != null) {
                        mailbox.enqueueCheckpoint(EditorCommand.PersistCheckpoint(sessionId, checkpointCandidate))
                    }
                }
            }

            debounceJob = persistenceScope.launch {
                delay(debounceMs)
                val currentLatest = stateMutex.withLock {
                    if (terminated || _state.value.isTrashed || _state.value.isDiscarded) null else latestSnapshot
                }
                if (currentLatest != null) {
                    mailbox.enqueuePersist(EditorCommand.PersistSnapshot(sessionId, currentLatest))
                }
            }
        }
        return snapshotToSchedule.revision
    }

    suspend fun closeSession(
        finalSnapshotProvider: ((sessionId: String, revision: Long, isNewNote: Boolean) -> EditorDraftSnapshot)? = null
    ): CloseFlushResult {
        debounceJob?.cancel()
        checkpointDebounceJob?.cancel()
        val snapshotToFlush = stateMutex.withLock {
            val current = _state.value
            if (terminated || current.isTrashed || current.isDiscarded) {
                return CloseFlushResult.Success
            }
            _state.value = current.copy(status = EditorPersistenceStatus.Closing)
            if (finalSnapshotProvider != null && current.noteLoaded) {
                val now = System.currentTimeMillis()
                val rawCandidate = finalSnapshotProvider(sessionId, current.latestRevision, current.isNewNote)
                val prev = latestSnapshot
                val hasUnsyncedDiff = prev == null ||
                    prev.title != rawCandidate.title ||
                    prev.content != rawCandidate.content ||
                    prev.folderId != rawCandidate.folderId ||
                    prev.paperTone != rawCandidate.paperTone ||
                    prev.paperPattern != rawCandidate.paperPattern ||
                    prev.fontSize != rawCandidate.fontSize ||
                    prev.isPinned != rawCandidate.isPinned
                val canSaveCandidate = !(current.isNewNote && rawCandidate.isEffectivelyEmpty)
                val hasRealEdit = current.latestRevision > 0L ||
                    (prev == null && current.isNewNote && !rawCandidate.isEffectivelyEmpty) ||
                    hasDiffFromLoadedNote(current.loadedNote, rawCandidate, current.openingMetadata)
                if (hasUnsyncedDiff && canSaveCandidate && hasRealEdit) {
                    val created = draftCreatedAtMs ?: now.also { draftCreatedAtMs = it }
                    val nextRevision = current.latestRevision + 1L
                    val bumped = rawCandidate.copy(
                        revision = nextRevision,
                        draftId = draftId,
                        openingMetadata = current.openingMetadata,
                        draftCreatedAt = created
                    )
                    latestSnapshot = bumped
                    _state.value = _state.value.copy(latestRevision = nextRevision)
                    bumped
                } else if (current.latestRevision > current.persistedRevision) {
                    latestSnapshot
                } else {
                    null
                }
            } else if (current.latestRevision > current.persistedRevision) {
                latestSnapshot
            } else {
                null
            }
        }

        val deferred = mailbox.enqueueFlushAndClose(
            EditorCommand.FlushAndClose(sessionId, snapshotToFlush)
        )
        return deferred.await()
    }

    private fun hasDiffFromLoadedNote(
        loadedNote: Note?,
        candidate: EditorDraftSnapshot,
        openingMetadata: SessionOpeningMetadata
    ): Boolean {
        return if (loadedNote == null) {
            !candidate.isEffectivelyEmpty ||
                candidate.folderId != openingMetadata.initialFolderId ||
                candidate.paperTone != openingMetadata.initialPaperTone ||
                candidate.paperPattern != openingMetadata.initialPaperPattern ||
                candidate.fontSize != openingMetadata.initialFontSize ||
                candidate.isPinned
        } else {
            loadedNote.title != candidate.title ||
                loadedNote.content != candidate.content ||
                loadedNote.folderId != candidate.folderId ||
                loadedNote.paperTone != candidate.paperTone ||
                loadedNote.paperPattern != candidate.paperPattern ||
                loadedNote.fontSize != candidate.fontSize ||
                loadedNote.isPinned != candidate.isPinned
        }
    }

    suspend fun moveToTrash(): Result<Unit> {
        debounceJob?.cancel()
        checkpointDebounceJob?.cancel()
        stateMutex.withLock {
            if (terminated) return Result.failure(IllegalStateException("Sessão encerrada"))
            _state.value = _state.value.copy(
                isTrashed = true,
                status = EditorPersistenceStatus.Trashed
            )
        }
        val deferred = mailbox.enqueueMoveToTrash(
            EditorCommand.MoveToTrash(sessionId = sessionId, noteId = noteId, draftId = draftId)
        )
        return deferred.await()
    }

    suspend fun discardDraft(): Result<Unit> {
        debounceJob?.cancel()
        checkpointDebounceJob?.cancel()
        stateMutex.withLock {
            if (terminated) return Result.success(Unit)
            _state.value = _state.value.copy(
                isDiscarded = true,
                status = EditorPersistenceStatus.Idle
            )
        }
        val deferred = mailbox.enqueueDiscardDraft(
            EditorCommand.DiscardDraft(sessionId = sessionId, draftId = draftId)
        )
        return deferred.await()
    }

    /**
     * Chamado quando a UI é descartada inesperadamente sem passar por closeSession.
     * Não cancela gravações necessárias em andamento: garante flush assíncrono no escopo da aplicação.
     */
    fun flushAndTerminateAsync() {
        persistenceScope.launch {
            val shouldFlush = stateMutex.withLock {
                !terminated && !_state.value.isTrashed && !_state.value.isDiscarded &&
                    (_state.value.hasPendingChanges || _state.value.inFlightRevision != null)
            }
            if (shouldFlush) {
                closeSession()
            }
            terminate()
        }
    }

    suspend fun terminate() {
        debounceJob?.cancel()
        checkpointDebounceJob?.cancel()
        stateMutex.withLock {
            terminated = true
        }
        mailbox.close()
        actorJob.join()
    }

    private suspend fun runLoop() {
        while (true) {
            val work = mailbox.receiveNext() ?: break
            when (work) {
                is CoalescingCommandMailbox.MailboxWork.Checkpoint -> {
                    processCheckpoint(work.command.snapshot)
                }

                is CoalescingCommandMailbox.MailboxWork.Persist -> {
                    processPersist(work.command.snapshot)
                }

                is CoalescingCommandMailbox.MailboxWork.FlushAndClose -> {
                    val pendingSnap = stateMutex.withLock {
                        val current = _state.value
                        val alreadyFailedForLatest = current.status is EditorPersistenceStatus.Error &&
                            current.status.revision >= current.latestRevision
                        when {
                            current.isTrashed || current.isDiscarded -> null
                            alreadyFailedForLatest -> null
                            current.latestRevision > current.persistedRevision -> {
                                val candidate = work.command.snapshot ?: latestSnapshot
                                if (candidate != null && !(current.isNewNote && candidate.isEffectivelyEmpty)) {
                                    candidate
                                } else {
                                    null
                                }
                            }
                            else -> null
                        }
                    }

                    if (pendingSnap != null) {
                        // Garante que o último checkpoint necessário exista antes da consolidação definitiva
                        val needsPreCheckpoint = stateMutex.withLock {
                            pendingSnap.revision > _state.value.checkpointedRevision &&
                                !_state.value.isTrashed &&
                                !_state.value.isDiscarded
                        }
                        if (needsPreCheckpoint) {
                            processCheckpoint(pendingSnap)
                        }
                        processPersist(pendingSnap)
                    }

                    val postResult = stateMutex.withLock {
                        val current = _state.value
                        when {
                            current.isTrashed || current.isDiscarded -> CloseFlushResult.Success
                            current.status is EditorPersistenceStatus.Error &&
                                current.latestRevision > current.persistedRevision -> {
                                val err = current.status
                                CloseFlushResult.Failed(err.message, err.revision)
                            }
                            else -> {
                                if (current.status is EditorPersistenceStatus.Closing) {
                                    val nextStatus = if (current.persistedRevision > 0L || !current.isNewNote) {
                                        EditorPersistenceStatus.Saved(current.persistedRevision, System.currentTimeMillis())
                                    } else {
                                        EditorPersistenceStatus.Idle
                                    }
                                    _state.value = current.copy(status = nextStatus)
                                }
                                CloseFlushResult.Success
                            }
                        }
                    }
                    work.completion.complete(postResult)
                }

                is CoalescingCommandMailbox.MailboxWork.MoveToTrash -> {
                    val trashResult = executor.executeMoveToTrash(
                        noteId = work.command.noteId,
                        draftId = work.command.draftId,
                        sessionId = work.command.sessionId
                    )
                    work.completion.complete(trashResult)
                }

                is CoalescingCommandMailbox.MailboxWork.DiscardDraft -> {
                    val discardResult = executor.executeDiscardDraft(
                        draftId = work.command.draftId,
                        sessionId = work.command.sessionId
                    )
                    work.completion.complete(discardResult)
                }
            }
        }
    }

    private suspend fun processCheckpoint(candidate: EditorDraftSnapshot) {
        val decision = stateMutex.withLock {
            val current = _state.value
            val latest = latestSnapshot
            val target = if (latest != null && latest.revision > candidate.revision) latest else candidate
            NoteEditorSessionEvaluator.evaluateCheckpoint(current, target)
        }

        when (decision) {
            is CheckpointDecision.ExecuteCheckpoint -> {
                val target = decision.snapshot
                val outcome = executor.executeCheckpoint(target) {
                    val current = _state.value
                    !terminated && !current.isTrashed && !current.isDiscarded && current.sessionId == target.sessionId
                }
                stateMutex.withLock {
                    _state.value = NoteEditorSessionEvaluator.applyCheckpointOutcome(_state.value, outcome)
                }
            }

            is CheckpointDecision.SupersededByNewerRevision -> {
                val newer = stateMutex.withLock {
                    if (!terminated && !_state.value.isTrashed && !_state.value.isDiscarded) latestSnapshot else null
                }
                if (newer != null) {
                    mailbox.enqueueCheckpoint(EditorCommand.PersistCheckpoint(sessionId, newer))
                }
            }

            CheckpointDecision.SkipEmptyNewNote,
            CheckpointDecision.SkipAlreadyCheckpointedOrPersisted,
            CheckpointDecision.SkipStaleSession,
            CheckpointDecision.SkipTrashedOrDiscarded -> Unit
        }
    }

    private suspend fun processPersist(candidate: EditorDraftSnapshot) {
        val decision = stateMutex.withLock {
            val current = _state.value
            val latest = latestSnapshot
            val target = if (latest != null && latest.revision > candidate.revision) latest else candidate
            NoteEditorSessionEvaluator.evaluatePersist(current, target)
        }

        when (decision) {
            is PersistDecision.ExecutePersist -> {
                val target = decision.snapshot
                stateMutex.withLock {
                    _state.value = _state.value.copy(
                        inFlightRevision = target.revision,
                        status = if (_state.value.status is EditorPersistenceStatus.Closing) {
                            EditorPersistenceStatus.Closing
                        } else {
                            EditorPersistenceStatus.Saving
                        }
                    )
                }

                val outcome = executor.executePersist(target) {
                    val current = _state.value
                    !terminated && !current.isTrashed && !current.isDiscarded && current.sessionId == target.sessionId
                }

                var needsFollowUpSnapshot: EditorDraftSnapshot? = null
                stateMutex.withLock {
                    val updated = NoteEditorSessionEvaluator.applyOutcome(_state.value, outcome)
                    _state.value = updated
                    if (outcome !is PersistenceOutcome.Failed &&
                        updated.latestRevision > updated.persistedRevision &&
                        !updated.isTrashed &&
                        !updated.isDiscarded &&
                        !terminated
                    ) {
                        needsFollowUpSnapshot = latestSnapshot
                    }
                }

                // Se houve edição durante o salvamento em andamento, enfileira a revisão mais nova
                needsFollowUpSnapshot?.let { followUp ->
                    mailbox.enqueuePersist(EditorCommand.PersistSnapshot(sessionId, followUp))
                }
            }

            is PersistDecision.SupersededByNewerRevision -> {
                val newer = stateMutex.withLock {
                    if (!terminated && !_state.value.isTrashed && !_state.value.isDiscarded) latestSnapshot else null
                }
                if (newer != null) {
                    mailbox.enqueuePersist(EditorCommand.PersistSnapshot(sessionId, newer))
                }
            }

            is PersistDecision.SkipEmptyNewNote -> {
                stateMutex.withLock {
                    _state.value = NoteEditorSessionEvaluator.applyOutcome(
                        _state.value,
                        PersistenceOutcome.SkippedEmptyNewNote(sessionId, candidate.revision)
                    )
                }
            }

            PersistDecision.SkipAlreadyPersisted,
            PersistDecision.SkipStaleSession,
            PersistDecision.SkipTrashed -> Unit
        }
    }
}
