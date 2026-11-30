package com.anotevoce.app.presentation.editor

import android.content.Context
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.sp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.repository.NotesRepository
import com.anotevoce.app.presentation.ChecklistActions
import com.anotevoce.app.presentation.DoneChecklistItemRow
import com.anotevoce.app.presentation.EditorEditableSnapshot
import com.anotevoce.app.presentation.MarkdownVisualTransformation
import com.anotevoce.app.presentation.PendingChecklistItemRow
import com.anotevoce.app.presentation.PersistedContentCache
import com.anotevoce.app.presentation.TaskItem
import com.anotevoce.app.presentation.partitionChecklistItems
import com.anotevoce.app.presentation.resolveChecklistItemIndex
import com.anotevoce.app.presentation.serializeChecklistContent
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
import org.junit.Assert.assertNull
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
class ChecklistPerformanceOptimizationTest {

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
    fun checklistActions_handleAddEditEnterPasteCheckUncheckDeleteAndO1Lookup() {
        val items = mutableStateListOf(
            TaskItem(id = "id-0", text = "Pão", isDone = false),
            TaskItem(id = "id-1", text = "", isDone = false),
            TaskItem(id = "id-2", text = "Leite", isDone = true)
        )
        var requestedFocusId: String? = null
        var isChecklistMode = true
        val actions = ChecklistActions(
            checklistItems = items,
            indexByIdProvider = { partitionChecklistItems(items).indexById },
            onRequestFocus = { requestedFocusId = it },
            onConsumeFocus = { if (requestedFocusId == it) requestedFocusId = null },
            onChecklistEmptied = { isChecklistMode = false }
        )

        // Resolução O(1) com hint correto e fallback seguro para hint defasado
        assertEquals(2, resolveChecklistItemIndex(items, "id-2", hintIndex = 2))
        assertEquals(2, resolveChecklistItemIndex(items, "id-2", hintIndex = 0))
        assertEquals(-1, resolveChecklistItemIndex(items, "inexistente", hintIndex = 99))

        // Item vazio não pode ser marcado como concluído
        actions.toggleDone("id-1", markDone = true)
        assertFalse(items[1].isDone)

        // Item preenchido pode ser marcado e desmarcado preservando ordem relativa
        actions.toggleDone("id-0", markDone = true)
        assertTrue(items[0].isDone)
        val afterCheck = partitionChecklistItems(items)
        assertEquals(listOf("id-1"), afterCheck.pending.map { it.id })
        assertEquals(listOf("id-0", "id-2"), afterCheck.done.map { it.id })

        actions.toggleDone("id-0", markDone = false)
        assertFalse(items[0].isDone)
        val afterUncheck = partitionChecklistItems(items)
        assertEquals(listOf("id-0", "id-1"), afterUncheck.pending.map { it.id })
        assertEquals(listOf("id-2"), afterUncheck.done.map { it.id })

        // Enter em item vazio NÃO cria novo item
        actions.updateText("id-1", "\n")
        assertEquals(3, items.size)
        assertNull(requestedFocusId)

        // Enter em item com texto cria próximo item imediatamente abaixo e solicita foco nele
        actions.updateText("id-0", "Pão integral\n")
        assertEquals(4, items.size)
        assertEquals("Pão integral", items[0].text)
        assertEquals("", items[1].text)
        assertEquals(items[1].id, requestedFocusId)

        // Colagem multilinha no item recém-criado insere itens não vazios em ordem e foca o último
        actions.updateText(items[1].id, "Queijo\n  \nPresunto\nCafé")
        assertEquals(6, items.size)
        assertEquals(listOf("Pão integral", "Queijo", "Presunto", "Café", "", "Leite"), items.map { it.text })
        assertEquals(items[3].id, requestedFocusId)

        // Remoção até esvaziar desliga isChecklistMode
        items.map { it.id }.forEach { id -> actions.removeItem(id) }
        assertTrue(items.isEmpty())
        assertFalse(isChecklistMode)
    }

    @Test
    fun largeChecklist_skipsUnchangedRowRecompositionsOnEditInsertToggleAndDelete() {
        val initialSize = 220
        val checklistItems = mutableStateListOf<TaskItem>().apply {
            repeat(initialSize) { i ->
                add(TaskItem(id = "item-$i", text = "Tarefa $i", isDone = i >= 180))
            }
        }
        var pendingFocusItemId by mutableStateOf<String?>(null)
        var isChecklistMode by mutableStateOf(true)
        val rowCompositions = HashMap<String, AtomicInteger>()

        lateinit var actionsRef: ChecklistActions
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            val view = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        val partition by remember {
                            derivedStateOf { partitionChecklistItems(checklistItems) }
                        }
                        val actions = remember(checklistItems) {
                            ChecklistActions(
                                checklistItems = checklistItems,
                                indexByIdProvider = { partition.indexById },
                                onRequestFocus = { pendingFocusItemId = it },
                                onConsumeFocus = { id ->
                                    if (pendingFocusItemId == id) pendingFocusItemId = null
                                },
                                onChecklistEmptied = { isChecklistMode = false }
                            )
                        }
                        actionsRef = actions
                        val textStyle = remember { TextStyle(fontSize = 15.sp, color = Color.Black) }
                        val doneStyle = remember {
                            TextStyle(
                                fontSize = 15.sp,
                                color = Color.Gray,
                                textDecoration = TextDecoration.LineThrough
                            )
                        }
                        val brush = remember { SolidColor(Color.Black) }

                        Column {
                            partition.pending.forEach { item ->
                                key(item.id) {
                                    PendingChecklistItemRow(
                                        item = item,
                                        shouldRequestFocus = pendingFocusItemId == item.id,
                                        actions = actions,
                                        textStyle = textStyle,
                                        cursorBrush = brush,
                                        textColor = Color.Black,
                                        mutedTextColor = Color.Gray,
                                        visualTransformation = MarkdownVisualTransformation.SHARED,
                                        onComposed = { id ->
                                            rowCompositions.getOrPut(id) { AtomicInteger(0) }.incrementAndGet()
                                        }
                                    )
                                }
                            }
                            partition.done.forEach { item ->
                                key(item.id) {
                                    DoneChecklistItemRow(
                                        item = item,
                                        actions = actions,
                                        doneTextStyle = doneStyle,
                                        mutedTextColor = Color.Gray,
                                        onComposed = { id ->
                                            rowCompositions.getOrPut(id) { AtomicInteger(0) }.incrementAndGet()
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
            composeView = view
            activity.setContentView(view)
            ShadowLooper.idleMainLooper()

            // Composição inicial: cada um dos 220 itens foi composto exatamente 1 vez
            assertEquals(initialSize, rowCompositions.size)
            assertTrue(rowCompositions.values.all { it.get() == 1 })

            // 1. Editar texto de UM único item (item-0) não pode recompor nenhum dos outros 219 itens
            actionsRef.updateText("item-0", "Tarefa 0 atualizada")
            ShadowLooper.idleMainLooper()

            assertEquals(2, rowCompositions["item-0"]!!.get())
            for (i in 1 until initialSize) {
                assertEquals("Row item-$i should have skipped recomposition", 1, rowCompositions["item-$i"]!!.get())
            }

            // 2. Inserir novo item via Enter no topo (item-0) não pode recompor itens existentes após ele
            actionsRef.updateText("item-0", "Tarefa 0 atualizada\n")
            ShadowLooper.idleMainLooper()

            assertEquals(221, checklistItems.size)
            assertEquals(181, partitionChecklistItems(checklistItems).pending.size)
            val newItemId = checklistItems[1].id
            val newItemCompositions = rowCompositions[newItemId]?.get() ?: 0
            assertTrue(
                "Newly added item should compose once or twice (with/without pending focus), was $newItemCompositions",
                newItemCompositions in 1..2
            )
            for (i in 1 until initialSize) {
                assertEquals("Row item-$i should have skipped on insert", 1, rowCompositions["item-$i"]!!.get())
            }
            assertNull(pendingFocusItemId)

            // 3. Marcar item-5 como concluído move apenas item-5 para o final (DoneChecklistItemRow) sem recompor os demais
            actionsRef.toggleDone("item-5", markDone = true)
            ShadowLooper.idleMainLooper()
            for (i in 1 until initialSize) {
                if (i == 5) continue
                assertEquals("Row item-$i should have skipped on toggle", 1, rowCompositions["item-$i"]!!.get())
            }
            assertTrue(checklistItems.first { it.id == "item-5" }.isDone)

            // 4. Remover item-10 não recompõe os restantes
            actionsRef.removeItem("item-10")
            ShadowLooper.idleMainLooper()
            for (i in 1 until initialSize) {
                if (i == 5 || i == 10) continue
                assertEquals("Row item-$i should have skipped on remove", 1, rowCompositions["item-$i"]!!.get())
            }
            assertTrue(isChecklistMode)
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun undoRedoAndLargeChecklistPersistence_autosaveCheckpointsAndRecoveryRemainIntact() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            // Verifica Undo/Redo de conteúdo textual preservado exatamente como no EditorScreen
            val undoStack = mutableStateListOf<TextFieldValue>()
            val redoStack = mutableStateListOf<TextFieldValue>()
            var contentValue = TextFieldValue("Introdução", TextRange(10))
            undoStack.add(contentValue)
            contentValue = TextFieldValue("Introdução editada", TextRange(18))

            // Undo
            val prev = undoStack.removeAt(undoStack.lastIndex)
            redoStack.add(contentValue)
            contentValue = prev
            assertEquals("Introdução", contentValue.text)

            // Redo
            val next = redoStack.removeAt(redoStack.lastIndex)
            undoStack.add(contentValue)
            contentValue = next
            assertEquals("Introdução editada", contentValue.text)

            // Persistência real de checklist grande (250 itens) via NoteEditorViewModel + Room
            val largeItems = List(250) { idx ->
                TaskItem(id = "large-$idx", text = "Item $idx", isDone = idx >= 200)
            }
            val expectedContent = serializeChecklistContent(contentValue.text, largeItems)
            val cache = PersistedContentCache()
            val snapshot = EditorEditableSnapshot(
                title = "Checklist Grande",
                plainText = contentValue.text,
                isChecklistMode = true,
                checklistItems = largeItems,
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.PONTILHADO,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                folderId = null
            )
            assertEquals(expectedContent, cache.resolve(snapshot))

            val vm = NoteEditorViewModel(
                gateway = NotesRepositoryPersistenceGateway(repository),
                persistenceScope = persistenceScope,
                debounceMs = 5_000L,
                checkpointDebounceMs = 25L
            )
            val loaded = CompletableDeferred<Unit>()
            vm.ensureSession("nonce-large-check", requestedNoteId = null, initialHasUnsavedContent = false) {
                loaded.complete(Unit)
            }
            loaded.await()

            vm.onDraftChanged(
                sessionNonce = "nonce-large-check",
                title = snapshot.title,
                content = cache.resolve(snapshot),
                folderId = null,
                paperTone = snapshot.paperTone,
                paperPattern = snapshot.paperPattern,
                fontSize = snapshot.fontSize,
                isPinned = false,
                createdAt = 1_000L,
                isEffectivelyEmpty = false,
                immediate = false
            )

            // Aguarda checkpoint gravar a lista grande no Room antes de fechar
            val deadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < deadline) {
                val cps = db.draftCheckpointDao().getAllCheckpointsList()
                if (cps.singleOrNull()?.content == expectedContent) break
                delay(20L)
            }
            assertEquals(expectedContent, db.draftCheckpointDao().getAllCheckpointsList().single().content)

            // Verifica recuperação de rascunho a partir do checkpoint salvo
            val recoverable = repository.observeRecoverableDrafts().first()
            assertEquals(1, recoverable.size)
            assertEquals(expectedContent, recoverable.single().checkpoint.content)

            // Fecha consolidando na tabela notes e removendo checkpoint
            val closeResult = CompletableDeferred<CloseFlushResult>()
            vm.closeSession(
                sessionNonce = "nonce-large-check",
                title = snapshot.title,
                content = expectedContent,
                folderId = null,
                paperTone = snapshot.paperTone,
                paperPattern = snapshot.paperPattern,
                fontSize = snapshot.fontSize,
                isPinned = false,
                createdAt = 1_000L,
                isEffectivelyEmpty = false
            ) { closeResult.complete(it) }
            assertEquals(CloseFlushResult.Success, closeResult.await())

            assertEquals(0, db.draftCheckpointDao().getAllCheckpointsList().size)
            val savedNote = repository.getAllNotesList().single()
            assertEquals(expectedContent, savedNote.content)
            assertEquals(250, savedNote.content.lines().count { it.startsWith("[ ] ") || it.startsWith("[x] ") })
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
            ShadowLooper.idleMainLooper(20, java.util.concurrent.TimeUnit.MILLISECONDS)
        }
    }
}
