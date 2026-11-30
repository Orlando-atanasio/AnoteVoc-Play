package com.anotevoce.app.presentation.editor

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Executor single-flight para gravações no Room (notas definitivas e checkpoints).
 * Garante serialização estrita das operações de escrita, proteção contra ressurreição
 * após descarte/lixeira e preservação do último checkpoint válido em caso de falha na gravação definitiva.
 */
class SingleFlightRoomPersistenceExecutor(
    private val gateway: NotePersistenceGateway
) {
    private val executionMutex = Mutex()
    private val discardedDraftSessions = LinkedHashSet<String>()

    private fun draftSessionKey(draftId: String, sessionId: String): String = "$draftId::$sessionId"

    private fun markDiscardedLocked(draftId: String, sessionId: String) {
        if (draftId.isBlank() || sessionId.isBlank()) return
        if (discardedDraftSessions.size >= 256) {
            val first = discardedDraftSessions.firstOrNull()
            if (first != null) discardedDraftSessions.remove(first)
        }
        discardedDraftSessions.add(draftSessionKey(draftId, sessionId))
    }

    private fun isDiscardedLocked(draftId: String, sessionId: String): Boolean {
        if (draftId.isBlank() || sessionId.isBlank()) return false
        return discardedDraftSessions.contains(draftSessionKey(draftId, sessionId))
    }

    suspend fun executeCheckpoint(
        snapshot: EditorDraftSnapshot,
        canExecute: () -> Boolean
    ): CheckpointOutcome {
        return executionMutex.withLock {
            if (!canExecute() || isDiscardedLocked(snapshot.draftId, snapshot.sessionId)) {
                return@withLock CheckpointOutcome.IgnoredStaleOrDiscarded(
                    sessionId = snapshot.sessionId,
                    revision = snapshot.revision
                )
            }
            if (snapshot.draftId.isBlank() || snapshot.revision <= 0L) {
                return@withLock CheckpointOutcome.IgnoredStaleOrDiscarded(
                    sessionId = snapshot.sessionId,
                    revision = snapshot.revision
                )
            }
            if (snapshot.isNewNote && snapshot.isEffectivelyEmpty) {
                return@withLock CheckpointOutcome.SkippedEmptyNewNote(
                    sessionId = snapshot.sessionId,
                    revision = snapshot.revision
                )
            }

            try {
                val result = gateway.saveDraftCheckpoint(snapshot.toDraftCheckpoint())
                result.fold(
                    onSuccess = { persisted ->
                        if (persisted) {
                            CheckpointOutcome.Saved(
                                sessionId = snapshot.sessionId,
                                draftId = snapshot.draftId,
                                revision = snapshot.revision
                            )
                        } else {
                            CheckpointOutcome.IgnoredStaleOrDiscarded(
                                sessionId = snapshot.sessionId,
                                revision = snapshot.revision
                            )
                        }
                    },
                    onFailure = { error ->
                        CheckpointOutcome.Failed(
                            sessionId = snapshot.sessionId,
                            revision = snapshot.revision,
                            message = error.message ?: "Falha ao gravar checkpoint",
                            cause = error
                        )
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CheckpointOutcome.Failed(
                    sessionId = snapshot.sessionId,
                    revision = snapshot.revision,
                    message = e.message ?: "Falha ao gravar checkpoint",
                    cause = e
                )
            }
        }
    }

    suspend fun executePersist(
        snapshot: EditorDraftSnapshot,
        canExecute: () -> Boolean
    ): PersistenceOutcome {
        return executionMutex.withLock {
            if (!canExecute() || isDiscardedLocked(snapshot.draftId, snapshot.sessionId)) {
                return@withLock PersistenceOutcome.IgnoredStaleOrTrashed(
                    sessionId = snapshot.sessionId,
                    revision = snapshot.revision
                )
            }
            if (snapshot.isNewNote && snapshot.isEffectivelyEmpty) {
                return@withLock PersistenceOutcome.SkippedEmptyNewNote(
                    sessionId = snapshot.sessionId,
                    revision = snapshot.revision
                )
            }

            try {
                val result = if (snapshot.draftId.isNotBlank()) {
                    gateway.consolidateNoteAndCleanupDraft(
                        note = snapshot.toNote(),
                        draftId = snapshot.draftId,
                        sessionId = snapshot.sessionId,
                        revision = snapshot.revision
                    )
                } else {
                    gateway.saveNote(snapshot.toNote())
                }

                result.fold(
                    onSuccess = { saved ->
                        PersistenceOutcome.Saved(
                            sessionId = snapshot.sessionId,
                            revision = snapshot.revision,
                            note = saved
                        )
                    },
                    onFailure = { error ->
                        // Nunca permitir que falha na gravação definitiva apague o último rascunho;
                        // tenta garantir que o checkpoint mais recente fique salvo para recuperação.
                        ensureFallbackCheckpointOnFailureLocked(snapshot)
                        PersistenceOutcome.Failed(
                            sessionId = snapshot.sessionId,
                            revision = snapshot.revision,
                            message = error.message ?: "Falha ao salvar nota",
                            cause = error
                        )
                    }
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureFallbackCheckpointOnFailureLocked(snapshot)
                PersistenceOutcome.Failed(
                    sessionId = snapshot.sessionId,
                    revision = snapshot.revision,
                    message = e.message ?: "Falha ao salvar nota",
                    cause = e
                )
            }
        }
    }

    private suspend fun ensureFallbackCheckpointOnFailureLocked(snapshot: EditorDraftSnapshot) {
        if (snapshot.draftId.isBlank() || snapshot.revision <= 0L) return
        if (snapshot.isNewNote && snapshot.isEffectivelyEmpty) return
        if (isDiscardedLocked(snapshot.draftId, snapshot.sessionId)) return
        try {
            gateway.saveDraftCheckpoint(snapshot.toDraftCheckpoint())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Mantém qualquer checkpoint anterior já salvo no disco sem mascarar o erro definitivo
        }
    }

    suspend fun executeMoveToTrash(
        noteId: String,
        draftId: String = "",
        sessionId: String = ""
    ): Result<Unit> {
        return executionMutex.withLock {
            try {
                markDiscardedLocked(draftId, sessionId)
                if (draftId.isNotBlank() && sessionId.isNotBlank()) {
                    gateway.moveToTrashAndCleanupDraft(noteId, draftId, sessionId)
                } else {
                    gateway.moveToTrash(noteId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }

    suspend fun executeDiscardDraft(draftId: String, sessionId: String): Result<Unit> {
        return executionMutex.withLock {
            try {
                markDiscardedLocked(draftId, sessionId)
                gateway.discardDraftCheckpoint(draftId, sessionId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
    }
}
