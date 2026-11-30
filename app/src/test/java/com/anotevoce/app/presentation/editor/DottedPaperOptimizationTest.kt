package com.anotevoce.app.presentation.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.dp
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.presentation.DOTTED_PAPER_DOT_RADIUS_PX
import com.anotevoce.app.presentation.DOTTED_PAPER_MIN_Y_DP
import com.anotevoce.app.presentation.DOTTED_PAPER_START_X_DP
import com.anotevoce.app.presentation.DOTTED_PAPER_START_Y_DP
import com.anotevoce.app.presentation.DOTTED_PAPER_STEP_DP
import com.anotevoce.app.presentation.DottedPaperBackground
import com.anotevoce.app.presentation.DottedPaperGridCache
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DottedPaperOptimizationTest {

    private fun referenceDotPositions(
        widthPx: Float,
        heightPx: Float,
        density: Float,
        scrollValue: Int
    ): List<Pair<Float, Float>> {
        val result = mutableListOf<Pair<Float, Float>>()
        val stepPx = 28f * density
        val offset = scrollValue.toFloat() % stepPx
        var y = 130f * density - offset
        val minY = 60f * density
        val startX = 20f * density
        while (y < heightPx) {
            if (y >= minY) {
                var x = startX
                while (x < widthPx) {
                    result.add(x to y)
                    x += stepPx
                }
            }
            y += stepPx
        }
        return result
    }

    private fun cachedDotPositions(
        cache: DottedPaperGridCache,
        scrollValue: Int
    ): List<Pair<Float, Float>> {
        val offset = scrollValue.toFloat() % cache.stepPx
        val floatCount = cache.countVisibleFloats(offset)
        val result = ArrayList<Pair<Float, Float>>(floatCount / 2)
        var i = 0
        while (i < floatCount) {
            result.add(cache.points[i] to (cache.points[i + 1] - offset))
            i += 2
        }
        return result
    }

    @Test
    fun gridCache_matchesReferenceCoordinatesAcrossSizesDensitiesAndScrollOffsets() {
        val densities = listOf(1.0f, 1.5f, 2.0f, 2.625f, 2.75f, 3.0f, 4.0f)
        val viewports = listOf(
            0f to 0f,
            100f to 150f,
            360f to 640f,
            412f to 915f,
            800f to 1280f
        )
        val scrollValues = listOf(0, 1, 7, 27, 56, 73, 140, 513, 2400)

        for (density in densities) {
            for ((widthDp, heightDp) in viewports) {
                val widthPx = widthDp * density
                val heightPx = heightDp * density
                val cache = DottedPaperGridCache.build(widthPx, heightPx, density)

                assertEquals(DOTTED_PAPER_STEP_DP * density, cache.stepPx, 1e-4f)
                assertEquals(DOTTED_PAPER_MIN_Y_DP * density, cache.minYPx, 1e-4f)
                assertEquals(DOTTED_PAPER_START_Y_DP * density, cache.baseStartYPx, 1e-4f)

                for (scroll in scrollValues) {
                    val expected = referenceDotPositions(widthPx, heightPx, density, scroll)
                    val actual = cachedDotPositions(cache, scroll)
                    assertEquals(
                        "Mismatch count for density=$density size=${widthPx}x$heightPx scroll=$scroll",
                        expected.size,
                        actual.size
                    )
                    for (idx in expected.indices) {
                        assertEquals(expected[idx].first, actual[idx].first, 1e-3f)
                        assertEquals(expected[idx].second, actual[idx].second, 1e-3f)
                    }
                }
            }
        }
    }

    @Test
    fun gridCache_preservesContinuous28dpSpacingBetweenAdjacentDotsAndScrollWraps() {
        val density = 2.625f
        val cache = DottedPaperGridCache.build(widthPx = 412f * density, heightPx = 915f * density, density = density)
        val stepPx = 28f * density

        val atZero = cachedDotPositions(cache, 0)
        val atAlmostStep = cachedDotPositions(cache, 73) // 73f < 73.5f
        val atWrapped = cachedDotPositions(cache, 74) // 74f % 73.5f == 0.5f

        assertTrue(atZero.isNotEmpty())
        assertTrue(cache.columns >= 14)

        // Espaçamento horizontal constante de 28dp
        for (col in 1 until cache.columns) {
            assertEquals(stepPx, atZero[col].first - atZero[col - 1].first, 1e-3f)
        }
        // Espaçamento vertical constante de 28dp
        assertEquals(stepPx, atZero[cache.columns].second - atZero[0].second, 1e-3f)

        // Alinhamento contínuo ao cruzar o módulo do passo de 28dp
        assertEquals(atZero[0].first, atAlmostStep[0].first, 1e-3f)
        assertEquals(atZero[0].first, atWrapped[0].first, 1e-3f)
        assertEquals(atZero[0].second - 73f, atAlmostStep[0].second, 1e-3f)
        assertEquals(atZero[0].second - (74f % stepPx), atWrapped[0].second, 1e-3f)
    }

    @Test
    fun dottedPaperBackground_scrollAndColorChangesDoNotRebuildCache_andResizeRebuildsOnce() {
        val cacheBuilds = AtomicInteger(0)
        val drawCalls = AtomicInteger(0)
        var lastFloatCount = 0
        var lastOffsetPx = -1f

        val scrollState = ScrollState(initial = 0)
        var patternColor by mutableStateOf(Color(0x35000000))
        var boxWidthDp by mutableStateOf(360)
        var boxHeightDp by mutableStateOf(640)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            val view = ComposeView(activity).apply {
                setContent {
                    MaterialTheme {
                        Box(modifier = Modifier.size(boxWidthDp.dp, boxHeightDp.dp)) {
                            DottedPaperBackground(
                                linePatternColor = patternColor,
                                scrollState = scrollState,
                                modifier = Modifier.size(boxWidthDp.dp, boxHeightDp.dp),
                                onCacheBuilt = { cacheBuilds.incrementAndGet() },
                                onDrawBatch = { floatCount, offsetPx ->
                                    drawCalls.incrementAndGet()
                                    lastFloatCount = floatCount
                                    lastOffsetPx = offsetPx
                                }
                            )
                        }
                    }
                }
            }
            composeView = view
            activity.setContentView(view)

            fun pumpLayoutAndDraw(wDp: Int = boxWidthDp, hDp: Int = boxHeightDp) {
                androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
                ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS)
                val density = activity.resources.displayMetrics.density
                val wPx = (wDp * density).toInt()
                val hPx = (hDp * density).toInt()
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY)
                )
                view.layout(0, 0, wPx, hPx)
                val bitmap = Bitmap.createBitmap(wPx.coerceAtLeast(1), hPx.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                view.draw(canvas)
                ShadowLooper.idleMainLooper(16, java.util.concurrent.TimeUnit.MILLISECONDS)
            }

            pumpLayoutAndDraw()
            assertEquals(1, cacheBuilds.get())
            assertTrue(drawCalls.get() >= 1)
            assertTrue(lastFloatCount > 0)
            assertEquals(0, lastFloatCount % 2)
            assertEquals(0f, lastOffsetPx, 1e-4f)

            val buildsBeforeScrollAndTint = cacheBuilds.get()
            val drawsBeforeScroll = drawCalls.get()

            // Simula rolagem contínua: NÃO deve reconstruir o cache de pontos
            runBlocking {
                scrollState.scrollTo(15)
            }
            pumpLayoutAndDraw()
            runBlocking {
                scrollState.scrollTo(40)
            }
            pumpLayoutAndDraw()
            runBlocking {
                scrollState.scrollTo(115)
            }
            pumpLayoutAndDraw()
            assertEquals(buildsBeforeScrollAndTint, cacheBuilds.get())
            assertTrue(drawCalls.get() > drawsBeforeScroll)
            assertTrue(lastOffsetPx > 0f)

            // Troca de tom claro -> escuro altera apenas a cor do Paint sem reconstruir o cache geométrico
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                patternColor = Color(0x45FFFFFF)
            }
            pumpLayoutAndDraw()
            assertEquals(buildsBeforeScrollAndTint, cacheBuilds.get())

            // Redimensionamento de tela/janela invalida o drawWithCache e reconstrói para o novo tamanho
            androidx.compose.runtime.snapshots.Snapshot.withMutableSnapshot {
                boxWidthDp = 500
                boxHeightDp = 760
            }
            view.requestLayout()
            val resizeDeadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < resizeDeadline && cacheBuilds.get() < buildsBeforeScrollAndTint + 1) {
                pumpLayoutAndDraw(500, 760)
                if (cacheBuilds.get() >= buildsBeforeScrollAndTint + 1) break
                Thread.sleep(10L)
            }
            assertEquals(buildsBeforeScrollAndTint + 1, cacheBuilds.get())
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.idleMainLooper()
        }
    }

    @Test
    fun otherPaperTonesPatternsAndDotDiameterRemainUnchanged() {
        assertEquals(9, PaperTone.entries.size)
        assertEquals(3, PaperPattern.entries.size)
        assertEquals(listOf(PaperPattern.LINHAS, PaperPattern.SEM_LINHAS, PaperPattern.PONTILHADO), PaperPattern.entries)
        assertEquals(3, FontSize.entries.size)

        // Diâmetro do ponto preservado em 4.4f px (raio = 2.2f px) com pontas arredondadas e anti-alias
        val expectedDiameter = DOTTED_PAPER_DOT_RADIUS_PX * 2f
        assertEquals(4.4f, expectedDiameter, 1e-5f)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = expectedDiameter
            strokeCap = Paint.Cap.ROUND
            color = Color(0x35000000).toArgb()
        }
        assertTrue(paint.isAntiAlias)
        assertEquals(Paint.Cap.ROUND, paint.strokeCap)
        assertEquals(4.4f, paint.strokeWidth, 1e-5f)
        assertEquals(0x35000000, paint.color)
        assertEquals(20f, DOTTED_PAPER_START_X_DP, 1e-5f)
        assertEquals(130f, DOTTED_PAPER_START_Y_DP, 1e-5f)
    }
}
