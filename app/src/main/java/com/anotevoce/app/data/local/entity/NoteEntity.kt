package com.anotevoce.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "note",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folder_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index("folder_id"),
        Index(
            value = ["deleted_at", "is_pinned", "updated_at"],
            orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.DESC]
        )
    ]
)
data class NoteEntity(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),
    @ColumnInfo(name = "folder_id")
    val folderId: String? = null,
    val title: String = "",
    val content: String = "",
    @ColumnInfo(name = "paper_tone")
    val paperTone: String = "MINIMALIST_PRO",
    @ColumnInfo(name = "paper_pattern")
    val paperPattern: String = "LINHAS",
    @ColumnInfo(name = "font_size")
    val fontSize: String = "normal",
    @ColumnInfo(name = "is_pinned")
    val isPinned: Boolean = false,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long? = null,
    @ColumnInfo(name = "deleted_with_folder")
    val deletedWithFolder: Boolean = false,
    @ColumnInfo(name = "sync_state")
    val syncState: String = "LOCAL_ONLY" // Reservado para v3.0 (nuvem)
)
