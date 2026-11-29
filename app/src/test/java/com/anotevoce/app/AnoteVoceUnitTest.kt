package com.anotevoce.app

import com.anotevoce.app.backup.BackupManager
import com.anotevoce.app.backup.BackupSnapshot
import com.anotevoce.app.domain.model.Folder
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.presentation.MarkdownVisualTransformation
import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnoteVoceUnitTest {

    @Test
    fun paperTonesAndPatterns_haveExpectedDefaultsAndEntries() {
        assertEquals(9, PaperTone.entries.size)
        assertEquals(PaperTone.TECH_DARK, PaperTone.fromId("TECH_DARK"))
        assertEquals(PaperTone.MINIMALIST_PRO, PaperTone.fromId("DESCONHECIDO"))

        assertEquals(3, PaperPattern.entries.size)
        assertEquals(PaperPattern.PONTILHADO, PaperPattern.fromId("PONTILHADO"))
        assertEquals(PaperPattern.LINHAS, PaperPattern.fromId("INVALIDO"))

        assertEquals(FontSize.MEDIO, FontSize.next(FontSize.NORMAL))
        assertEquals(FontSize.GRANDE, FontSize.next(FontSize.MEDIO))
        assertEquals(FontSize.NORMAL, FontSize.next(FontSize.GRANDE))
    }

    @Test
    fun note_displayTitleAndSnippet_fallbackCorrectly() {
        val now = 1_700_000_000_000L
        val untitledNote = Note(
            id = "n1",
            folderId = "f1",
            title = "",
            content = "Primeira linha\nSegunda linha",
            paperTone = PaperTone.TECH_DARK,
            paperPattern = PaperPattern.LINHAS,
            fontSize = FontSize.NORMAL,
            isPinned = false,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            deletedWithFolder = false
        )
        assertEquals("Primeira linha", untitledNote.displayTitle)
        assertEquals("Segunda linha", untitledNote.displaySnippet)

        val titledNote = untitledNote.copy(title = "Compras")
        assertEquals("Compras", titledNote.displayTitle)
        assertEquals("Primeira linha\nSegunda linha", titledNote.displaySnippet)
    }

    @Test
    fun folderNoteCounts_computesTotalAndPerFolderAccurately() {
        val now = 1_700_000_000_000L
        val notes = listOf(
            Note("n1", "f1", "A", "1", PaperTone.MINIMALIST_PRO, PaperPattern.LINHAS, FontSize.NORMAL, false, now, now, null, false),
            Note("n2", "f1", "B", "2", PaperTone.TECH_DARK, PaperPattern.PONTILHADO, FontSize.NORMAL, false, now, now, null, false),
            Note("n3", "f2", "C", "3", PaperTone.ELEGANCE_NOIR, PaperPattern.SEM_LINHAS, FontSize.GRANDE, true, now, now, null, false),
            Note("n4", null, "D", "4", PaperTone.ARCTIC_FRESH, PaperPattern.LINHAS, FontSize.NORMAL, false, now, now, null, false)
        )

        val counts = notes.groupingBy { it.folderId }.eachCount()
        assertEquals(4, notes.size)
        assertEquals(2, counts["f1"] ?: 0)
        assertEquals(1, counts["f2"] ?: 0)
        assertEquals(0, counts["f3"] ?: 0)
    }

    @Test
    fun backupManager_encryptDecryptAndParseRoundTrip() {
        val now = 1_700_000_000_000L
        val folder = Folder("f1", "Trabalho", "trabalho", now, now, null)
        val note = Note(
            id = "n1",
            folderId = "f1",
            title = "Reunião",
            content = "**Importante** ~~antigo~~",
            paperTone = PaperTone.TECH_DARK,
            paperPattern = PaperPattern.PONTILHADO,
            fontSize = FontSize.MEDIO,
            isPinned = true,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            deletedWithFolder = false
        )
        val snapshot = BackupSnapshot(
            notes = listOf(note),
            folders = listOf(folder),
            theme = "day",
            viewMode = "grid",
            defaultPaper = PaperTone.MINIMALIST_PRO.id,
            fontSize = FontSize.NORMAL.id
        )

        val json = BackupManager.createJsonSnapshot(snapshot)
        assertTrue(json.contains("\"product\":\"AnoteVocê\""))

        val encrypted = BackupManager.encryptPayload(json, "SenhaForte123")
        assertTrue(encrypted.contains("\"encrypted\":true"))

        val decrypted = BackupManager.decryptPayload(encrypted, "SenhaForte123")
        val restored = BackupManager.parseJsonSnapshot(decrypted)

        assertEquals(1, restored.folders.size)
        assertEquals("Trabalho", restored.folders[0].name)
        assertEquals(1, restored.notes.size)
        assertEquals("Reunião", restored.notes[0].title)
        assertEquals(PaperTone.TECH_DARK, restored.notes[0].paperTone)
        assertEquals(PaperPattern.PONTILHADO, restored.notes[0].paperPattern)
        assertEquals("grid", restored.viewMode)
        assertNotNull(restored.notes[0].content)
    }

    @Test
    fun note_displayTitleAndSnippet_cleansMarkdownAndChecklist() {
        val now = 1_700_000_000_000L
        val note = Note(
            id = "n1",
            folderId = null,
            title = "**Título em Negrito**",
            content = "Subtítulo com ~~riscado~~ e <u>sublinhado</u>\n[ ] Primeiro item\n[x] Segundo item",
            paperTone = PaperTone.MINIMALIST_PRO,
            paperPattern = PaperPattern.LINHAS,
            fontSize = FontSize.NORMAL,
            isPinned = false,
            createdAt = now,
            updatedAt = now,
            deletedAt = null,
            deletedWithFolder = false
        )
        assertEquals("Título em Negrito", note.displayTitle)
        assertTrue(note.displaySnippet.contains("Subtítulo com riscado e sublinhado"))
        assertTrue(note.displaySnippet.contains("☐ Primeiro item"))
        assertTrue(note.displaySnippet.contains("☑ Segundo item"))
    }

    @Test
    fun markdownVisualTransformation_hidesDelimitersAndMapsOffsetsSafely() {
        val vt = MarkdownVisualTransformation()
        val raw = "Ola **mundo** e *italico* com <u>sub</u> e ~~risco~~!"
        val transformed = vt.filter(AnnotatedString(raw))

        assertEquals("Ola mundo e italico com sub e risco!", transformed.text.text)

        for (i in 0..raw.length) {
            val tIdx = transformed.offsetMapping.originalToTransformed(i)
            assertTrue("originalToTransformed($i) out of bounds: $tIdx", tIdx in 0..transformed.text.length)
        }
        for (j in 0..transformed.text.length) {
            val oIdx = transformed.offsetMapping.transformedToOriginal(j)
            assertTrue("transformedToOriginal($j) out of bounds: $oIdx", oIdx in 0..raw.length)
        }
    }
}
