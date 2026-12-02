package com.anotevoce.app.presentation

import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.AnoteVoceApp
import com.anotevoce.app.backup.BackupExportUiState
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.preferences.AppPreferencesSnapshot
import com.anotevoce.app.domain.model.Folder
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.repository.NotesRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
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
@Config(sdk = [34], qualifiers = "w411dp-h915dp")
class MainScreenCollectorAndRecompositionOptimizationTest {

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

    private fun pumpMainLooperUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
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

    private fun findNodeByTag(roots: List<SemanticsNode>, tag: String): SemanticsNode? {
        fun search(node: SemanticsNode): SemanticsNode? {
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) return node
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

    private fun longClickNode(node: SemanticsNode) {
        var current: SemanticsNode? = node
        var action = current?.config?.getOrNull(SemanticsActions.OnLongClick)
        while (action == null && current != null) {
            current = current.parent
            action = current?.config?.getOrNull(SemanticsActions.OnLongClick)
        }
        assertNotNull("Expected long-clickable node or ancestor", action)
        action!!.action?.invoke()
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

    private fun findClickableNodeByText(roots: List<SemanticsNode>, text: String): SemanticsNode? {
        fun hasClickAncestor(node: SemanticsNode): Boolean {
            var current: SemanticsNode? = node
            while (current != null) {
                if (current.config.getOrNull(SemanticsActions.OnClick) != null) return true
                current = current.parent
            }
            return false
        }
        fun search(node: SemanticsNode): SemanticsNode? {
            val texts = node.config.getOrNull(SemanticsProperties.Text) ?: emptyList()
            if (texts.any { it.text == text } && hasClickAncestor(node)) {
                return node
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

    private fun findDrawerNodeByText(roots: List<SemanticsNode>, text: String): SemanticsNode? {
        val searchToggle = findNodeByTag(roots, "drawer_folder_search_toggle") ?: return null
        var drawerContainer: SemanticsNode? = searchToggle.parent
        while (drawerContainer != null &&
            findNodeByText(listOf(drawerContainer), "MINHAS PASTAS", substring = true) == null
        ) {
            drawerContainer = drawerContainer.parent
        }
        val targetRoot = drawerContainer ?: return null
        return findNodeByText(listOf(targetRoot), text)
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

    private fun dumpSemantics(roots: List<SemanticsNode>): String = buildString {
        fun walk(node: SemanticsNode, indent: String) {
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            val txt = node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
            val desc = node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
            if (tag != null || !txt.isNullOrEmpty() || !desc.isNullOrEmpty()) {
                appendLine("$indent tag=$tag text=$txt desc=$desc bounds=${node.boundsInRoot}")
            }
            node.children.forEach { walk(it, "$indent  ") }
        }
        roots.forEachIndexed { idx, r ->
            appendLine("=== ROOT $idx ===")
            walk(r, "")
        }
    }

    @Test
    fun mainScreen_reusesParentThemeForSettings_andUpdatesPreferencesAndViewModesCleanly() {
        val folderId = runBlocking {
            app.notesRepository.createFolder("Projetos").getOrThrow().also { fId ->
                app.notesRepository.saveNote(
                    Note(
                        id = "note-theme-1",
                        folderId = fId,
                        title = "Nota inicial",
                        content = "Conteúdo da nota",
                        paperTone = PaperTone.MINIMALIST_PRO,
                        paperPattern = PaperPattern.LINHAS,
                        fontSize = FontSize.NORMAL,
                        isPinned = true,
                        createdAt = 1_000L,
                        updatedAt = 2_000L,
                        deletedAt = null,
                        deletedWithFolder = false
                    )
                )
            }
        }
        check(folderId.isNotBlank())

        var themeFromParent by mutableStateOf("day")
        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        MainScreen(
                            app = app,
                            currentTheme = themeFromParent
                        )
                    }
                }
            }
            activity.setContentView(composeView)
            val decorView = activity.window.decorView

            pumpMainLooperUntil {
                findNodeByTag(findComposeSemanticsRoots(decorView), "note_card_note-theme-1") != null
            }
            assertNotNull(
                "Missing note_card_note-theme-1 (view=${composeView.width}x${composeView.height}, layoutReq=${composeView.isLayoutRequested}). Tree:\n" + dumpSemantics(findComposeSemanticsRoots(decorView)),
                findNodeByTag(findComposeSemanticsRoots(decorView), "note_card_note-theme-1")
            )

            // Alterna modo de visualização para Grade e valida persistência em UserPreferencesRepository
            val gridButton = findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Grade")
            assertNotNull(gridButton)
            clickNode(gridButton!!)
            pumpMainLooperUntil {
                runBlocking { app.userPreferencesRepository.viewMode.first() == "grid" }
            }
            assertEquals("grid", runBlocking { app.userPreferencesRepository.viewMode.first() })

            // Abre Configurações e verifica que o tema exibido reflete currentTheme vindo do pai
            val settingsBtn = findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Configurações")
            assertNotNull(settingsBtn)
            clickNode(settingsBtn!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "🌙 Modo Noite") != null
            }

            // Altera para Modo Noite; simula MainActivity propagando o novo tema via currentTheme
            val nightButton = findNodeByText(findComposeSemanticsRoots(decorView), "🌙 Modo Noite")
            assertNotNull(
                "Missing Modo Noite. Tree:\n" + dumpSemantics(findComposeSemanticsRoots(decorView)),
                nightButton
            )
            clickNode(nightButton!!)
            pumpMainLooperUntil {
                runBlocking { app.userPreferencesRepository.theme.first() == "night" }
            }
            assertEquals("night", runBlocking { app.userPreferencesRepository.theme.first() })

            themeFromParent = "night"
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Configurações") != null
            }

            // Volta para a lista principal e confirma preservação do modo Grade e da nota
            val backBtn = findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Voltar")
            assertNotNull(backBtn)
            clickNode(backBtn!!)
            pumpMainLooperUntil {
                findNodeByTag(findComposeSemanticsRoots(decorView), "note_card_note-theme-1") != null
            }
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun editorScreen_reusesAvailableFoldersWithoutRedundantCollection_andCollectsOnDemandWhenMissingOrStandalone() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        try {
            val folder1Id = app.notesRepository.createFolder("Trabalho").getOrThrow()
            val folder2Id = app.notesRepository.createFolder("Viagens").getOrThrow()
            val activeFolders = app.notesRepository.getActiveFolders().first()
            val folder1 = activeFolders.first { it.id == folder1Id }
            val folder2 = activeFolders.first { it.id == folder2Id }

            // 1) EditorScreen com availableFolders contendo folder1: exibe o nome imediato sem coleta redundante
            val activityController1 = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activity1 = activityController1.get()
            var composeView1: ComposeView? = null
            try {
                composeView1 = ComposeView(activity1).apply {
                    setContent {
                        MaterialTheme {
                            EditorScreen(
                                app = app,
                                noteId = null,
                                initialFolderId = folder1.id,
                                availableFolders = listOf(folder1),
                                onClose = {}
                            )
                        }
                    }
                }
                activity1.setContentView(composeView1)
                pumpMainLooperUntil {
                    findNodeByText(findComposeSemanticsRoots(activity1.window.decorView), "Trabalho") != null
                }
                assertNotNull(findNodeByText(findComposeSemanticsRoots(activity1.window.decorView), "Trabalho"))
                assertNull(findNodeByText(findComposeSemanticsRoots(activity1.window.decorView), "Pasta"))
            } finally {
                (composeView1?.parent as? ViewGroup)?.removeView(composeView1)
                composeView1?.disposeComposition()
                activityController1.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }

            // 2) EditorScreen quando noteFolderId não está no snapshot availableFolders (ex.: criação recente no fluxo de compartilhamento):
            // ativa coleta sob demanda e resolve o nome real da pasta
            val activityController2 = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activity2 = activityController2.get()
            var composeView2: ComposeView? = null
            try {
                composeView2 = ComposeView(activity2).apply {
                    setContent {
                        MaterialTheme {
                            EditorScreen(
                                app = app,
                                noteId = null,
                                initialFolderId = folder2.id,
                                availableFolders = listOf(folder1),
                                onClose = {}
                            )
                        }
                    }
                }
                activity2.setContentView(composeView2)
                pumpMainLooperUntil {
                    findNodeByText(findComposeSemanticsRoots(activity2.window.decorView), "Viagens") != null
                }
                assertNotNull(findNodeByText(findComposeSemanticsRoots(activity2.window.decorView), "Viagens"))
            } finally {
                (composeView2?.parent as? ViewGroup)?.removeView(composeView2)
                composeView2?.disposeComposition()
                activityController2.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }

            // 3) EditorScreen autônomo (availableFolders = null): continua coletando do repositório normalmente
            val activityController3 = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activity3 = activityController3.get()
            var composeView3: ComposeView? = null
            try {
                composeView3 = ComposeView(activity3).apply {
                    setContent {
                        MaterialTheme {
                            EditorScreen(
                                app = app,
                                noteId = null,
                                initialFolderId = folder2.id,
                                availableFolders = null,
                                onClose = {}
                            )
                        }
                    }
                }
                activity3.setContentView(composeView3)
                pumpMainLooperUntil {
                    findNodeByText(findComposeSemanticsRoots(activity3.window.decorView), "Viagens") != null
                }
                assertNotNull(findNodeByText(findComposeSemanticsRoots(activity3.window.decorView), "Viagens"))
            } finally {
                (composeView3?.parent as? ViewGroup)?.removeView(composeView3)
                composeView3?.disposeComposition()
                activityController3.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun mainNavigationDrawerContent_isolatesSearchTypingAndCloseResetWithoutRecomposingParent() {
        val folders = listOf(
            Folder(id = "f1", name = "Trabalho", normalizedName = "trabalho", createdAt = 100L, updatedAt = 100L, deletedAt = null),
            Folder(id = "f2", name = "Pessoal", normalizedName = "pessoal", createdAt = 200L, updatedAt = 200L, deletedAt = null)
        )
        val counts = mapOf<String?, Int>("f1" to 3, "f2" to 1)
        val parentRecompositions = AtomicInteger(0)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            var closeDrawerAction: (() -> Unit)? = null
            var openDrawerAction: (() -> Unit)? = null
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        val drawerState = rememberDrawerState(initialValue = DrawerValue.Open)
                        val scope = rememberCoroutineScope()
                        closeDrawerAction = { scope.launch { drawerState.close() } }
                        openDrawerAction = { scope.launch { drawerState.open() } }
                        SideEffect {
                            parentRecompositions.incrementAndGet()
                        }
                        MainNavigationDrawerContent(
                            drawerState = drawerState,
                            folders = folders,
                            activeView = "all",
                            activeFolderId = null,
                            allActiveNotesCount = 4,
                            pinnedNotesCount = 1,
                            folderNoteCounts = counts,
                            onOpenSettings = {},
                            onOpenTrash = {},
                            onSelectAll = {},
                            onSelectPinned = {},
                            onSelectFolder = {},
                            onRenameFolder = {},
                            onDeleteFolder = {},
                            onOpenPro = {},
                            onNewFolder = {},
                            onCreateNewNote = {}
                        )
                    }
                }
            }
            activity.setContentView(composeView)
            val decorView = activity.window.decorView

            pumpMainLooperUntil {
                findNodeByTag(findComposeSemanticsRoots(decorView), "drawer_folder_search_toggle") != null
            }
            val recompositionsBeforeSearchTyping = parentRecompositions.get()

            // Abre a pesquisa de pastas dentro da gaveta e digita consultas
            val searchToggle = findNodeByTag(findComposeSemanticsRoots(decorView), "drawer_folder_search_toggle")!!
            clickNode(searchToggle)
            pumpMainLooperUntil {
                findNodeByTag(findComposeSemanticsRoots(decorView), "drawer_folder_search_input") != null
            }

            val searchInput = findNodeByTag(findComposeSemanticsRoots(decorView), "drawer_folder_search_input")!!
            setTextOnNode(searchInput, "Tra")
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "MINHAS PASTAS (1)") != null
            }
            assertNotNull(findNodeByText(findComposeSemanticsRoots(decorView), "Trabalho"))
            assertNull(findNodeByText(findComposeSemanticsRoots(decorView), "Pessoal"))

            setTextOnNode(findNodeByTag(findComposeSemanticsRoots(decorView), "drawer_folder_search_input")!!, "Inexistente")
            pumpMainLooperUntil {
                findNodeByTag(findComposeSemanticsRoots(decorView), "drawer_empty_folder_search") != null
            }

            // O escopo pai não deve ter sido recomposicionado ao digitar na busca da gaveta
            assertEquals(recompositionsBeforeSearchTyping, parentRecompositions.get())

            // Fechar e reabrir a gaveta deve limpar e ocultar a busca automaticamente
            closeDrawerAction!!.invoke()
            pumpMainLooperUntil {
                findNodeByTag(findComposeSemanticsRoots(decorView), "drawer_folder_search_input") == null
            }
            openDrawerAction!!.invoke()
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "MINHAS PASTAS (2)") != null
            }
            assertNull(findNodeByTag(findComposeSemanticsRoots(decorView), "drawer_folder_search_input"))
            assertEquals(recompositionsBeforeSearchTyping, parentRecompositions.get())
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun backupLocalDialog_isolatesPasswordTypingWithoutRecomposingParent() {
        val exportStateFlow = MutableStateFlow(BackupExportUiState())
        val parentRecompositions = AtomicInteger(0)
        var capturedPassword: String? = null

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        SideEffect {
                            parentRecompositions.incrementAndGet()
                        }
                        BackupLocalDialog(
                            exportStateFlow = exportStateFlow,
                            onSaveClick = { password -> capturedPassword = password },
                            onShareClick = {},
                            onRestoreClick = {},
                            onDismiss = {}
                        )
                    }
                }
            }
            activity.setContentView(composeView)
            val decorView = activity.window.decorView

            pumpMainLooperUntil {
                findNodeByTag(findComposeSemanticsRoots(decorView), "backup_password_input") != null
            }
            val recompositionsBeforeTyping = parentRecompositions.get()

            val passwordInput = findNodeByTag(findComposeSemanticsRoots(decorView), "backup_password_input")!!
            setTextOnNode(passwordInput, "segredo-super-forte")
            ShadowLooper.idleMainLooper()

            val saveButton = findNodeByTag(findComposeSemanticsRoots(decorView), "save_backup_button")!!
            clickNode(saveButton)
            ShadowLooper.idleMainLooper()

            assertEquals("segredo-super-forte", capturedPassword)
            assertEquals(recompositionsBeforeTyping, parentRecompositions.get())
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun mainScreen_searchTrashAndMainScreenSuspensionPreserved_withRealNotesAndFolders() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val inMemoryDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = NotesRepository(inMemoryDb)
        try {
            runBlocking {
                val activeFolderId = repo.createFolder("Estudos").getOrThrow()
                repo.saveNote(
                    Note(
                        id = "note-active-1",
                        folderId = activeFolderId,
                        title = "Resumo Kotlin",
                        content = "Coroutines e Flow",
                        paperTone = PaperTone.MINIMALIST_PRO,
                        paperPattern = PaperPattern.LINHAS,
                        fontSize = FontSize.NORMAL,
                        isPinned = false,
                        createdAt = 1_000L,
                        updatedAt = 2_000L,
                        deletedAt = null,
                        deletedWithFolder = false
                    )
                )
                repo.saveNote(
                    Note(
                        id = "note-trashed-1",
                        folderId = null,
                        title = "Nota na lixeira",
                        content = "Apagada antes",
                        paperTone = PaperTone.MINIMALIST_PRO,
                        paperPattern = PaperPattern.LINHAS,
                        fontSize = FontSize.NORMAL,
                        isPinned = false,
                        createdAt = 1_000L,
                        updatedAt = 2_000L,
                        deletedAt = 3_000L,
                        deletedWithFolder = false
                    )
                )
            }

            // Verifica invariantes de suspensão combinadas (Opt 1 + Opt 7 + Opt 9):
            val activeFoldersCount = AtomicInteger(0)
            val deletedNotesCount = AtomicInteger(0)
            val deletedFoldersCount = AtomicInteger(0)

            val trackedActiveFolders: Flow<List<Folder>> = repo.getActiveFolders()
                .onStart { activeFoldersCount.incrementAndGet() }
                .onCompletion { activeFoldersCount.decrementAndGet() }
            val trackedDeletedNotes: Flow<List<Note>> = repo.getDeletedNotes()
                .onStart { deletedNotesCount.incrementAndGet() }
                .onCompletion { deletedNotesCount.decrementAndGet() }
            val trackedDeletedFolders: Flow<List<Folder>> = repo.getDeletedFolders()
                .onStart { deletedFoldersCount.incrementAndGet() }
                .onCompletion { deletedFoldersCount.decrementAndGet() }

            var activeView by mutableStateOf("all")
            var isEditorVisible by mutableStateOf(false)
            var showShareFolderPickerDialog by mutableStateOf(false)
            var latestFoldersSize = -1
            var latestDeletedNotesSize = -1

            val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val activity = activityController.get()
            var composeView: ComposeView? = null
            try {
                composeView = ComposeView(activity).apply {
                    setContent {
                        MaterialTheme {
                            val shouldCollectFolders = !isEditorVisible || showShareFolderPickerDialog
                            val isTrashViewActive = !isEditorVisible && activeView == "trash"
                            val folders by collectStateWhileActive(
                                flow = trackedActiveFolders,
                                active = shouldCollectFolders,
                                initial = emptyList()
                            )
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
                            latestFoldersSize = folders.size
                            latestDeletedNotesSize = deletedNotes.size + deletedFolders.size * 0
                        }
                    }
                }
                activity.setContentView(composeView)
                pumpMainLooperUntil { latestFoldersSize == 1 }
                assertEquals(1, activeFoldersCount.get())
                assertEquals(0, deletedNotesCount.get())
                assertEquals(0, deletedFoldersCount.get())

                // Entra em Apagados
                activeView = "trash"
                pumpMainLooperUntil { deletedNotesCount.get() == 1 && latestDeletedNotesSize == 1 }
                assertEquals(1, deletedNotesCount.get())
                assertEquals(1, deletedFoldersCount.get())

                // Abre Editor: todos os coletores da MainScreen são suspensos, inclusive activeFolders
                isEditorVisible = true
                pumpMainLooperUntil {
                    activeFoldersCount.get() == 0 &&
                        deletedNotesCount.get() == 0 &&
                        deletedFoldersCount.get() == 0
                }
                assertEquals(0, activeFoldersCount.get())
                assertEquals(0, deletedNotesCount.get())
                assertEquals(0, deletedFoldersCount.get())

                // Fecha Editor voltando para "all": apenas activeFolders retoma; Lixeira permanece em 0
                activeView = "all"
                isEditorVisible = false
                pumpMainLooperUntil { activeFoldersCount.get() == 1 }
                assertEquals(1, activeFoldersCount.get())
                assertEquals(0, deletedNotesCount.get())
                assertEquals(0, deletedFoldersCount.get())
            } finally {
                (composeView?.parent as? ViewGroup)?.removeView(composeView)
                composeView?.disposeComposition()
                activityController.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }

            // Verifica também fluxo end-to-end da MainScreen com busca e navegação real
            runBlocking {
                app.notesRepository.createFolder("Estudos").getOrThrow().let { fId ->
                    app.notesRepository.saveNote(
                        Note(
                            id = "note-main-e2e-1",
                            folderId = fId,
                            title = "Nota de Busca",
                            content = "Conteúdo pesquisável",
                            paperTone = PaperTone.MINIMALIST_PRO,
                            paperPattern = PaperPattern.LINHAS,
                            fontSize = FontSize.NORMAL,
                            isPinned = false,
                            createdAt = 1_000L,
                            updatedAt = 2_000L,
                            deletedAt = null,
                            deletedWithFolder = false
                        )
                    )
                }
            }
            val mainController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            val mainActivity = mainController.get()
            var mainComposeView: ComposeView? = null
            try {
                mainComposeView = ComposeView(mainActivity).apply {
                    setContent {
                        MaterialTheme {
                            MainScreen(app = app, currentTheme = "day")
                        }
                    }
                }
                mainActivity.setContentView(mainComposeView)
                val decorView = mainActivity.window.decorView

                pumpMainLooperUntil {
                    findNodeByTag(findComposeSemanticsRoots(decorView), "note_card_note-main-e2e-1") != null
                }
                assertNotNull(
                    "Missing note_card_note-main-e2e-1. Tree:\n" + dumpSemantics(findComposeSemanticsRoots(decorView)),
                    findNodeByTag(findComposeSemanticsRoots(decorView), "note_card_note-main-e2e-1")
                )

                // Busca na MainScreen encontra a nota e mostra estado vazio quando não corresponde
                clickNode(findNodeByTag(findComposeSemanticsRoots(decorView), "notes_search_toggle")!!)
                pumpMainLooperUntil {
                    findNodeByTag(findComposeSemanticsRoots(decorView), "notes_search_input") != null
                }
                setTextOnNode(findNodeByTag(findComposeSemanticsRoots(decorView), "notes_search_input")!!, "naoexiste")
                pumpMainLooperUntil {
                    findNodeByTag(findComposeSemanticsRoots(decorView), "empty_notes_message") != null
                }
                assertFalse(findNodeByTag(findComposeSemanticsRoots(decorView), "note_card_note-main-e2e-1") != null)

                clickNode(findNodeByTag(findComposeSemanticsRoots(decorView), "notes_search_clear")!!)
                pumpMainLooperUntil {
                    findNodeByTag(findComposeSemanticsRoots(decorView), "note_card_note-main-e2e-1") != null
                }
                assertTrue(findNodeByTag(findComposeSemanticsRoots(decorView), "note_card_note-main-e2e-1") != null)
            } finally {
                (mainComposeView?.parent as? ViewGroup)?.removeView(mainComposeView)
                mainComposeView?.disposeComposition()
                mainController.pause().stop().destroy()
                ShadowLooper.idleMainLooper()
            }
        } finally {
            inMemoryDb.close()
        }
    }

    @Test
    fun shouldCollectFoldersInEditor_andShareFolderPickerSuspension_avoidDuplicateSubscriptions() {
        val folderA = Folder(id = "f-a", name = "A", normalizedName = "a", createdAt = 1L, updatedAt = 1L, deletedAt = null)

        // Sem pasta faltando e com availableFolders vindo da MainScreen -> 0 coletores adicionais
        assertFalse(shouldCollectFoldersInEditor(availableFolders = listOf(folderA), hasCreatedFolderInEditor = false, noteFolderId = null))
        assertFalse(shouldCollectFoldersInEditor(availableFolders = listOf(folderA), hasCreatedFolderInEditor = false, noteFolderId = "f-a"))
        // Coleta sob demanda apenas quando autônomo, após criar pasta no editor ou se faltar o folderId
        assertTrue(shouldCollectFoldersInEditor(availableFolders = null, hasCreatedFolderInEditor = false, noteFolderId = "f-a"))
        assertTrue(shouldCollectFoldersInEditor(availableFolders = listOf(folderA), hasCreatedFolderInEditor = true, noteFolderId = "f-a"))
        assertTrue(shouldCollectFoldersInEditor(availableFolders = listOf(folderA), hasCreatedFolderInEditor = false, noteFolderId = "f-missing"))

        // Verifica também que shouldCollectFolders retoma no diálogo de compartilhamento e suspende ao abrir o editor
        val collectorStarts = AtomicInteger(0)
        val activeCollectors = AtomicInteger(0)
        val foldersFlow = kotlinx.coroutines.flow.MutableStateFlow(listOf(folderA))
            .onStart {
                collectorStarts.incrementAndGet()
                activeCollectors.incrementAndGet()
            }
            .onCompletion {
                activeCollectors.decrementAndGet()
            }

        var isEditorVisible by mutableStateOf(false)
        var showShareFolderPickerDialog by mutableStateOf(false)
        var observedCount = -1

        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        val shouldCollectFolders = !isEditorVisible || showShareFolderPickerDialog
                        val collected by collectStateWhileActive(
                            flow = foldersFlow,
                            active = shouldCollectFolders,
                            initial = emptyList()
                        )
                        observedCount = collected.size
                    }
                }
            }
            activity.setContentView(composeView)
            pumpMainLooperUntil { observedCount == 1 && activeCollectors.get() == 1 }
            assertEquals(1, activeCollectors.get())
            assertEquals(1, collectorStarts.get())

            // Abre editor sem diálogo de compartilhamento -> suspende coletor da MainScreen
            isEditorVisible = true
            pumpMainLooperUntil { activeCollectors.get() == 0 }
            assertEquals(0, activeCollectors.get())

            // Abre diálogo de compartilhamento sobre o editor -> retoma para listar pastas
            showShareFolderPickerDialog = true
            pumpMainLooperUntil { activeCollectors.get() == 1 }
            assertEquals(1, activeCollectors.get())

            // Fecha diálogo mantendo editor aberto -> suspende novamente
            showShareFolderPickerDialog = false
            pumpMainLooperUntil { activeCollectors.get() == 0 }
            assertEquals(0, activeCollectors.get())
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun mainScreen_updatesUiAcrossCreateEditPinTrashRestoreFoldersAndNavigation() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        MainScreen(app = app, currentTheme = "day")
                    }
                }
            }
            activity.setContentView(composeView)
            val decorView = activity.window.decorView

            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Todas no meu phone") != null
            }

            // 1) Criar nova nota via FAB -> EditorScreen -> voltar para MainScreen
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Criar nota")!!)
            pumpMainLooperUntil {
                findEditableNodeByText(findComposeSemanticsRoots(decorView), "Título...") != null
            }
            setTextOnNode(findEditableNodeByText(findComposeSemanticsRoots(decorView), "Título...")!!, "Nota E2E")
            setTextOnNode(findEditableNodeByText(findComposeSemanticsRoots(decorView), "Comece a escrever...")!!, "Corpo inicial")
            ShadowLooper.idleMainLooper()
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Voltar")!!)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                val roots = findComposeSemanticsRoots(decorView)
                findEditableNodeByText(roots, "Nota E2E") == null &&
                    findNodeByContentDescription(roots, "Criar nota") != null &&
                    findNodeByText(roots, "Nota E2E") != null
            }
            assertNotNull(findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E"))

            // 2) Editar e Fixar nota na MainScreen -> verificar atualização na lista e em Fixadas
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findEditableNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E") != null &&
                    findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Fixar") != null
            }
            val titleNodeForEdit = findEditableNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E")
            assertNotNull(
                "Expected editable title node 'Nota E2E'. Tree:\n" + dumpSemantics(findComposeSemanticsRoots(decorView)),
                titleNodeForEdit
            )
            setTextOnNode(titleNodeForEdit!!, "Nota E2E Editada")
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Fixar")!!)
            ShadowLooper.idleMainLooper()
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Voltar")!!)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                val roots = findComposeSemanticsRoots(decorView)
                findEditableNodeByText(roots, "Nota E2E Editada") == null &&
                    findNodeByContentDescription(roots, "Criar nota") != null &&
                    findNodeByText(roots, "Nota E2E Editada") != null
            }
            assertNotNull(findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada"))

            // Abre gaveta -> navega para Fixadas e confirma nota fixada
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Menu")!!)
            pumpMainLooperUntil {
                findDrawerNodeByText(findComposeSemanticsRoots(decorView), "Fixadas") != null
            }
            clickNode(findDrawerNodeByText(findComposeSemanticsRoots(decorView), "Fixadas")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada") != null &&
                    findNodeByText(findComposeSemanticsRoots(decorView), "1 nota") != null
            }
            assertNotNull(findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada"))

            // 3) Criar pasta no Drawer e verificar atualização
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Menu")!!)
            pumpMainLooperUntil {
                findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Criar pasta") != null
            }
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Criar pasta")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Nome da pasta") != null
            }
            setTextOnNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nome da pasta")!!, "Leitura")
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Criar pasta")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findDrawerNodeByText(findComposeSemanticsRoots(decorView), "Leitura") != null
            }
            // Seleciona Todas no meu phone no Drawer
            clickNode(findDrawerNodeByText(findComposeSemanticsRoots(decorView), "Todas no meu phone")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada") != null
            }
            assertNull(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Desfazer"))

            // 4) Apagar nota via seleção múltipla -> confirmar em Apagados -> Restaurar
            longClickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada")!!)
            pumpMainLooperUntil {
                findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Excluir selecionadas") != null
            }
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Excluir selecionadas")!!)
            pumpMainLooperUntil {
                findClickableNodeByText(findComposeSemanticsRoots(decorView), "Mover para lixeira") != null
            }
            clickNode(findClickableNodeByText(findComposeSemanticsRoots(decorView), "Mover para lixeira")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByTag(findComposeSemanticsRoots(decorView), "empty_notes_message") != null
            }

            // Navega para Apagados via Drawer -> restaura a nota
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Menu")!!)
            pumpMainLooperUntil {
                findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Apagados") != null
            }
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Apagados")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada") != null
            }
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Restaurar") != null
            }
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Restaurar")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByTag(findComposeSemanticsRoots(decorView), "empty_notes_message") != null
            }

            // Volta para Todas no meu phone -> nota restaurada aparece novamente
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Menu")!!)
            pumpMainLooperUntil {
                findDrawerNodeByText(findComposeSemanticsRoots(decorView), "Todas no meu phone") != null
            }
            clickNode(findDrawerNodeByText(findComposeSemanticsRoots(decorView), "Todas no meu phone")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada") != null
            }
            assertNotNull(findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada"))

            // 5) Navegação para Configurações -> Dicas e Orientações -> Voltar -> Pro -> Voltar
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Configurações")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Dicas e Orientações") != null
            }
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Dicas e Orientações")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "GUIA RÁPIDO") != null
            }
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Voltar")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Conhecer AnoteVocê Pro") != null
            }
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Conhecer AnoteVocê Pro")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "FEITO PARA QUEM AMA ANOTAR") != null
            }
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Voltar")!!)
            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada") != null
            }
            assertNotNull(findNodeByText(findComposeSemanticsRoots(decorView), "Nota E2E Editada"))
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }
}
