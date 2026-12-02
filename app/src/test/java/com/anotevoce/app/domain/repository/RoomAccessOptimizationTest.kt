package com.anotevoce.app.domain.repository

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.AnoteVoceApp
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.preferences.AppPreferencesSnapshot
import com.anotevoce.app.data.preferences.PreRestoreDraftRecord
import com.anotevoce.app.data.preferences.PreRestoreFolderFingerprint
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.DraftFolderConflict
import com.anotevoce.app.domain.model.DraftRecoveryConflict
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.model.RecoverableDraftItem
import com.anotevoce.app.presentation.collectStateWhileActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RoomAccessOptimizationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var preferencesRepository: UserPreferencesRepository
    private lateinit var repository: NotesRepository

    private val baseTime = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferencesRepository = (context as AnoteVoceApp).userPreferencesRepository
        repository = NotesRepository(db, preferencesRepository)
        runBlocking {
            preferencesRepository.applyPreferencesAndPreRestoreContext(
                snapshot = AppPreferencesSnapshot(
                    theme = "day",
                    viewMode = "list",
                    defaultPaper = PaperTone.MINIMALIST_PRO.id,
                    fontSize = FontSize.NORMAL.id
                ),
                preRestoreRecords = emptyList()
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun sampleNote(
        id: String,
        folderId: String? = null,
        title: String = "Nota $id",
        content: String = "Conteúdo $id",
        updatedAt: Long = baseTime + 100L,
        deletedAt: Long? = null
    ) = Note(
        id = id,
        folderId = folderId,
        title = title,
        content = content,
        paperTone = PaperTone.MINIMALIST_PRO,
        paperPattern = PaperPattern.LINHAS,
        fontSize = FontSize.NORMAL,
        isPinned = false,
        createdAt = baseTime,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        deletedWithFolder = false
    )

    private fun sampleDraft(
        draftId: String,
        sessionId: String = "sess_$draftId",
        targetNoteId: String? = null,
        isNewNote: Boolean = targetNoteId == null,
        title: String = "Título $draftId",
        content: String = "Conteúdo $draftId",
        folderId: String? = null,
        baseNoteUpdatedAt: Long? = if (isNewNote) null else baseTime + 100L
    ) = DraftCheckpoint(
        draftId = draftId,
        sessionId = sessionId,
        targetNoteId = targetNoteId,
        isNewNote = isNewNote,
        title = title,
        content = content,
        folderId = folderId,
        paperTone = PaperTone.MINIMALIST_PRO,
        paperPattern = PaperPattern.LINHAS,
        fontSize = FontSize.NORMAL,
        isPinned = false,
        initialFolderId = folderId,
        fallbackSourceFolderId = folderId,
        initialPaperTone = PaperTone.MINIMALIST_PRO,
        initialPaperPattern = PaperPattern.LINHAS,
        initialFontSize = FontSize.NORMAL,
        baseNoteUpdatedAt = baseNoteUpdatedAt,
        noteCreatedAt = baseTime,
        checkpointRevision = 1L,
        createdAt = baseTime + 10L,
        updatedAt = baseTime + 20L
    )

    @Test
    fun observeRecoverableDrafts_doesNotReEmitWhenNoDraftsExist_acrossNoteFolderAndPrefChanges() = runBlocking {
        val emissions = mutableListOf<List<RecoverableDraftItem>>()
        val collector = launch(Dispatchers.Default) {
            repository.observeRecoverableDrafts().collect { list ->
                emissions.add(list)
            }
        }

        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline && emissions.isEmpty()) {
            delay(10L)
        }
        assertEquals(1, emissions.size)
        assertTrue(emissions.single().isEmpty())

        // Salvar notas, pastas, apagar notas e alterar preferências não deve reemitir quando não há rascunhos
        val folderId = repository.createFolder("Projetos").getOrThrow()
        repository.saveNote(sampleNote("n1", folderId = folderId))
        repository.saveNote(sampleNote("n2", folderId = folderId))
        repository.moveToTrash("n2")
        preferencesRepository.setViewMode("grid")
        preferencesRepository.setTheme("night")
        // Rascunho vazio de nova nota também deve manter curto-circuito sem reemissão
        repository.saveDraftCheckpoint(sampleDraft("empty_new", isNewNote = true, title = "   ", content = "\n  "))

        delay(150L)
        assertEquals(1, emissions.size)

        // Somente ao surgir um rascunho recuperável real há nova emissão
        repository.saveDraftCheckpoint(sampleDraft("real_draft", targetNoteId = "n1", isNewNote = false, folderId = folderId))
        val draftDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < draftDeadline && emissions.size < 2) {
            delay(10L)
        }
        assertEquals(2, emissions.size)
        assertEquals(listOf("real_draft"), emissions.last().map { it.checkpoint.draftId })

        collector.cancel()
    }

    @Test
    fun observeRecoverableDrafts_ignoresUnrelatedChanges_andReactsToReferencedNoteAndFolderChanges() = runBlocking {
        val folderA = repository.createFolder("Pasta A").getOrThrow()
        val folderB = repository.createFolder("Pasta B").getOrThrow()
        repository.saveNote(sampleNote("note_A", folderId = folderA))
        repository.saveNote(sampleNote("note_B", folderId = folderB))
        repository.saveDraftCheckpoint(
            sampleDraft(
                draftId = "draft_A",
                targetNoteId = "note_A",
                isNewNote = false,
                folderId = folderA
            )
        )

        val emissions = mutableListOf<List<RecoverableDraftItem>>()
        val collector = launch(Dispatchers.Default) {
            repository.observeRecoverableDrafts().collect { list ->
                emissions.add(list)
            }
        }

        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline && emissions.isEmpty()) {
            delay(10L)
        }
        assertEquals(1, emissions.size)
        assertEquals(DraftRecoveryConflict.NONE, emissions.last().single().conflict)
        assertEquals("Pasta A", emissions.last().single().folderDisplayName)

        // Alterações em notas não referenciadas, pastas não referenciadas e preferências visuais não causam reemissão
        repository.saveNote(sampleNote("note_B", folderId = folderB, title = "B alterado", updatedAt = baseTime + 500L))
        repository.renameFolder(folderB, "Pasta B Renomeada")
        preferencesRepository.setViewMode("compact")
        preferencesRepository.setTheme("night")
        delay(150L)
        assertEquals(1, emissions.size)

        // Alteração na nota alvo (note_A) deve refletir imediatamente conflito ORIGINAL_MODIFIED_EXTERNALLY
        repository.saveNote(sampleNote("note_A", folderId = folderA, title = "Nota A externa", updatedAt = baseTime + 900L))
        val modDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < modDeadline && emissions.size < 2) {
            delay(10L)
        }
        assertEquals(2, emissions.size)
        assertEquals(DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY, emissions.last().single().conflict)

        // Exclusão da pasta referenciada (folderA) deve refletir fallback de pasta imediatamente
        repository.deleteFolderOnly(folderA)
        val folderDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < folderDeadline && emissions.size < 3) {
            delay(10L)
        }
        assertEquals(3, emissions.size)
        val latest = emissions.last().single()
        assertTrue(latest.folderMissingFallback)
        assertEquals(DraftFolderConflict.FOLDER_MISSING, latest.folderConflict)
        assertNull(latest.resolvedFolderId)

        collector.cancel()
    }

    @Test
    fun pendingCount_getRecoverableDraftItem_andEditorPersistenceSanitization_preserveExactSemantics() = runBlocking {
        val activeFolder = repository.createFolder("Ativa").getOrThrow()
        val deletedFolder = repository.createFolder("Temporária").getOrThrow()
        repository.deleteFolderOnly(deletedFolder)

        val liveNote = sampleNote("n_live", folderId = activeFolder, updatedAt = baseTime + 200L)
        val trashedNote = sampleNote("n_trashed", folderId = activeFolder, deletedAt = baseTime + 300L)
        repository.saveNote(liveNote)
        repository.saveNote(trashedNote)

        // persistEditorNote / consolidateEditorNoteAndCleanupDraft devem rejeitar nota na lixeira e limpar pasta inexistente
        val trashReject = repository.persistEditorNote(trashedNote.copy(title = "Tentativa"))
        assertTrue(trashReject.isFailure)

        val sanitized = repository.persistEditorNote(
            sampleNote("n_new_sanitized", folderId = deletedFolder, title = "Com pasta removida")
        ).getOrThrow()
        assertNull(sanitized.folderId)

        // Rascunhos: 1 novo em branco com quebras de linha (ignorado), 2 irmãos para n_live, 1 para n_live em pasta substituída
        repository.saveDraftCheckpoint(sampleDraft("d_blank_nl", isNewNote = true, title = " \n ", content = "\t\n"))
        repository.saveDraftCheckpoint(
            sampleDraft(
                draftId = "d_sib_1",
                sessionId = "s1",
                targetNoteId = "n_live",
                isNewNote = false,
                folderId = activeFolder,
                baseNoteUpdatedAt = baseTime + 200L
            )
        )
        repository.saveDraftCheckpoint(
            sampleDraft(
                draftId = "d_sib_2",
                sessionId = "s2",
                targetNoteId = "n_live",
                isNewNote = false,
                folderId = activeFolder,
                baseNoteUpdatedAt = baseTime + 200L
            )
        )
        repository.saveDraftCheckpoint(
            sampleDraft(
                draftId = "d_new_valid",
                sessionId = "s3",
                isNewNote = true,
                title = "Nova ideia",
                content = "Texto"
            )
        )

        assertEquals(3, repository.getPendingDraftCheckpointCount())

        val preRestore = listOf(
            PreRestoreDraftRecord(
                draftId = "d_sib_1",
                sessionId = "s1",
                targetNoteId = "n_live",
                isNewNote = false,
                folderFingerprint = PreRestoreFolderFingerprint(
                    folderId = activeFolder,
                    normalizedName = "outra_pasta_anterior",
                    createdAt = baseTime - 5000L
                )
            )
        )

        val singleItem = repository.getRecoverableDraftItem("d_sib_1", preRestore)!!
        assertEquals(2, singleItem.siblingDraftsCountForTarget)
        assertTrue(singleItem.isPreRestoreDraft)
        assertEquals(DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY, singleItem.conflict)
        assertEquals(DraftFolderConflict.FOLDER_REPLACED, singleItem.folderConflict)
        assertNull(singleItem.resolvedFolderId)

        // Equivalência exata com observeRecoverableDrafts()
        preferencesRepository.applyPreferencesAndPreRestoreContext(
            snapshot = preferencesRepository.readPreferencesSnapshot(),
            preRestoreRecords = preRestore
        )
        val observedById = repository.observeRecoverableDrafts().take(1).toList().single()
            .associateBy { it.checkpoint.draftId }
        assertEquals(3, observedById.size)
        assertEquals(singleItem, observedById["d_sib_1"])
        assertEquals(2, observedById["d_sib_2"]!!.siblingDraftsCountForTarget)
        assertEquals("Ativa", observedById["d_sib_2"]!!.folderDisplayName)
        assertEquals(1, observedById["d_new_valid"]!!.siblingDraftsCountForTarget)
        assertNull(observedById["d_blank_nl"])

        // Consolidação limpa apenas o checkpoint correspondente
        val consolidated = repository.consolidateEditorNoteAndCleanupDraft(
            note = liveNote.copy(title = "Consolidada", folderId = deletedFolder, updatedAt = baseTime + 999L),
            draftId = "d_sib_2",
            sessionId = "s2",
            savedRevision = 1L
        ).getOrThrow()
        assertNull(consolidated.folderId)
        assertEquals(2, repository.getPendingDraftCheckpointCount())
        assertNotNull(repository.getDraftCheckpoint("d_sib_1"))
        assertNull(repository.getDraftCheckpoint("d_sib_2"))
    }

    @Test
    fun mainScreenTrashCollectors_stayInactiveOutsideTrashView_andActivateOnDemand() = runBlocking {
        repository.saveNote(sampleNote("n_trashed_1", title = "Apagada 1", deletedAt = baseTime + 50L))
        val deletedFolderId = repository.createFolder("Pasta Apagada").getOrThrow()
        repository.deleteFolderAndContent(deletedFolderId)

        val deletedNotesCollectors = AtomicInteger(0)
        val deletedFoldersCollectors = AtomicInteger(0)

        val trackedDeletedNotes = repository.getDeletedNotes()
            .onStart { deletedNotesCollectors.incrementAndGet() }
            .onCompletion { deletedNotesCollectors.decrementAndGet() }
        val trackedDeletedFolders = repository.getDeletedFolders()
            .onStart { deletedFoldersCollectors.incrementAndGet() }
            .onCompletion { deletedFoldersCollectors.decrementAndGet() }

        var activeView by mutableStateOf("all")
        var isEditorVisible by mutableStateOf(false)
        var observedDeletedNotesCount = -1
        var observedDeletedFoldersCount = -1

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        val isTrashViewActive = !isEditorVisible && activeView == "trash"
                        val deletedNotes by collectStateWhileActive(
                            flow = trackedDeletedNotes,
                            active = isTrashViewActive,
                            initial = emptyList()
                        )
                        val deletedFolders by collectStateWhileActive(
                            flow = trackedDeletedFolders,
                            active = isTrashViewActive,
                            initial = emptyList()
                        )
                        observedDeletedNotesCount = deletedNotes.size
                        observedDeletedFoldersCount = deletedFolders.size
                    }
                }
            }
            activity.setContentView(composeView)

            fun pumpUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
                val end = System.currentTimeMillis() + timeoutMs
                while (System.currentTimeMillis() < end) {
                    androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                    ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
                    if (predicate()) return
                    Thread.sleep(10L)
                }
            }

            pumpUntil { false }
            // Em "all", nenhum coletor da lixeira deve estar ativo
            assertEquals(0, deletedNotesCollectors.get())
            assertEquals(0, deletedFoldersCollectors.get())
            assertEquals(0, observedDeletedNotesCount)
            assertEquals(0, observedDeletedFoldersCount)

            // Ao entrar em "trash", coletores ativam e entregam os itens da lixeira
            activeView = "trash"
            pumpUntil {
                deletedNotesCollectors.get() == 1 &&
                    deletedFoldersCollectors.get() == 1 &&
                    observedDeletedNotesCount == 1 &&
                    observedDeletedFoldersCount == 1
            }
            assertEquals(1, deletedNotesCollectors.get())
            assertEquals(1, deletedFoldersCollectors.get())
            assertEquals(1, observedDeletedNotesCount)
            assertEquals(1, observedDeletedFoldersCount)

            // Ao sair de "trash", coletores são encerrados imediatamente
            activeView = "pinned"
            pumpUntil { deletedNotesCollectors.get() == 0 && deletedFoldersCollectors.get() == 0 }
            assertEquals(0, deletedNotesCollectors.get())
            assertEquals(0, deletedFoldersCollectors.get())
        } finally {
            (composeView?.parent as? android.view.ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
