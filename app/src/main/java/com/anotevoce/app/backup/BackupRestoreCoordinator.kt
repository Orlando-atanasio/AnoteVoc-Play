package com.anotevoce.app.backup

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import com.anotevoce.app.data.preferences.AppPreferencesSnapshot
import com.anotevoce.app.data.preferences.PreRestoreDraftRecord
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.repository.NotesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.SyncFailedException
import java.nio.charset.StandardCharsets

enum class RestoreStage {
    VALIDATION,
    PREVENTIVE_BACKUP,
    DATABASE_REPLACE,
    PREFERENCES_UPDATE,
    POST_RESTORE_VERIFICATION,
    ROLLBACK,
    COMPLETED
}

sealed class SafeRestoreResult {
    data class Success(
        val foldersCount: Int,
        val notesCount: Int,
        val preservedDraftsCount: Int
    ) : SafeRestoreResult()

    data class Failure(
        val stage: RestoreStage,
        val userMessage: String,
        val rollbackAttempted: Boolean,
        val rollbackSucceeded: Boolean,
        val cause: Throwable? = null
    ) : SafeRestoreResult()
}

interface RoomBackupPort {
    suspend fun captureDatabaseSnapshot(prefs: AppPreferencesSnapshot): BackupSnapshot
    suspend fun capturePreRestoreDraftRecords(existingRecords: List<PreRestoreDraftRecord>): List<PreRestoreDraftRecord>
    suspend fun replaceDatabaseWithBackup(snapshot: BackupSnapshot): Result<Unit>
    suspend fun verifyDatabaseMatches(expected: BackupSnapshot): Boolean
    suspend fun getPendingDraftCheckpointCount(): Int
}

interface PreferencesBackupPort {
    suspend fun readPreferencesSnapshot(): AppPreferencesSnapshot
    suspend fun readPreRestoreDraftRecords(): List<PreRestoreDraftRecord>
    suspend fun applyPreferencesSnapshot(snapshot: AppPreferencesSnapshot)
    suspend fun applyPreferencesAndPreRestoreContext(
        snapshot: AppPreferencesSnapshot,
        preRestoreRecords: List<PreRestoreDraftRecord>
    )
    suspend fun verifyPreferencesMatch(expected: AppPreferencesSnapshot): Boolean
    suspend fun verifyPreferencesAndPreRestoreContext(
        expectedPrefs: AppPreferencesSnapshot,
        expectedRecords: List<PreRestoreDraftRecord>
    ): Boolean
}

interface PreventiveBackupStore {
    fun hasPendingInterruptedRestoreSync(): Boolean
    suspend fun saveAndVerifyPreventiveBackup(avbPayload: String, expected: BackupSnapshot): Result<Unit>
    suspend fun savePreventivePreRestoreContext(records: List<PreRestoreDraftRecord>)
    suspend fun readPreventivePreRestoreContext(): List<PreRestoreDraftRecord>
    suspend fun markRestoreInProgress()
    suspend fun clearRestoreInProgressAndCleanup()
    suspend fun readPreventiveBackupPayload(): String?
    suspend fun isRestoreInProgress(): Boolean
}

class RepositoryRoomBackupPort(
    private val notesRepository: NotesRepository
) : RoomBackupPort {
    override suspend fun captureDatabaseSnapshot(prefs: AppPreferencesSnapshot): BackupSnapshot {
        return notesRepository.captureCurrentDatabaseSnapshot(prefs)
    }

    override suspend fun capturePreRestoreDraftRecords(
        existingRecords: List<PreRestoreDraftRecord>
    ): List<PreRestoreDraftRecord> {
        return notesRepository.capturePreRestoreDraftRecords(existingRecords)
    }

    override suspend fun replaceDatabaseWithBackup(snapshot: BackupSnapshot): Result<Unit> {
        return notesRepository.replaceDatabaseWithBackup(snapshot)
    }

    override suspend fun verifyDatabaseMatches(expected: BackupSnapshot): Boolean {
        return notesRepository.verifyDatabaseMatches(expected)
    }

    override suspend fun getPendingDraftCheckpointCount(): Int {
        return notesRepository.getPendingDraftCheckpointCount()
    }
}

class DataStorePreferencesBackupPort(
    private val preferencesRepository: UserPreferencesRepository
) : PreferencesBackupPort {
    override suspend fun readPreferencesSnapshot(): AppPreferencesSnapshot {
        return preferencesRepository.readPreferencesSnapshot()
    }

    override suspend fun readPreRestoreDraftRecords(): List<PreRestoreDraftRecord> {
        return preferencesRepository.readPreRestoreDraftRecords()
    }

    override suspend fun applyPreferencesSnapshot(snapshot: AppPreferencesSnapshot) {
        preferencesRepository.applyPreferencesSnapshot(snapshot)
    }

    override suspend fun applyPreferencesAndPreRestoreContext(
        snapshot: AppPreferencesSnapshot,
        preRestoreRecords: List<PreRestoreDraftRecord>
    ) {
        preferencesRepository.applyPreferencesAndPreRestoreContext(snapshot, preRestoreRecords)
    }

    override suspend fun verifyPreferencesMatch(expected: AppPreferencesSnapshot): Boolean {
        return preferencesRepository.readPreferencesSnapshot() == expected
    }

    override suspend fun verifyPreferencesAndPreRestoreContext(
        expectedPrefs: AppPreferencesSnapshot,
        expectedRecords: List<PreRestoreDraftRecord>
    ): Boolean {
        return preferencesRepository.readPreferencesSnapshot() == expectedPrefs &&
            preferencesRepository.readPreRestoreDraftRecords() == expectedRecords
    }
}

class FilePreventiveBackupStore(
    context: Context
) : PreventiveBackupStore {
    private val stagingDir = File(context.filesDir, "backup_staging")
    private val preventiveFile = File(stagingDir, "preventive_restore_backup.avb")
    private val preventiveContextFile = File(stagingDir, "preventive_restore_context.json")
    private val inProgressFlagFile = File(stagingDir, "restore_in_progress.flag")

    override fun hasPendingInterruptedRestoreSync(): Boolean {
        return inProgressFlagFile.exists()
    }

    override suspend fun saveAndVerifyPreventiveBackup(
        avbPayload: String,
        expected: BackupSnapshot
    ): Result<Unit> {
        return try {
            writeAtomically(preventiveFile, avbPayload)
            if (!preventiveFile.exists() || preventiveFile.length() == 0L) {
                throw IllegalStateException("Arquivo de backup preventivo não foi gravado corretamente.")
            }
            val readBack = preventiveFile.readText(StandardCharsets.UTF_8)
            val decoded = BackupManager.validateAndDecodeAvb(readBack)
            if (decoded.folders.size != expected.folders.size ||
                decoded.notes.size != expected.notes.size ||
                decoded.theme != expected.theme ||
                decoded.viewMode != expected.viewMode ||
                decoded.defaultPaper != expected.defaultPaper ||
                decoded.fontSize != expected.fontSize
            ) {
                throw IllegalStateException("Validação do backup preventivo divergiu dos dados atuais.")
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun savePreventivePreRestoreContext(records: List<PreRestoreDraftRecord>) {
        val encoded = UserPreferencesRepository.encodePreRestoreRecords(records)
        writeAtomically(preventiveContextFile, encoded)
    }

    override suspend fun readPreventivePreRestoreContext(): List<PreRestoreDraftRecord> {
        if (!preventiveContextFile.exists()) return emptyList()
        return UserPreferencesRepository.decodePreRestoreRecords(
            preventiveContextFile.readText(StandardCharsets.UTF_8)
        )
    }

    override suspend fun markRestoreInProgress() {
        writeAtomically(inProgressFlagFile, System.currentTimeMillis().toString())
        if (!inProgressFlagFile.exists()) {
            throw IllegalStateException("Não foi possível confirmar o marcador de restauração em andamento.")
        }
    }

    override suspend fun clearRestoreInProgressAndCleanup() {
        if (inProgressFlagFile.exists()) {
            inProgressFlagFile.delete()
        }
        if (preventiveFile.exists()) {
            preventiveFile.delete()
        }
        if (preventiveContextFile.exists()) {
            preventiveContextFile.delete()
        }
    }

    override suspend fun readPreventiveBackupPayload(): String? {
        if (!preventiveFile.exists()) return null
        return preventiveFile.readText(StandardCharsets.UTF_8)
    }

    override suspend fun isRestoreInProgress(): Boolean {
        return inProgressFlagFile.exists()
    }

    private fun writeAtomically(target: File, content: String) {
        if (!stagingDir.exists() && !stagingDir.mkdirs()) {
            throw IllegalStateException("Não foi possível criar diretório de proteção para restauração.")
        }
        val temp = File(stagingDir, "${target.name}.tmp")
        FileOutputStream(temp).use { fos ->
            fos.write(content.toByteArray(StandardCharsets.UTF_8))
            fos.flush()
            try {
                fos.fd.sync()
            } catch (_: SyncFailedException) {
                // Alguns sistemas de arquivos virtuais não suportam fsync explícito.
            }
        }
        if (target.exists()) {
            target.delete()
        }
        if (!temp.renameTo(target)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }
}

class BackupRestoreCoordinator(
    private val roomPort: RoomBackupPort,
    private val preferencesPort: PreferencesBackupPort,
    private val preventiveStore: PreventiveBackupStore
) {
    private val restoreMutex = Mutex()

    constructor(
        context: Context,
        notesRepository: NotesRepository,
        preferencesRepository: UserPreferencesRepository
    ) : this(
        roomPort = RepositoryRoomBackupPort(notesRepository),
        preferencesPort = DataStorePreferencesBackupPort(preferencesRepository),
        preventiveStore = FilePreventiveBackupStore(context)
    )

    fun hasPendingInterruptedRestoreSync(): Boolean = preventiveStore.hasPendingInterruptedRestoreSync()

    suspend fun getPendingDraftCount(): Int = roomPort.getPendingDraftCheckpointCount()

    suspend fun recoverInterruptedRestoreIfNeeded(): Boolean = restoreMutex.withLock {
        if (!preventiveStore.isRestoreInProgress()) {
            runCatching { preventiveStore.clearRestoreInProgressAndCleanup() }
            return@withLock false
        }
        val preventivePayload = preventiveStore.readPreventiveBackupPayload() ?: return@withLock false
        return@withLock try {
            val previousSnapshot = BackupManager.validateAndDecodeAvb(preventivePayload)
            val previousPrefs = AppPreferencesSnapshot(
                theme = previousSnapshot.theme,
                viewMode = previousSnapshot.viewMode,
                defaultPaper = previousSnapshot.defaultPaper,
                fontSize = previousSnapshot.fontSize
            )
            val previousRestoreRecords = preventiveStore.readPreventivePreRestoreContext()
            roomPort.replaceDatabaseWithBackup(previousSnapshot).getOrThrow()
            preferencesPort.applyPreferencesAndPreRestoreContext(previousPrefs, previousRestoreRecords)
            val dbOk = roomPort.verifyDatabaseMatches(previousSnapshot)
            val prefsOk = preferencesPort.verifyPreferencesAndPreRestoreContext(previousPrefs, previousRestoreRecords)
            if (dbOk && prefsOk) {
                preventiveStore.clearRestoreInProgressAndCleanup()
                true
            } else {
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    suspend fun restoreSafely(avbContent: String, password: String?): SafeRestoreResult =
        restoreMutex.withLock {
            // Passo 1: validar completamente o arquivo de entrada antes de tocar qualquer estado local
            val targetSnapshot = try {
                BackupManager.validateAndDecodeAvb(avbContent, password)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock SafeRestoreResult.Failure(
                    stage = RestoreStage.VALIDATION,
                    userMessage = e.message ?: "Arquivo de backup inválido ou incompatível com o AnoteVocê.",
                    rollbackAttempted = false,
                    rollbackSucceeded = true,
                    cause = e
                )
            }

            // Passo 2: capturar estado atual (incluindo proveniência de rascunhos locais) e validar backup preventivo em disco
            val previousPrefs: AppPreferencesSnapshot
            val previousRestoreRecords: List<PreRestoreDraftRecord>
            val mergedPostRestoreRecords: List<PreRestoreDraftRecord>
            val previousSnapshot: BackupSnapshot
            try {
                previousPrefs = preferencesPort.readPreferencesSnapshot()
                previousRestoreRecords = preferencesPort.readPreRestoreDraftRecords()
                mergedPostRestoreRecords = roomPort.capturePreRestoreDraftRecords(previousRestoreRecords)
                previousSnapshot = roomPort.captureDatabaseSnapshot(previousPrefs)
                val preventivePayload = BackupManager.exportUnencryptedAvb(previousSnapshot)
                preventiveStore.saveAndVerifyPreventiveBackup(preventivePayload, previousSnapshot).getOrThrow()
                preventiveStore.savePreventivePreRestoreContext(previousRestoreRecords)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock SafeRestoreResult.Failure(
                    stage = RestoreStage.PREVENTIVE_BACKUP,
                    userMessage = "Não foi possível criar e validar o backup preventivo antes da restauração. Nenhum dado atual foi alterado.",
                    rollbackAttempted = false,
                    rollbackSucceeded = true,
                    cause = e
                )
            }

            // Passo 3: registrar marcador de restauração em andamento
            try {
                preventiveStore.markRestoreInProgress()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withLock SafeRestoreResult.Failure(
                    stage = RestoreStage.PREVENTIVE_BACKUP,
                    userMessage = "Não foi possível preparar a trava de segurança da restauração. Nenhum dado foi alterado.",
                    rollbackAttempted = false,
                    rollbackSucceeded = true,
                    cause = e
                )
            }

            // Passo 4: substituir Room em transação única preservando draft_checkpoint
            val roomResult = try {
                roomPort.replaceDatabaseWithBackup(targetSnapshot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }

            if (roomResult.isFailure) {
                val err = roomResult.exceptionOrNull()
                val dbStillIntact = runCatching { roomPort.verifyDatabaseMatches(previousSnapshot) }
                    .getOrDefault(false)
                val finalRollbackOk = if (dbStillIntact) {
                    runCatching { preventiveStore.clearRestoreInProgressAndCleanup() }
                    true
                } else {
                    attemptRollback(previousSnapshot, previousPrefs, previousRestoreRecords)
                }
                return@withLock SafeRestoreResult.Failure(
                    stage = RestoreStage.DATABASE_REPLACE,
                    userMessage = if (finalRollbackOk) {
                        "Falha ao gravar as notas e pastas no banco local. Seus dados anteriores foram preservados."
                    } else {
                        "Falha ao gravar os dados e ao confirmar reversão. O backup preventivo foi mantido para recuperação."
                    },
                    rollbackAttempted = true,
                    rollbackSucceeded = finalRollbackOk,
                    cause = err
                )
            }

            // Passo 5: atualizar preferências + proveniência de rascunhos atomicamente e validar consistência final Room + DataStore
            val targetPrefs = AppPreferencesSnapshot(
                theme = targetSnapshot.theme,
                viewMode = targetSnapshot.viewMode,
                defaultPaper = targetSnapshot.defaultPaper,
                fontSize = targetSnapshot.fontSize
            )

            var failureStage = RestoreStage.PREFERENCES_UPDATE
            try {
                preferencesPort.applyPreferencesAndPreRestoreContext(targetPrefs, mergedPostRestoreRecords)
                failureStage = RestoreStage.POST_RESTORE_VERIFICATION
                val dbVerified = roomPort.verifyDatabaseMatches(targetSnapshot)
                val prefsVerified = preferencesPort.verifyPreferencesAndPreRestoreContext(targetPrefs, mergedPostRestoreRecords)
                if (!dbVerified || !prefsVerified) {
                    throw IllegalStateException("Inconsistência detectada na verificação pós-restauração.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val rollbackOk = attemptRollback(previousSnapshot, previousPrefs, previousRestoreRecords)
                return@withLock SafeRestoreResult.Failure(
                    stage = failureStage,
                    userMessage = if (rollbackOk) {
                        "Falha durante a restauração. Os dados e configurações anteriores foram revertidos com segurança."
                    } else {
                        "Falha na restauração e na reversão automática. O backup preventivo foi preservado."
                    },
                    rollbackAttempted = true,
                    rollbackSucceeded = rollbackOk,
                    cause = e
                )
            }

            // Passo 6: limpar backup preventivo temporário somente após confirmação total
            val preservedDrafts = runCatching { roomPort.getPendingDraftCheckpointCount() }.getOrDefault(0)
            runCatching { preventiveStore.clearRestoreInProgressAndCleanup() }

            SafeRestoreResult.Success(
                foldersCount = targetSnapshot.folders.size,
                notesCount = targetSnapshot.notes.size,
                preservedDraftsCount = preservedDrafts
            )
        }

    private suspend fun attemptRollback(
        fallbackSnapshot: BackupSnapshot,
        fallbackPrefs: AppPreferencesSnapshot,
        fallbackRestoreRecords: List<PreRestoreDraftRecord>
    ): Boolean {
        return try {
            val preventiveSnapshot = preventiveStore.readPreventiveBackupPayload()
                ?.let { runCatching { BackupManager.validateAndDecodeAvb(it) }.getOrNull() }
                ?: fallbackSnapshot
            val preventivePrefs = AppPreferencesSnapshot(
                theme = preventiveSnapshot.theme,
                viewMode = preventiveSnapshot.viewMode,
                defaultPaper = preventiveSnapshot.defaultPaper,
                fontSize = preventiveSnapshot.fontSize
            )
            val preventiveRestoreRecords = runCatching {
                preventiveStore.readPreventivePreRestoreContext()
            }.getOrDefault(fallbackRestoreRecords)

            val rollbackDbResult = roomPort.replaceDatabaseWithBackup(preventiveSnapshot)
            if (rollbackDbResult.isFailure) return false

            preferencesPort.applyPreferencesAndPreRestoreContext(preventivePrefs, preventiveRestoreRecords)
            val dbOk = roomPort.verifyDatabaseMatches(preventiveSnapshot)
            val prefsOk = preferencesPort.verifyPreferencesAndPreRestoreContext(preventivePrefs, preventiveRestoreRecords)
            if (dbOk && prefsOk) {
                runCatching { preventiveStore.clearRestoreInProgressAndCleanup() }
                true
            } else {
                false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
}

object BackupFileStorageHelper {
    private const val MAX_AVB_BYTES = 50L * 1024 * 1024 // 50 MB limite seguro contra OOM
    private const val SHARED_BACKUPS_DIR = "shared_backups"

    fun ensureAvbExtension(fileName: String): String {
        val trimmed = fileName.trim().ifBlank { "AnoteVoce_backup_${System.currentTimeMillis()}" }
        return if (trimmed.lowercase().endsWith(BackupManager.FILE_EXTENSION)) {
            trimmed
        } else {
            "$trimmed${BackupManager.FILE_EXTENSION}"
        }
    }

    fun queryDisplayName(contentResolver: ContentResolver, uri: Uri): String? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0) cursor.getString(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    fun queryFileSize(contentResolver: ContentResolver, uri: Uri): Long? {
        return runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (idx >= 0 && !cursor.isNull(idx)) cursor.getLong(idx) else null
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    fun readAvbContentSafely(contentResolver: ContentResolver, uri: Uri): Result<String> {
        return try {
            val displayName = queryDisplayName(contentResolver, uri)
            if (!displayName.isNullOrBlank() && !BackupManager.isValidAvbFileName(displayName)) {
                return Result.failure(
                    BackupValidationException.InvalidStructure(
                        "Arquivo rejeitado ($displayName): selecione um arquivo de backup válido com extensão .avb."
                    )
                )
            }

            val reportedSize = queryFileSize(contentResolver, uri)
            if (reportedSize != null && reportedSize > MAX_AVB_BYTES) {
                return Result.failure(
                    BackupValidationException.InvalidStructure(
                        "O arquivo selecionado excede o tamanho máximo suportado."
                    )
                )
            }

            val bytes = contentResolver.openInputStream(uri)?.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_AVB_BYTES) {
                        throw BackupValidationException.InvalidStructure(
                            "O arquivo de backup excede o limite seguro suportado."
                        )
                    }
                    out.write(buffer, 0, read)
                }
                out.toByteArray()
            } ?: return Result.failure(
                BackupValidationException.InvalidStructure("Não foi possível abrir o arquivo selecionado.")
            )

            if (bytes.isEmpty()) {
                return Result.failure(
                    BackupValidationException.InvalidStructure("O arquivo de backup selecionado está vazio.")
                )
            }

            Result.success(String(bytes, StandardCharsets.UTF_8))
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun writeAvbFileAndEnsureExtension(
        contentResolver: ContentResolver,
        uri: Uri,
        payload: String
    ): Result<String> {
        return try {
            val bytes = payload.toByteArray(StandardCharsets.UTF_8)
            val stream = contentResolver.openOutputStream(uri, "wt")
                ?: contentResolver.openOutputStream(uri)
                ?: throw IllegalStateException("Não foi possível abrir o destino para gravar o backup.")
            stream.use { os ->
                os.write(bytes)
                os.flush()
            }

            var currentName = queryDisplayName(contentResolver, uri) ?: "AnoteVoce_backup.avb"
            if (!BackupManager.isValidAvbFileName(currentName)) {
                val renamedUri = runCatching {
                    DocumentsContract.renameDocument(
                        contentResolver,
                        uri,
                        ensureAvbExtension(currentName)
                    )
                }.getOrNull()
                if (renamedUri != null) {
                    currentName = queryDisplayName(contentResolver, renamedUri)
                        ?: ensureAvbExtension(currentName)
                }
            }
            Result.success(currentName)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun createShareableBackupUri(context: Context, fileName: String, payload: String): Uri {
        val safeName = ensureAvbExtension(fileName).replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val shareDir = File(context.cacheDir, SHARED_BACKUPS_DIR)
        if (!shareDir.exists() && !shareDir.mkdirs()) {
            throw IllegalStateException("Não foi possível preparar diretório temporário de compartilhamento.")
        }
        // Limpa arquivos temporários anteriores de compartilhamento para evitar acúmulo
        shareDir.listFiles()?.forEach { existing ->
            if (existing.isFile) {
                existing.delete()
            }
        }
        val targetFile = File(shareDir, safeName)
        FileOutputStream(targetFile).use { fos ->
            fos.write(payload.toByteArray(StandardCharsets.UTF_8))
            fos.flush()
        }
        if (!targetFile.exists() || targetFile.length() == 0L) {
            throw IllegalStateException("Falha ao gerar arquivo .avb para compartilhamento.")
        }
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            targetFile
        )
    }

    fun createBackupShareIntent(context: Context, shareUri: Uri, fileName: String): Intent {
        return Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, shareUri)
            putExtra(Intent.EXTRA_SUBJECT, fileName)
            clipData = ClipData.newUri(context.contentResolver, fileName, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
