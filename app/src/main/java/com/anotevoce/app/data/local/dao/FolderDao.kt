package com.anotevoce.app.data.local.dao

import androidx.room.*
import com.anotevoce.app.data.local.entity.FolderEntity
import kotlinx.coroutines.flow.Flow

data class FolderRecoveryMetadata(
    @ColumnInfo(name = "id") val id: String,
    @ColumnInfo(name = "name") val name: String,
    @ColumnInfo(name = "normalized_name") val normalizedName: String,
    @ColumnInfo(name = "created_at") val createdAt: Long
)

@Dao
interface FolderDao {
    @Query("SELECT * FROM folder WHERE deleted_at IS NULL ORDER BY name COLLATE LOCALIZED ASC")
    fun getActiveFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folder WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC")
    fun getDeletedFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folder WHERE id = :id LIMIT 1")
    suspend fun getFolderById(id: String): FolderEntity?

    @Query("SELECT EXISTS(SELECT 1 FROM folder WHERE id = :id AND deleted_at IS NULL)")
    suspend fun isFolderActive(id: String): Boolean

    @Query("SELECT id, name, normalized_name, created_at FROM folder WHERE id = :id AND deleted_at IS NULL LIMIT 1")
    suspend fun getActiveRecoveryMetadataById(id: String): FolderRecoveryMetadata?

    @Query("SELECT id, name, normalized_name, created_at FROM folder WHERE deleted_at IS NULL AND id IN (:ids)")
    fun observeActiveRecoveryMetadataByIds(ids: List<String>): Flow<List<FolderRecoveryMetadata>>

    @Query("SELECT id, name, normalized_name, created_at FROM folder WHERE deleted_at IS NULL")
    fun observeAllActiveRecoveryMetadata(): Flow<List<FolderRecoveryMetadata>>

    @Query("SELECT * FROM folder WHERE normalized_name = :normalizedName AND deleted_at IS NULL LIMIT 1")
    suspend fun findActiveByNormalizedName(normalizedName: String): FolderEntity?

    @Upsert
    suspend fun insert(folder: FolderEntity)

    @Upsert
    suspend fun insertAll(folders: List<FolderEntity>)

    @Update
    suspend fun update(folder: FolderEntity)

    @Query("UPDATE folder SET deleted_at = :deletedAt WHERE id = :id")
    suspend fun markDeleted(id: String, deletedAt: Long = System.currentTimeMillis())

    @Query("UPDATE folder SET deleted_at = NULL WHERE id = :id")
    suspend fun restore(id: String)

    @Query("SELECT * FROM folder")
    suspend fun getAllFoldersList(): List<FolderEntity>

    @Query("DELETE FROM folder WHERE id = :id")
    suspend fun deletePermanently(id: String)

    @Query("DELETE FROM folder WHERE deleted_at IS NOT NULL")
    suspend fun clearDeletedFolders()

    @Query("DELETE FROM folder")
    suspend fun deleteAll()
}
