package com.anotevoce.app.presentation.editor

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.repository.NotesRepository
import com.anotevoce.app.presentation.EditorEditableSnapshot
import com.anotevoce.app.presentation.EditorPersistenceStatusText
import com.anotevoce.app.presentation.PersistedContentCache
import com.anotevoce.app.presentation.TaskItem
import com.anotevoce.app.presentation.serializeChecklistContent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditorChangeDetectionOptimizationTest {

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

    /**
     * Espelha exatamente o coordenador de detecção de alterações usado no EditorScreen:
     * derivedStateOf { contentValue.text } + snapshotFlow { captureEditableSnapshot(plainContentText) }
     * comparando contra baselineSnapshot, sem depender da recomposição da tela ou de sessionState.status.
     */
    private class EditorSnapshotCoordinatorHarness(
        private val viewModel: NoteEditorViewModel,
        private val sessionNonce: String
    ) {
        var title by mutableStateOf("")
        var contentValue by mutableStateOf(TextFieldValue("", TextRange.Zero))
        var isChecklistMode by mutableStateOf(false)
        val checklistItems = mutableStateListOf<TaskItem>()
        var paperTone by mutableStateOf(PaperTone.MINIMALIST_PRO)
        var paperPattern by mutableStateOf(PaperPattern.LINHAS)
        var fontSize by mutableStateOf(FontSize.NORMAL)
        var isPinned by mutableStateOf(false)
        var noteFolderId by mutableStateOf<String?>(null)
        var createdAt by mutableStateOf(1_700_000_000_000L)

        var baselineSnapshot: EditorEditableSnapshot? = null
        val snapshotEvaluations = AtomicInteger(0)
        val snapshotEmissions = AtomicInteger(0)
        val notificationsSent = AtomicInteger(0)

        private val plainContentText by derivedStateOf { contentValue.text }

        fun captureEditableSnapshot(plainText: String = contentValue.text): EditorEditableSnapshot =
            EditorEditableSnapshot(
                title = title,
                plainText = plainText,
                isChecklistMode = isChecklistMode,
                checklistItems = if (isChecklistMode) checklistItems.toList() else emptyList(),
                paperTone = paperTone,
                paperPattern = paperPattern,
                fontSize = fontSize,
                isPinned = isPinned,
                folderId = noteFolderId
            )

        fun setBaselineFromCurrent() {
            baselineSnapshot = captureEditableSnapshot()
        }

        fun notifySessionChanged(
            immediate: Boolean = false,
            snapshot: EditorEditableSnapshot = captureEditableSnapshot()
        ) {
            baselineSnapshot = snapshot
            notificationsSent.incrementAndGet()
            viewModel.onDraftChanged(
                sessionNonce = sessionNonce,
                title = snapshot.title,
                content = snapshot.toPersistedContent(),
                folderId = snapshot.folderId,
                paperTone = snapshot.paperTone,
                paperPattern = snapshot.paperPattern,
                fontSize = snapshot.fontSize,
                isPinned = snapshot.isPinned,
                createdAt = createdAt,
                isEffectivelyEmpty = snapshot.isEffectivelyEmpty(),
                immediate = immediate
            )
        }

        fun startObserving(scope: CoroutineScope) = scope.launch {
            snapshotFlow {
                snapshotEvaluations.incrementAndGet()
                captureEditableSnapshot(plainText = plainContentText)
            }.collect { currentSnapshot ->
                snapshotEmissions.incrementAndGet()
                if (currentSnapshot != baselineSnapshot) {
                    notifySessionChanged(immediate = false, snapshot = currentSnapshot)
                }
            }
        }
    }

    @Test
    fun serializeChecklistContent_andEditableSnapshot_coverAllPersistableFields() {
        val base = EditorEditableSnapshot(
            title = "",
            plainText = "   ",
            isChecklistMode = true,
            checklistItems = listOf(TaskItem(id = "1", text = " ", isDone = false)),
            paperTone = PaperTone.MINIMALIST_PRO,
            paperPattern = PaperPattern.LINHAS,
            fontSize = FontSize.NORMAL,
            isPinned = false,
            folderId = null
        )
        assertTrue(base.isEffectivelyEmpty())
        assertEquals("[ ]  ", base.toPersistedContent())

        val withTextAbove = base.copy(
            plainText = "Cabeçalho  \n",
            checklistItems = listOf(
                TaskItem(id = "1", text = "Comprar café", isDone = false),
                TaskItem(id = "2", text = "Enviar relatório", isDone = true)
            )
        )
        assertFalse(withTextAbove.isEffectivelyEmpty())
        assertEquals(
            "Cabeçalho\n\n[ ] Comprar café\n[x] Enviar relatório",
            withTextAbove.toPersistedContent()
        )
        assertEquals(
            "[ ] Comprar café\n[x] Enviar relatório",
            serializeChecklistContent("", withTextAbove.checklistItems)
        )

        // Qualquer campo persistível altera igualdade estrutural do snapshot
        assertNotEquals(base, base.copy(title = "T"))
        assertNotEquals(base, base.copy(plainText = "C"))
        assertNotEquals(base, base.copy(isChecklistMode = false))
        assertNotEquals(base, base.copy(paperTone = PaperTone.TECH_DARK))
        assertNotEquals(base, base.copy(paperPattern = PaperPattern.PONTILHADO))
        assertNotEquals(base, base.copy(fontSize = FontSize.GRANDE))
        assertNotEquals(base, base.copy(isPinned = true))
        assertNotEquals(base, base.copy(folderId = "folder-1"))
    }

    @Test
    fun titleContentChecklistAndMetadataChanges_notifyViewModelAndAutosave() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val folderId = repository.createFolder("Projetos").getOrThrow()
            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope,
                debounceMs = 60L,
                checkpointDebounceMs = 30L
            )
            val harness = EditorSnapshotCoordinatorHarness(vm, "nonce-all")

            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession("nonce-all", requestedNoteId = null, initialHasUnsavedContent = false) {
                Snapshot.withMutableSnapshot { harness.setBaselineFromCurrent() }
                loaded.complete(Unit)
            }
            loaded.await()

            val observerJob = harness.startObserving(this)
            delay(30L)
            val baselineCount = harness.notificationsSent.get()
            assertEquals(0, baselineCount)

            // 1. Alteração de título
            Snapshot.withMutableSnapshot { harness.title = "Título Editado" }
            delay(20L)
            assertEquals(1, harness.notificationsSent.get())

            // 2. Alteração de conteúdo textual
            Snapshot.withMutableSnapshot {
                harness.contentValue = TextFieldValue("Texto inicial", TextRange(13))
            }
            delay(20L)
            assertEquals(2, harness.notificationsSent.get())

            // 3. Checklist: ativação, adição de itens, edição, marcar/desmarcar, remoção e reordenação
            Snapshot.withMutableSnapshot {
                harness.isChecklistMode = true
                harness.checklistItems.add(TaskItem(id = "a", text = "Item A", isDone = false))
                harness.checklistItems.add(TaskItem(id = "b", text = "Item B", isDone = false))
            }
            delay(20L)
            assertEquals(3, harness.notificationsSent.get())

            // Editar texto de item existente
            Snapshot.withMutableSnapshot {
                harness.checklistItems[0] = harness.checklistItems[0].copy(text = "Item A editado")
            }
            delay(20L)
            assertEquals(4, harness.notificationsSent.get())

            // Marcar Item A como concluído
            Snapshot.withMutableSnapshot {
                harness.checklistItems[0] = harness.checklistItems[0].copy(isDone = true)
            }
            delay(20L)
            assertEquals(5, harness.notificationsSent.get())

            // Desmarcar Item A
            Snapshot.withMutableSnapshot {
                harness.checklistItems[0] = harness.checklistItems[0].copy(isDone = false)
            }
            delay(20L)
            assertEquals(6, harness.notificationsSent.get())

            // Reordenar itens (B antes de A)
            Snapshot.withMutableSnapshot {
                val first = harness.checklistItems.removeAt(0)
                harness.checklistItems.add(first)
            }
            delay(20L)
            assertEquals(7, harness.notificationsSent.get())

            // Remover Item A
            Snapshot.withMutableSnapshot {
                harness.checklistItems.removeAll { it.id == "a" }
            }
            delay(20L)
            assertEquals(8, harness.notificationsSent.get())

            // 4. Estilo e metadados persistíveis com immediate = true (sem notificação duplicada do snapshotFlow)
            Snapshot.withMutableSnapshot {
                harness.paperTone = PaperTone.SALVIA_BOTANICA
                harness.paperPattern = PaperPattern.SEM_LINHAS
                harness.fontSize = FontSize.GRANDE
                harness.isPinned = true
                harness.noteFolderId = folderId
                harness.notifySessionChanged(immediate = true)
            }
            delay(150L)
            assertEquals(9, harness.notificationsSent.get())

            val savedNotes = repository.getAllNotesList()
            assertEquals(1, savedNotes.size)
            val saved = savedNotes.single()
            assertEquals("Título Editado", saved.title)
            assertEquals("Texto inicial\n\n[ ] Item B", saved.content)
            assertEquals(PaperTone.SALVIA_BOTANICA, saved.paperTone)
            assertEquals(PaperPattern.SEM_LINHAS, saved.paperPattern)
            assertEquals(FontSize.GRANDE, saved.fontSize)
            assertTrue(saved.isPinned)
            assertEquals(folderId, saved.folderId)

            observerJob.cancel()
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun statusChangesAndSelectionOnlyMoves_doNotTriggerSnapshotRecomputationOrNotifications() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope,
                debounceMs = 60L,
                checkpointDebounceMs = 30L
            )
            val harness = EditorSnapshotCoordinatorHarness(vm, "nonce-iso")
            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession("nonce-iso", requestedNoteId = null, initialHasUnsavedContent = false) {
                Snapshot.withMutableSnapshot {
                    harness.title = "Nota Estável"
                    harness.contentValue = TextFieldValue("Conteúdo com 200 linhas", TextRange(0))
                    harness.setBaselineFromCurrent()
                }
                loaded.complete(Unit)
            }
            loaded.await()

            val observerJob = harness.startObserving(this)
            delay(30L)
            val emissionsAfterStart = harness.snapshotEmissions.get()
            assertEquals(1, emissionsAfterStart)
            assertEquals(0, harness.notificationsSent.get())

            // Mover cursor/seleção sem alterar texto NÃO deve gerar emissões no snapshotFlow nem notificações
            Snapshot.withMutableSnapshot {
                harness.contentValue = harness.contentValue.copy(selection = TextRange(5, 12))
            }
            delay(30L)
            Snapshot.withMutableSnapshot {
                harness.contentValue = harness.contentValue.copy(selection = TextRange(20))
            }
            delay(30L)
            assertEquals(emissionsAfterStart, harness.snapshotEmissions.get())
            assertEquals(0, harness.notificationsSent.get())

            val evalsBeforeTextEdit = harness.snapshotEvaluations.get()

            // Alterar texto dispara exatamente 1 emissão/notificação e transições de status (Pending -> Saving -> Saved)
            // NÃO devem causar avaliações adicionais no snapshotFlow
            Snapshot.withMutableSnapshot {
                harness.contentValue = TextFieldValue("Conteúdo modificado", TextRange(19))
            }
            delay(200L) // Aguarda debounce + save + transição de status para Saved
            assertTrue(vm.sessionState.value.status is EditorPersistenceStatus.Saved)
            assertEquals(emissionsAfterStart + 1, harness.snapshotEmissions.get())
            assertEquals(1, harness.notificationsSent.get())
            assertEquals(evalsBeforeTextEdit + 1, harness.snapshotEvaluations.get())

            observerJob.cancel()
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun persistenceStatusText_isolatesSessionStateRecompositionsFromParentComposable() {
        val statusFlow = MutableStateFlow(
            EditorSessionState(
                sessionId = "s-ui",
                noteId = "n-ui",
                noteLoaded = true,
                status = EditorPersistenceStatus.Idle
            )
        )
        var parentRecompositions = 0
        var childReads = 0

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val composeView = ComposeView(activity).apply {
            setContent {
                MaterialTheme {
                    SideEffect { parentRecompositions++ }
                    EditorPersistenceStatusText(
                        sessionStateFlow = statusFlow,
                        mutedTextColor = Color.Gray
                    )
                }
            }
        }
        activity.setContentView(composeView)
        ShadowLooper.idleMainLooper()
        assertEquals(1, parentRecompositions)

        // Transições sucessivas de status NÃO devem recompor o pai do EditorPersistenceStatusText
        listOf(
            EditorPersistenceStatus.Pending,
            EditorPersistenceStatus.Saving,
            EditorPersistenceStatus.Saved(1L, 100L),
            EditorPersistenceStatus.Error(1L, "Falha temporária"),
            EditorPersistenceStatus.Trashed,
            EditorPersistenceStatus.Closing
        ).forEach { nextStatus ->
            childReads++
            statusFlow.value = statusFlow.value.copy(status = nextStatus)
            ShadowLooper.idleMainLooper()
        }

        assertEquals(6, childReads)
        assertEquals(1, parentRecompositions)

        // Incrementos apenas de revisão/checkpoint sem troca de status não recompõem o pai nem reemitem status
        statusFlow.value = statusFlow.value.copy(latestRevision = 99L, checkpointedRevision = 98L)
        ShadowLooper.idleMainLooper()
        assertEquals(1, parentRecompositions)
    }

    @Test
    fun persistedContentCache_skipsChecklistReserializationWhenOnlyTitleOrMetadataChanges() {
        val cache = PersistedContentCache()
        val serializeCount = AtomicInteger(0)
        val items = List(200) { idx -> TaskItem(id = "id-$idx", text = "Tarefa $idx", isDone = idx % 2 == 0) }
        val base = EditorEditableSnapshot(
            title = "Checklist Grande",
            plainText = "Resumo",
            isChecklistMode = true,
            checklistItems = items,
            paperTone = PaperTone.MINIMALIST_PRO,
            paperPattern = PaperPattern.LINHAS,
            fontSize = FontSize.NORMAL,
            isPinned = false,
            folderId = null
        )

        val first = cache.resolve(base) {
            serializeCount.incrementAndGet()
            it.toPersistedContent()
        }
        assertEquals(1, serializeCount.get())

        // Alterar título, papel, pauta, fonte, fixação e pasta NÃO deve resserializar o checklist
        listOf(
            base.copy(title = "Novo Título"),
            base.copy(paperTone = PaperTone.TECH_DARK),
            base.copy(paperPattern = PaperPattern.PONTILHADO),
            base.copy(fontSize = FontSize.GRANDE),
            base.copy(isPinned = true),
            base.copy(folderId = "folder-x")
        ).forEach { metaOnlyChange ->
            val resolved = cache.resolve(metaOnlyChange) {
                serializeCount.incrementAndGet()
                it.toPersistedContent()
            }
            assertEquals(first, resolved)
        }
        assertEquals(1, serializeCount.get())

        // Alterar item de checklist ou texto acima DEVE resserializar exatamente uma vez por alteração
        val updatedItems = items.toMutableList().apply { this[0] = this[0].copy(isDone = false) }
        val second = cache.resolve(base.copy(checklistItems = updatedItems)) {
            serializeCount.incrementAndGet()
            it.toPersistedContent()
        }
        assertEquals(2, serializeCount.get())
        assertNotEquals(first, second)

        val third = cache.resolve(base.copy(checklistItems = updatedItems, plainText = "Resumo 2")) {
            serializeCount.incrementAndGet()
            it.toPersistedContent()
        }
        assertEquals(3, serializeCount.get())
        assertTrue(third.startsWith("Resumo 2\n\n"))
    }

    @Test
    fun sharedInitialContent_withNullBaseline_triggersInitialAutosaveWhileExistingNoteDoesNot() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val existing = Note(
                id = "note-exist-2",
                folderId = null,
                title = "Existente",
                content = "Conteúdo existente",
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 100L,
                updatedAt = 200L,
                deletedAt = null,
                deletedWithFolder = false
            )
            repository.saveNote(existing)

            // Caso A: nota existente carregada -> baseline = snapshot atual -> 0 notificações espúrias
            val vmExisting = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope,
                debounceMs = 60L,
                checkpointDebounceMs = 30L
            )
            val harnessExisting = EditorSnapshotCoordinatorHarness(vmExisting, "nonce-ex")
            val loadedExisting = CompletableDeferred<Unit>()
            vmExisting.ensureSession("nonce-ex", requestedNoteId = existing.id, initialHasUnsavedContent = false) { loaded ->
                Snapshot.withMutableSnapshot {
                    harnessExisting.title = loaded!!.title
                    harnessExisting.contentValue = TextFieldValue(loaded.content, TextRange(loaded.content.length))
                    harnessExisting.setBaselineFromCurrent()
                }
                loadedExisting.complete(Unit)
            }
            loadedExisting.await()
            val jobExisting = harnessExisting.startObserving(this)
            delay(100L)
            assertEquals(0, harnessExisting.notificationsSent.get())
            jobExisting.cancel()

            // Caso B: conteúdo compartilhado inicial -> baselineSnapshot = null -> notifica e salva
            val vmShared = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope,
                debounceMs = 60L,
                checkpointDebounceMs = 30L
            )
            val harnessShared = EditorSnapshotCoordinatorHarness(vmShared, "nonce-shared")
            val loadedShared = CompletableDeferred<Unit>()
            vmShared.ensureSession("nonce-shared", requestedNoteId = null, initialHasUnsavedContent = true) {
                Snapshot.withMutableSnapshot {
                    harnessShared.title = "Compartilhado"
                    harnessShared.contentValue = TextFieldValue("Texto recebido", TextRange(14))
                    harnessShared.baselineSnapshot = null
                }
                loadedShared.complete(Unit)
            }
            loadedShared.await()
            val jobShared = harnessShared.startObserving(this)
            delay(150L)
            assertEquals(1, harnessShared.notificationsSent.get())
            assertEquals(2, repository.getAllNotesList().size)
            jobShared.cancel()
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun rapidEdits_monotonicCheckpoints_closeFlush_andDraftRecovery_remainIntact() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Garante inicialização do banco em memória antes de corrotinas concorrentes em Dispatchers.IO
            assertTrue(db.draftCheckpointDao().getAllCheckpointsList().isEmpty())

            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope,
                debounceMs = 3_000L,
                checkpointDebounceMs = 40L
            )
            val harness = EditorSnapshotCoordinatorHarness(vm, "nonce-rapid")
            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession("nonce-rapid", requestedNoteId = null, initialHasUnsavedContent = false) {
                Snapshot.withMutableSnapshot { harness.setBaselineFromCurrent() }
                loaded.complete(Unit)
            }
            loaded.await()

            val observerJob = harness.startObserving(this)

            // Rajada rápida de edições antes do debounce definitivo
            for (i in 1..24) {
                Snapshot.withMutableSnapshot {
                    harness.title = "Nota rápida"
                    harness.contentValue = TextFieldValue("Versão $i", TextRange("Versão $i".length))
                }
                delay(2L)
            }
            delay(20L)
            Snapshot.withMutableSnapshot {
                harness.contentValue = TextFieldValue("Versão 25", TextRange("Versão 25".length))
            }

            // Checkpoint deve gravar monotonicamente mesmo antes do debounce de 3000ms
            var checkpoints = emptyList<com.anotevoce.app.data.local.entity.DraftCheckpointEntity>()
            val deadlineMs = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < deadlineMs) {
                checkpoints = db.draftCheckpointDao().getAllCheckpointsList()
                if (checkpoints.singleOrNull()?.content == "Versão 25") break
                delay(20L)
            }
            val notesBeforeClose = repository.getAllNotesList()
            val byDraftId = db.draftCheckpointDao().getByDraftId(vm.sessionState.value.draftId)
            assertEquals(
                "Expected 1 checkpoint; notifications=${harness.notificationsSent.get()}, " +
                    "state=${vm.sessionState.value}, byDraftId=$byDraftId, notes=${notesBeforeClose.map { it.content }}, " +
                    "checkpoints=${checkpoints.map { it.content to it.checkpointRevision }}",
                1,
                checkpoints.size
            )
            val cp = checkpoints.single()
            assertEquals("Versão 25", cp.content)
            assertTrue(cp.checkpointRevision >= 1L)

            // Tentativa de regressão de revisão no DAO continua bloqueada pela guarda monotônica
            val staleRejected = db.draftCheckpointDao().upsertMonotonic(
                cp.copy(checkpointRevision = 0L, content = "Versão antiga")
            )
            assertFalse(staleRejected)
            assertEquals("Versão 25", db.draftCheckpointDao().getByDraftId(cp.draftId)!!.content)

            // Fechar o editor imediatamente consolida a última edição e remove o checkpoint
            val closeResult = CompletableDeferred<CloseFlushResult>()
            val finalSnapshot = harness.captureEditableSnapshot()
            vm.closeSession(
                sessionNonce = "nonce-rapid",
                title = finalSnapshot.title,
                content = finalSnapshot.toPersistedContent(),
                folderId = finalSnapshot.folderId,
                paperTone = finalSnapshot.paperTone,
                paperPattern = finalSnapshot.paperPattern,
                fontSize = finalSnapshot.fontSize,
                isPinned = finalSnapshot.isPinned,
                createdAt = harness.createdAt,
                isEffectivelyEmpty = finalSnapshot.isEffectivelyEmpty()
            ) { closeResult.complete(it) }

            assertEquals(CloseFlushResult.Success, closeResult.await())
            assertEquals(0, db.draftCheckpointDao().getAllCheckpointsList().size)
            val persisted = repository.getAllNotesList().single()
            assertEquals("Versão 25", persisted.content)

            observerJob.cancel()

            // Verifica que recuperação de rascunho continua intacta quando existe um checkpoint pendente
            repository.saveDraftCheckpoint(
                DraftCheckpoint(
                    draftId = "draft-rec-1",
                    sessionId = "crashed-sess",
                    targetNoteId = "note-rec-1",
                    isNewNote = true,
                    title = "Recuperada",
                    content = "[ ] Tarefa recuperada",
                    folderId = null,
                    paperTone = PaperTone.ARCTIC_FRESH,
                    paperPattern = PaperPattern.PONTILHADO,
                    fontSize = FontSize.MEDIO,
                    isPinned = true,
                    initialFolderId = null,
                    fallbackSourceFolderId = null,
                    initialPaperTone = PaperTone.MINIMALIST_PRO,
                    initialPaperPattern = PaperPattern.LINHAS,
                    initialFontSize = FontSize.NORMAL,
                    baseNoteUpdatedAt = null,
                    noteCreatedAt = 1000L,
                    checkpointRevision = 3L,
                    createdAt = 1100L,
                    updatedAt = 1200L
                )
            )
            val recoveryList = repository.observeRecoverableDrafts().first()
            assertEquals(1, recoveryList.size)
            assertEquals("Recuperada", recoveryList.single().checkpoint.title)

            val vmRecover = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope
            )
            val recoveredLoaded = CompletableDeferred<Note?>()
            vmRecover.ensureSession(
                sessionNonce = "nonce-rec",
                requestedNoteId = null,
                initialFolderId = null,
                initialHasUnsavedContent = true,
                recoveryDraftId = "draft-rec-1",
                recoveryAsCopy = false
            ) { recoveredLoaded.complete(it) }
            val noteFromDraft = recoveredLoaded.await()!!
            assertEquals("Recuperada", noteFromDraft.title)
            assertEquals("[ ] Tarefa recuperada", noteFromDraft.content)
            assertEquals(PaperTone.ARCTIC_FRESH, noteFromDraft.paperTone)
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
