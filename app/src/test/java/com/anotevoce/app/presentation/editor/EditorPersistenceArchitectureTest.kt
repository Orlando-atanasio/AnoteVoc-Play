package com.anotevoce.app.presentation.editor

import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class EditorPersistenceArchitectureTest {

    private class FakeNotePersistenceGateway : NotePersistenceGateway {
        val savedNotes = mutableListOf<Note>()
        val trashedIds = mutableListOf<String>()
        val activeSaveCount = AtomicInteger(0)
        var maxConcurrentSaves = 0

        var initialNotes: MutableMap<String, Note> = mutableMapOf()
        var failNextSaveMessage: String? = null
        var onSaveHook: (suspend (Note) -> Unit)? = null

        override suspend fun loadNote(noteId: String): Note? = initialNotes[noteId]

        override suspend fun saveNote(note: Note): Result<Note> {
            val concurrent = activeSaveCount.incrementAndGet()
            if (concurrent > maxConcurrentSaves) {
                maxConcurrentSaves = concurrent
            }
            return try {
                onSaveHook?.invoke(note)
                val failMsg = failNextSaveMessage
                if (failMsg != null) {
                    failNextSaveMessage = null
                    Result.failure(IllegalStateException(failMsg))
                } else {
                    savedNotes.add(note)
                    initialNotes[note.id] = note
                    Result.success(note)
                }
            } finally {
                activeSaveCount.decrementAndGet()
            }
        }

        override suspend fun moveToTrash(noteId: String): Result<Unit> {
            trashedIds.add(noteId)
            initialNotes.remove(noteId)
            return Result.success(Unit)
        }
    }

    private fun snapshot(
        sessionId: String,
        noteId: String = "note-1",
        revision: Long,
        content: String,
        isNewNote: Boolean = false
    ) = EditorDraftSnapshot(
        sessionId = sessionId,
        noteId = noteId,
        revision = revision,
        title = "Título",
        content = content,
        folderId = null,
        paperTone = PaperTone.MINIMALIST_PRO,
        paperPattern = PaperPattern.LINHAS,
        fontSize = FontSize.NORMAL,
        isPinned = false,
        createdAt = 1_700_000_000_000L,
        isNewNote = isNewNote,
        isEffectivelyEmpty = content.isBlank()
    )

    @Test
    fun singleChange_savesAfterDebounceAndUpdatesStatusToSaved() = runTest {
        val gateway = FakeNotePersistenceGateway()
        val actorScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val actor = SessionCommandActor(
            sessionId = "s-1",
            noteId = "note-1",
            persistenceScope = actorScope,
            executor = SingleFlightRoomPersistenceExecutor(gateway),
            debounceMs = 500L
        )

        actor.markLoaded(loadedNote = null, initialHasUnsavedContent = false)
        actor.submitDraftAndEnqueue({ sid, rev, isNew ->
            snapshot(sid, revision = rev, content = "Primeira edição", isNewNote = isNew)
        })

        // Antes dos 500ms do debounce, ainda não gravou
        advanceTimeBy(300L)
        assertEquals(0, gateway.savedNotes.size)
        assertTrue(actor.state.value.hasPendingChanges)

        // Após debounce, grava revisão 1
        advanceTimeBy(250L)
        advanceUntilIdle()

        assertEquals(1, gateway.savedNotes.size)
        assertEquals("Primeira edição", gateway.savedNotes.last().content)
        assertEquals(1L, actor.state.value.persistedRevision)
        assertFalse(actor.state.value.hasPendingChanges)
        assertTrue(actor.state.value.status is EditorPersistenceStatus.Saved)

        actor.terminate()
        actorScope.cancel()
    }

    @Test
    fun editWhileSaveInFlight_serializesSingleFlightAndPersistsLatestRevision() = runTest {
        val gateway = FakeNotePersistenceGateway()
        val firstSaveStarted = CompletableDeferred<Unit>()
        val releaseFirstSave = CompletableDeferred<Unit>()
        var saveCallIndex = 0
        gateway.onSaveHook = {
            saveCallIndex++
            if (saveCallIndex == 1) {
                firstSaveStarted.complete(Unit)
                releaseFirstSave.await()
            }
        }

        val actorScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val actor = SessionCommandActor(
            sessionId = "s-1",
            noteId = "note-1",
            persistenceScope = actorScope,
            executor = SingleFlightRoomPersistenceExecutor(gateway),
            debounceMs = 500L
        )
        actor.markLoaded(loadedNote = null, initialHasUnsavedContent = false)

        // Dispara salvamento imediato da revisão 1 e aguarda entrar no Room
        actor.submitDraftAndEnqueue({ sid, rev, isNew ->
            snapshot(sid, revision = rev, content = "v1", isNewNote = isNew)
        }, immediate = true)
        advanceUntilIdle()
        firstSaveStarted.await()

        // Enquanto v1 ainda está gravando no Room, usuário edita v2 e v3
        actor.submitDraftAndEnqueue({ sid, rev, isNew ->
            snapshot(sid, revision = rev, content = "v2", isNewNote = isNew)
        }, immediate = true)
        actor.submitDraftAndEnqueue({ sid, rev, isNew ->
            snapshot(sid, revision = rev, content = "v3-final", isNewNote = isNew)
        }, immediate = true)

        // Libera v1; executor deve manter single-flight (maxConcurrentSaves == 1) e persistir v3-final em seguida
        releaseFirstSave.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, gateway.maxConcurrentSaves)
        assertEquals("v3-final", gateway.savedNotes.last().content)
        assertEquals(3L, actor.state.value.persistedRevision)
        assertFalse(actor.state.value.hasPendingChanges)

        actor.terminate()
        actorScope.cancel()
    }

    @Test
    fun evaluatorAndActor_preventOlderRevisionFromOverwritingNewerRevision() = runTest {
        // Verifica no avaliador que resultado atrasado de revisão menor nunca regride estado mais novo
        val stateAtRev3 = EditorSessionState(
            sessionId = "s-1",
            noteId = "note-1",
            noteLoaded = true,
            isNewNote = false,
            latestRevision = 3L,
            persistedRevision = 3L,
            status = EditorPersistenceStatus.Saved(3L, 1000L)
        )
        val staleOutcome = PersistenceOutcome.Saved(
            sessionId = "s-1",
            revision = 1L,
            note = snapshot("s-1", revision = 1L, content = "obsoleto").toNote()
        )
        val afterStale = NoteEditorSessionEvaluator.applyOutcome(stateAtRev3, staleOutcome)
        assertEquals(3L, afterStale.persistedRevision)
        assertEquals(stateAtRev3.status, afterStale.status)

        // Verifica também que a avaliação rejeita snapshot de revisão antiga
        val decision = NoteEditorSessionEvaluator.evaluatePersist(
            stateAtRev3.copy(latestRevision = 4L),
            snapshot("s-1", revision = 2L, content = "antigo")
        )
        assertTrue(decision is PersistDecision.SupersededByNewerRevision)

        // Verifica no ator que burst de revisões rápidas coalescem e só persistem a mais recente
        val gateway = FakeNotePersistenceGateway()
        val actorScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val actor = SessionCommandActor(
            sessionId = "s-2",
            noteId = "note-1",
            persistenceScope = actorScope,
            executor = SingleFlightRoomPersistenceExecutor(gateway),
            debounceMs = 500L
        )
        actor.markLoaded(loadedNote = null, initialHasUnsavedContent = false)

        actor.submitDraftAndEnqueue({ sid, rev, isNew -> snapshot(sid, revision = rev, content = "r1", isNewNote = isNew) })
        advanceTimeBy(100L)
        actor.submitDraftAndEnqueue({ sid, rev, isNew -> snapshot(sid, revision = rev, content = "r2", isNewNote = isNew) })
        advanceTimeBy(100L)
        actor.submitDraftAndEnqueue({ sid, rev, isNew -> snapshot(sid, revision = rev, content = "r3-mais-nova", isNewNote = isNew) })

        advanceTimeBy(600L)
        advanceUntilIdle()

        assertEquals(1, gateway.savedNotes.size)
        assertEquals("r3-mais-nova", gateway.savedNotes.single().content)

        actor.terminate()
        actorScope.cancel()
    }

    @Test
    fun closeSession_flushesPendingEditsImmediatelyAndDoesNotCancelInFlightSave() = runTest {
        val gateway = FakeNotePersistenceGateway()
        val actorScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val actor = SessionCommandActor(
            sessionId = "s-close",
            noteId = "note-close",
            persistenceScope = actorScope,
            executor = SingleFlightRoomPersistenceExecutor(gateway),
            debounceMs = 500L
        )
        actor.markLoaded(loadedNote = null, initialHasUnsavedContent = false)

        // Edição ainda aguardando debounce (não esperou 500ms)
        actor.submitDraftAndEnqueue({ sid, rev, isNew ->
            snapshot(sid, noteId = "note-close", revision = rev, content = "Texto ao fechar", isNewNote = isNew)
        })

        val closeDeferred = async {
            actor.closeSession()
        }
        advanceUntilIdle()
        val result = closeDeferred.await()

        assertEquals(CloseFlushResult.Success, result)
        assertEquals(1, gateway.savedNotes.size)
        assertEquals("Texto ao fechar", gateway.savedNotes.single().content)
        assertEquals(1L, actor.state.value.persistedRevision)

        actor.terminate()
        actorScope.cancel()
    }

    @Test
    fun closeSession_onPersistenceError_reportsFailedWithoutFalselyMarkingSaved() = runTest {
        val gateway = FakeNotePersistenceGateway().apply {
            failNextSaveMessage = "SQLite disk error"
        }
        val actorScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val actor = SessionCommandActor(
            sessionId = "s-err",
            noteId = "note-err",
            persistenceScope = actorScope,
            executor = SingleFlightRoomPersistenceExecutor(gateway),
            debounceMs = 500L
        )
        actor.markLoaded(loadedNote = null, initialHasUnsavedContent = false)
        actor.submitDraftAndEnqueue({ sid, rev, isNew ->
            snapshot(sid, noteId = "note-err", revision = rev, content = "Alteração com falha", isNewNote = isNew)
        })

        val result = async { actor.closeSession() }
        advanceUntilIdle()
        val flushResult = result.await()

        assertTrue(flushResult is CloseFlushResult.Failed)
        assertEquals(0L, actor.state.value.persistedRevision)
        assertTrue(actor.state.value.hasPendingChanges)
        assertTrue(actor.state.value.status is EditorPersistenceStatus.Error)

        actor.terminate()
        actorScope.cancel()
    }

    @Test
    fun sessionIsolation_andMoveToTrashOrdering_preventCrossSessionOrResurrectionBugs() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val gateway = FakeNotePersistenceGateway()
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val viewModel = NoteEditorViewModel(
                gateway = gateway,
                persistenceScope = persistenceScope,
                debounceMs = 500L
            )

            // Sessão 1 abre e recebe alteração pendente
            val loaded1 = CompletableDeferred<Unit>()
            viewModel.ensureSession("nonce-1", requestedNoteId = null, initialHasUnsavedContent = false) {
                loaded1.complete(Unit)
            }
            loaded1.await()
            viewModel.onDraftChanged(
                sessionNonce = "nonce-1",
                title = "Sessão 1",
                content = "Conteúdo 1",
                folderId = null,
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 100L,
                isEffectivelyEmpty = false,
                immediate = false
            )

            // Troca rápida para Sessão 2: nova sessão começa limpa com identidade própria
            val loaded2 = CompletableDeferred<Unit>()
            viewModel.ensureSession("nonce-2", requestedNoteId = null, initialHasUnsavedContent = false) {
                loaded2.complete(Unit)
            }
            loaded2.await()

            val state2 = viewModel.sessionState.value
            assertEquals(0L, state2.latestRevision)
            assertEquals(0L, state2.persistedRevision)

            // Edição com nonce antigo ("nonce-1") é ignorada na sessão 2
            viewModel.onDraftChanged(
                sessionNonce = "nonce-1",
                title = "Invasor",
                content = "Não deve afetar sessão 2",
                folderId = null,
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 100L,
                isEffectivelyEmpty = false,
                immediate = true
            )
            assertEquals(0L, viewModel.sessionState.value.latestRevision)

            // Exclusão (moveToTrash) após salvamento na sessão 2 não pode ser sobrescrita por save pendente
            viewModel.onDraftChanged(
                sessionNonce = "nonce-2",
                title = "Sessão 2",
                content = "Conteúdo 2",
                folderId = null,
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 200L,
                isEffectivelyEmpty = false,
                immediate = false
            )
            val trashDone = CompletableDeferred<Result<Unit>>()
            viewModel.moveToTrash("nonce-2") { trashDone.complete(it) }
            assertTrue(trashDone.await().isSuccess)
            assertEquals(1, gateway.trashedIds.size)
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
