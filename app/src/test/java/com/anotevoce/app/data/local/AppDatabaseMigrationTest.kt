package com.anotevoce.app.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.data.local.entity.FolderEntity
import com.anotevoce.app.data.local.entity.NoteEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppDatabaseMigrationTest {

    private lateinit var context: Context
    private lateinit var dbFile: File
    private var roomDb: AppDatabase? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        dbFile = File(context.cacheDir, "test_anotevoce_${System.nanoTime()}.db")
        if (dbFile.exists()) dbFile.delete()
    }

    @After
    fun tearDown() {
        roomDb?.close()
        if (dbFile.exists()) dbFile.delete()
    }

    @Test
    fun migrate_2_to_3_preservesAllFoldersNotesAndRelationshipsAndCreatesIndices() = runBlocking {
        seedDatabaseAtVersion(version = 2, includeLegacyNoteFts = false)

        val db = openRoomDatabaseAtLatestVersion()
        val folders = db.folderDao().getAllFoldersList().associateBy { it.id }
        val notes = db.noteDao().getAllNotesList().associateBy { it.id }

        assertEquals(2, folders.size)
        val activeFolder = folders["folder-active"]!!
        assertEquals("Trabalho", activeFolder.name)
        assertEquals("trabalho", activeFolder.normalizedName)
        assertEquals(1_700_000_001_000L, activeFolder.createdAt)
        assertEquals(1_700_000_002_000L, activeFolder.updatedAt)
        assertNull(activeFolder.deletedAt)

        val deletedFolder = folders["folder-deleted"]!!
        assertEquals("Arquivo", deletedFolder.name)
        assertEquals(1_700_000_050_000L, deletedFolder.deletedAt)

        assertEquals(3, notes.size)
        val pinnedNote = notes["note-pinned"]!!
        assertEquals("folder-active", pinnedNote.folderId)
        assertEquals("Planejamento", pinnedNote.title)
        assertEquals("Conteúdo preservado **100%**", pinnedNote.content)
        assertEquals("TECH_DARK", pinnedNote.paperTone)
        assertEquals("PONTILHADO", pinnedNote.paperPattern)
        assertEquals("medio", pinnedNote.fontSize)
        assertTrue(pinnedNote.isPinned)
        assertEquals(1_700_000_010_000L, pinnedNote.createdAt)
        assertEquals(1_700_000_020_000L, pinnedNote.updatedAt)
        assertNull(pinnedNote.deletedAt)
        assertFalse(pinnedNote.deletedWithFolder)
        assertEquals("LOCAL_ONLY", pinnedNote.syncState)

        val trashedWithFolder = notes["note-trashed"]!!
        assertEquals("folder-deleted", trashedWithFolder.folderId)
        assertEquals(1_700_000_050_000L, trashedWithFolder.deletedAt)
        assertTrue(trashedWithFolder.deletedWithFolder)

        val unfiledNote = notes["note-unfiled"]!!
        assertNull(unfiledNote.folderId)
        assertFalse(unfiledNote.isPinned)

        // Confirma que os índices novos na tabela folder foram criados
        val sqliteDb = db.openHelper.readableDatabase
        val indexNames = mutableSetOf<String>()
        sqliteDb.query("PRAGMA index_list(`folder`)").use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                indexNames.add(cursor.getString(nameIdx))
            }
        }
        assertTrue(indexNames.contains("index_folder_normalized_name"))
        assertTrue(indexNames.contains("index_folder_deleted_at"))
        assertTrue(indexNames.contains("index_folder_parent_folder_id"))
    }

    @Test
    fun migrate_1_to_3_dropsLegacyNoteFtsAndPreservesAllRecords() = runBlocking {
        seedDatabaseAtVersion(version = 1, includeLegacyNoteFts = true)

        val db = openRoomDatabaseAtLatestVersion()
        val folders = db.folderDao().getAllFoldersList()
        val notes = db.noteDao().getAllNotesList()

        assertEquals(2, folders.size)
        assertEquals(3, notes.size)

        val sqliteDb = db.openHelper.readableDatabase
        sqliteDb.query(
            "SELECT name FROM sqlite_master WHERE type='table' AND name='note_fts'"
        ).use { cursor ->
            assertFalse("note_fts table should have been dropped by MIGRATION_1_2", cursor.moveToFirst())
        }
    }

    @Test
    fun migrate_3_to_4_createsDraftCheckpointTableAndIndicesAndPreservesExistingData() = runBlocking {
        seedDatabaseAtVersion(version = 3, includeLegacyNoteFts = false, includeV3FolderIndices = true)

        val db = openRoomDatabaseAtLatestVersion()
        val folders = db.folderDao().getAllFoldersList()
        val notes = db.noteDao().getAllNotesList()

        assertEquals(2, folders.size)
        assertEquals(3, notes.size)
        assertEquals(0, db.draftCheckpointDao().getAllCheckpointsList().size)

        val sqliteDb = db.openHelper.readableDatabase
        val indexNames = mutableSetOf<String>()
        sqliteDb.query("PRAGMA index_list(`draft_checkpoint`)").use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                indexNames.add(cursor.getString(nameIdx))
            }
        }
        assertTrue(indexNames.contains("index_draft_checkpoint_session_id"))
        assertTrue(indexNames.contains("index_draft_checkpoint_target_note_id"))
        assertTrue(indexNames.contains("index_draft_checkpoint_updated_at"))
    }

    @Test
    fun migrate_4_to_5_replacesRedundantNoteIndicesAndPreservesAllData() = runBlocking {
        seedDatabaseAtVersion4()

        val db = openRoomDatabaseAtLatestVersion()
        val folders = db.folderDao().getAllFoldersList().associateBy { it.id }
        val notes = db.noteDao().getAllNotesList().associateBy { it.id }
        val drafts = db.draftCheckpointDao().getAllCheckpointsList().associateBy { it.draftId }

        assertEquals(2, folders.size)
        assertEquals(3, notes.size)
        assertEquals(1, drafts.size)

        val pinnedNote = notes["note-pinned"]!!
        assertEquals("folder-active", pinnedNote.folderId)
        assertEquals("Planejamento", pinnedNote.title)
        assertTrue(pinnedNote.isPinned)
        assertNull(pinnedNote.deletedAt)

        val draft = drafts["draft-1"]!!
        assertEquals("session-1", draft.sessionId)
        assertEquals("note-pinned", draft.targetNoteId)
        assertEquals("Rascunho em edição", draft.content)

        val sqliteDb = db.openHelper.readableDatabase
        val noteIndexNames = mutableSetOf<String>()
        sqliteDb.query("PRAGMA index_list(`note`)").use { cursor ->
            val nameIdx = cursor.getColumnIndexOrThrow("name")
            while (cursor.moveToNext()) {
                noteIndexNames.add(cursor.getString(nameIdx))
            }
        }
        assertTrue(noteIndexNames.contains("index_note_folder_id"))
        assertTrue(noteIndexNames.contains("index_note_deleted_at_is_pinned_updated_at"))
        assertFalse(noteIndexNames.contains("index_note_is_pinned"))
        assertFalse(noteIndexNames.contains("index_note_updated_at"))
        assertFalse(noteIndexNames.contains("index_note_deleted_at"))

        // Confirma definição exata (ordem ASC/DESC) na tabela sqlite_master
        var indexSql = ""
        sqliteDb.query(
            "SELECT sql FROM sqlite_master WHERE type='index' AND name='index_note_deleted_at_is_pinned_updated_at'"
        ).use { cursor ->
            if (cursor.moveToFirst()) {
                indexSql = cursor.getString(0)
            }
        }
        assertTrue(indexSql.contains("`deleted_at` ASC", ignoreCase = true) || indexSql.contains("deleted_at ASC", ignoreCase = true))
        assertTrue(indexSql.contains("`is_pinned` DESC", ignoreCase = true) || indexSql.contains("is_pinned DESC", ignoreCase = true))
        assertTrue(indexSql.contains("`updated_at` DESC", ignoreCase = true) || indexSql.contains("updated_at DESC", ignoreCase = true))
    }

    @Test
    fun explainQueryPlan_usesCompositeNoteIndexWithoutTempBTreeAndPreservesDaoOrdering() = runBlocking {
        seedDatabaseAtVersion4()
        val db = openRoomDatabaseAtLatestVersion()

        // Popula massa representativa para que o otimizador SQLite utilize estatísticas reais
        val extraFolders = (1..5).map { idx ->
            FolderEntity(
                id = "extra-folder-$idx",
                name = "Pasta $idx",
                normalizedName = "pasta $idx",
                createdAt = 1_700_000_000_000L + idx,
                updatedAt = 1_700_000_000_000L + idx
            )
        }
        db.folderDao().insertAll(extraFolders)

        val extraNotes = (1..120).map { idx ->
            val inTrash = idx % 5 == 0
            val pinned = !inTrash && idx % 6 == 0
            NoteEntity(
                id = "extra-note-$idx",
                folderId = "extra-folder-${(idx % 5) + 1}",
                title = "Nota $idx",
                content = "Conteúdo $idx",
                isPinned = pinned,
                createdAt = 1_700_000_100_000L + idx,
                updatedAt = 1_700_000_100_000L + idx * 10L,
                deletedAt = if (inTrash) 1_700_001_000_000L + idx * 10L else null
            )
        }
        db.noteDao().insertAll(extraNotes)
        db.openHelper.writableDatabase.execSQL("ANALYZE")

        fun explainPlan(sql: String): List<String> {
            val details = mutableListOf<String>()
            db.openHelper.readableDatabase.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
                val detailIdx = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) {
                    details.add(cursor.getString(detailIdx))
                }
            }
            return details
        }

        val activePlan = explainPlan(
            "SELECT * FROM note WHERE deleted_at IS NULL ORDER BY is_pinned DESC, updated_at DESC"
        )
        assertTrue(
            "Active notes query should use composite index, got: $activePlan",
            activePlan.any { it.contains("index_note_deleted_at_is_pinned_updated_at") }
        )
        assertFalse(
            "Active notes query should not use TEMP B-TREE FOR ORDER BY, got: $activePlan",
            activePlan.any { it.contains("TEMP B-TREE", ignoreCase = true) }
        )

        val pinnedPlan = explainPlan(
            "SELECT * FROM note WHERE deleted_at IS NULL AND is_pinned = 1 ORDER BY updated_at DESC"
        )
        assertTrue(
            "Pinned notes query should use composite index, got: $pinnedPlan",
            pinnedPlan.any { it.contains("index_note_deleted_at_is_pinned_updated_at") }
        )
        assertFalse(
            "Pinned notes query should not use TEMP B-TREE FOR ORDER BY, got: $pinnedPlan",
            pinnedPlan.any { it.contains("TEMP B-TREE", ignoreCase = true) }
        )

        val deletedPlan = explainPlan(
            "SELECT * FROM note WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC"
        )
        assertTrue(
            "Deleted notes query should use composite index, got: $deletedPlan",
            deletedPlan.any { it.contains("index_note_deleted_at_is_pinned_updated_at") }
        )
        assertFalse(
            "Deleted notes query should not use TEMP B-TREE FOR ORDER BY, got: $deletedPlan",
            deletedPlan.any { it.contains("TEMP B-TREE", ignoreCase = true) }
        )

        val detachFolderPlan = explainPlan(
            "UPDATE note SET folder_id = NULL WHERE folder_id = 'extra-folder-1'"
        )
        assertTrue(
            "detachFolder should use index_note_folder_id, got: $detachFolderPlan",
            detachFolderPlan.any { it.contains("index_note_folder_id") }
        )

        val folderDeletePlan = explainPlan(
            "UPDATE note SET deleted_at = 1700009999000, deleted_with_folder = 1 WHERE folder_id = 'extra-folder-1' AND deleted_at IS NULL"
        )
        assertTrue(
            "markDeletedByFolder should use an index on note, got: $folderDeletePlan",
            folderDeletePlan.any {
                it.contains("index_note_folder_id") ||
                    it.contains("index_note_deleted_at_is_pinned_updated_at")
            }
        )
        assertFalse(
            "markDeletedByFolder should not fall back to full table scan, got: $folderDeletePlan",
            folderDeletePlan.any { it.contains("SCAN", ignoreCase = true) }
        )

        // Verifica ordenação semântica exata dos DAOs após a migração
        val activeNotes = db.noteDao().getAllActiveNotes().first()
        val expectedActiveOrder = activeNotes.sortedWith(
            compareByDescending<NoteEntity> { it.isPinned }.thenByDescending { it.updatedAt }
        )
        assertEquals(expectedActiveOrder.map { it.id }, activeNotes.map { it.id })

        val pinnedNotes = db.noteDao().getPinnedActiveNotes().first()
        assertTrue(pinnedNotes.all { it.isPinned && it.deletedAt == null })
        assertEquals(pinnedNotes.sortedByDescending { it.updatedAt }.map { it.id }, pinnedNotes.map { it.id })

        val deletedNotes = db.noteDao().getDeletedNotes().first()
        assertTrue(deletedNotes.all { it.deletedAt != null })
        assertEquals(deletedNotes.sortedByDescending { it.deletedAt }.map { it.id }, deletedNotes.map { it.id })
    }

    @Test
    fun folderUpsert_doesNotCascadeSetNullToNotes() = runBlocking {
        seedDatabaseAtVersion(version = 2, includeLegacyNoteFts = false)
        val db = openRoomDatabaseAtLatestVersion()

        val existingFolder = db.folderDao().getFolderById("folder-active")
        assertNotNull(existingFolder)

        // Atualiza via @Upsert (como ocorre na restauração de snapshot ou edição)
        db.folderDao().insert(
            FolderEntity(
                id = "folder-active",
                name = "Trabalho Atualizado",
                normalizedName = "trabalho atualizado",
                createdAt = existingFolder!!.createdAt,
                updatedAt = existingFolder.updatedAt + 1000L,
                deletedAt = null,
                parentFolderId = null
            )
        )

        val note = db.noteDao().getNoteById("note-pinned")!!
        assertEquals("folder-active", note.folderId)

        // Testa também @Upsert em NoteEntity preservando dados
        db.noteDao().insert(
            NoteEntity(
                id = "note-pinned",
                folderId = note.folderId,
                title = "Planejamento Revisado",
                content = note.content,
                paperTone = note.paperTone,
                paperPattern = note.paperPattern,
                fontSize = note.fontSize,
                isPinned = note.isPinned,
                createdAt = note.createdAt,
                updatedAt = note.updatedAt + 500L,
                deletedAt = note.deletedAt,
                deletedWithFolder = note.deletedWithFolder,
                syncState = note.syncState
            )
        )

        val updatedNote = db.noteDao().getNoteById("note-pinned")!!
        assertEquals("Planejamento Revisado", updatedNote.title)
        assertEquals("folder-active", updatedNote.folderId)
    }

    private fun openRoomDatabaseAtLatestVersion(): AppDatabase {
        return Room.databaseBuilder(
            context,
            AppDatabase::class.java,
            dbFile.absolutePath
        )
            .allowMainThreadQueries()
            .addMigrations(*DatabaseMigrations.ALL_MIGRATIONS)
            .build()
            .also { roomDb = it }
    }

    private fun seedDatabaseAtVersion(
        version: Int,
        includeLegacyNoteFts: Boolean,
        includeV3FolderIndices: Boolean = false
    ) {
        val helper = object : SQLiteOpenHelper(context, dbFile.absolutePath, null, version) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `folder` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `normalized_name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, `parent_folder_id` TEXT, PRIMARY KEY(`id`))"
                )
                if (includeV3FolderIndices) {
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_normalized_name` ON `folder` (`normalized_name`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_deleted_at` ON `folder` (`deleted_at`)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_parent_folder_id` ON `folder` (`parent_folder_id`)")
                }
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `note` (`id` TEXT NOT NULL, `folder_id` TEXT, `title` TEXT NOT NULL, `content` TEXT NOT NULL, `paper_tone` TEXT NOT NULL, `paper_pattern` TEXT NOT NULL, `font_size` TEXT NOT NULL, `is_pinned` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, `deleted_with_folder` INTEGER NOT NULL, `sync_state` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`folder_id`) REFERENCES `folder`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_folder_id` ON `note` (`folder_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_is_pinned` ON `note` (`is_pinned`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_updated_at` ON `note` (`updated_at`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_deleted_at` ON `note` (`deleted_at`)")

                if (includeLegacyNoteFts) {
                    db.execSQL(
                        "CREATE VIRTUAL TABLE IF NOT EXISTS `note_fts` USING FTS4(`title` TEXT NOT NULL, `content` TEXT NOT NULL)"
                    )
                    db.execSQL(
                        "INSERT INTO `note_fts` (`title`, `content`) VALUES ('Planejamento', 'Conteúdo preservado')"
                    )
                }

                db.execSQL(
                    """
                    INSERT INTO `folder` (`id`, `name`, `normalized_name`, `created_at`, `updated_at`, `deleted_at`, `parent_folder_id`)
                    VALUES
                        ('folder-active', 'Trabalho', 'trabalho', 1700000001000, 1700000002000, NULL, NULL),
                        ('folder-deleted', 'Arquivo', 'arquivo', 1700000003000, 1700000004000, 1700000050000, NULL)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `note` (`id`, `folder_id`, `title`, `content`, `paper_tone`, `paper_pattern`, `font_size`, `is_pinned`, `created_at`, `updated_at`, `deleted_at`, `deleted_with_folder`, `sync_state`)
                    VALUES
                        ('note-pinned', 'folder-active', 'Planejamento', 'Conteúdo preservado **100%**', 'TECH_DARK', 'PONTILHADO', 'medio', 1, 1700000010000, 1700000020000, NULL, 0, 'LOCAL_ONLY'),
                        ('note-trashed', 'folder-deleted', 'Antiga', 'Texto na lixeira', 'MINIMALIST_PRO', 'LINHAS', 'normal', 0, 1700000011000, 1700000021000, 1700000050000, 1, 'LOCAL_ONLY'),
                        ('note-unfiled', NULL, 'Solta', 'Sem pasta', 'MINIMALIST_PRO', 'SEM_LINHAS', 'grande', 0, 1700000012000, 1700000022000, NULL, 0, 'LOCAL_ONLY')
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()
    }

    private fun seedDatabaseAtVersion4() {
        val helper = object : SQLiteOpenHelper(context, dbFile.absolutePath, null, 4) {
            override fun onCreate(db: SQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `folder` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `normalized_name` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, `parent_folder_id` TEXT, PRIMARY KEY(`id`))"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_normalized_name` ON `folder` (`normalized_name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_deleted_at` ON `folder` (`deleted_at`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_parent_folder_id` ON `folder` (`parent_folder_id`)")

                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `note` (`id` TEXT NOT NULL, `folder_id` TEXT, `title` TEXT NOT NULL, `content` TEXT NOT NULL, `paper_tone` TEXT NOT NULL, `paper_pattern` TEXT NOT NULL, `font_size` TEXT NOT NULL, `is_pinned` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `deleted_at` INTEGER, `deleted_with_folder` INTEGER NOT NULL, `sync_state` TEXT NOT NULL, PRIMARY KEY(`id`), FOREIGN KEY(`folder_id`) REFERENCES `folder`(`id`) ON UPDATE NO ACTION ON DELETE SET NULL )"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_folder_id` ON `note` (`folder_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_is_pinned` ON `note` (`is_pinned`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_updated_at` ON `note` (`updated_at`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_note_deleted_at` ON `note` (`deleted_at`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `draft_checkpoint` (
                        `draft_id` TEXT NOT NULL,
                        `session_id` TEXT NOT NULL,
                        `target_note_id` TEXT,
                        `is_new_note` INTEGER NOT NULL,
                        `title` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `folder_id` TEXT,
                        `paper_tone` TEXT NOT NULL,
                        `paper_pattern` TEXT NOT NULL,
                        `font_size` TEXT NOT NULL,
                        `is_pinned` INTEGER NOT NULL,
                        `initial_folder_id` TEXT,
                        `fallback_source_folder_id` TEXT,
                        `initial_paper_tone` TEXT NOT NULL,
                        `initial_paper_pattern` TEXT NOT NULL,
                        `initial_font_size` TEXT NOT NULL,
                        `base_note_updated_at` INTEGER,
                        `note_created_at` INTEGER NOT NULL,
                        `checkpoint_revision` INTEGER NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`draft_id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_draft_checkpoint_session_id` ON `draft_checkpoint` (`session_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_draft_checkpoint_target_note_id` ON `draft_checkpoint` (`target_note_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_draft_checkpoint_updated_at` ON `draft_checkpoint` (`updated_at`)")

                db.execSQL(
                    """
                    INSERT INTO `folder` (`id`, `name`, `normalized_name`, `created_at`, `updated_at`, `deleted_at`, `parent_folder_id`)
                    VALUES
                        ('folder-active', 'Trabalho', 'trabalho', 1700000001000, 1700000002000, NULL, NULL),
                        ('folder-deleted', 'Arquivo', 'arquivo', 1700000003000, 1700000004000, 1700000050000, NULL)
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `note` (`id`, `folder_id`, `title`, `content`, `paper_tone`, `paper_pattern`, `font_size`, `is_pinned`, `created_at`, `updated_at`, `deleted_at`, `deleted_with_folder`, `sync_state`)
                    VALUES
                        ('note-pinned', 'folder-active', 'Planejamento', 'Conteúdo preservado **100%**', 'TECH_DARK', 'PONTILHADO', 'medio', 1, 1700000010000, 1700000020000, NULL, 0, 'LOCAL_ONLY'),
                        ('note-trashed', 'folder-deleted', 'Antiga', 'Texto na lixeira', 'MINIMALIST_PRO', 'LINHAS', 'normal', 0, 1700000011000, 1700000021000, 1700000050000, 1, 'LOCAL_ONLY'),
                        ('note-unfiled', NULL, 'Solta', 'Sem pasta', 'MINIMALIST_PRO', 'SEM_LINHAS', 'grande', 0, 1700000012000, 1700000022000, NULL, 0, 'LOCAL_ONLY')
                    """.trimIndent()
                )
                db.execSQL(
                    """
                    INSERT INTO `draft_checkpoint` (
                        `draft_id`, `session_id`, `target_note_id`, `is_new_note`, `title`, `content`,
                        `folder_id`, `paper_tone`, `paper_pattern`, `font_size`, `is_pinned`,
                        `initial_folder_id`, `fallback_source_folder_id`, `initial_paper_tone`,
                        `initial_paper_pattern`, `initial_font_size`, `base_note_updated_at`,
                        `note_created_at`, `checkpoint_revision`, `created_at`, `updated_at`
                    )
                    VALUES (
                        'draft-1', 'session-1', 'note-pinned', 0, 'Planejamento', 'Rascunho em edição',
                        'folder-active', 'TECH_DARK', 'PONTILHADO', 'medio', 1,
                        'folder-active', 'folder-active', 'TECH_DARK', 'PONTILHADO', 'medio',
                        1700000020000, 1700000010000, 2, 1700000030000, 1700000031000
                    )
                    """.trimIndent()
                )
            }

            override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
        }
        helper.writableDatabase.close()
        helper.close()
    }
}
