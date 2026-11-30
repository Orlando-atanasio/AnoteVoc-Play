package com.anotevoce.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "draft_checkpoint",
    indices = [
        Index("session_id"),
        Index("target_note_id"),
        Index("updated_at")
    ]
)
data class DraftCheckpointEntity(
    @PrimaryKey
    @ColumnInfo(name = "draft_id")
    val draftId: String,
    @ColumnInfo(name = "session_id")
    val sessionId: String,
    @ColumnInfo(name = "target_note_id")
    val targetNoteId: String? = null,
    @ColumnInfo(name = "is_new_note")
    val isNewNote: Boolean = true,
    val title: String = "",
    val content: String = "",
    @ColumnInfo(name = "folder_id")
    val folderId: String? = null,
    @ColumnInfo(name = "paper_tone")
    val paperTone: String = "MINIMALIST_PRO",
    @ColumnInfo(name = "paper_pattern")
    val paperPattern: String = "LINHAS",
    @ColumnInfo(name = "font_size")
    val fontSize: String = "normal",
    @ColumnInfo(name = "is_pinned")
    val isPinned: Boolean = false,
    @ColumnInfo(name = "initial_folder_id")
    val initialFolderId: String? = null,
    @ColumnInfo(name = "fallback_source_folder_id")
    val fallbackSourceFolderId: String? = null,
    @ColumnInfo(name = "initial_paper_tone")
    val initialPaperTone: String = "MINIMALIST_PRO",
    @ColumnInfo(name = "initial_paper_pattern")
    val initialPaperPattern: String = "LINHAS",
    @ColumnInfo(name = "initial_font_size")
    val initialFontSize: String = "normal",
    @ColumnInfo(name = "base_note_updated_at")
    val baseNoteUpdatedAt: Long? = null,
    @ColumnInfo(name = "note_created_at")
    val noteCreatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "checkpoint_revision")
    val checkpointRevision: Long = 1L,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
)
