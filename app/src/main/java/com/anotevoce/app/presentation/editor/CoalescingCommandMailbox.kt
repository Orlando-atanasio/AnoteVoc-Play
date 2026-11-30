package com.anotevoce.app.presentation.editor

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Mailbox coalescente por sessão de edição:
 * - Agrupa múltiplas solicitações de gravação definitiva e checkpoints mantendo a revisão mais recente.
 * - Preserva prioridade de comandos críticos (MoveToTrash, DiscardDraft e FlushAndClose).
 * - Impede que checkpoints ou saves pendentes ressuscitem rascunhos descartados ou movidos para lixeira.
 */
class CoalescingCommandMailbox {

    sealed interface MailboxWork {
        data class Checkpoint(val command: EditorCommand.PersistCheckpoint) : MailboxWork
        data class Persist(val command: EditorCommand.PersistSnapshot) : MailboxWork
        data class FlushAndClose(
            val command: EditorCommand.FlushAndClose,
            val completion: CompletableDeferred<CloseFlushResult>
        ) : MailboxWork

        data class MoveToTrash(
            val command: EditorCommand.MoveToTrash,
            val completion: CompletableDeferred<Result<Unit>>
        ) : MailboxWork

        data class DiscardDraft(
            val command: EditorCommand.DiscardDraft,
            val completion: CompletableDeferred<Result<Unit>>
        ) : MailboxWork
    }

    private val mutex = Mutex()
    private val signal = Channel<Unit>(Channel.CONFLATED)

    private var pendingCheckpoint: EditorCommand.PersistCheckpoint? = null
    private var pendingPersist: EditorCommand.PersistSnapshot? = null
    private var pendingClose: Pair<EditorCommand.FlushAndClose, CompletableDeferred<CloseFlushResult>>? = null
    private var pendingTrash: Pair<EditorCommand.MoveToTrash, CompletableDeferred<Result<Unit>>>? = null
    private var pendingDiscard: Pair<EditorCommand.DiscardDraft, CompletableDeferred<Result<Unit>>>? = null
    private var isClosed: Boolean = false

    suspend fun enqueueCheckpoint(command: EditorCommand.PersistCheckpoint): Boolean {
        val accepted = mutex.withLock {
            if (isClosed || pendingTrash != null || pendingDiscard != null) {
                false
            } else {
                val current = pendingCheckpoint
                if (current == null || command.snapshot.revision >= current.snapshot.revision) {
                    pendingCheckpoint = command
                }
                true
            }
        }
        if (accepted) {
            signal.trySend(Unit)
        }
        return accepted
    }

    suspend fun enqueuePersist(command: EditorCommand.PersistSnapshot): Boolean {
        val accepted = mutex.withLock {
            if (isClosed || pendingTrash != null || pendingDiscard != null) {
                false
            } else {
                val current = pendingPersist
                if (current == null || command.snapshot.revision >= current.snapshot.revision) {
                    pendingPersist = command
                }
                true
            }
        }
        if (accepted) {
            signal.trySend(Unit)
        }
        return accepted
    }

    suspend fun enqueueFlushAndClose(
        command: EditorCommand.FlushAndClose
    ): CompletableDeferred<CloseFlushResult> {
        val deferred = CompletableDeferred<CloseFlushResult>()
        val accepted = mutex.withLock {
            if (isClosed) {
                false
            } else {
                val snapshot = command.snapshot
                if (snapshot != null && pendingTrash == null && pendingDiscard == null) {
                    val current = pendingPersist
                    if (current == null || snapshot.revision >= current.snapshot.revision) {
                        pendingPersist = EditorCommand.PersistSnapshot(command.sessionId, snapshot)
                    }
                }
                pendingClose?.second?.complete(CloseFlushResult.Success)
                pendingClose = command to deferred
                true
            }
        }
        if (!accepted) {
            deferred.complete(CloseFlushResult.Success)
        } else {
            signal.trySend(Unit)
        }
        return deferred
    }

    suspend fun enqueueMoveToTrash(
        command: EditorCommand.MoveToTrash
    ): CompletableDeferred<Result<Unit>> {
        val deferred = CompletableDeferred<Result<Unit>>()
        val accepted = mutex.withLock {
            if (isClosed) {
                false
            } else {
                pendingCheckpoint = null
                pendingPersist = null
                pendingClose?.second?.complete(CloseFlushResult.Success)
                pendingClose = null
                pendingTrash?.second?.complete(Result.success(Unit))
                pendingTrash = command to deferred
                true
            }
        }
        if (!accepted) {
            deferred.complete(Result.failure(IllegalStateException("Sessão encerrada")))
        } else {
            signal.trySend(Unit)
        }
        return deferred
    }

    suspend fun enqueueDiscardDraft(
        command: EditorCommand.DiscardDraft
    ): CompletableDeferred<Result<Unit>> {
        val deferred = CompletableDeferred<Result<Unit>>()
        val accepted = mutex.withLock {
            if (isClosed) {
                false
            } else {
                pendingCheckpoint = null
                pendingPersist = null
                pendingClose?.second?.complete(CloseFlushResult.Success)
                pendingClose = null
                pendingDiscard?.second?.complete(Result.success(Unit))
                pendingDiscard = command to deferred
                true
            }
        }
        if (!accepted) {
            deferred.complete(Result.failure(IllegalStateException("Sessão encerrada")))
        } else {
            signal.trySend(Unit)
        }
        return deferred
    }

    private fun pollNextLocked(): Any? {
        return when {
            pendingDiscard != null -> {
                val (cmd, deferred) = pendingDiscard!!
                pendingDiscard = null
                pendingCheckpoint = null
                pendingPersist = null
                MailboxWork.DiscardDraft(cmd, deferred)
            }

            pendingTrash != null -> {
                val (cmd, deferred) = pendingTrash!!
                pendingTrash = null
                pendingCheckpoint = null
                pendingPersist = null
                MailboxWork.MoveToTrash(cmd, deferred)
            }

            pendingCheckpoint != null &&
                (pendingPersist == null || pendingCheckpoint!!.snapshot.revision > pendingPersist!!.snapshot.revision) -> {
                val cmd = pendingCheckpoint!!
                pendingCheckpoint = null
                MailboxWork.Checkpoint(cmd)
            }

            pendingPersist != null -> {
                val cmd = pendingPersist!!
                if (pendingCheckpoint != null && pendingCheckpoint!!.snapshot.revision <= cmd.snapshot.revision) {
                    pendingCheckpoint = null
                }
                pendingPersist = null
                MailboxWork.Persist(cmd)
            }

            pendingCheckpoint != null -> {
                val cmd = pendingCheckpoint!!
                pendingCheckpoint = null
                MailboxWork.Checkpoint(cmd)
            }

            pendingClose != null -> {
                val (cmd, deferred) = pendingClose!!
                pendingClose = null
                MailboxWork.FlushAndClose(cmd, deferred)
            }

            isClosed -> null
            else -> Unit
        }
    }

    suspend fun receiveNext(): MailboxWork? {
        while (true) {
            val work = mutex.withLock { pollNextLocked() }
            if (work !== Unit) {
                return work as MailboxWork?
            }

            val received = signal.receiveCatching()
            if (received.isClosed) {
                val remaining = mutex.withLock {
                    val polled = pollNextLocked()
                    if (polled === Unit) null else polled as MailboxWork?
                }
                return remaining
            }
        }
    }

    suspend fun close() {
        mutex.withLock {
            isClosed = true
        }
        signal.close()
    }
}
