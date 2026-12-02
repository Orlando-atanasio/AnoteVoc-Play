package com.anotevoce.app.data.local.dao

import androidx.room.*
import com.anotevoce.app.data.local.entity.NoteEntity
import kotlinx.coroutines.flow.Flow

data class NoteRecoveryMetadata(
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
    @ColumnInfo(name = "deleted_at") val deletedAt: Long?
)

@Dao
interface NoteDao {
    @Query("SELECT * FROM note WHERE deleted_at IS NULL ORDER BY is_pinned DESC, updated_at DESC")
    fun getAllActiveNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM note WHERE deleted_at IS NULL AND is_pinned = 1 ORDER BY updated_at DESC")
    fun getPinnedActiveNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM note WHERE deleted_at IS NULL AND folder_id = :folderId ORDER BY is_pinned DESC, updated_at DESC")
    fun getActiveNotesByFolder(folderId: String): Flow<List<NoteEntity>>

    @Query("SELECT * FROM note WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC")
    fun getDeletedNotes(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM note WHERE id = :id LIMIT 1")
    suspend fun getNoteById(id: String): NoteEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM note WHERE id = :id AND deleted_at IS NOT NULL)")
    suspend fun isNoteInTrash(id: String): Boolean

    @Query("SELECT id, created_at, updated_at, deleted_at FROM note WHERE id = :id LIMIT 1")
    suspend fun getRecoveryMetadataById(id: String): NoteRecoveryMetadata?

    @Query("SELECT id, created_at, updated_at, deleted_at FROM note WHERE id IN (:ids)")
    fun observeRecoveryMetadataByIds(ids: List<String>): Flow<List<NoteRecoveryMetadata>>

    @Query("SELECT id, created_at, updated_at, deleted_at FROM note")
    fun observeAllRecoveryMetadata(): Flow<List<NoteRecoveryMetadata>>

    @Query("SELECT * FROM note WHERE id = :id LIMIT 1")
    fun observeNoteById(id: String): Flow<NoteEntity?>

    @Upsert
    suspend fun insert(note: NoteEntity)

    @Upsert
    suspend fun insertAll(notes: List<NoteEntity>)

    @Update
    suspend fun update(note: NoteEntity)

    @Query("UPDATE note SET is_pinned = :isPinned, updated_at = :updatedAt WHERE id = :id")
    suspend fun updatePinned(id: String, isPinned: Boolean, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE note SET deleted_at = :deletedAt, deleted_with_folder = :deletedWithFolder WHERE id = :id")
    suspend fun markDeleted(id: String, deletedAt: Long = System.currentTimeMillis(), deletedWithFolder: Boolean = false)

    @Query("UPDATE note SET deleted_at = :deletedAt, deleted_with_folder = 0 WHERE id IN (:ids)")
    suspend fun markDeletedBatch(ids: List<String>, deletedAt: Long = System.currentTimeMillis())

    @Query("DELETE FROM note WHERE id IN (:ids)")
    suspend fun deletePermanentlyBatch(ids: List<String>)

    @Query("UPDATE note SET deleted_at = NULL, deleted_with_folder = 0 WHERE id IN (:ids)")
    suspend fun restoreBatch(ids: List<String>)

    @Query("UPDATE note SET deleted_at = :deletedAt, deleted_with_folder = 1 WHERE folder_id = :folderId AND deleted_at IS NULL")
    suspend fun markDeletedByFolder(folderId: String, deletedAt: Long = System.currentTimeMillis())

    @Query("UPDATE note SET deleted_at = NULL, deleted_with_folder = 0 WHERE id = :id")
    suspend fun restore(id: String)

    @Query("UPDATE note SET deleted_at = NULL, deleted_with_folder = 0 WHERE folder_id = :folderId AND deleted_at IS NOT NULL")
    suspend fun restoreByFolder(folderId: String)

    @Query("UPDATE note SET folder_id = NULL WHERE folder_id = :folderId")
    suspend fun detachFolder(folderId: String)

    @Query("DELETE FROM note WHERE id = :id")
    suspend fun deletePermanently(id: String)

    @Query("SELECT * FROM note")
    suspend fun getAllNotesList(): List<NoteEntity>

    @Query("UPDATE note SET folder_id = :folderId, updated_at = :updatedAt WHERE id = :id")
    suspend fun updateFolder(id: String, folderId: String?, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE note SET folder_id = :newFolderId WHERE folder_id = :oldFolderId")
    suspend fun reassignFolder(oldFolderId: String, newFolderId: String)

    @Query("DELETE FROM note WHERE deleted_at IS NOT NULL")
    suspend fun clearTrash()

    @Query("DELETE FROM note")
    suspend fun deleteAll()
}
