package com.anotevoce.app.domain.repository

import androidx.room.withTransaction
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.local.dao.FolderRecoveryMetadata
import com.anotevoce.app.data.local.dao.NoteRecoveryMetadata
import com.anotevoce.app.data.local.entity.DraftCheckpointEntity
import com.anotevoce.app.data.local.entity.FolderEntity
import com.anotevoce.app.data.local.entity.NoteEntity
import com.anotevoce.app.data.preferences.PreRestoreDraftRecord
import com.anotevoce.app.data.preferences.PreRestoreFolderFingerprint
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.model.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.text.Normalizer
import java.util.Collections

class NotesRepository(
    private val db: AppDatabase,
    private val preferencesRepository: UserPreferencesRepository? = null
) {
    private val noteDao = db.noteDao()
    private val folderDao = db.folderDao()
    private val draftCheckpointDao = db.draftCheckpointDao()
    private val discardedDraftSessions: MutableSet<String> =
        Collections.synchronizedSet(LinkedHashSet())

    companion object {
        private val DIACRITICS_REGEX = "\\p{InCombiningDiacriticalMarks}+".toRegex()
        private const val MAX_DISCARDED_CACHE = 256
        private const val SQLITE_IN_BATCH_LIMIT = 900

        fun normalizeText(input: String): String {
            return Normalizer.normalize(input, Normalizer.Form.NFD)
                .replace(DIACRITICS_REGEX, "")
                .lowercase()
                .trim()
        }
    }

    private fun draftSessionKey(draftId: String, sessionId: String): String = "$draftId::$sessionId"

    private fun rememberDiscardedSession(draftId: String, sessionId: String) {
        synchronized(discardedDraftSessions) {
            if (discardedDraftSessions.size >= MAX_DISCARDED_CACHE) {
                val first = discardedDraftSessions.firstOrNull()
                if (first != null) discardedDraftSessions.remove(first)
            }
            discardedDraftSessions.add(draftSessionKey(draftId, sessionId))
        }
    }

    fun normalizeText(input: String): String = Companion.normalizeText(input)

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

        return db.withTransaction {
            val existing = folderDao.findActiveByNormalizedName(norm)
            if (existing != null) {
                Result.failure(IllegalArgumentException("Já existe uma pasta com esse nome"))
            } else {
                val folder = FolderEntity(name = trimmed, normalizedName = norm)
                folderDao.insert(folder)
                Result.success(folder.id)
            }
        }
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

        return db.withTransaction {
            val existing = folderDao.findActiveByNormalizedName(norm)
            if (existing != null && existing.id != id) {
                Result.failure(IllegalArgumentException("Já existe uma pasta com esse nome"))
            } else {
                val folder = folderDao.getFolderById(id)
                    ?: return@withTransaction Result.failure(IllegalArgumentException("Pasta não encontrada"))
                folderDao.update(folder.copy(name = trimmed, normalizedName = norm, updatedAt = System.currentTimeMillis()))
                Result.success(Unit)
            }
        }
    }

    suspend fun deleteFolderOnly(id: String) {
        db.withTransaction {
            noteDao.detachFolder(id)
            folderDao.deletePermanently(id)
        }
    }

    suspend fun deleteFolderAndContent(id: String) {
        val now = System.currentTimeMillis()
        db.withTransaction {
            folderDao.markDeleted(id, now)
            noteDao.markDeletedByFolder(id, now)
        }
    }

    suspend fun restoreFolderWithConflictCheck(id: String) {
        db.withTransaction {
            val folder = folderDao.getFolderById(id) ?: return@withTransaction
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
    }

    suspend fun deleteFolderPermanently(id: String) {
        db.withTransaction {
            noteDao.detachFolder(id)
            folderDao.deletePermanently(id)
        }
    }

    suspend fun clearTrash() {
        db.withTransaction {
            noteDao.clearTrash()
            folderDao.clearDeletedFolders()
        }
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

    suspend fun persistEditorNote(note: Note): Result<Note> {
        return try {
            val savedNote = db.withTransaction {
                if (noteDao.isNoteInTrash(note.id)) {
                    throw IllegalStateException("A nota já foi movida para a lixeira")
                }
                val safeFolderId = note.folderId?.takeIf { folderDao.isFolderActive(it) }
                val sanitized = if (safeFolderId != note.folderId) note.copy(folderId = null) else note
                noteDao.insert(sanitized.toEntity())
                sanitized
            }
            Result.success(savedNote)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Consolida a anotação definitivamente na tabela principal `note` e, somente após
     * confirmar a escrita dentro da mesma transação, remove o checkpoint correspondente
     * filtrado estritamente por (draftId, sessionId, checkpoint_revision <= savedRevision).
     * Em caso de falha, a transação é revertida e o último checkpoint permanece preservado.
     */
    suspend fun consolidateEditorNoteAndCleanupDraft(
        note: Note,
        draftId: String,
        sessionId: String,
        savedRevision: Long
    ): Result<Note> {
        return try {
            val savedNote = db.withTransaction {
                if (noteDao.isNoteInTrash(note.id)) {
                    throw IllegalStateException("A nota já foi movida para a lixeira")
                }
                val safeFolderId = note.folderId?.takeIf { folderDao.isFolderActive(it) }
                val sanitized = if (safeFolderId != note.folderId) note.copy(folderId = null) else note
                noteDao.insert(sanitized.toEntity())
                if (draftId.isNotBlank() && sessionId.isNotBlank()) {
                    draftCheckpointDao.deleteConsolidated(
                        draftId = draftId,
                        sessionId = sessionId,
                        maxConsolidatedRevision = savedRevision
                    )
                }
                sanitized
            }
            Result.success(savedNote)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun saveDraftCheckpoint(checkpoint: DraftCheckpoint): Result<Boolean> {
        return try {
            val key = draftSessionKey(checkpoint.draftId, checkpoint.sessionId)
            if (discardedDraftSessions.contains(key)) {
                return Result.success(false)
            }
            val persisted = db.withTransaction {
                if (discardedDraftSessions.contains(key)) {
                    false
                } else {
                    draftCheckpointDao.upsertMonotonic(checkpoint.toEntity())
                }
            }
            Result.success(persisted)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getDraftCheckpoint(draftId: String): DraftCheckpoint? {
        return draftCheckpointDao.getByDraftId(draftId)?.toDomain()
    }

    suspend fun capturePreRestoreDraftRecords(
        existingRecords: List<PreRestoreDraftRecord>
    ): List<PreRestoreDraftRecord> {
        return db.withTransaction {
            val checkpoints = draftCheckpointDao.getAllCheckpointsList().map { it.toDomain() }
            if (checkpoints.isEmpty()) return@withTransaction emptyList()
            val foldersById = folderDao.getAllFoldersList().associateBy { it.id }
            val existingByDraftId = existingRecords.associateBy { it.draftId }

            checkpoints
                .filterNot { it.isNewNote && it.isEffectivelyEmpty }
                .map { checkpoint ->
                    existingByDraftId[checkpoint.draftId] ?: PreRestoreDraftRecord(
                        draftId = checkpoint.draftId,
                        sessionId = checkpoint.sessionId,
                        targetNoteId = checkpoint.targetNoteId,
                        isNewNote = checkpoint.isNewNote,
                        folderFingerprint = checkpoint.folderId?.let { fid ->
                            foldersById[fid]?.let { folder ->
                                PreRestoreFolderFingerprint(
                                    folderId = folder.id,
                                    normalizedName = folder.normalizedName,
                                    createdAt = folder.createdAt
                                )
                            }
                        }
                    )
                }
        }
    }

    suspend fun getRecoverableDraftItem(draftId: String): RecoverableDraftItem? {
        val preRestoreRecords = preferencesRepository?.readPreRestoreDraftRecords() ?: emptyList()
        return getRecoverableDraftItem(draftId, preRestoreRecords)
    }

    suspend fun getRecoverableDraftItem(
        draftId: String,
        preRestoreRecords: List<PreRestoreDraftRecord>
    ): RecoverableDraftItem? {
        val preRestoreRecord = preRestoreRecords.firstOrNull { it.draftId == draftId }
        return db.withTransaction {
            val checkpoint = draftCheckpointDao.getByDraftId(draftId)?.toDomain() ?: return@withTransaction null
            val targetId = checkpoint.targetNoteId
            val siblingCount = if (targetId == null) {
                1
            } else {
                val nonNewCount = draftCheckpointDao.countNonNewCheckpointsByTarget(targetId)
                val newNonEmptyCount = draftCheckpointDao.getCandidateNonEmptyNewNoteCheckpointsByTarget(targetId)
                    .count { it.title.isNotBlank() || it.content.isNotBlank() }
                (nonNewCount + newNonEmptyCount).takeIf { it > 0 } ?: 1
            }
            val targetNoteMeta = targetId?.let { noteDao.getRecoveryMetadataById(it) }
            val activeFolderMeta = checkpoint.folderId?.let { folderDao.getActiveRecoveryMetadataById(it) }
            buildRecoverableDraftItem(
                checkpoint = checkpoint,
                targetNoteMeta = targetNoteMeta,
                activeFolderMeta = activeFolderMeta,
                preRestoreRecord = preRestoreRecord,
                siblingDraftsCountForTarget = siblingCount
            )
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeRecoverableDrafts(): Flow<List<RecoverableDraftItem>> {
        val preRestoreFlow = preferencesRepository?.preRestoreDraftRecords ?: flowOf(emptyList())
        return draftCheckpointDao.observeAllCheckpoints()
            .flatMapLatest { checkpoints ->
                val activeCheckpoints = checkpoints
                    .asSequence()
                    .map { it.toDomain() }
                    .filterNot { it.isNewNote && it.isEffectivelyEmpty }
                    .toList()

                if (activeCheckpoints.isEmpty()) {
                    return@flatMapLatest flowOf(emptyList())
                }

                val targetNoteIds = activeCheckpoints
                    .mapNotNullTo(LinkedHashSet()) { it.targetNoteId }
                    .toList()
                val requestedFolderIds = activeCheckpoints
                    .mapNotNullTo(LinkedHashSet()) { it.folderId }
                    .toList()
                val activeDraftIds = activeCheckpoints.mapTo(HashSet(activeCheckpoints.size)) { it.draftId }
                val siblingCounts = activeCheckpoints
                    .mapNotNull { it.targetNoteId }
                    .groupingBy { it }
                    .eachCount()

                val noteMetadataFlow: Flow<Map<String, NoteRecoveryMetadata>> = when {
                    targetNoteIds.isEmpty() -> flowOf(emptyMap())
                    targetNoteIds.size <= SQLITE_IN_BATCH_LIMIT ->
                        noteDao.observeRecoveryMetadataByIds(targetNoteIds)
                            .map { list -> list.associateBy { it.id } }
                    else -> {
                        val needed = targetNoteIds.toHashSet()
                        noteDao.observeAllRecoveryMetadata()
                            .map { list -> list.asSequence().filter { it.id in needed }.associateBy { it.id } }
                    }
                }.distinctUntilChanged()

                val folderMetadataFlow: Flow<Map<String, FolderRecoveryMetadata>> = when {
                    requestedFolderIds.isEmpty() -> flowOf(emptyMap())
                    requestedFolderIds.size <= SQLITE_IN_BATCH_LIMIT ->
                        folderDao.observeActiveRecoveryMetadataByIds(requestedFolderIds)
                            .map { list -> list.associateBy { it.id } }
                    else -> {
                        val needed = requestedFolderIds.toHashSet()
                        folderDao.observeAllActiveRecoveryMetadata()
                            .map { list -> list.asSequence().filter { it.id in needed }.associateBy { it.id } }
                    }
                }.distinctUntilChanged()

                val relevantPreRestoreFlow: Flow<Map<String, PreRestoreDraftRecord>> = preRestoreFlow
                    .map { records ->
                        records.asSequence()
                            .filter { it.draftId in activeDraftIds }
                            .associateBy { it.draftId }
                    }
                    .distinctUntilChanged()

                combine(
                    noteMetadataFlow,
                    folderMetadataFlow,
                    relevantPreRestoreFlow
                ) { notesById, foldersById, preRestoreByDraftId ->
                    activeCheckpoints.map { checkpoint ->
                        val targetId = checkpoint.targetNoteId
                        buildRecoverableDraftItem(
                            checkpoint = checkpoint,
                            targetNoteMeta = targetId?.let { notesById[it] },
                            activeFolderMeta = checkpoint.folderId?.let { foldersById[it] },
                            preRestoreRecord = preRestoreByDraftId[checkpoint.draftId],
                            siblingDraftsCountForTarget = targetId?.let { siblingCounts[it] } ?: 1
                        )
                    }
                }
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
    }

    suspend fun claimDraftSession(
        draftId: String,
        oldSessionId: String,
        newSessionId: String
    ): Result<Unit> {
        return try {
            draftCheckpointDao.claimDraftSession(
                draftId = draftId,
                oldSessionId = oldSessionId,
                newSessionId = newSessionId
            )
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun discardDraftCheckpoint(draftId: String, sessionId: String): Result<Unit> {
        return try {
            rememberDiscardedSession(draftId, sessionId)
            draftCheckpointDao.deleteByDraftAndSession(draftId = draftId, sessionId = sessionId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun togglePin(id: String, currentPinned: Boolean) {
        noteDao.updatePinned(id, !currentPinned)
    }

    suspend fun moveToTrash(id: String) {
        noteDao.markDeleted(id)
    }

    suspend fun moveToTrashSafely(id: String): Result<Unit> {
        return try {
            noteDao.markDeleted(id)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun moveToTrashAndCleanupDraft(
        noteId: String,
        draftId: String?,
        sessionId: String?
    ): Result<Unit> {
        return try {
            db.withTransaction {
                noteDao.markDeleted(noteId)
                if (!draftId.isNullOrBlank() && !sessionId.isNullOrBlank()) {
                    rememberDiscardedSession(draftId, sessionId)
                    draftCheckpointDao.deleteByDraftAndSession(draftId = draftId, sessionId = sessionId)
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun moveToTrashBatch(ids: List<String>) {
        if (ids.isNotEmpty()) {
            val now = System.currentTimeMillis()
            db.withTransaction {
                ids.chunked(500).forEach { chunk ->
                    noteDao.markDeletedBatch(chunk, now)
                }
            }
        }
    }

    suspend fun restoreNoteBatch(ids: List<String>) {
        if (ids.isNotEmpty()) {
            db.withTransaction {
                ids.chunked(500).forEach { chunk ->
                    noteDao.restoreBatch(chunk)
                }
            }
        }
    }

    suspend fun deletePermanentlyBatch(ids: List<String>) {
        if (ids.isNotEmpty()) {
            db.withTransaction {
                ids.chunked(500).forEach { chunk ->
                    noteDao.deletePermanentlyBatch(chunk)
                }
            }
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

    suspend fun getPendingDraftCheckpointCount(): Int {
        return db.withTransaction {
            val nonNewCount = draftCheckpointDao.countNonNewCheckpoints()
            val nonEmptyNewCount = draftCheckpointDao.getCandidateNonEmptyNewNoteCheckpoints()
                .count { it.title.isNotBlank() || it.content.isNotBlank() }
            nonNewCount + nonEmptyNewCount
        }
    }

    suspend fun captureCurrentDatabaseSnapshot(
        prefs: com.anotevoce.app.data.preferences.AppPreferencesSnapshot,
        createdAt: Long = System.currentTimeMillis()
    ): com.anotevoce.app.backup.BackupSnapshot {
        return db.withTransaction {
            val folders = folderDao.getAllFoldersList().map { it.toDomain() }
            val notes = noteDao.getAllNotesList().map { it.toDomain() }
            com.anotevoce.app.backup.BackupSnapshot(
                notes = notes,
                folders = folders,
                theme = prefs.theme,
                viewMode = prefs.viewMode,
                defaultPaper = prefs.defaultPaper,
                fontSize = prefs.fontSize,
                createdAt = createdAt
            )
        }
    }

    suspend fun replaceDatabaseWithBackup(snapshot: com.anotevoce.app.backup.BackupSnapshot): Result<Unit> {
        return try {
            db.withTransaction {
                noteDao.deleteAll()
                folderDao.deleteAll()

                val folderEntities = snapshot.folders.map { f ->
                    FolderEntity(
                        id = f.id,
                        name = f.name,
                        normalizedName = f.normalizedName,
                        createdAt = f.createdAt,
                        updatedAt = f.updatedAt,
                        deletedAt = f.deletedAt
                    )
                }
                if (folderEntities.isNotEmpty()) {
                    folderEntities.chunked(500).forEach { chunk ->
                        folderDao.insertAll(chunk)
                    }
                }

                val noteEntities = snapshot.notes.map { it.toEntity() }
                if (noteEntities.isNotEmpty()) {
                    noteEntities.chunked(500).forEach { chunk ->
                        noteDao.insertAll(chunk)
                    }
                }

                val persistedFolders = folderDao.getAllFoldersList()
                val persistedNotes = noteDao.getAllNotesList()
                if (persistedFolders.size != snapshot.folders.size || persistedNotes.size != snapshot.notes.size) {
                    throw IllegalStateException(
                        "Contagem divergente após gravação: esperado ${snapshot.folders.size} pastas e ${snapshot.notes.size} notas, gravado ${persistedFolders.size} e ${persistedNotes.size}."
                    )
                }

                val persistedNotesById = persistedNotes.associateBy { it.id }
                snapshot.notes.forEach { expectedNote ->
                    val actual = persistedNotesById[expectedNote.id]
                        ?: throw IllegalStateException("Nota '${expectedNote.id}' ausente após gravação.")
                    if (actual.title != expectedNote.title ||
                        actual.content != expectedNote.content ||
                        actual.folderId != expectedNote.folderId
                    ) {
                        throw IllegalStateException("Conteúdo divergente na nota '${expectedNote.id}' após gravação.")
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun verifyDatabaseMatches(expected: com.anotevoce.app.backup.BackupSnapshot): Boolean {
        return db.withTransaction {
            val actualFolders = folderDao.getAllFoldersList()
            val actualNotes = noteDao.getAllNotesList()
            if (actualFolders.size != expected.folders.size || actualNotes.size != expected.notes.size) {
                return@withTransaction false
            }
            val actualFolderMap = actualFolders.associateBy { it.id }
            val foldersMatch = expected.folders.all { f ->
                val actual = actualFolderMap[f.id] ?: return@all false
                actual.name == f.name &&
                    actual.normalizedName == f.normalizedName &&
                    actual.deletedAt == f.deletedAt
            }
            if (!foldersMatch) return@withTransaction false

            val actualNoteMap = actualNotes.associateBy { it.id }
            expected.notes.all { n ->
                val actual = actualNoteMap[n.id] ?: return@all false
                actual.folderId == n.folderId &&
                    actual.title == n.title &&
                    actual.content == n.content &&
                    actual.paperTone == n.paperTone.id &&
                    actual.paperPattern == n.paperPattern.id &&
                    actual.fontSize == n.fontSize.id &&
                    actual.isPinned == n.isPinned &&
                    actual.deletedAt == n.deletedAt &&
                    actual.deletedWithFolder == n.deletedWithFolder
            }
        }
    }

    suspend fun restoreSnapshot(snapshot: com.anotevoce.app.backup.BackupSnapshot) {
        replaceDatabaseWithBackup(snapshot).getOrThrow()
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

    private fun buildRecoverableDraftItem(
        checkpoint: DraftCheckpoint,
        targetNoteMeta: NoteRecoveryMetadata?,
        activeFolderMeta: FolderRecoveryMetadata?,
        preRestoreRecord: PreRestoreDraftRecord? = null,
        siblingDraftsCountForTarget: Int = 1
    ): RecoverableDraftItem {
        val activeMeta = targetNoteMeta?.takeIf { it.deletedAt == null }
        val deletedMeta = targetNoteMeta?.takeIf { it.deletedAt != null }
        val isPreRestore = preRestoreRecord != null
        val conflict = when {
            checkpoint.isNewNote -> {
                when {
                    deletedMeta != null -> DraftRecoveryConflict.ORIGINAL_TRASHED
                    activeMeta != null -> DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY
                    else -> DraftRecoveryConflict.NONE
                }
            }
            deletedMeta != null -> DraftRecoveryConflict.ORIGINAL_TRASHED
            activeMeta == null -> DraftRecoveryConflict.ORIGINAL_DELETED
            // ID reutilizado por outra anotação distinta (data de criação diferente)
            activeMeta.createdAt != checkpoint.noteCreatedAt ->
                DraftRecoveryConflict.TARGET_NOTE_IDENTITY_MISMATCH
            // Rascunho anterior à restauração cuja revisão base não corresponde exatamente à nota restaurada
            isPreRestore && (checkpoint.baseNoteUpdatedAt == null || activeMeta.updatedAt != checkpoint.baseNoteUpdatedAt) ->
                DraftRecoveryConflict.TARGET_NOTE_IDENTITY_MISMATCH
            // Rascunho anterior à restauração mesmo com mesma revisão base: exige decisão explícita
            isPreRestore -> DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY
            // Alteração externa em qualquer direção (versão mais recente ou revertida)
            checkpoint.baseNoteUpdatedAt != null && activeMeta.updatedAt != checkpoint.baseNoteUpdatedAt ->
                DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY
            else -> DraftRecoveryConflict.NONE
        }

        val requestedFolderId = checkpoint.folderId
        val activeFolder = if (requestedFolderId != null) activeFolderMeta else null
        val expectedFolderFingerprint = preRestoreRecord?.folderFingerprint
        val folderConflict = when {
            requestedFolderId == null -> DraftFolderConflict.NONE
            activeFolder == null -> DraftFolderConflict.FOLDER_MISSING
            expectedFolderFingerprint != null &&
                (activeFolder.normalizedName != expectedFolderFingerprint.normalizedName ||
                    activeFolder.createdAt != expectedFolderFingerprint.createdAt) ->
                DraftFolderConflict.FOLDER_REPLACED
            else -> DraftFolderConflict.NONE
        }
        val folderMissingFallback = folderConflict != DraftFolderConflict.NONE
        val safeFolder = if (folderConflict == DraftFolderConflict.NONE) activeFolder else null

        return RecoverableDraftItem(
            checkpoint = checkpoint,
            conflict = conflict,
            resolvedFolderId = safeFolder?.id,
            folderMissingFallback = folderMissingFallback,
            folderDisplayName = safeFolder?.name,
            originalNoteUpdatedAt = activeMeta?.updatedAt ?: deletedMeta?.updatedAt,
            folderConflict = folderConflict,
            isPreRestoreDraft = isPreRestore,
            siblingDraftsCountForTarget = siblingDraftsCountForTarget
        )
    }

    private fun DraftCheckpointEntity.toDomain() = DraftCheckpoint(
        draftId = draftId,
        sessionId = sessionId,
        targetNoteId = targetNoteId,
        isNewNote = isNewNote,
        title = title,
        content = content,
        folderId = folderId,
        paperTone = PaperTone.fromId(paperTone),
        paperPattern = PaperPattern.fromId(paperPattern),
        fontSize = FontSize.fromId(fontSize),
        isPinned = isPinned,
        initialFolderId = initialFolderId,
        fallbackSourceFolderId = fallbackSourceFolderId,
        initialPaperTone = PaperTone.fromId(initialPaperTone),
        initialPaperPattern = PaperPattern.fromId(initialPaperPattern),
        initialFontSize = FontSize.fromId(initialFontSize),
        baseNoteUpdatedAt = baseNoteUpdatedAt,
        noteCreatedAt = noteCreatedAt,
        checkpointRevision = checkpointRevision,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    private fun DraftCheckpoint.toEntity() = DraftCheckpointEntity(
        draftId = draftId,
        sessionId = sessionId,
        targetNoteId = targetNoteId,
        isNewNote = isNewNote,
        title = title,
        content = content,
        folderId = folderId,
        paperTone = paperTone.id,
        paperPattern = paperPattern.id,
        fontSize = fontSize.id,
        isPinned = isPinned,
        initialFolderId = initialFolderId,
        fallbackSourceFolderId = fallbackSourceFolderId,
        initialPaperTone = initialPaperTone.id,
        initialPaperPattern = initialPaperPattern.id,
        initialFontSize = initialFontSize.id,
        baseNoteUpdatedAt = baseNoteUpdatedAt,
        noteCreatedAt = noteCreatedAt,
        checkpointRevision = checkpointRevision,
        createdAt = createdAt,
        updatedAt = updatedAt
    )
}
