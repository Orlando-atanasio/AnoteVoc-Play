package com.anotevoce.app.presentation.editor

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.local.entity.DraftCheckpointEntity
import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.DraftRecoveryConflict
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.repository.NotesRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DraftCheckpointRecoveryTest {

    private lateinit var db: AppDatabase
    private lateinit var repository: NotesRepository

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = NotesRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun openingNoteWithoutRealEdit_doesNotCreateDraftCheckpoint() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val existing = Note(
                id = "note-existing",
                folderId = null,
                title = "Original",
                content = "Sem alterações",
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 1000L,
                updatedAt = 2000L,
                deletedAt = null,
                deletedWithFolder = false
            )
            repository.saveNote(existing)

            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope,
                debounceMs = 500L,
                checkpointDebounceMs = 100L
            )

            val loadedNew = CompletableDeferred<Unit>()
            vm.ensureSession("nonce-new", requestedNoteId = null, initialHasUnsavedContent = false) {
                loadedNew.complete(Unit)
            }
            loadedNew.await()

            val loadedExisting = CompletableDeferred<Unit>()
            vm.ensureSession("nonce-existing", requestedNoteId = "note-existing", initialHasUnsavedContent = false) {
                loadedExisting.complete(Unit)
            }
            loadedExisting.await()

            delay(250L)
            assertEquals(0, db.draftCheckpointDao().getAllCheckpointsList().size)
            assertEquals(0, repository.observeRecoverableDrafts().first().size)
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun realEdit_writesCheckpointWithImmutableOpeningMetadata_andNormalCloseCleansUp() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val folderId = repository.createFolder("Trabalho").getOrThrow()
            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope,
                debounceMs = 2_000L,
                checkpointDebounceMs = 80L
            )

            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession(
                sessionNonce = "nonce-1",
                requestedNoteId = null,
                initialFolderId = folderId,
                initialHasUnsavedContent = false
            ) {
                loaded.complete(Unit)
            }
            loaded.await()

            // Edição real altera conteúdo, pasta e papel — abertura original deve permanecer imutável no checkpoint
            vm.onDraftChanged(
                sessionNonce = "nonce-1",
                title = "Rascunho importante",
                content = "Conteúdo em progresso",
                folderId = null,
                paperTone = PaperTone.TECH_DARK,
                paperPattern = PaperPattern.PONTILHADO,
                fontSize = FontSize.GRANDE,
                isPinned = true,
                createdAt = 5_000L,
                isEffectivelyEmpty = false,
                immediate = false
            )

            // Aguarda gravação de checkpoint (antes do debounce definitivo de 2000ms)
            delay(250L)
            val checkpoints = db.draftCheckpointDao().getAllCheckpointsList()
            assertEquals(1, checkpoints.size)
            val cp = checkpoints.single()
            assertEquals("Rascunho importante", cp.title)
            assertEquals(folderId, cp.initialFolderId)
            assertEquals(folderId, cp.fallbackSourceFolderId)
            assertNull(cp.folderId)
            assertEquals(PaperTone.MINIMALIST_PRO.id, cp.initialPaperTone)
            assertEquals(PaperTone.TECH_DARK.id, cp.paperTone)
            assertEquals(1L, cp.checkpointRevision)

            // Fechamento normal consolida nota definitiva e remove o rascunho fantasma
            val closeResult = CompletableDeferred<CloseFlushResult>()
            vm.closeSession(
                sessionNonce = "nonce-1",
                title = "Rascunho importante",
                content = "Conteúdo final",
                folderId = null,
                paperTone = PaperTone.TECH_DARK,
                paperPattern = PaperPattern.PONTILHADO,
                fontSize = FontSize.GRANDE,
                isPinned = true,
                createdAt = 5_000L,
                isEffectivelyEmpty = false
            ) { closeResult.complete(it) }

            assertEquals(CloseFlushResult.Success, closeResult.await())
            assertEquals(0, db.draftCheckpointDao().getAllCheckpointsList().size)

            val savedNotes = repository.getAllNotesList()
            assertEquals(1, savedNotes.size)
            assertEquals("Conteúdo final", savedNotes.single().content)
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun monotonicCheckpointGuard_rejectsOlderRevisionOverwrite() = runBlocking {
        val dao = db.draftCheckpointDao()
        val base = DraftCheckpointEntity(
            draftId = "draft-mono",
            sessionId = "session-1",
            targetNoteId = "note-1",
            isNewNote = false,
            title = "V5",
            content = "Conteúdo mais novo",
            initialFolderId = "folder-orig",
            fallbackSourceFolderId = "folder-orig",
            checkpointRevision = 5L,
            createdAt = 100L,
            updatedAt = 500L
        )
        assertTrue(dao.upsertMonotonic(base))

        val older = base.copy(
            sessionId = "session-stale",
            title = "V3",
            content = "Conteúdo obsoleto",
            initialFolderId = "folder-errada",
            checkpointRevision = 3L,
            updatedAt = 300L
        )
        assertFalse(dao.upsertMonotonic(older))

        val stored = dao.getByDraftId("draft-mono")!!
        assertEquals(5L, stored.checkpointRevision)
        assertEquals("Conteúdo mais novo", stored.content)
        assertEquals("session-1", stored.sessionId)
        assertEquals("folder-orig", stored.initialFolderId)
    }

    @Test
    fun definitiveSaveFailure_preservesLastValidCheckpointForRecovery() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val failingGateway = object : NotePersistenceGateway {
                private val delegate = NotesRepositoryPersistenceGateway(repository)
                override suspend fun loadNote(noteId: String): Note? = delegate.loadNote(noteId)
                override suspend fun saveNote(note: Note): Result<Note> =
                    Result.failure(IllegalStateException("Erro simulado no disco"))
                override suspend fun consolidateNoteAndCleanupDraft(
                    note: Note,
                    draftId: String,
                    sessionId: String,
                    revision: Long
                ): Result<Note> = Result.failure(IllegalStateException("Erro simulado no disco"))
                override suspend fun moveToTrash(noteId: String): Result<Unit> = delegate.moveToTrash(noteId)
                override suspend fun saveDraftCheckpoint(checkpoint: DraftCheckpoint): Result<Boolean> =
                    delegate.saveDraftCheckpoint(checkpoint)
                override suspend fun discardDraftCheckpoint(draftId: String, sessionId: String): Result<Unit> =
                    delegate.discardDraftCheckpoint(draftId, sessionId)
                override suspend fun loadRecoverableDraftItem(draftId: String) =
                    delegate.loadRecoverableDraftItem(draftId)
            }

            val vm = NoteEditorViewModel(
                gateway = failingGateway,
                persistenceScope = persistenceScope,
                debounceMs = 500L,
                checkpointDebounceMs = 100L
            )
            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession("nonce-fail", requestedNoteId = null, initialHasUnsavedContent = false) {
                loaded.complete(Unit)
            }
            loaded.await()

            vm.onDraftChanged(
                sessionNonce = "nonce-fail",
                title = "Texto protegido",
                content = "Não pode se perder na falha",
                folderId = null,
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 1_000L,
                isEffectivelyEmpty = false,
                immediate = true
            )

            // Tenta fechar enquanto gravação definitiva falha
            val closeResult = CompletableDeferred<CloseFlushResult>()
            vm.closeSession(
                sessionNonce = "nonce-fail",
                title = "Texto protegido",
                content = "Não pode se perder na falha",
                folderId = null,
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 1_000L,
                isEffectivelyEmpty = false
            ) { closeResult.complete(it) }

            assertTrue(closeResult.await() is CloseFlushResult.Failed)
            assertEquals(0L, vm.sessionState.value.persistedRevision)

            // Checkpoint recuperável deve estar intacto no banco
            val recoverable = repository.observeRecoverableDrafts().first()
            assertEquals(1, recoverable.size)
            assertEquals("Não pode se perder na falha", recoverable.single().checkpoint.content)
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun recoveringNewNote_consolidatesWithoutCreatingDuplicates_andHandlesMissingFolderFallback() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val folderId = repository.createFolder("Temporária").getOrThrow()
            val pendingNoteId = "new-note-uuid-1"
            repository.saveDraftCheckpoint(
                DraftCheckpoint(
                    draftId = "draft-new-1",
                    sessionId = "crashed-session-1",
                    targetNoteId = pendingNoteId,
                    isNewNote = true,
                    title = "Nova nota recuperada",
                    content = "Conteúdo antes do encerramento",
                    folderId = folderId,
                    paperTone = PaperTone.ARCTIC_FRESH,
                    paperPattern = PaperPattern.SEM_LINHAS,
                    fontSize = FontSize.MEDIO,
                    isPinned = true,
                    initialFolderId = folderId,
                    fallbackSourceFolderId = folderId,
                    initialPaperTone = PaperTone.MINIMALIST_PRO,
                    initialPaperPattern = PaperPattern.LINHAS,
                    initialFontSize = FontSize.NORMAL,
                    baseNoteUpdatedAt = null,
                    noteCreatedAt = 10_000L,
                    checkpointRevision = 4L,
                    createdAt = 10_000L,
                    updatedAt = 10_500L
                )
            )

            // Apaga a pasta original antes da recuperação
            repository.deleteFolderOnly(folderId)

            val item = repository.getRecoverableDraftItem("draft-new-1")!!
            assertTrue(item.folderMissingFallback)
            assertNull(item.resolvedFolderId)
            assertEquals(folderId, item.checkpoint.fallbackSourceFolderId)
            assertEquals(DraftRecoveryConflict.NONE, item.conflict)

            // Abre editor recuperando esse rascunho em uma nova sessão
            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope
            )
            var loadedNote: Note? = null
            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession(
                sessionNonce = "nonce-recover-new",
                requestedNoteId = null,
                initialFolderId = item.resolvedFolderId,
                initialHasUnsavedContent = true,
                recoveryDraftId = "draft-new-1",
                recoveryAsCopy = false
            ) {
                loadedNote = it
                loaded.complete(Unit)
            }
            loaded.await()

            assertNotNull(loadedNote)
            assertEquals("Nova nota recuperada", loadedNote!!.title)
            assertNull(loadedNote!!.folderId)
            assertNotEquals("crashed-session-1", vm.sessionState.value.sessionId)
            assertEquals("draft-new-1", vm.sessionState.value.draftId)

            // Fecha consolidando a nova nota sem duplicatas
            val closeResult = CompletableDeferred<CloseFlushResult>()
            vm.closeSession(
                sessionNonce = "nonce-recover-new",
                title = "Nova nota recuperada",
                content = "Conteúdo antes do encerramento + complemento",
                folderId = null,
                paperTone = PaperTone.ARCTIC_FRESH,
                paperPattern = PaperPattern.SEM_LINHAS,
                fontSize = FontSize.MEDIO,
                isPinned = true,
                createdAt = 10_000L,
                isEffectivelyEmpty = false
            ) { closeResult.complete(it) }

            assertEquals(CloseFlushResult.Success, closeResult.await())
            val notes = repository.getAllNotesList()
            assertEquals(1, notes.size)
            assertEquals(pendingNoteId, notes.single().id)
            assertEquals("Conteúdo antes do encerramento + complemento", notes.single().content)
            assertEquals(0, db.draftCheckpointDao().getAllCheckpointsList().size)
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun recoveringExistingNote_detectsExternalModificationConflict_andCanRecoverAsSafeCopy() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val original = Note(
                id = "note-shared",
                folderId = null,
                title = "Original v1",
                content = "Texto base",
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 1_000L,
                updatedAt = 2_000L,
                deletedAt = null,
                deletedWithFolder = false
            )
            repository.saveNote(original)

            // Checkpoint antigo baseado em updatedAt = 2000L
            repository.saveDraftCheckpoint(
                DraftCheckpoint(
                    draftId = "draft-conflict",
                    sessionId = "session-old",
                    targetNoteId = "note-shared",
                    isNewNote = false,
                    title = "Edição pendente",
                    content = "Texto do rascunho",
                    folderId = null,
                    paperTone = PaperTone.MINIMALIST_PRO,
                    paperPattern = PaperPattern.LINHAS,
                    fontSize = FontSize.NORMAL,
                    isPinned = false,
                    initialFolderId = null,
                    fallbackSourceFolderId = null,
                    initialPaperTone = PaperTone.MINIMALIST_PRO,
                    initialPaperPattern = PaperPattern.LINHAS,
                    initialFontSize = FontSize.NORMAL,
                    baseNoteUpdatedAt = 2_000L,
                    noteCreatedAt = 1_000L,
                    checkpointRevision = 2L,
                    createdAt = 2_100L,
                    updatedAt = 2_200L
                )
            )

            // Outra operação externa atualiza a nota original para updatedAt = 9000L
            repository.saveNote(original.copy(title = "Original v2 mais recente", updatedAt = 9_000L))

            val item = repository.getRecoverableDraftItem("draft-conflict")!!
            assertEquals(DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY, item.conflict)

            // Recupera como cópia segura sem sobrescrever a original v2
            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope
            )
            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession(
                sessionNonce = "nonce-copy",
                requestedNoteId = null,
                initialFolderId = null,
                initialHasUnsavedContent = true,
                recoveryDraftId = "draft-conflict",
                recoveryAsCopy = true
            ) {
                loaded.complete(Unit)
            }
            loaded.await()

            val closeResult = CompletableDeferred<CloseFlushResult>()
            vm.closeSession(
                sessionNonce = "nonce-copy",
                title = "Edição pendente",
                content = "Texto do rascunho",
                folderId = null,
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 1_000L,
                isEffectivelyEmpty = false
            ) { closeResult.complete(it) }

            assertEquals(CloseFlushResult.Success, closeResult.await())

            val allNotes = repository.getAllNotesList().associateBy { it.id }
            assertEquals(2, allNotes.size)
            assertEquals("Original v2 mais recente", allNotes["note-shared"]!!.title)
            assertEquals(0, db.draftCheckpointDao().getAllCheckpointsList().size)
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun discardDraft_isScopedStrictlyByDraftAndSession_andCannotBeResurrected() = runBlocking {
        val cp1 = DraftCheckpoint(
            draftId = "draft-A",
            sessionId = "session-A",
            targetNoteId = "shared-note-id",
            isNewNote = false,
            title = "Rascunho A",
            content = "Conteúdo A",
            folderId = null,
            paperTone = PaperTone.MINIMALIST_PRO,
            paperPattern = PaperPattern.LINHAS,
            fontSize = FontSize.NORMAL,
            isPinned = false,
            initialFolderId = null,
            fallbackSourceFolderId = null,
            initialPaperTone = PaperTone.MINIMALIST_PRO,
            initialPaperPattern = PaperPattern.LINHAS,
            initialFontSize = FontSize.NORMAL,
            baseNoteUpdatedAt = 100L,
            noteCreatedAt = 50L,
            checkpointRevision = 1L,
            createdAt = 110L,
            updatedAt = 120L
        )
        val cp2 = cp1.copy(
            draftId = "draft-B",
            sessionId = "session-B",
            title = "Rascunho B",
            content = "Conteúdo B"
        )
        repository.saveDraftCheckpoint(cp1)
        repository.saveDraftCheckpoint(cp2)

        // Descarta apenas (draft-A, session-A); (draft-B, session-B) com mesmo targetNoteId deve permanecer
        repository.discardDraftCheckpoint(draftId = "draft-A", sessionId = "session-A")

        val remaining = db.draftCheckpointDao().getAllCheckpointsList()
        assertEquals(1, remaining.size)
        assertEquals("draft-B", remaining.single().draftId)

        // Tentativa tardia de gravar checkpoint da mesma dupla descartada não ressuscita
        val lateResult = repository.saveDraftCheckpoint(cp1.copy(checkpointRevision = 2L))
        assertEquals(false, lateResult.getOrThrow())
        assertNull(db.draftCheckpointDao().getByDraftId("draft-A"))
    }
}
