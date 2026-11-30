package com.anotevoce.app.presentation

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.model.RecoverableDraftItem
import com.anotevoce.app.domain.repository.NotesRepository
import com.anotevoce.app.domain.search.AppSearch
import com.anotevoce.app.domain.search.NoteSearchIndex
import com.anotevoce.app.presentation.editor.CloseFlushResult
import com.anotevoce.app.presentation.editor.NoteEditorViewModel
import com.anotevoce.app.presentation.editor.NotesRepositoryPersistenceGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class MainScreenEditorSuspensionOptimizationTest {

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

    private fun pumpMainLooperUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (predicate()) return
            Thread.sleep(10L)
        }
        ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    @Test
    fun collectStateWhileActive_cancelsAndResumesCleanlyAcrossRepeatedCyclesWithoutLeaks() {
        val activeCollectors = AtomicInteger(0)
        val totalStarts = AtomicInteger(0)
        val totalCompletions = AtomicInteger(0)
        val sourceFlow = MutableSharedFlow<Int>(replay = 1).apply { tryEmit(10) }
        val trackedFlow: Flow<Int> = sourceFlow
            .onStart {
                activeCollectors.incrementAndGet()
                totalStarts.incrementAndGet()
            }
            .onCompletion {
                activeCollectors.decrementAndGet()
                totalCompletions.incrementAndGet()
            }

        var isEditorVisible by mutableStateOf(false)
        var observedValue = -1
        val observedHistory = mutableListOf<Int>()

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        val composeView = ComposeView(activity).apply {
            setContent {
                MaterialTheme {
                    val value by collectStateWhileActive(
                        flow = trackedFlow,
                        active = !isEditorVisible,
                        initial = 0
                    )
                    observedValue = value
                    observedHistory.add(value)
                }
            }
        }
        activity.setContentView(composeView)
        pumpMainLooperUntil { observedValue == 10 }

        assertEquals(1, activeCollectors.get())
        assertEquals(1, totalStarts.get())
        assertEquals(0, totalCompletions.get())

        // Ciclos repetidos de abrir/fechar editor não podem vazar corrotinas nem duplicar coletores
        repeat(5) { cycle ->
            isEditorVisible = true
            pumpMainLooperUntil { activeCollectors.get() == 0 }
            assertEquals(0, activeCollectors.get())
            // Emissões enquanto editor está aberto não devem atualizar ou vazar para o estado suspenso
            sourceFlow.tryEmit(100 + cycle)
            ShadowLooper.idleMainLooper()
            assertEquals(if (cycle == 0) 10 else 200 + (cycle - 1), observedValue)

            isEditorVisible = false
            pumpMainLooperUntil { activeCollectors.get() == 1 }
            sourceFlow.tryEmit(200 + cycle)
            pumpMainLooperUntil { observedValue == 200 + cycle }
            assertEquals(1, activeCollectors.get())
        }

        assertEquals(6, totalStarts.get())
        assertEquals(5, totalCompletions.get())

        // Ao remover/descartar a composição, o último coletor também é encerrado sem recriação
        (composeView.parent as? android.view.ViewGroup)?.removeView(composeView)
        composeView.disposeComposition()
        activityController.pause().stop().destroy()
        pumpMainLooperUntil { activeCollectors.get() == 0 }
        assertEquals(0, activeCollectors.get())
        assertEquals(6, totalStarts.get())
        assertEquals(6, totalCompletions.get())
    }

    @Test
    fun mainScreenPipeline_suspendsCollectorsAndSearchIndexDuringEditing_andRefreshesOnClosePreservingState() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val folderId = repository.createFolder("Trabalho").getOrThrow()
            val initialNote = Note(
                id = "note-1",
                folderId = folderId,
                title = "Lista café",
                content = "Comprar grãos",
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 1_000L,
                updatedAt = 2_000L,
                deletedAt = null,
                deletedWithFolder = false
            )
            repository.saveNote(initialNote)

            val activeNotesCollectorCount = AtomicInteger(0)
            val draftsCollectorCount = AtomicInteger(0)
            val searchIndexBuilds = AtomicInteger(0)
            val mainListRecompositions = AtomicInteger(0)

            val trackedActiveNotesFlow = repository.getAllActiveNotes()
                .onStart { activeNotesCollectorCount.incrementAndGet() }
                .onCompletion { activeNotesCollectorCount.decrementAndGet() }
            val trackedDraftsFlow = repository.observeRecoverableDrafts()
                .onStart { draftsCollectorCount.incrementAndGet() }
                .onCompletion { draftsCollectorCount.decrementAndGet() }

            var isEditorVisible by mutableStateOf(false)
            var activeView by mutableStateOf("folder:$folderId")
            var activeFolderId by mutableStateOf<String?>(folderId)
            var isSearchOpen by mutableStateOf(true)
            var searchQuery by mutableStateOf("cafe")
            val selectedNoteIds = mutableStateListOf("note-1")

            var latestNotesInMain: List<Note> = emptyList()
            var latestFilteredNotes: List<Note> = emptyList()
            var latestPendingDrafts: List<RecoverableDraftItem> = listOf()
            val observedNoteSizes = mutableListOf<Int>()

            val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activity = activityController.get()
            var composeView: ComposeView? = null
            try {
                composeView = ComposeView(activity).apply {
                    setContent {
                    MaterialTheme {
                        var isRecoverySnapshotFresh by remember { mutableStateOf(true) }
                        LaunchedEffect(isEditorVisible) {
                            if (isEditorVisible) {
                                isRecoverySnapshotFresh = false
                            }
                        }

                        val allActiveNotes by collectStateWhileActive(
                            flow = trackedActiveNotesFlow,
                            active = !isEditorVisible,
                            initial = emptyList()
                        )
                        val recoverableDrafts by collectStateWhileActive(
                            flow = trackedDraftsFlow,
                            active = !isEditorVisible,
                            initial = emptyList(),
                            onEmission = { isRecoverySnapshotFresh = true }
                        )
                        val pendingRecoveryDrafts = remember(recoverableDrafts, isEditorVisible, isRecoverySnapshotFresh) {
                            if (isEditorVisible || !isRecoverySnapshotFresh) emptyList() else recoverableDrafts
                        }

                        val notes = remember(activeView, activeFolderId, allActiveNotes) {
                            when {
                                activeFolderId != null -> allActiveNotes.filter { it.folderId == activeFolderId }
                                else -> allActiveNotes
                            }
                        }

                        val noteSearchIndex by produceState(
                            initialValue = NoteSearchIndex(emptyList(), emptyMap()),
                            allActiveNotes,
                            isEditorVisible,
                            isSearchOpen,
                            activeView
                        ) {
                            if (!isEditorVisible && isSearchOpen && activeView != "trash") {
                                value = kotlinx.coroutines.withContext(Dispatchers.Default) {
                                    searchIndexBuilds.incrementAndGet()
                                    AppSearch.buildNoteSearchIndex(allActiveNotes, value.cacheById)
                                }
                            }
                        }

                        val filteredNotes by produceState(
                            initialValue = notes,
                            notes,
                            allActiveNotes,
                            noteSearchIndex,
                            isSearchOpen,
                            searchQuery,
                            activeView,
                            isEditorVisible
                        ) {
                            if (isEditorVisible) return@produceState
                            if (!isSearchOpen || activeView == "trash" || searchQuery.isBlank()) {
                                value = notes
                            } else {
                                delay(20L)
                                value = kotlinx.coroutines.withContext(Dispatchers.Default) {
                                    val indexToUse = if (noteSearchIndex.entries.size == allActiveNotes.size) {
                                        noteSearchIndex
                                    } else {
                                        searchIndexBuilds.incrementAndGet()
                                        AppSearch.buildNoteSearchIndex(allActiveNotes, noteSearchIndex.cacheById)
                                    }
                                    AppSearch.searchIndexedNotes(indexToUse, searchQuery)
                                }
                            }
                        }

                        val currentNotesInMain = allActiveNotes
                        val currentFilteredNotes = filteredNotes
                        val currentPendingDrafts = pendingRecoveryDrafts
                        SideEffect {
                            mainListRecompositions.incrementAndGet()
                            latestNotesInMain = currentNotesInMain
                            latestFilteredNotes = currentFilteredNotes
                            latestPendingDrafts = currentPendingDrafts
                            if (currentNotesInMain.isNotEmpty()) {
                                observedNoteSizes.add(currentNotesInMain.size)
                            }
                        }
                    }
                }
            }
            activity.setContentView(composeView)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                latestNotesInMain.size == 1 && latestFilteredNotes.size == 1
            }
            assertEquals(1, activeNotesCollectorCount.get())
            assertEquals(1, draftsCollectorCount.get())
            val indexBuildsBeforeEdit = searchIndexBuilds.get()
            assertTrue(indexBuildsBeforeEdit >= 1)

            // Abre o editor: coletores da MainScreen devem parar imediatamente
            isEditorVisible = true
            pumpMainLooperUntil { activeNotesCollectorCount.get() == 0 && draftsCollectorCount.get() == 0 }
            val recompositionsWhileOpenStart = mainListRecompositions.get()
            val indexBuildsWhileOpenStart = searchIndexBuilds.get()

            // Simula sessão real de edição com checkpoints e autosave enquanto o editor está aberto
            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope,
                debounceMs = 40L,
                checkpointDebounceMs = 20L
            )
            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession("nonce-edit", requestedNoteId = "note-1", initialHasUnsavedContent = false) {
                loaded.complete(Unit)
            }
            loaded.await()

            for (step in 1..5) {
                vm.onDraftChanged(
                    sessionNonce = "nonce-edit",
                    title = "Lista café atualizada $step",
                    content = "Comprar grãos especiais v$step",
                    folderId = folderId,
                    paperTone = PaperTone.SALVIA_BOTANICA,
                    paperPattern = PaperPattern.PONTILHADO,
                    fontSize = FontSize.GRANDE,
                    isPinned = true,
                    createdAt = 1_000L,
                    isEffectivelyEmpty = false,
                    immediate = false
                )
                delay(30L)
            }
            // Aguarda autosave gravar no Room enquanto editor ainda está aberto
            pumpMainLooperUntil {
                runBlocking { repository.getNote("note-1")?.title == "Lista café atualizada 5" }
            }
            ShadowLooper.idleMainLooper()

            // Enquanto editor aberto: 0 coletores ativos na MainScreen, 0 recomposições extras, 0 reconstruções do índice
            assertEquals(0, activeNotesCollectorCount.get())
            assertEquals(0, draftsCollectorCount.get())
            assertEquals(recompositionsWhileOpenStart, mainListRecompositions.get())
            assertEquals(indexBuildsWhileOpenStart, searchIndexBuilds.get())
            // Estado anterior foi retido sem piscar vazio
            assertEquals("Lista café", latestNotesInMain.single().title)
            assertTrue(latestPendingDrafts.isEmpty())

            // Fecha o editor aguardando flush final (com edição final que ainda preserva termo "cafe")
            val closeDone = CompletableDeferred<CloseFlushResult>()
            vm.closeSession(
                sessionNonce = "nonce-edit",
                title = "Lista café final",
                content = "Comprar grãos torrados",
                folderId = folderId,
                paperTone = PaperTone.SALVIA_BOTANICA,
                paperPattern = PaperPattern.PONTILHADO,
                fontSize = FontSize.GRANDE,
                isPinned = true,
                createdAt = 1_000L,
                isEffectivelyEmpty = false
            ) { closeDone.complete(it) }
            assertEquals(CloseFlushResult.Success, closeDone.await())

            // Retorna para a MainScreen
            isEditorVisible = false
            pumpMainLooperUntil {
                activeNotesCollectorCount.get() == 1 &&
                    draftsCollectorCount.get() == 1 &&
                    latestNotesInMain.singleOrNull()?.title == "Lista café final" &&
                    latestFilteredNotes.singleOrNull()?.title == "Lista café final"
            }

            // Dados mais recentes visíveis, sem flash para lista vazia e sem perda de estado de navegação/busca/seleção
            assertEquals("Lista café final", latestNotesInMain.single().title)
            assertEquals("Lista café final", latestFilteredNotes.single().title)
            assertFalse(observedNoteSizes.contains(0))
            assertEquals("folder:$folderId", activeView)
            assertEquals(folderId, activeFolderId)
            assertTrue(isSearchOpen)
            assertEquals("cafe", searchQuery)
            assertEquals(listOf("note-1"), selectedNoteIds.toList())
            assertTrue(latestPendingDrafts.isEmpty())
            assertEquals(0, db.draftCheckpointDao().getAllCheckpointsList().size)

            } finally {
                (composeView?.parent as? android.view.ViewGroup)?.removeView(composeView)
                composeView?.disposeComposition()
                activityController.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun recoveryFreshnessGate_preventsStaleRecoveryFlashWhenDraftIsConsolidatedOnEditorClose() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val draft = DraftCheckpoint(
                draftId = "draft-stale-check",
                sessionId = "old-session",
                targetNoteId = "note-rec-main",
                isNewNote = true,
                title = "Rascunho pendente",
                content = "Texto pendente",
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
                baseNoteUpdatedAt = null,
                noteCreatedAt = 1_000L,
                checkpointRevision = 2L,
                createdAt = 1_000L,
                updatedAt = 2_000L
            )
            repository.saveDraftCheckpoint(draft)

            val draftsFlow = repository.observeRecoverableDrafts()
            var isEditorVisible by mutableStateOf(false)
            val observedPendingCountsAfterClose = mutableListOf<Int>()
            var currentPendingCount = -1

            val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activity = activityController.get()
            var composeView: ComposeView? = null
            try {
                composeView = ComposeView(activity).apply {
                    setContent {
                        MaterialTheme {
                            var isRecoverySnapshotFresh by remember { mutableStateOf(true) }
                            LaunchedEffect(isEditorVisible) {
                                if (isEditorVisible) {
                                    isRecoverySnapshotFresh = false
                                }
                            }
                            val recoverableDrafts by collectStateWhileActive(
                                flow = draftsFlow,
                                active = !isEditorVisible,
                                initial = emptyList(),
                                onEmission = { isRecoverySnapshotFresh = true }
                            )
                            val pending = remember(recoverableDrafts, isEditorVisible, isRecoverySnapshotFresh) {
                                if (isEditorVisible || !isRecoverySnapshotFresh) emptyList() else recoverableDrafts
                            }
                            val pendingSize = pending.size
                            SideEffect {
                                currentPendingCount = pendingSize
                                if (!isEditorVisible && isRecoverySnapshotFresh) {
                                    observedPendingCountsAfterClose.add(pendingSize)
                                }
                            }
                        }
                    }
                }
                activity.setContentView(composeView)
                pumpMainLooperUntil(timeoutMs = 5_000L) { currentPendingCount == 1 }
                assertEquals(1, currentPendingCount)

            // Abre editor recuperando o rascunho
            isEditorVisible = true
            pumpMainLooperUntil { currentPendingCount == 0 }

            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope
            )
            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession(
                sessionNonce = "nonce-rec-close",
                requestedNoteId = null,
                initialFolderId = null,
                initialHasUnsavedContent = true,
                recoveryDraftId = "draft-stale-check",
                recoveryAsCopy = false
            ) { loaded.complete(Unit) }
            loaded.await()

            val closeResult = CompletableDeferred<CloseFlushResult>()
            vm.closeSession(
                sessionNonce = "nonce-rec-close",
                title = "Rascunho consolidado",
                content = "Texto salvo",
                folderId = null,
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = 1_000L,
                isEffectivelyEmpty = false
            ) { closeResult.complete(it) }
            assertEquals(CloseFlushResult.Success, closeResult.await())

            // Fecha editor: não deve exibir 1 rascunho obsoleto antes da emissão atualizada do Room
            observedPendingCountsAfterClose.clear()
            isEditorVisible = false
            pumpMainLooperUntil { observedPendingCountsAfterClose.isNotEmpty() }

            assertTrue(observedPendingCountsAfterClose.all { it == 0 })
            assertEquals(0, currentPendingCount)
            assertEquals(1, repository.getAllNotesList().size)

            } finally {
                (composeView?.parent as? android.view.ViewGroup)?.removeView(composeView)
                composeView?.disposeComposition()
                activityController.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }
}
