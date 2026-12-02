package com.anotevoce.app.presentation

import android.content.Context
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.res.painterResource
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.R
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GridPaperPainterLazyLoadingTest {

    private fun sampleNote(
        id: String,
        paperTone: PaperTone,
        title: String = "Nota $id"
    ): Note = Note(
        id = id,
        folderId = null,
        title = title,
        content = "Conteúdo da nota $id",
        paperTone = paperTone,
        paperPattern = PaperPattern.LINHAS,
        fontSize = FontSize.NORMAL,
        isPinned = false,
        createdAt = 1_000L,
        updatedAt = 2_000L,
        deletedAt = null,
        deletedWithFolder = false
    )

    private fun pumpMainLooperUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
            ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
            if (predicate()) return
            Thread.sleep(10L)
        }
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
    }

    @Test
    fun gridWallpaperDrawableResOrNull_mapsOnlyTheFourImagePaperTones() {
        assertEquals(R.drawable.papel_floral, PaperTone.BOTANICO_FLORAL.gridWallpaperDrawableResOrNull())
        assertEquals(R.drawable.papel_lua, PaperTone.LUA_NUVENS.gridWallpaperDrawableResOrNull())
        assertEquals(R.drawable.papel_salvia, PaperTone.SALVIA_BOTANICA.gridWallpaperDrawableResOrNull())
        assertEquals(R.drawable.papel_terracota, PaperTone.AREIA_TERRACOTA.gridWallpaperDrawableResOrNull())

        assertNull(PaperTone.ELEGANCE_NOIR.gridWallpaperDrawableResOrNull())
        assertNull(PaperTone.MINIMALIST_PRO.gridWallpaperDrawableResOrNull())
        assertNull(PaperTone.TROPICAL_VIBES.gridWallpaperDrawableResOrNull())
        assertNull(PaperTone.TECH_DARK.gridWallpaperDrawableResOrNull())
        assertNull(PaperTone.ARCTIC_FRESH.gridWallpaperDrawableResOrNull())
    }

    @Test
    fun listAndCompactModes_loadZeroGridPaperPainters_evenWithAllImageTonesPresent() {
        var viewMode by mutableStateOf("list")
        var recompositionTrigger by mutableIntStateOf(0)
        val notes = listOf(
            sampleNote("n1", PaperTone.BOTANICO_FLORAL),
            sampleNote("n2", PaperTone.LUA_NUVENS),
            sampleNote("n3", PaperTone.SALVIA_BOTANICA),
            sampleNote("n4", PaperTone.AREIA_TERRACOTA),
            sampleNote("n5", PaperTone.MINIMALIST_PRO)
        )

        val totalLoads = AtomicInteger(0)
        val loadedResources = mutableListOf<Int>()
        var latestLookup: ((PaperTone) -> Painter?)? = null
        var compositionCount = 0

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        @Suppress("UNUSED_EXPRESSION")
                        recompositionTrigger
                        val lookup = rememberOnDemandGridPaperPainterLookup(
                            isGridMode = viewMode == "grid",
                            notes = notes,
                            painterLoader = { resId ->
                                totalLoads.incrementAndGet()
                                loadedResources.add(resId)
                                painterResource(id = resId)
                            }
                        )
                        SideEffect {
                            latestLookup = lookup
                            compositionCount++
                        }
                    }
                }
            }
            activity.setContentView(composeView)
            pumpMainLooperUntil { compositionCount >= 1 }

            assertEquals(0, totalLoads.get())
            assertTrue(loadedResources.isEmpty())
            val initialLookup = requireNotNull(latestLookup)
            PaperTone.entries.forEach { tone ->
                assertNull("No mode 'list' nenhum painter deve ser preparado para $tone", initialLookup(tone))
            }

            // Troca para modo "compact" e força recomposição
            viewMode = "compact"
            recompositionTrigger++
            pumpMainLooperUntil { compositionCount >= 2 }

            assertEquals(0, totalLoads.get())
            assertTrue(loadedResources.isEmpty())
            val compactLookup = requireNotNull(latestLookup)
            PaperTone.entries.forEach { tone ->
                assertNull("No mode 'compact' nenhum painter deve ser preparado para $tone", compactLookup(tone))
            }
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun gridModeWithOnlySolidPapers_loadsZeroImagePainters() {
        val solidNotes = listOf(
            sampleNote("s1", PaperTone.ELEGANCE_NOIR),
            sampleNote("s2", PaperTone.MINIMALIST_PRO),
            sampleNote("s3", PaperTone.TROPICAL_VIBES),
            sampleNote("s4", PaperTone.TECH_DARK),
            sampleNote("s5", PaperTone.ARCTIC_FRESH)
        )

        val totalLoads = AtomicInteger(0)
        var latestLookup: ((PaperTone) -> Painter?)? = null
        var compositionCount = 0

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        val lookup = rememberOnDemandGridPaperPainterLookup(
                            isGridMode = true,
                            notes = solidNotes,
                            painterLoader = { resId ->
                                totalLoads.incrementAndGet()
                                painterResource(id = resId)
                            }
                        )
                        SideEffect {
                            latestLookup = lookup
                            compositionCount++
                        }
                    }
                }
            }
            activity.setContentView(composeView)
            pumpMainLooperUntil { compositionCount >= 1 }

            assertEquals(0, totalLoads.get())
            val lookup = requireNotNull(latestLookup)
            PaperTone.entries.forEach { tone ->
                assertNull(lookup(tone))
            }
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun switchingToGrid_loadsOnlyUsedImagePaintersSynchronously_andPreservesCacheAcrossModeToggles() {
        var viewMode by mutableStateOf("list")
        var notes by mutableStateOf(
            listOf(
                sampleNote("n1", PaperTone.BOTANICO_FLORAL),
                sampleNote("n2", PaperTone.SALVIA_BOTANICA),
                sampleNote("n3", PaperTone.BOTANICO_FLORAL),
                sampleNote("n4", PaperTone.MINIMALIST_PRO)
            )
        )
        var recompositionTrigger by mutableIntStateOf(0)

        val slotEvalCountsByRes = mutableMapOf<Int, Int>()
        val cachedDecodeCountsByRes = mutableMapOf<Int, Int>()
        val totalCachedDecodes = AtomicInteger(0)
        val firstGridFramePainterPresence = mutableListOf<Boolean>()
        var latestLookup: ((PaperTone) -> Painter?)? = null
        var compositionCount = 0

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        @Suppress("UNUSED_EXPRESSION")
                        recompositionTrigger
                        val isGrid = viewMode == "grid"
                        val lookup = rememberOnDemandGridPaperPainterLookup(
                            isGridMode = isGrid,
                            notes = notes,
                            painterLoader = { resId ->
                                slotEvalCountsByRes[resId] = (slotEvalCountsByRes[resId] ?: 0) + 1
                                androidx.compose.runtime.remember(resId) {
                                    totalCachedDecodes.incrementAndGet()
                                    cachedDecodeCountsByRes[resId] =
                                        (cachedDecodeCountsByRes[resId] ?: 0) + 1
                                }
                                painterResource(id = resId)
                            }
                        )
                        if (isGrid) {
                            firstGridFramePainterPresence.add(
                                lookup(PaperTone.BOTANICO_FLORAL) != null &&
                                    lookup(PaperTone.SALVIA_BOTANICA) != null
                            )
                        }
                        SideEffect {
                            latestLookup = lookup
                            compositionCount++
                        }
                    }
                }
            }
            activity.setContentView(composeView)
            pumpMainLooperUntil { compositionCount >= 1 }
            assertEquals(0, totalCachedDecodes.get())
            assertTrue(slotEvalCountsByRes.isEmpty())

            // Entra em Grade: deve carregar síncronamente no 1º frame apenas floral e salvia
            val beforeGridComp = compositionCount
            viewMode = "grid"
            pumpMainLooperUntil { compositionCount > beforeGridComp }

            assertTrue("Deve renderizar sem frame vazio na 1ª composição de Grade", firstGridFramePainterPresence.isNotEmpty())
            assertTrue("Painters devem existir imediatamente no 1º frame da Grade", firstGridFramePainterPresence.first())
            assertEquals(2, totalCachedDecodes.get())
            assertEquals(1, cachedDecodeCountsByRes[R.drawable.papel_floral])
            assertEquals(1, cachedDecodeCountsByRes[R.drawable.papel_salvia])
            assertNull(cachedDecodeCountsByRes[R.drawable.papel_lua])
            assertNull(cachedDecodeCountsByRes[R.drawable.papel_terracota])
            assertNull(slotEvalCountsByRes[R.drawable.papel_lua])
            assertNull(slotEvalCountsByRes[R.drawable.papel_terracota])

            val gridLookup = requireNotNull(latestLookup)
            val floralPainterFirst = gridLookup(PaperTone.BOTANICO_FLORAL)
            val salviaPainterFirst = gridLookup(PaperTone.SALVIA_BOTANICA)
            assertNotNull(floralPainterFirst)
            assertNotNull(salviaPainterFirst)
            assertNull(gridLookup(PaperTone.LUA_NUVENS))
            assertNull(gridLookup(PaperTone.AREIA_TERRACOTA))

            // Recomposições repetidas na Grade não recarregam nem recriam os Painters
            repeat(3) {
                val prevComp = compositionCount
                recompositionTrigger++
                pumpMainLooperUntil { compositionCount > prevComp }
            }
            assertEquals(2, totalCachedDecodes.get())
            val afterRecomposeLookup = requireNotNull(latestLookup)
            assertSame(floralPainterFirst, afterRecomposeLookup(PaperTone.BOTANICO_FLORAL))
            assertSame(salviaPainterFirst, afterRecomposeLookup(PaperTone.SALVIA_BOTANICA))

            // Alterna Grade -> Lista -> Compacta -> Grade e verifica que o cache em SlotTable sobreviveu sem recriar Painters
            val compList = compositionCount
            viewMode = "list"
            pumpMainLooperUntil { compositionCount > compList }
            val compCompact = compositionCount
            viewMode = "compact"
            pumpMainLooperUntil { compositionCount > compCompact }
            val compGridBack = compositionCount
            viewMode = "grid"
            pumpMainLooperUntil { compositionCount > compGridBack }

            assertEquals(2, totalCachedDecodes.get())
            val backToGridLookup = requireNotNull(latestLookup)
            assertSame(floralPainterFirst, backToGridLookup(PaperTone.BOTANICO_FLORAL))
            assertSame(salviaPainterFirst, backToGridLookup(PaperTone.SALVIA_BOTANICA))

            // Nova nota com LUA_NUVENS na Grade carrega apenas papel_lua (1x), preservando o ImageBitmap anterior
            val compAddLua = compositionCount
            notes = notes + sampleNote("n5", PaperTone.LUA_NUVENS)
            pumpMainLooperUntil { compositionCount > compAddLua }

            assertEquals(3, totalCachedDecodes.get())
            assertEquals(1, cachedDecodeCountsByRes[R.drawable.papel_floral])
            assertEquals(1, cachedDecodeCountsByRes[R.drawable.papel_salvia])
            assertEquals(1, cachedDecodeCountsByRes[R.drawable.papel_lua])
            assertNull(cachedDecodeCountsByRes[R.drawable.papel_terracota])
            assertNull(slotEvalCountsByRes[R.drawable.papel_terracota])
            val afterAddLuaLookup = requireNotNull(latestLookup)
            assertEquals(floralPainterFirst, afterAddLuaLookup(PaperTone.BOTANICO_FLORAL))
            assertEquals(salviaPainterFirst, afterAddLuaLookup(PaperTone.SALVIA_BOTANICA))
            assertNotNull(afterAddLuaLookup(PaperTone.LUA_NUVENS))
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun userPreferencesViewMode_drivesOnDemandPaperLoadingAndNoteCardRenderingWithoutCorruptingPreference() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        // Garante estado limpo do DataStore entre execuções do Robolectric
        val dataStoreFile = File(context.filesDir, "datastore/user_preferences.preferences_pb")
        if (dataStoreFile.exists()) {
            dataStoreFile.delete()
        }
        val prefsRepo = UserPreferencesRepository(context)
        prefsRepo.setViewMode("list")
        assertEquals("list", prefsRepo.readPreferencesSnapshot().viewMode)

        val notes = listOf(
            sampleNote("pref1", PaperTone.AREIA_TERRACOTA, title = "Nota Terracota"),
            sampleNote("pref2", PaperTone.MINIMALIST_PRO, title = "Nota Clara")
        )
        var isEditorVisible by mutableStateOf(false)
        val totalCachedDecodes = AtomicInteger(0)
        val slotEvalCountsByRes = mutableMapOf<Int, Int>()
        var currentObservedViewMode = ""
        var latestLookup: ((PaperTone) -> Painter?)? = null

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            composeView = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        val viewMode by collectStateWhileActive(
                            flow = prefsRepo.viewMode,
                            active = !isEditorVisible,
                            initial = "list"
                        )
                        val getPaperPainter = rememberOnDemandGridPaperPainterLookup(
                            isGridMode = !isEditorVisible && viewMode == "grid",
                            notes = notes,
                            painterLoader = { resId ->
                                slotEvalCountsByRes[resId] = (slotEvalCountsByRes[resId] ?: 0) + 1
                                androidx.compose.runtime.remember(resId) {
                                    totalCachedDecodes.incrementAndGet()
                                }
                                painterResource(id = resId)
                            }
                        )
                        Column {
                            notes.forEach { note ->
                                NoteCard(
                                    note = note,
                                    mode = viewMode,
                                    paperPainter = if (viewMode == "grid") getPaperPainter(note.paperTone) else null,
                                    onClick = {}
                                )
                            }
                        }
                        SideEffect {
                            currentObservedViewMode = viewMode
                            latestLookup = getPaperPainter
                        }
                    }
                }
            }
            activity.setContentView(composeView)
            pumpMainLooperUntil { currentObservedViewMode == "list" && latestLookup != null }
            assertEquals(0, totalCachedDecodes.get())
            assertTrue(slotEvalCountsByRes.isEmpty())

            // Enquanto o editor estiver aberto, mesmo que viewMode mude para grid no repositório,
            // a MainScreen suspensa não carrega painters antecipadamente.
            isEditorVisible = true
            pumpMainLooperUntil { latestLookup != null }
            prefsRepo.setViewMode("grid")
            ShadowLooper.idleMainLooper(50, TimeUnit.MILLISECONDS)
            assertEquals(0, totalCachedDecodes.get())
            assertTrue(slotEvalCountsByRes.isEmpty())

            // Ao fechar o editor com preferência "grid", carrega sob demanda apenas papel_terracota
            isEditorVisible = false
            pumpMainLooperUntil(timeoutMs = 5_000L) {
                currentObservedViewMode == "grid" &&
                    latestLookup?.invoke(PaperTone.AREIA_TERRACOTA) != null
            }

            assertEquals(1, totalCachedDecodes.get())
            assertNull(slotEvalCountsByRes[R.drawable.papel_floral])
            assertNull(slotEvalCountsByRes[R.drawable.papel_lua])
            assertNull(slotEvalCountsByRes[R.drawable.papel_salvia])
            val finalLookup = latestLookup!!
            assertNotNull(finalLookup(PaperTone.AREIA_TERRACOTA))
            assertNull(finalLookup(PaperTone.BOTANICO_FLORAL))
            assertNull(finalLookup(PaperTone.LUA_NUVENS))
            assertNull(finalLookup(PaperTone.SALVIA_BOTANICA))
            assertEquals("grid", prefsRepo.readPreferencesSnapshot().viewMode)
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
            if (dataStoreFile.exists()) {
                dataStoreFile.delete()
            }
        }
    }
}
