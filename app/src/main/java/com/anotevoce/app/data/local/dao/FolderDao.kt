package com.anotevoce.app.data.local.dao

import androidx.room.*
import com.anotevoce.app.data.local.entity.FolderEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {
    @Query("SELECT * FROM folder WHERE deleted_at IS NULL ORDER BY name COLLATE LOCALIZED ASC")
    fun getActiveFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folder WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC")
    fun getDeletedFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folder WHERE id = :id LIMIT 1")
    suspend fun getFolderById(id: String): FolderEntity?

    @Query("SELECT * FROM folder WHERE normalized_name = :normalizedName AND deleted_at IS NULL LIMIT 1")
    suspend fun findActiveByNormalizedName(normalizedName: String): FolderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(folder: FolderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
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
}
