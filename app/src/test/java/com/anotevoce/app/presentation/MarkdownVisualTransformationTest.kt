package com.anotevoce.app.presentation

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownVisualTransformationTest {

    @Test
    fun instances_areEqualAndSharedInstanceIsReused() {
        val shared = MarkdownVisualTransformation.SHARED
        val other = MarkdownVisualTransformation()
        assertEquals(shared, other)
        assertEquals(shared.hashCode(), other.hashCode())
        assertSame(shared, MarkdownVisualTransformation.SHARED)
    }

    @Test
    fun plainAndEmptyText_usesFastIdentityPath() {
        val vt = MarkdownVisualTransformation.SHARED

        val empty = vt.filter(AnnotatedString(""))
        assertEquals("", empty.text.text)
        assertSame(OffsetMapping.Identity, empty.offsetMapping)

        val plain = "Lista de compras: arroz, feijao e cafe 100% puro."
        val plainResult = vt.filter(AnnotatedString(plain))
        assertEquals(plain, plainResult.text.text)
        assertTrue(plainResult.text.spanStyles.isEmpty())
        assertSame(OffsetMapping.Identity, plainResult.offsetMapping)
        for (i in 0..plain.length) {
            assertEquals(i, plainResult.offsetMapping.originalToTransformed(i))
            assertEquals(i, plainResult.offsetMapping.transformedToOriginal(i))
        }
    }

    @Test
    fun unclosedOrLonelyDelimiters_keepTextIntactWithIdentityMapping() {
        val vt = MarkdownVisualTransformation.SHARED
        val samples = listOf(
            "Texto com *asterisco solto",
            "Negrito **sem fechar",
            "Sublinhado <u>aberto sem fim",
            "Riscado ~~incompleto",
            "**quebra\nde linha**"
        )
        for (sample in samples) {
            val result = vt.filter(AnnotatedString(sample))
            assertEquals(sample, result.text.text)
            assertTrue(result.text.spanStyles.isEmpty())
            assertSame(OffsetMapping.Identity, result.offsetMapping)
        }
    }

    @Test
    fun allFourFormats_applyExpectedStylesAndStripDelimiters() {
        val vt = MarkdownVisualTransformation.SHARED
        val raw = "**negrito** *italico* <u>sub</u> ~~risco~~"
        val result = vt.filter(AnnotatedString(raw))

        assertEquals("negrito italico sub risco", result.text.text)
        val spans = result.text.spanStyles
        assertEquals(4, spans.size)

        assertEquals(0, spans[0].start)
        assertEquals(7, spans[0].end)
        assertEquals(FontWeight.Bold, spans[0].item.fontWeight)

        assertEquals(8, spans[1].start)
        assertEquals(15, spans[1].end)
        assertEquals(FontStyle.Italic, spans[1].item.fontStyle)

        assertEquals(16, spans[2].start)
        assertEquals(19, spans[2].end)
        assertEquals(TextDecoration.Underline, spans[2].item.textDecoration)

        assertEquals(20, spans[3].start)
        assertEquals(25, spans[3].end)
        assertEquals(TextDecoration.LineThrough, spans[3].item.textDecoration)
    }

    @Test
    fun offsetMapping_preservesCursorAndSelectionAcrossEdits() {
        val vt = MarkdownVisualTransformation.SHARED
        val raw = "ab**cd**ef"
        val result = vt.filter(AnnotatedString(raw))

        assertEquals("abcdef", result.text.text)

        // Posições originais antes, dentro e após o trecho em negrito
        assertEquals(0, result.offsetMapping.originalToTransformed(0)) // |ab**cd**ef
        assertEquals(1, result.offsetMapping.originalToTransformed(1)) // a|b**cd**ef
        assertEquals(2, result.offsetMapping.originalToTransformed(4)) // ab**|cd**ef -> antes de 'c'
        assertEquals(3, result.offsetMapping.originalToTransformed(5)) // ab**c|d**ef -> entre 'c' e 'd'
        assertEquals(4, result.offsetMapping.originalToTransformed(8)) // ab**cd**|ef -> antes de 'e'
        assertEquals(6, result.offsetMapping.originalToTransformed(10)) // fim

        // Mapeamento inverso (clique/cursor no texto visualizado)
        assertEquals(0, result.offsetMapping.transformedToOriginal(0))
        assertEquals(1, result.offsetMapping.transformedToOriginal(1))
        assertEquals(4, result.offsetMapping.transformedToOriginal(2)) // 'c' no texto original
        assertEquals(5, result.offsetMapping.transformedToOriginal(3)) // 'd' no texto original
        assertEquals(8, result.offsetMapping.transformedToOriginal(4)) // 'e' no texto original
        assertEquals(9, result.offsetMapping.transformedToOriginal(5)) // 'f' no texto original
        assertEquals(10, result.offsetMapping.transformedToOriginal(6))

        // Simula inserção no meio de conteúdo formatado ("ab**cXd**ef")
        val cursorInTransformed = 3 // entre 'c' e 'd'
        val origInsertPos = result.offsetMapping.transformedToOriginal(cursorInTransformed)
        val afterInsert = raw.substring(0, origInsertPos) + "X" + raw.substring(origInsertPos)
        assertEquals("ab**cXd**ef", afterInsert)
        val afterInsertTransformed = vt.filter(AnnotatedString(afterInsert))
        assertEquals("abcXdef", afterInsertTransformed.text.text)

        // Simula exclusão de um caractere de conteúdo formatado ('d')
        val afterDelete = raw.removeRange(5, 6)
        assertEquals("ab**c**ef", afterDelete)
        val afterDeleteTransformed = vt.filter(AnnotatedString(afterDelete))
        assertEquals("abcef", afterDeleteTransformed.text.text)
    }

    @Test
    fun longMultilineContent_handlesMultipleDelimitersAndSafeBounds() {
        val vt = MarkdownVisualTransformation.SHARED
        val longRaw = buildString {
            repeat(250) { idx ->
                append("Linha $idx com **negrito $idx**, *italico*, <u>sub</u> e ~~risco~~ e texto normal.\n")
            }
        }
        val expectedTransformed = buildString {
            repeat(250) { idx ->
                append("Linha $idx com negrito $idx, italico, sub e risco e texto normal.\n")
            }
        }

        val result = vt.filter(AnnotatedString(longRaw))
        assertEquals(expectedTransformed, result.text.text)
        assertEquals(1000, result.text.spanStyles.size)

        var prevTransformed = 0
        for (i in 0..longRaw.length) {
            val mapped = result.offsetMapping.originalToTransformed(i)
            assertTrue(mapped in 0..result.text.length)
            assertTrue("Mapeamento deve ser monotônico", mapped >= prevTransformed)
            prevTransformed = mapped
        }
        var prevOrig = 0
        for (j in 0..result.text.length) {
            val mapped = result.offsetMapping.transformedToOriginal(j)
            assertTrue(mapped in 0..longRaw.length)
            assertTrue("Mapeamento inverso deve ser monotônico", mapped >= prevOrig)
            prevOrig = mapped
        }
    }
}
