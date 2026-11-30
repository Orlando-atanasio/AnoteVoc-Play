package com.anotevoce.app.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.data.local.entity.FolderEntity
import com.anotevoce.app.data.local.entity.NoteEntity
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
}
