package com.anotevoce.app.data.local.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.anotevoce.app.data.local.entity.DraftCheckpointEntity
import kotlinx.coroutines.flow.Flow

data class DraftBlankCheck(
    @ColumnInfo(name = "title") val title: String,
    @ColumnInfo(name = "content") val content: String
)

@Dao
interface DraftCheckpointDao {
    @Query("SELECT * FROM draft_checkpoint ORDER BY updated_at DESC")
    fun observeAllCheckpoints(): Flow<List<DraftCheckpointEntity>>

    @Query("SELECT * FROM draft_checkpoint ORDER BY updated_at DESC")
    suspend fun getAllCheckpointsList(): List<DraftCheckpointEntity>

    @Query("SELECT COUNT(*) FROM draft_checkpoint WHERE is_new_note = 0")
    suspend fun countNonNewCheckpoints(): Int

    @Query("SELECT title, content FROM draft_checkpoint WHERE is_new_note = 1 AND (title != '' OR content != '')")
    suspend fun getCandidateNonEmptyNewNoteCheckpoints(): List<DraftBlankCheck>

    @Query("SELECT COUNT(*) FROM draft_checkpoint WHERE target_note_id = :targetNoteId AND is_new_note = 0")
    suspend fun countNonNewCheckpointsByTarget(targetNoteId: String): Int

    @Query(
        "SELECT title, content FROM draft_checkpoint WHERE target_note_id = :targetNoteId AND is_new_note = 1 AND (title != '' OR content != '')"
    )
    suspend fun getCandidateNonEmptyNewNoteCheckpointsByTarget(targetNoteId: String): List<DraftBlankCheck>

    @Query("SELECT * FROM draft_checkpoint WHERE draft_id = :draftId LIMIT 1")
    suspend fun getByDraftId(draftId: String): DraftCheckpointEntity?

    @Query("SELECT * FROM draft_checkpoint WHERE draft_id = :draftId AND session_id = :sessionId LIMIT 1")
    suspend fun getByDraftAndSession(draftId: String, sessionId: String): DraftCheckpointEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(entity: DraftCheckpointEntity): Long

    @Query(
        """
        UPDATE draft_checkpoint SET
            session_id = :sessionId,
            target_note_id = :targetNoteId,
            is_new_note = :isNewNote,
            title = :title,
            content = :content,
            folder_id = :folderId,
            paper_tone = :paperTone,
            paper_pattern = :paperPattern,
            font_size = :fontSize,
            is_pinned = :isPinned,
            base_note_updated_at = :baseNoteUpdatedAt,
            checkpoint_revision = :checkpointRevision,
            updated_at = :updatedAt
        WHERE draft_id = :draftId AND checkpoint_revision < :checkpointRevision
        """
    )
    suspend fun updateIfNewerRevision(
        draftId: String,
        sessionId: String,
        targetNoteId: String?,
        isNewNote: Boolean,
        title: String,
        content: String,
        folderId: String?,
        paperTone: String,
        paperPattern: String,
        fontSize: String,
        isPinned: Boolean,
        baseNoteUpdatedAt: Long?,
        checkpointRevision: Long,
        updatedAt: Long
    ): Int

    /**
     * Persiste checkpoint garantindo ordem monotônica estrita:
     * uma revisão anterior nunca sobrescreve uma revisão mais recente já gravada,
     * e os metadados imutáveis de abertura (initial_*, fallback_source_folder_id) são preservados.
     */
    @Transaction
    suspend fun upsertMonotonic(entity: DraftCheckpointEntity): Boolean {
        val insertedRow = insertIfAbsent(entity)
        if (insertedRow != -1L) {
            return true
        }
        val updatedRows = updateIfNewerRevision(
            draftId = entity.draftId,
            sessionId = entity.sessionId,
            targetNoteId = entity.targetNoteId,
            isNewNote = entity.isNewNote,
            title = entity.title,
            content = entity.content,
            folderId = entity.folderId,
            paperTone = entity.paperTone,
            paperPattern = entity.paperPattern,
            fontSize = entity.fontSize,
            isPinned = entity.isPinned,
            baseNoteUpdatedAt = entity.baseNoteUpdatedAt,
            checkpointRevision = entity.checkpointRevision,
            updatedAt = entity.updatedAt
        )
        return updatedRows > 0
    }

    /**
     * Limpa somente o checkpoint consolidado da dupla exata (draftId, sessionId) cuja
     * revisão já foi confirmada na tabela principal `note`.
     */
    @Query(
        """
        DELETE FROM draft_checkpoint
        WHERE draft_id = :draftId
          AND session_id = :sessionId
          AND checkpoint_revision <= :maxConsolidatedRevision
        """
    )
    suspend fun deleteConsolidated(
        draftId: String,
        sessionId: String,
        maxConsolidatedRevision: Long
    ): Int

    /**
     * Transfere a posse de um rascunho recuperado para a nova sessão ativa de recuperação.
     */
    @Query(
        """
        UPDATE draft_checkpoint
        SET session_id = :newSessionId
        WHERE draft_id = :draftId AND session_id = :oldSessionId
        """
    )
    suspend fun claimDraftSession(
        draftId: String,
        oldSessionId: String,
        newSessionId: String
    ): Int

    /**
     * Descarta estritamente o rascunho pela dupla (draftId, sessionId),
     * sem jamais apagar outros rascunhos pelo target_note_id.
     */
    @Query("DELETE FROM draft_checkpoint WHERE draft_id = :draftId AND session_id = :sessionId")
    suspend fun deleteByDraftAndSession(draftId: String, sessionId: String): Int
}
