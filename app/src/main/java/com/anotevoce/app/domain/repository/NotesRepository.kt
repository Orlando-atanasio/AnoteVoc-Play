package com.anotevoce.app.domain.repository

import androidx.room.withTransaction
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.local.entity.FolderEntity
import com.anotevoce.app.data.local.entity.NoteEntity
import com.anotevoce.app.domain.model.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.text.Normalizer

class NotesRepository(private val db: AppDatabase) {
    private val noteDao = db.noteDao()
    private val folderDao = db.folderDao()

    companion object {
        private val DIACRITICS_REGEX = "\\p{InCombiningDiacriticalMarks}+".toRegex()
    }

    fun normalizeText(input: String): String {
        return Normalizer.normalize(input, Normalizer.Form.NFD)
            .replace(DIACRITICS_REGEX, "")
            .lowercase()
            .trim()
    }

    // Pastas
    fun getActiveFolders(): Flow<List<Folder>> = folderDao.getActiveFolders()
        .map { list -> list.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)

    suspend fun createFolder(name: String): Result<String> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Digite um nome para a pasta"))
        if (trimmed.length > 40) return Result.failure(IllegalArgumentException("O nome pode ter no máximo 40 caracteres"))

        val reserved = listOf("todas no meu phone", "fixadas", "apagados")
        val norm = normalizeText(trimmed)
        if (reserved.contains(norm)) {
            return Result.failure(IllegalArgumentException("Esse nome é reservado pelo sistema"))
        }

        val existing = folderDao.findActiveByNormalizedName(norm)
        if (existing != null) {
            return Result.failure(IllegalArgumentException("Já existe uma pasta com esse nome"))
        }

        val folder = FolderEntity(name = trimmed, normalizedName = norm)
        folderDao.insert(folder)
        return Result.success(folder.id)
    }

    suspend fun renameFolder(id: String, newName: String): Result<Unit> {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Digite um nome para a pasta"))
        if (trimmed.length > 40) return Result.failure(IllegalArgumentException("O nome pode ter no máximo 40 caracteres"))

        val reserved = listOf("todas no meu phone", "fixadas", "apagados")
        val norm = normalizeText(trimmed)
        if (reserved.contains(norm)) {
            return Result.failure(IllegalArgumentException("Esse nome é reservado pelo sistema"))
        }

        val existing = folderDao.findActiveByNormalizedName(norm)
        if (existing != null && existing.id != id) {
            return Result.failure(IllegalArgumentException("Já existe uma pasta com esse nome"))
        }
        val folder = folderDao.getFolderById(id) ?: return Result.failure(IllegalArgumentException("Pasta não encontrada"))
        folderDao.update(folder.copy(name = trimmed, normalizedName = norm, updatedAt = System.currentTimeMillis()))
        return Result.success(Unit)
    }

    suspend fun deleteFolderOnly(id: String) {
        noteDao.detachFolder(id)
        folderDao.deletePermanently(id)
    }

    suspend fun deleteFolderAndContent(id: String) {
        val now = System.currentTimeMillis()
        folderDao.markDeleted(id, now)
        noteDao.markDeletedByFolder(id, now)
    }

    suspend fun restoreFolderWithConflictCheck(id: String) {
        val folder = folderDao.getFolderById(id) ?: return
        val active = folderDao.findActiveByNormalizedName(folder.normalizedName)
        if (active != null) {
            // Mesclar notas na pasta ativa com o mesmo nome para não ficarem órfãs
            noteDao.restoreByFolder(id)
            noteDao.reassignFolder(id, active.id)
            folderDao.deletePermanently(id)
        } else {
            folderDao.restore(id)
            noteDao.restoreByFolder(id)
        }
    }

    suspend fun deleteFolderPermanently(id: String) {
        noteDao.detachFolder(id)
        folderDao.deletePermanently(id)
    }

    suspend fun clearTrash() {
        noteDao.clearTrash()
        folderDao.clearDeletedFolders()
    }

    fun getDeletedFolders(): Flow<List<Folder>> = folderDao.getDeletedFolders()
        .map { list -> list.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)

    // Notas
    fun getAllActiveNotes(): Flow<List<Note>> = noteDao.getAllActiveNotes()
        .map { list -> list.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)

    fun getPinnedActiveNotes(): Flow<List<Note>> = noteDao.getPinnedActiveNotes()
        .map { list -> list.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)

    fun getActiveNotesByFolder(folderId: String): Flow<List<Note>> = noteDao.getActiveNotesByFolder(folderId)
        .map { list -> list.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)

    fun getDeletedNotes(): Flow<List<Note>> = noteDao.getDeletedNotes()
        .map { list -> list.map { it.toDomain() } }
        .flowOn(Dispatchers.Default)

    fun observeNote(id: String): Flow<Note?> = noteDao.observeNoteById(id)
        .map { it?.toDomain() }
        .flowOn(Dispatchers.Default)

    suspend fun getNote(id: String): Note? = noteDao.getNoteById(id)?.toDomain()

    suspend fun saveNote(note: Note) {
        val entity = note.toEntity()
        noteDao.insert(entity)
    }

    suspend fun togglePin(id: String, currentPinned: Boolean) {
        noteDao.updatePinned(id, !currentPinned)
    }

    suspend fun moveToTrash(id: String) {
        noteDao.markDeleted(id)
    }

    suspend fun moveToTrashBatch(ids: List<String>) {
        if (ids.isNotEmpty()) {
            noteDao.markDeletedBatch(ids)
        }
    }

    suspend fun restoreNoteBatch(ids: List<String>) {
        if (ids.isNotEmpty()) {
            noteDao.restoreBatch(ids)
        }
    }

    suspend fun deletePermanentlyBatch(ids: List<String>) {
        if (ids.isNotEmpty()) {
            noteDao.deletePermanentlyBatch(ids)
        }
    }

    suspend fun restoreNote(id: String) {
        noteDao.restore(id)
    }

    suspend fun deletePermanently(id: String) {
        noteDao.deletePermanently(id)
    }

    suspend fun moveNoteToFolder(noteId: String, folderId: String?) {
        noteDao.updateFolder(noteId, folderId)
    }

    suspend fun getAllFoldersList(): List<Folder> = folderDao.getAllFoldersList().map { it.toDomain() }
    suspend fun getAllNotesList(): List<Note> = noteDao.getAllNotesList().map { it.toDomain() }

    suspend fun restoreSnapshot(snapshot: com.anotevoce.app.backup.BackupSnapshot) {
        db.withTransaction {
            val existingFolders = folderDao.getAllFoldersList().associateBy { it.id }
            val foldersToInsert = snapshot.folders.filter { f ->
                val existing = existingFolders[f.id]
                existing == null || f.updatedAt >= existing.updatedAt
            }.map { f ->
                FolderEntity(
                    id = f.id,
                    name = f.name,
                    normalizedName = f.normalizedName,
                    createdAt = f.createdAt,
                    updatedAt = f.updatedAt,
                    deletedAt = f.deletedAt
                )
            }
            if (foldersToInsert.isNotEmpty()) {
                folderDao.insertAll(foldersToInsert)
            }

            val existingNotes = noteDao.getAllNotesList().associateBy { it.id }
            val notesToInsert = snapshot.notes.filter { n ->
                val existing = existingNotes[n.id]
                existing == null || n.updatedAt >= existing.updatedAt
            }.map { it.toEntity() }

            if (notesToInsert.isNotEmpty()) {
                noteDao.insertAll(notesToInsert)
            }
        }
    }

    private fun FolderEntity.toDomain() = Folder(
        id = id,
        name = name,
        normalizedName = normalizedName,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt
    )

    private fun NoteEntity.toDomain() = Note(
        id = id,
        folderId = folderId,
        title = title,
        content = content,
        paperTone = PaperTone.fromId(paperTone),
        paperPattern = PaperPattern.fromId(paperPattern),
        fontSize = FontSize.fromId(fontSize),
        isPinned = isPinned,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        deletedWithFolder = deletedWithFolder
    )

    private fun Note.toEntity() = NoteEntity(
        id = id,
        folderId = folderId,
        title = title,
        content = content,
        paperTone = paperTone.id,
        paperPattern = paperPattern.id,
        fontSize = fontSize.id,
        isPinned = isPinned,
        createdAt = createdAt,
        updatedAt = updatedAt,
        deletedAt = deletedAt,
        deletedWithFolder = deletedWithFolder
    )
}
