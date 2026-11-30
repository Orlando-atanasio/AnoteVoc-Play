package com.anotevoce.app.domain.search

import com.anotevoce.app.domain.model.Folder
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.repository.NotesRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppSearchTest {

    private val baseTime = 1_700_000_000_000L

    private fun makeNote(
        id: String,
        title: String = "",
        content: String = "",
        folderId: String? = null,
        isPinned: Boolean = false,
        updatedAt: Long = baseTime,
        deletedAt: Long? = null,
        deletedWithFolder: Boolean = false
    ): Note = Note(
        id = id,
        folderId = folderId,
        title = title,
        content = content,
        paperTone = PaperTone.MINIMALIST_PRO,
        paperPattern = PaperPattern.LINHAS,
        fontSize = FontSize.NORMAL,
        isPinned = isPinned,
        createdAt = baseTime,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        deletedWithFolder = deletedWithFolder
    )

    private fun makeFolder(
        id: String,
        name: String,
        normalizedName: String = NotesRepository.normalizeText(name),
        deletedAt: Long? = null
    ): Folder = Folder(
        id = id,
        name = name,
        normalizedName = normalizedName,
        createdAt = baseTime,
        updatedAt = baseTime,
        deletedAt = deletedAt
    )

    // ==================== BUSCA DE NOTAS ====================

    @Test
    fun noteSearch_matchesTitleAndContentAcrossFoldersGlobally() {
        val nTitle = makeNote("n1", title = "Lista de Mercado", content = "Itens da semana", folderId = "f1", updatedAt = 200L)
        val nContent = makeNote("n2", title = "Lembrete", content = "Passar no mercado amanhã", folderId = "f2", updatedAt = 300L)
        val nNoFolder = makeNote("n3", title = "Avulsa", content = "Feira livre e mercado", folderId = null, updatedAt = 100L)
        val nOther = makeNote("n4", title = "Trabalho", content = "Reunião de projeto", folderId = "f1", updatedAt = 400L)

        val results = AppSearch.searchActiveNotes(listOf(nTitle, nContent, nNoFolder, nOther), "mercado")
        assertEquals(listOf("n2", "n1", "n3"), results.map { it.id })
    }

    @Test
    fun noteSearch_ignoresCaseAndAccents() {
        val note1 = makeNote("n1", title = "AÇÃO de GRAÇAS", content = "Organização e bênção")
        val note2 = makeNote("n2", title = "Pão Francês", content = "Café com açúcar e limão")

        assertEquals(listOf("n1"), AppSearch.searchActiveNotes(listOf(note1, note2), "acao bencao").map { it.id })
        assertEquals(listOf("n2"), AppSearch.searchActiveNotes(listOf(note1, note2), "PAO ACUCAR").map { it.id })
    }

    @Test
    fun noteSearch_matchesPartialSubstringsInsideWords() {
        val note = makeNote("n1", title = "Obra", content = "Projeto de construção civil")
        val other = makeNote("n2", title = "Receita", content = "Bolo de cenoura")

        val results = AppSearch.searchActiveNotes(listOf(note, other), "stru")
        assertEquals(listOf("n1"), results.map { it.id })
    }

    @Test
    fun noteSearch_requiresAllNonContiguousTermsInAnyOrder() {
        val match = makeNote("n1", title = "Compras", content = "Leite integral, café moído e pão francês")
        val partial = makeNote("n2", title = "Compras", content = "Somente leite integral")

        val results = AppSearch.searchActiveNotes(listOf(match, partial), "frances leite")
        assertEquals(listOf("n1"), results.map { it.id })
    }

    @Test
    fun noteSearch_matchesTermsDistributedBetweenTitleAndContent() {
        val note = makeNote("n1", title = "Reunião Trimestral", content = "Aprovar orçamento da equipe")
        val onlyTitle = makeNote("n2", title = "Reunião Trimestral", content = "Pauta de férias")

        val results = AppSearch.searchActiveNotes(listOf(note, onlyTitle), "orcamento reuniao")
        assertEquals(listOf("n1"), results.map { it.id })
    }

    @Test
    fun noteSearch_excludesDeletedNotes() {
        val active = makeNote("n1", title = "Viagem", content = "Passagens compradas", updatedAt = 100L)
        val trashed = makeNote("n2", title = "Viagem antiga", content = "Passagens antigas", updatedAt = 500L, deletedAt = 600L)
        val trashedWithFolder = makeNote(
            "n3",
            title = "Viagem pasta apagada",
            content = "Passagens da pasta",
            folderId = "f_del",
            updatedAt = 700L,
            deletedAt = 800L,
            deletedWithFolder = true
        )

        val results = AppSearch.searchActiveNotes(listOf(active, trashed, trashedWithFolder), "passagens")
        assertEquals(listOf("n1"), results.map { it.id })
    }

    @Test
    fun noteSearch_ordersExclusivelyByUpdatedAtDescendingIgnoringPinned() {
        val oldPinned = makeNote("n_old_pin", title = "Projeto Alpha", isPinned = true, updatedAt = 100L)
        val recentUnpinned = makeNote("n_recent", title = "Projeto Beta", isPinned = false, updatedAt = 900L)
        val midUnpinned = makeNote("n_mid", title = "Projeto Gama", isPinned = false, updatedAt = 500L)
        val newerPinned = makeNote("n_new_pin", title = "Projeto Delta", isPinned = true, updatedAt = 1200L)

        val results = AppSearch.searchActiveNotes(
            listOf(oldPinned, recentUnpinned, midUnpinned, newerPinned),
            "projeto"
        )
        assertEquals(
            listOf("n_new_pin", "n_recent", "n_mid", "n_old_pin"),
            results.map { it.id }
        )
    }

    @Test
    fun noteSearch_handlesFormattedContentWithoutMutatingStoredContentOrMatchingTags() {
        val formattedNote = makeNote(
            id = "n1",
            title = "**<u>Reunião</u>**",
            content = "**con**strução de ~~plano~~ *estratégico*\n[ ] Comprar café\n[x] Enviar relatório\n- [x] Revisar atas"
        )
        val originalContent = formattedNote.content

        // Encontra palavra mesmo com formatação parcial no meio da palavra
        assertEquals(listOf("n1"), AppSearch.searchActiveNotes(listOf(formattedNote), "construcao").map { it.id })
        // Encontra termos formatados com sublinhado, riscado, itálico e checklist
        assertEquals(
            listOf("n1"),
            AppSearch.searchActiveNotes(listOf(formattedNote), "reuniao plano estrategico relatorio atas").map { it.id }
        )
        // Marcadores internos <u> e [x] não devem gerar falso positivo ao buscar 'u' ou 'x'
        val cleanTagTest = makeNote("n2", title = "Nota", content = "<u>Casa</u>\n[x] Feito")
        assertTrue(AppSearch.searchActiveNotes(listOf(cleanTagTest), "u").isEmpty())
        assertTrue(AppSearch.searchActiveNotes(listOf(cleanTagTest), "x").isEmpty())
        assertEquals(listOf("n2"), AppSearch.searchActiveNotes(listOf(cleanTagTest), "casa feito").map { it.id })

        // Conteúdo armazenado permanece intacto
        assertEquals(originalContent, formattedNote.content)
        assertFalse(formattedNote.content.isEmpty())
    }

    // ==================== BUSCA DE PASTAS ====================

    @Test
    fun folderSearch_ignoresCaseAndAccentsAndMatchesPartialAndMultipleTerms() {
        val folders = listOf(
            makeFolder("f1", "Administração Financeira"),
            makeFolder("f2", "Construção Civil 2026"),
            makeFolder("f3", "Estudos de Música"),
            makeFolder("f4", "Viagens e Passeios")
        )

        assertEquals(listOf("f1"), AppSearch.searchActiveFolders(folders, "FINAN ADMIN").map { it.id })
        assertEquals(listOf("f2"), AppSearch.searchActiveFolders(folders, "2026 stru").map { it.id })
        assertEquals(listOf("f3"), AppSearch.searchActiveFolders(folders, "musica").map { it.id })
    }

    @Test
    fun folderSearch_excludesDeletedAndPreservesAlphabeticalOrder() {
        // Lista já na ordenação alfabética estabelecida pelo Room (COLLATE LOCALIZED ASC)
        val folders = listOf(
            makeFolder("f1", "Água e Energia"),
            makeFolder("f2", "Casa Apagada", deletedAt = 999L),
            makeFolder("f3", "Casa Nova"),
            makeFolder("f4", "Projetos de Casa"),
            makeFolder("f5", "Zeladoria da Casa")
        )

        val results = AppSearch.searchActiveFolders(folders, "casa")
        assertEquals(listOf("f3", "f4", "f5"), results.map { it.id })
    }

    @Test
    fun folderSearch_usesNormalizedNameAndFallsBackSafelyIfBlank() {
        val withNormalized = makeFolder("f1", "Relatórios Médicos", normalizedName = "relatorios medicos")
        val withoutNormalized = makeFolder("f2", "Relatórios Jurídicos", normalizedName = "")

        val results = AppSearch.searchActiveFolders(listOf(withNormalized, withoutNormalized), "relatorios")
        assertEquals(listOf("f1", "f2"), results.map { it.id })
    }

    // ==================== CACHE / ÍNDICE DE BUSCA ====================

    @Test
    fun noteSearchIndex_reusesUnchangedEntriesAndInvalidatesUpdatedOrTrashedNotes() {
        val unchanged = makeNote("n1", title = "Nota Fixa", content = "Conteúdo original", updatedAt = 100L)
        val willEdit = makeNote("n2", title = "Nota Antiga", content = "Texto antigo", updatedAt = 200L)
        val willTrash = makeNote("n3", title = "Vai apagar", content = "Mercado", updatedAt = 300L)

        val firstIndex = AppSearch.buildNoteSearchIndex(listOf(unchanged, willEdit, willTrash))
        val firstUnchangedEntry = firstIndex.cacheById.getValue("n1")

        val editedNote = willEdit.copy(content = "Texto atualizado com orçamento", updatedAt = 400L)
        val trashedNote = willTrash.copy(deletedAt = 500L)

        val secondIndex = AppSearch.buildNoteSearchIndex(
            notes = listOf(unchanged, editedNote, trashedNote),
            previousCache = firstIndex.cacheById
        )

        // Entrada inalterada deve reutilizar exatamente a mesma instância em cache
        assertTrue(firstUnchangedEntry === secondIndex.cacheById["n1"])
        // Nota apagada deve ser removida do índice
        assertFalse(secondIndex.cacheById.containsKey("n3"))
        // Nota editada deve ser reindexada com o novo conteúdo
        assertEquals(listOf("n2"), AppSearch.searchIndexedNotes(secondIndex, "orcamento").map { it.id })
        assertTrue(AppSearch.searchIndexedNotes(secondIndex, "antigo").isEmpty())
    }

    // ==================== PASTA DE ORIGEM E SELEÇÃO SEGURA ====================

    @Test
    fun resolveOriginFolderName_handlesCustomNullAndUnavailableFolders() {
        val activeFoldersById = mapOf(
            "f1" to makeFolder("f1", "Trabalho"),
            "f2" to makeFolder("f2", "Estudos")
        )

        assertEquals("Trabalho", AppSearch.resolveOriginFolderName("f1", activeFoldersById))
        assertEquals("Todas no meu phone", AppSearch.resolveOriginFolderName(null, activeFoldersById))
        assertEquals("Pasta indisponível", AppSearch.resolveOriginFolderName("f_missing", activeFoldersById))
    }

    @Test
    fun filterVisibleSelection_excludesIdsNotVisibleInFilteredResults() {
        val visible1 = makeNote("n1", title = "Visível 1")
        val visible2 = makeNote("n2", title = "Visível 2")

        val filtered = AppSearch.filterVisibleSelection(
            selectedIds = listOf("n1", "n_hidden_by_search", "n2", "n_other_folder"),
            visibleNotes = listOf(visible1, visible2)
        )

        assertEquals(listOf("n1", "n2"), filtered)
    }
}
