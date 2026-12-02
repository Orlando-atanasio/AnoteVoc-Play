package com.anotevoce.app.data.local

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Registro centralizado e versionado das migrações do banco Room do AnoteVocê.
 *
 * Regras:
 * - Nunca utilizar migração destrutiva.
 * - Preservar integralmente pastas, notas, IDs, relacionamentos e metadados existentes.
 * - Cada alteração de schema deve possuir uma migração incremental explícita.
 */
object DatabaseMigrations {

    /**
     * Migração 1 -> 2:
     * Remove a antiga tabela FTS `note_fts` caso exista em instalações legadas v1.
     */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP TABLE IF EXISTS `note_fts`")
        }
    }

    /**
     * Migração 2 -> 3:
     * Adiciona índices não-exclusivos na tabela `folder` para acelerar buscas por
     * `normalized_name`, filtragem por lixeira (`deleted_at`) e futura hierarquia
     * (`parent_folder_id`), preservando integralmente todos os registros existentes.
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_normalized_name` ON `folder` (`normalized_name`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_deleted_at` ON `folder` (`deleted_at`)")
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_folder_parent_folder_id` ON `folder` (`parent_folder_id`)")
        }
    }

    /**
     * Migração 3 -> 4:
     * Cria a tabela `draft_checkpoint` e seus índices para persistência e recuperação de rascunhos,
     * preservando integralmente pastas, notas e relacionamentos existentes.
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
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
        }
    }

    /**
     * Migração 4 -> 5:
     * Substitui os índices redundantes/subutilizados da tabela `note`
     * (`index_note_is_pinned`, `index_note_updated_at`, `index_note_deleted_at`)
     * pelo índice composto `(deleted_at ASC, is_pinned DESC, updated_at DESC)`,
     * preservando integralmente todas as notas, pastas, rascunhos e chaves estrangeiras.
     */
    val MIGRATION_4_5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("DROP INDEX IF EXISTS `index_note_is_pinned`")
            db.execSQL("DROP INDEX IF EXISTS `index_note_updated_at`")
            db.execSQL("DROP INDEX IF EXISTS `index_note_deleted_at`")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_note_deleted_at_is_pinned_updated_at` ON `note` (`deleted_at` ASC, `is_pinned` DESC, `updated_at` DESC)"
            )
        }
    }

    val ALL_MIGRATIONS: Array<Migration> = arrayOf(
        MIGRATION_1_2,
        MIGRATION_2_3,
        MIGRATION_3_4,
        MIGRATION_4_5
    )
}
