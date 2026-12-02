package com.anotevoce.app.presentation

import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.AnoteVoceApp
import com.anotevoce.app.MainActivity
import com.anotevoce.app.data.preferences.AppPreferencesSnapshot
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.presentation.theme.EdgeToEdgeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp")
class EdgeToEdgeSystemBarsTest {

    private lateinit var app: AnoteVoceApp

    @Before
    fun setUp() {
        EdgeToEdgeController.resetTestTracking()
        app = ApplicationProvider.getApplicationContext()
        cleanupStaging()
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
        EdgeToEdgeController.resetTestTracking()
        cleanupStaging()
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

    private fun cleanupStaging() {
        File(app.filesDir, "backup_staging").deleteRecursively()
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

    @Test
    fun mainActivity_enablesEdgeToEdgeOnceAndSyncsPolarityAcrossDayAndNightThemes() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            val decorView = activity.window.decorView
            val insetsController = WindowCompat.getInsetsController(activity.window, decorView)

            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Todas no meu phone") != null &&
                    insetsController.isAppearanceLightStatusBars &&
                    insetsController.isAppearanceLightNavigationBars
            }

            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            val initialPolarityUpdates = EdgeToEdgeController.polarityUpdateCount
            assertTrue(initialPolarityUpdates >= 1)
            assertTrue(insetsController.isAppearanceLightStatusBars)
            assertTrue(insetsController.isAppearanceLightNavigationBars)
            assertEquals(android.graphics.Color.TRANSPARENT, activity.window.statusBarColor)

            // Alterna para Modo Noite sem recriar a Activity e sem reexecutar enableEdgeToEdge
            runBlocking { app.userPreferencesRepository.setTheme("night") }
            pumpMainLooperUntil {
                !insetsController.isAppearanceLightStatusBars &&
                    !insetsController.isAppearanceLightNavigationBars
            }
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            assertEquals(initialPolarityUpdates + 1, EdgeToEdgeController.polarityUpdateCount)
            assertFalse(insetsController.isAppearanceLightStatusBars)
            assertFalse(insetsController.isAppearanceLightNavigationBars)

            // Alterna de volta para Modo Dia sem reexecutar enableEdgeToEdge
            runBlocking { app.userPreferencesRepository.setTheme("day") }
            pumpMainLooperUntil {
                insetsController.isAppearanceLightStatusBars &&
                    insetsController.isAppearanceLightNavigationBars
            }
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            assertEquals(initialPolarityUpdates + 2, EdgeToEdgeController.polarityUpdateCount)
            assertTrue(insetsController.isAppearanceLightStatusBars)
            assertTrue(insetsController.isAppearanceLightNavigationBars)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun editorScreen_opensDarkPaperWithoutTransitoryLightPolarityAndRestoresParentThemeOnClose() {
        runBlocking {
            app.notesRepository.saveNote(
                Note(
                    id = "note-dark-paper",
                    folderId = null,
                    title = "Nota Escura",
                    content = "Texto no papel escuro",
                    paperTone = PaperTone.TECH_DARK,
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

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            val decorView = activity.window.decorView
            val insetsController = WindowCompat.getInsetsController(activity.window, decorView)

            pumpMainLooperUntil {
                findNodeByText(findComposeSemanticsRoots(decorView), "Nota Escura") != null &&
                    insetsController.isAppearanceLightStatusBars
            }
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            assertTrue(insetsController.isAppearanceLightStatusBars)
            assertTrue(insetsController.isAppearanceLightNavigationBars)

            val history = mutableListOf<Boolean>()
            EdgeToEdgeController.polarityHistoryForTest = history

            // Abre nota com papel escuro (TECH_DARK) dentro do tema Dia -> vai direto para ícones claros
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nota Escura")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Fixar") != null &&
                    !insetsController.isAppearanceLightStatusBars &&
                    !insetsController.isAppearanceLightNavigationBars
            }
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            assertEquals(listOf(true), history)
            assertFalse(insetsController.isAppearanceLightStatusBars)
            assertFalse(insetsController.isAppearanceLightNavigationBars)

            // Fecha editor -> restaura aparência clara do tema Dia sem reexecutar enableEdgeToEdge
            history.clear()
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Voltar")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Criar nota") != null &&
                    insetsController.isAppearanceLightStatusBars &&
                    insetsController.isAppearanceLightNavigationBars
            }
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            assertEquals(listOf(false), history)
            assertTrue(insetsController.isAppearanceLightStatusBars)
            assertTrue(insetsController.isAppearanceLightNavigationBars)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun editorScreen_lightPaperInNightThemeAndPaperSwitchingHaveNoTransitoryRestore() {
        runBlocking {
            app.userPreferencesRepository.setTheme("night")
            app.notesRepository.saveNote(
                Note(
                    id = "note-light-paper",
                    folderId = null,
                    title = "Nota Clara",
                    content = "Texto no papel claro",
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

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            val decorView = activity.window.decorView
            val insetsController = WindowCompat.getInsetsController(activity.window, decorView)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByText(findComposeSemanticsRoots(decorView), "Nota Clara") != null &&
                    !insetsController.isAppearanceLightStatusBars &&
                    !insetsController.isAppearanceLightNavigationBars
            }
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            assertFalse(insetsController.isAppearanceLightStatusBars)
            assertFalse(insetsController.isAppearanceLightNavigationBars)

            val history = mutableListOf<Boolean>()
            EdgeToEdgeController.polarityHistoryForTest = history

            // Entra no Editor com papel claro dentro do tema Noite -> ícones escuros
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Nota Clara")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Papel") != null &&
                    insetsController.isAppearanceLightStatusBars &&
                    insetsController.isAppearanceLightNavigationBars
            }
            assertEquals(listOf(false), history)
            assertTrue(insetsController.isAppearanceLightStatusBars)
            assertTrue(insetsController.isAppearanceLightNavigationBars)

            // Abre seletor de papel e troca de papel claro -> escuro sem restauração transitória
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Papel")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByText(findComposeSemanticsRoots(decorView), "Tech Dark") != null
            }

            history.clear()
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Tech Dark")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                !insetsController.isAppearanceLightStatusBars &&
                    !insetsController.isAppearanceLightNavigationBars
            }
            assertEquals(listOf(true), history)
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)

            // Troca de papel escuro -> claro sem restauração transitória
            history.clear()
            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Minimalist Pro")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                insetsController.isAppearanceLightStatusBars &&
                    insetsController.isAppearanceLightNavigationBars
            }
            assertEquals(listOf(false), history)
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)

            // Fecha seletor e Editor -> restaura tema pai Noite (ícones claros)
            history.clear()
            clickNode(findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Voltar")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByContentDescription(findComposeSemanticsRoots(decorView), "Criar nota") != null &&
                    !insetsController.isAppearanceLightStatusBars &&
                    !insetsController.isAppearanceLightNavigationBars
            }
            assertEquals(listOf(true), history)
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            assertFalse(insetsController.isAppearanceLightStatusBars)
            assertFalse(insetsController.isAppearanceLightNavigationBars)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun activityRecreation_preservesConsistentEdgeToEdgeAndThemePolarity() {
        runBlocking {
            app.userPreferencesRepository.setTheme("night")
        }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val firstActivity = controller.get()
            val firstController = WindowCompat.getInsetsController(firstActivity.window, firstActivity.window.decorView)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByText(findComposeSemanticsRoots(firstActivity.window.decorView), "Todas no meu phone") != null &&
                    !firstController.isAppearanceLightStatusBars &&
                    !firstController.isAppearanceLightNavigationBars
            }
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)

            // Recria a Activity (ex.: mudança de configuração) e valida consistência visual
            controller.recreate()
            val recreatedActivity = controller.get()
            val recreatedController = WindowCompat.getInsetsController(
                recreatedActivity.window,
                recreatedActivity.window.decorView
            )
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByText(findComposeSemanticsRoots(recreatedActivity.window.decorView), "Todas no meu phone") != null &&
                    !recreatedController.isAppearanceLightStatusBars &&
                    !recreatedController.isAppearanceLightNavigationBars
            }

            assertEquals(2, EdgeToEdgeController.structuralSetupCount)
            assertFalse(recreatedController.isAppearanceLightStatusBars)
            assertFalse(recreatedController.isAppearanceLightNavigationBars)
            assertEquals(android.graphics.Color.TRANSPARENT, recreatedActivity.window.statusBarColor)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun startupRecoveryGate_appliesPersistedNightThemeCoherentlyBeforeReady() {
        runBlocking {
            app.userPreferencesRepository.setTheme("night")
        }
        val stagingDir = File(app.filesDir, "backup_staging").apply { mkdirs() }
        File(stagingDir, "restore_in_progress.flag").writeText("interrupted")

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        try {
            val decorView = activity.window.decorView
            val insetsController = WindowCompat.getInsetsController(activity.window, decorView)

            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByText(findComposeSemanticsRoots(decorView), "Recuperação de Restauração Interrompida") != null &&
                    !insetsController.isAppearanceLightStatusBars &&
                    !insetsController.isAppearanceLightNavigationBars
            }

            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            assertNotNull(
                findNodeByText(findComposeSemanticsRoots(decorView), "Recuperação de Restauração Interrompida")
            )
            assertFalse(insetsController.isAppearanceLightStatusBars)
            assertFalse(insetsController.isAppearanceLightNavigationBars)

            clickNode(findNodeByText(findComposeSemanticsRoots(decorView), "Continuar mesmo assim")!!)
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                findNodeByText(findComposeSemanticsRoots(decorView), "Todas no meu phone") != null
            }
            assertEquals(1, EdgeToEdgeController.structuralSetupCount)
            assertFalse(insetsController.isAppearanceLightStatusBars)
            assertFalse(insetsController.isAppearanceLightNavigationBars)
        } finally {
            controller.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
            cleanupStaging()
        }
    }
}
