package com.anotevoce.app.presentation

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.AnoteVoceApp
import com.anotevoce.app.data.preferences.AppPreferencesSnapshot
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.PaperTone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp")
class MainScreenShareFolderCreationTest {

    private lateinit var app: AnoteVoceApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        runBlocking {
            withContext(Dispatchers.IO) {
                app.database.clearAllTables()
            }
            app.userPreferencesRepository.applyPreferencesAndPreRestoreContext(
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
        runBlocking {
            withContext(Dispatchers.IO) {
                app.database.clearAllTables()
            }
            app.userPreferencesRepository.applyPreferencesAndPreRestoreContext(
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

    private fun pumpMainLooperUntil(timeoutMs: Long = 4_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            Snapshot.sendApplyNotifications()
            android.view.inspector.WindowInspector.getGlobalWindowViews().forEach { root ->
                fun requestComposeLayout(v: View) {
                    if (v is ViewRootForTest && !v.isLayoutRequested) {
                        v.requestLayout()
                    }
                    if (v is ViewGroup) {
                        for (i in 0 until v.childCount) {
                            requestComposeLayout(v.getChildAt(i))
                        }
                    }
                }
                requestComposeLayout(root)
            }
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            if (predicate()) return
            Thread.sleep(10L)
        }
        Snapshot.sendApplyNotifications()
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
    }

    private fun findComposeSemanticsRoots(fallbackRoot: View? = null): List<SemanticsNode> {
        val roots = mutableListOf<SemanticsNode>()
        fun walk(view: View) {
            if (view is ViewRootForTest) {
                roots.add(view.semanticsOwner.unmergedRootSemanticsNode)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i))
                }
            }
        }
        val windowViews = runCatching { android.view.inspector.WindowInspector.getGlobalWindowViews() }
            .getOrDefault(emptyList())
        if (windowViews.isNotEmpty()) {
            windowViews.forEach { walk(it) }
        } else if (fallbackRoot != null) {
            walk(fallbackRoot)
        }
        return roots
    }

    private fun findNodeByText(roots: List<SemanticsNode>, text: String, substring: Boolean = false): SemanticsNode? {
        fun matches(node: SemanticsNode): Boolean {
            val texts = node.config.getOrNull(SemanticsProperties.Text) ?: emptyList()
            val editable = node.config.getOrNull(SemanticsProperties.EditableText)
            val all = texts.map { it.text } + listOfNotNull(editable?.text)
            return all.any { candidate ->
                if (substring) candidate.contains(text) else candidate == text
            }
        }
        fun search(node: SemanticsNode): SemanticsNode? {
            if (matches(node)) return node
            for (child in node.children) {
                search(child)?.let { return it }
            }
            return null
        }
        for (root in roots) {
            search(root)?.let { return it }
        }
        return null
    }

    private fun findNodeByContentDescription(roots: List<SemanticsNode>, description: String): SemanticsNode? {
        fun search(node: SemanticsNode): SemanticsNode? {
            val descriptions = node.config.getOrNull(SemanticsProperties.ContentDescription) ?: emptyList()
            if (descriptions.contains(description)) return node
            for (child in node.children) {
                search(child)?.let { return it }
            }
            return null
        }
        for (root in roots) {
            search(root)?.let { return it }
        }
        return null
    }

    private fun findEditableNodeByText(roots: List<SemanticsNode>, text: String): SemanticsNode? {
        fun search(node: SemanticsNode): SemanticsNode? {
            if (node.config.getOrNull(SemanticsActions.SetText) != null) {
                val editable = node.config.getOrNull(SemanticsProperties.EditableText)?.text
                val texts = node.config.getOrNull(SemanticsProperties.Text)?.map { it.text } ?: emptyList()
                val childTexts = node.children.flatMap { child ->
                    child.config.getOrNull(SemanticsProperties.Text)?.map { it.text } ?: emptyList()
                }
                if (editable == text || texts.contains(text) || childTexts.contains(text)) {
                    return node
                }
            }
            for (child in node.children) {
                search(child)?.let { return it }
            }
            return null
        }
        for (root in roots) {
            search(root)?.let { return it }
        }
        return null
    }

    private fun clickNode(node: SemanticsNode) {
        var current: SemanticsNode? = node
        var action = current?.config?.getOrNull(SemanticsActions.OnClick)
        while (action == null && current != null) {
            current = current.parent
            action = current?.config?.getOrNull(SemanticsActions.OnClick)
        }
        assertNotNull("Expected clickable node or clickable ancestor", action)
        action!!.action?.invoke()
    }

    private fun setTextOnNode(node: SemanticsNode, text: String) {
        var current: SemanticsNode? = node
        var setText = current?.config?.getOrNull(SemanticsActions.SetText)
        while (setText == null && current != null) {
            current = current.parent
            setText = current?.config?.getOrNull(SemanticsActions.SetText)
        }
        assertNotNull("Expected editable node with SetText", setText)
        setText!!.action?.invoke(AnnotatedString(text))
    }

    private fun openNewFolderFromShareFlow(decorView: View) {
        pumpMainLooperUntil {
            findNodeByText(findComposeSemanticsRoots(decorView), "Criar nova pasta") != null
        }
        clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Criar nova pasta")!!)
        pumpMainLooperUntil {
            findNodeByText(findComposeSemanticsRoots(decorView), "Uma pasta nova") != null
        }
    }

    private fun openRegularNewFolderDialogFromDrawer(decorView: View) {
        pumpMainLooperUntil {
            findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Menu") != null
        }
        clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Menu")!!)
        pumpMainLooperUntil {
            findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Criar pasta") != null
        }
        clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Criar pasta")!!)
        pumpMainLooperUntil {
            findNodeByText(findComposeSemanticsRoots(decorView), "Uma pasta nova") != null
        }
    }

    @Test
    fun actionSend_createFolderAndConfirm_opensEditorWithSharedNoteInNewFolder() {
        var sharedNoteState by mutableStateOf<Pair<String, String>?>(
            Pair("Título Compartilhado", "Conteúdo compartilhado")
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        MainScreen(
                            app = app,
                            currentTheme = "day",
                            sharedNote = sharedNoteState,
                            onClearSharedNote = { sharedNoteState = null }
                        )
                    }
                }
            }
            activity.setContentView(composeView)
            val decorView = activity.window.decorView

            openNewFolderFromShareFlow(decorView)

            setTextOnNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nome da pasta")!!, "Pasta Share")
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Criar pasta")!!)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                val roots = findComposeSemanticsRoots(decorView)
                findEditableNodeByText(roots, "Título Compartilhado") != null &&
                    findEditableNodeByText(roots, "Conteúdo compartilhado") != null
            }

            val roots = findComposeSemanticsRoots(decorView)
            assertNotNull(findEditableNodeByText(roots, "Título Compartilhado"))
            assertNotNull(findEditableNodeByText(roots, "Conteúdo compartilhado"))
            assertNotNull(findNodeByText(roots, "Pasta Share"))

            clickNode(findNodeByContentDescription(roots, "Voltar")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                val currentRoots = findComposeSemanticsRoots(decorView)
                findEditableNodeByText(currentRoots, "Título Compartilhado") == null &&
                    findNodeByText(currentRoots, "Título Compartilhado") != null
            }

            runBlocking {
                val folders = app.notesRepository.getAllFoldersList()
                val notes = app.notesRepository.getAllNotesList()
                assertEquals(1, folders.size)
                assertEquals("Pasta Share", folders[0].name)
                assertEquals(1, notes.size)
                assertEquals("Título Compartilhado", notes[0].title)
                assertEquals("Conteúdo compartilhado", notes[0].content)
                assertEquals(folders[0].id, notes[0].folderId)
            }
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun actionSend_cancelFolderCreation_discardsShareAndSubsequentRegularFolderDoesNotOpenOldShare() {
        var sharedNoteState by mutableStateOf<Pair<String, String>?>(
            Pair("Título Vazado", "Conteúdo que deve ser descartado")
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        MainScreen(
                            app = app,
                            currentTheme = "day",
                            sharedNote = sharedNoteState,
                            onClearSharedNote = { sharedNoteState = null }
                        )
                    }
                }
            }
            activity.setContentView(composeView)
            val decorView = activity.window.decorView

            // 1) ACTION_SEND -> Criar nova pasta -> Cancelar
            openNewFolderFromShareFlow(decorView)
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Cancelar")!!)

            pumpMainLooperUntil {
                val roots = findComposeSemanticsRoots(decorView)
                findNodeByText(roots, "Uma pasta nova") == null &&
                    findNodeByText(roots, "Salvar nota compartilhada") == null
            }
            assertNull(findEditableNodeByText(findComposeSemanticsRoots(decorView), "Título Vazado"))
            assertNull(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Fixar"))

            // 2) Criar pasta comum após cancelamento -> nenhuma nota antiga é aberta
            openRegularNewFolderDialogFromDrawer(decorView)
            setTextOnNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nome da pasta")!!, "Pasta Comum")
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Criar pasta")!!)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                val roots = findComposeSemanticsRoots(decorView)
                findNodeByText(roots, "Uma pasta nova") == null &&
                    findNodeByText(roots, "Pasta Comum") != null
            }

            val rootsAfterRegular = findComposeSemanticsRoots(decorView)
            assertNull(findEditableNodeByText(rootsAfterRegular, "Título Vazado"))
            assertNull(findEditableNodeByText(rootsAfterRegular, "Conteúdo que deve ser descartado"))
            assertNull(findNodeByContentDescription(rootsAfterRegular, "Fixar"))

            runBlocking {
                val folders = app.notesRepository.getAllFoldersList()
                val notes = app.notesRepository.getAllNotesList()
                assertEquals(1, folders.size)
                assertEquals("Pasta Comum", folders[0].name)
                assertTrue(notes.isEmpty())
            }
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun actionSend_afterCancellation_newActionSendWorksNormally() {
        var sharedNoteState by mutableStateOf<Pair<String, String>?>(
            Pair("Primeiro Título", "Primeiro Conteúdo")
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        MainScreen(
                            app = app,
                            currentTheme = "day",
                            sharedNote = sharedNoteState,
                            onClearSharedNote = { sharedNoteState = null }
                        )
                    }
                }
            }
            activity.setContentView(composeView)
            val decorView = activity.window.decorView

            // Cancela criação de pasta do primeiro compartilhamento
            openNewFolderFromShareFlow(decorView)
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Cancelar")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Uma pasta nova") == null
            }

            // Recebe novo ACTION_SEND legítimo
            sharedNoteState = Pair("Segundo Título", "Segundo Conteúdo")
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Sem pasta (Todas no meu phone)") != null
            }
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Sem pasta (Todas no meu phone)")!!)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                val roots = findComposeSemanticsRoots(decorView)
                findEditableNodeByText(roots, "Segundo Título") != null &&
                    findEditableNodeByText(roots, "Segundo Conteúdo") != null
            }

            val roots = findComposeSemanticsRoots(decorView)
            assertNotNull(findEditableNodeByText(roots, "Segundo Título"))
            assertNotNull(findEditableNodeByText(roots, "Segundo Conteúdo"))
            assertNull(findEditableNodeByText(roots, "Primeiro Título"))

            clickNode(findNodeByContentDescription(roots, "Voltar")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findEditableNodeByText(findComposeSemanticsRoots(decorView), "Segundo Título") == null &&
                    findNodeByText(findComposeSemanticsRoots(decorView), "Segundo Título") != null
            }

            runBlocking {
                val notes = app.notesRepository.getAllNotesList()
                assertEquals(1, notes.size)
                assertEquals("Segundo Título", notes[0].title)
                assertEquals("Segundo Conteúdo", notes[0].content)
            }
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun cancellingRegularFolderCreation_preservesNormalBehaviorAndDoesNotDiscardConcurrentShare() {
        var sharedNoteState by mutableStateOf<Pair<String, String>?>(null)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        MainScreen(
                            app = app,
                            currentTheme = "day",
                            sharedNote = sharedNoteState,
                            onClearSharedNote = { sharedNoteState = null }
                        )
                    }
                }
            }
            activity.setContentView(composeView)
            val decorView = activity.window.decorView

            // A) Cancelamento comum de pasta não cria pasta
            openRegularNewFolderDialogFromDrawer(decorView)
            setTextOnNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nome da pasta")!!, "Pasta Cancelada")
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Cancelar")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Uma pasta nova") == null
            }
            runBlocking {
                assertTrue(app.notesRepository.getAllFoldersList().isEmpty())
            }

            // B) Abre diálogo de criação comum e, enquanto aberto, chega um ACTION_SEND legítimo
            openRegularNewFolderDialogFromDrawer(decorView)
            sharedNoteState = Pair("Share Concorrente", "Texto Concorrente")
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Salvar nota compartilhada") != null
            }

            // Cancela apenas o diálogo comum de criação de pasta: o compartilhamento legítimo NÃO deve ser descartado
            val newFolderRoot = findComposeSemanticsRoots(decorView).first { root ->
                findNodeByText(listOf(root), "Uma pasta nova") != null
            }
            clickNode(findNodeByText(listOf(newFolderRoot), "Cancelar")!!)

            pumpMainLooperUntil {
                val roots = findComposeSemanticsRoots(decorView)
                findNodeByText(roots, "Uma pasta nova") == null &&
                    findNodeByText(roots, "Sem pasta (Todas no meu phone)") != null
            }

            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Sem pasta (Todas no meu phone)")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                val roots = findComposeSemanticsRoots(decorView)
                findEditableNodeByText(roots, "Share Concorrente") != null &&
                    findEditableNodeByText(roots, "Texto Concorrente") != null
            }
            assertNotNull(findEditableNodeByText(findComposeSemanticsRoots(decorView), "Share Concorrente"))
            assertNotNull(findEditableNodeByText(findComposeSemanticsRoots(decorView), "Texto Concorrente"))
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun actionSend_doubleClickConfirmAndLaterRegularFolder_doesNotConsumeShareTwice() {
        var sharedNoteState by mutableStateOf<Pair<String, String>?>(
            Pair("Nota Única", "Conteúdo Único")
        )
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        MainScreen(
                            app = app,
                            currentTheme = "day",
                            sharedNote = sharedNoteState,
                            onClearSharedNote = { sharedNoteState = null }
                        )
                    }
                }
            }
            activity.setContentView(composeView)
            val decorView = activity.window.decorView

            openNewFolderFromShareFlow(decorView)
            setTextOnNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nome da pasta")!!, "Pasta Única")
            val createButton = findNodeByText(findComposeSemanticsRoots(decorView), "Criar pasta")!!
            // Simula toque duplo rápido antes da conclusão da corrotina
            clickNode(createButton)
            clickNode(createButton)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                val roots = findComposeSemanticsRoots(decorView)
                findEditableNodeByText(roots, "Nota Única") != null &&
                    findNodeByText(roots, "Uma pasta nova") == null
            }

            // Fecha editor após persistir a nota compartilhada
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Voltar")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findEditableNodeByText(findComposeSemanticsRoots(decorView), "Nota Única") == null &&
                    findNodeByText(findComposeSemanticsRoots(decorView), "Nota Única") != null
            }

            // Cria nova pasta comum em seguida -> não pode reabrir a nota compartilhada novamente
            openRegularNewFolderDialogFromDrawer(decorView)
            setTextOnNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nome da pasta")!!, "Segunda Pasta")
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Criar pasta")!!)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                val roots = findComposeSemanticsRoots(decorView)
                findNodeByText(roots, "Uma pasta nova") == null &&
                    findNodeByText(roots, "Segunda Pasta") != null
            }

            assertNull(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Fixar"))

            runBlocking {
                val folders = app.notesRepository.getAllFoldersList()
                val notes = app.notesRepository.getAllNotesList()
                assertEquals(2, folders.size)
                assertEquals(1, notes.size)
                assertEquals("Nota Única", notes[0].title)
            }
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
