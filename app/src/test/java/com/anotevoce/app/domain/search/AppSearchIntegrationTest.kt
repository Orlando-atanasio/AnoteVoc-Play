package com.anotevoce.app.domain.search

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.repository.NotesRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppSearchIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: NotesRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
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
    fun repositoryAndAppSearch_globalNoteSearchExcludesTrashedAndDraftsAndResolvesOriginFolders() = runBlocking {
        val workFolderId = repository.createFolder("Trabalho & Projetos").getOrThrow()
        val homeFolderId = repository.createFolder("Casa").getOrThrow()
        val deletedFolderId = repository.createFolder("Arquivo Morto").getOrThrow()

        val baseTime = 1_700_000_000_000L

        // Nota fixada mais antiga em "Trabalho & Projetos"
        val oldPinnedId = "note_old_pinned"
        repository.saveNote(
            Note(
                id = oldPinnedId,
                folderId = workFolderId,
                title = "**Planejamento** Anual",
                content = "Revisar **con**strução do cronograma",
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = true,
                createdAt = baseTime,
                updatedAt = baseTime + 100L,
                deletedAt = null,
                deletedWithFolder = false
            )
        )

        // Nota não fixada mais recente sem pasta ("Todas no meu phone")
        val recentUnpinnedId = "note_recent_unpinned"
        repository.saveNote(
            Note(
                id = recentUnpinnedId,
                folderId = null,
                title = "Anotação avulsa",
                content = "Construção da garagem e orçamento",
                paperTone = PaperTone.TECH_DARK,
                paperPattern = PaperPattern.SEM_LINHAS,
                fontSize = FontSize.MEDIO,
                isPinned = false,
                createdAt = baseTime + 200L,
                updatedAt = baseTime + 500L,
                deletedAt = null,
                deletedWithFolder = false
            )
        )

        // Nota em pasta que será apagada (deve ir para a lixeira e ficar fora da busca)
        val trashedNoteId = "note_trashed_with_folder"
        repository.saveNote(
            Note(
                id = trashedNoteId,
                folderId = deletedFolderId,
                title = "Construção antiga",
                content = "Deve ficar fora da busca",
                paperTone = PaperTone.ARCTIC_FRESH,
                paperPattern = PaperPattern.PONTILHADO,
                fontSize = FontSize.GRANDE,
                isPinned = false,
                createdAt = baseTime + 300L,
                updatedAt = baseTime + 900L,
                deletedAt = null,
                deletedWithFolder = false
            )
        )

        // Nota em pasta Casa que não corresponde à busca
        repository.saveNote(
            Note(
                id = "note_unrelated",
                folderId = homeFolderId,
                title = "Lista de mercado",
                content = "Frutas e café",
                paperTone = PaperTone.TROPICAL_VIBES,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                createdAt = baseTime + 400L,
                updatedAt = baseTime + 400L,
                deletedAt = null,
                deletedWithFolder = false
            )
        )

        repository.deleteFolderAndContent(deletedFolderId)

        // Rascunho de recuperação pendente nunca deve aparecer na busca de notas ativas
        repository.saveDraftCheckpoint(
            DraftCheckpoint(
                draftId = "draft_only",
                sessionId = "session-1",
                targetNoteId = null,
                isNewNote = true,
                title = "Construção em rascunho",
                content = "Rascunho não salvo",
                folderId = workFolderId,
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                initialFolderId = workFolderId,
                fallbackSourceFolderId = null,
                initialPaperTone = PaperTone.MINIMALIST_PRO,
                initialPaperPattern = PaperPattern.LINHAS,
                initialFontSize = FontSize.NORMAL,
                baseNoteUpdatedAt = null,
                noteCreatedAt = baseTime + 1_000L,
                checkpointRevision = 1L,
                createdAt = baseTime + 1_000L,
                updatedAt = baseTime + 1_000L
            )
        ).getOrThrow()

        val allActiveNotes = repository.getAllActiveNotes().first()
        val activeFolders = repository.getActiveFolders().first()
        val foldersById = activeFolders.associateBy { it.id }

        // Constrói o índice como a MainScreen faz e pesquisa trecho parcial sem acento
        val index = AppSearch.buildNoteSearchIndex(allActiveNotes)
        val results = AppSearch.searchIndexedNotes(index, "stru")

        // Deve encontrar globalmente as duas notas ativas, ordenadas por updatedAt DESC (não por isPinned)
        assertEquals(listOf(recentUnpinnedId, oldPinnedId), results.map { it.id })
        assertFalse(results.any { it.id == trashedNoteId })
        assertFalse(results.any { it.id == "draft_only" })

        // Pasta de origem resolvida corretamente para cada resultado
        assertEquals(
            "Todas no meu phone",
            AppSearch.resolveOriginFolderName(results[0].folderId, foldersById)
        )
        assertEquals(
            "Trabalho & Projetos",
            AppSearch.resolveOriginFolderName(results[1].folderId, foldersById)
        )
        assertEquals(
            "Pasta indisponível",
            AppSearch.resolveOriginFolderName(deletedFolderId, foldersById)
        )
    }

    @Test
    fun repositoryAndAppSearch_folderSearchExcludesDeletedAndPreservesLocalizedOrder() = runBlocking {
        repository.createFolder("Zeladoria").getOrThrow()
        repository.createFolder("Água & Luz").getOrThrow()
        val deletedId = repository.createFolder("Água Antiga").getOrThrow()
        repository.createFolder("Agenda de Trabalho").getOrThrow()
        repository.deleteFolderAndContent(deletedId)

        val activeFolders = repository.getActiveFolders().first()
        val filtered = AppSearch.searchActiveFolders(activeFolders, "ag")

        assertEquals(listOf("Agenda de Trabalho", "Água & Luz"), filtered.map { it.name })
        assertTrue(filtered.none { it.id == deletedId })
    }
}
