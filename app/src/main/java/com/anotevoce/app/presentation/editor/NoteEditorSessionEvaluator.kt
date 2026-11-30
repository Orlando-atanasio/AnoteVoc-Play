package com.anotevoce.app.presentation.editor

sealed interface PersistDecision {
    data class ExecutePersist(val snapshot: EditorDraftSnapshot) : PersistDecision
    data object SkipStaleSession : PersistDecision
    data object SkipTrashed : PersistDecision
    data class SupersededByNewerRevision(val latestRevision: Long) : PersistDecision
    data object SkipAlreadyPersisted : PersistDecision
    data object SkipEmptyNewNote : PersistDecision
}

sealed interface CheckpointDecision {
    data class ExecuteCheckpoint(val snapshot: EditorDraftSnapshot) : CheckpointDecision
    data object SkipStaleSession : CheckpointDecision
    data object SkipTrashedOrDiscarded : CheckpointDecision
    data class SupersededByNewerRevision(val latestRevision: Long) : CheckpointDecision
    data object SkipAlreadyCheckpointedOrPersisted : CheckpointDecision
    data object SkipEmptyNewNote : CheckpointDecision
}

/**
 * Avaliador puro de regras de sessão, revisões e checkpoints do editor.
 * Garante ordem monotônica e impede que revisões antigas ou de outra sessão
 * sobrescrevam alterações mais recentes.
 */
object NoteEditorSessionEvaluator {

    fun evaluateCheckpoint(
        state: EditorSessionState,
        snapshot: EditorDraftSnapshot
    ): CheckpointDecision {
        if (snapshot.sessionId != state.sessionId || snapshot.draftId != state.draftId) {
            return CheckpointDecision.SkipStaleSession
        }
        if (state.isTrashed || state.isDiscarded) {
            return CheckpointDecision.SkipTrashedOrDiscarded
        }
        if (snapshot.revision <= 0L) {
            return CheckpointDecision.SkipAlreadyCheckpointedOrPersisted
        }
        if (snapshot.revision < state.latestRevision) {
            return CheckpointDecision.SupersededByNewerRevision(state.latestRevision)
        }
        if (snapshot.revision <= state.checkpointedRevision || snapshot.revision <= state.persistedRevision) {
            return CheckpointDecision.SkipAlreadyCheckpointedOrPersisted
        }
        if (snapshot.isNewNote && snapshot.isEffectivelyEmpty) {
            return CheckpointDecision.SkipEmptyNewNote
        }
        return CheckpointDecision.ExecuteCheckpoint(snapshot)
    }

    fun applyCheckpointOutcome(
        state: EditorSessionState,
        outcome: CheckpointOutcome
    ): EditorSessionState {
        if (outcome.sessionId != state.sessionId) {
            return state
        }
        return when (outcome) {
            is CheckpointOutcome.Saved -> {
                if (outcome.revision <= state.checkpointedRevision) {
                    state
                } else {
                    state.copy(
                        checkpointedRevision = maxOf(state.checkpointedRevision, outcome.revision)
                    )
                }
            }
            is CheckpointOutcome.SkippedEmptyNewNote,
            is CheckpointOutcome.IgnoredStaleOrDiscarded,
            is CheckpointOutcome.Failed -> state
        }
    }

    fun evaluatePersist(
        state: EditorSessionState,
        snapshot: EditorDraftSnapshot
    ): PersistDecision {
        if (snapshot.sessionId != state.sessionId) {
            return PersistDecision.SkipStaleSession
        }
        if (state.isTrashed || state.isDiscarded) {
            return PersistDecision.SkipTrashed
        }
        if (snapshot.revision < state.latestRevision) {
            return PersistDecision.SupersededByNewerRevision(state.latestRevision)
        }
        if (snapshot.revision <= state.persistedRevision) {
            return PersistDecision.SkipAlreadyPersisted
        }
        if (snapshot.isNewNote && snapshot.isEffectivelyEmpty) {
            return PersistDecision.SkipEmptyNewNote
        }
        return PersistDecision.ExecutePersist(snapshot)
    }

    fun applyOutcome(
        state: EditorSessionState,
        outcome: PersistenceOutcome
    ): EditorSessionState {
        if (outcome.sessionId != state.sessionId) {
            return state
        }

        val clearingInFlight = if (state.inFlightRevision == outcome.revision) null else state.inFlightRevision

        return when (outcome) {
            is PersistenceOutcome.Saved -> {
                if (outcome.revision < state.persistedRevision) {
                    return state.copy(inFlightRevision = clearingInFlight)
                }
                val newPersisted = maxOf(state.persistedRevision, outcome.revision)
                val stillDirty = state.latestRevision > newPersisted && !state.isTrashed && !state.isDiscarded
                val nextStatus = when {
                    state.isTrashed -> EditorPersistenceStatus.Trashed
                    stillDirty -> EditorPersistenceStatus.Pending
                    else -> EditorPersistenceStatus.Saved(newPersisted, outcome.timestampMs)
                }
                state.copy(
                    isNewNote = false,
                    inFlightRevision = clearingInFlight,
                    checkpointedRevision = maxOf(state.checkpointedRevision, newPersisted),
                    persistedRevision = newPersisted,
                    status = nextStatus,
                    openingMetadata = state.openingMetadata.copy(
                        baseNoteUpdatedAt = outcome.note.updatedAt
                    )
                )
            }

            is PersistenceOutcome.SkippedEmptyNewNote -> {
                val newPersisted = maxOf(state.persistedRevision, outcome.revision)
                val stillDirty = state.latestRevision > newPersisted && !state.isTrashed && !state.isDiscarded
                state.copy(
                    inFlightRevision = clearingInFlight,
                    persistedRevision = newPersisted,
                    status = if (stillDirty) EditorPersistenceStatus.Pending else EditorPersistenceStatus.Idle
                )
            }

            is PersistenceOutcome.IgnoredStaleOrTrashed -> {
                state.copy(
                    inFlightRevision = clearingInFlight,
                    status = if (state.isTrashed) EditorPersistenceStatus.Trashed else state.status
                )
            }

            is PersistenceOutcome.Failed -> {
                // Nunca avançar persistedRevision nem declarar "Salvo" quando houver falha no Room
                state.copy(
                    inFlightRevision = clearingInFlight,
                    status = if (state.isTrashed) {
                        EditorPersistenceStatus.Trashed
                    } else {
                        EditorPersistenceStatus.Error(outcome.revision, outcome.message)
                    }
                )
            }
        }
    }
}
