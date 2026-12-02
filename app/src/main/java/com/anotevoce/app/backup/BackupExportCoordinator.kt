package com.anotevoce.app.backup

import android.content.Context
import android.net.Uri
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.repository.NotesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

enum class BackupExportOperation {
    SAVE_TO_DEVICE,
    SHARE
}

sealed interface BackupExportPhase {
    data object Idle : BackupExportPhase
    data class PreparingPayload(
        val operation: BackupExportOperation,
        val encrypted: Boolean
    ) : BackupExportPhase

    data class AwaitingSaveDestination(val fileName: String) : BackupExportPhase
    data class WritingToDevice(val fileName: String) : BackupExportPhase
    data class PreparingShare(val fileName: String) : BackupExportPhase
}

data class BackupExportUiState(
    val phase: BackupExportPhase = BackupExportPhase.Idle
) {
    val isBusy: Boolean
        get() = phase !is BackupExportPhase.Idle

    val statusMessage: String?
        get() = when (val current = phase) {
            BackupExportPhase.Idle -> null
            is BackupExportPhase.PreparingPayload -> when (current.operation) {
                BackupExportOperation.SAVE_TO_DEVICE ->
                    if (current.encrypted) "Criptografando e preparando backup (.avb)..."
                    else "Gerando arquivo de backup (.avb)..."

                BackupExportOperation.SHARE ->
                    if (current.encrypted) "Criptografando backup para compartilhamento..."
                    else "Preparando backup para compartilhamento..."
            }

            is BackupExportPhase.AwaitingSaveDestination -> "Aguardando escolha do local para salvar..."
            is BackupExportPhase.WritingToDevice -> "Salvando arquivo de backup (.avb)..."
            is BackupExportPhase.PreparingShare -> "Preparando compartilhamento (.avb)..."
        }
}

sealed class BackupExportPrepareResult {
    data class ReadyToPickDestination(val token: Long, val fileName: String) : BackupExportPrepareResult()
    data object AlreadyInProgress : BackupExportPrepareResult()
    data class Failure(val userMessage: String, val cause: Throwable? = null) : BackupExportPrepareResult()
}

sealed class BackupExportSaveResult {
    data class Success(val savedName: String) : BackupExportSaveResult()
    data object CancelledOrUnavailable : BackupExportSaveResult()
    data class Failure(val userMessage: String, val cause: Throwable? = null) : BackupExportSaveResult()
}

sealed class BackupExportShareResult {
    data object Launched : BackupExportShareResult()
    data object AlreadyInProgress : BackupExportShareResult()
    data class Failure(val userMessage: String, val cause: Throwable? = null) : BackupExportShareResult()
}

interface BackupExportGateway {
    suspend fun captureSnapshot(): BackupSnapshot
    suspend fun buildAvbPayload(snapshot: BackupSnapshot, password: String): String
    suspend fun writeToDevice(uri: Uri, payload: String): Result<String>
    suspend fun createShareUri(fileName: String, payload: String): Uri
}

class AppBackupExportGateway(
    private val context: Context,
    private val notesRepository: NotesRepository,
    private val preferencesRepository: UserPreferencesRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) : BackupExportGateway {

    override suspend fun captureSnapshot(): BackupSnapshot = withContext(ioDispatcher) {
        val prefs = preferencesRepository.readPreferencesSnapshot()
        notesRepository.captureCurrentDatabaseSnapshot(prefs)
    }

    override suspend fun buildAvbPayload(snapshot: BackupSnapshot, password: String): String =
        withContext(defaultDispatcher) {
            if (password.isNotBlank()) {
                BackupManager.exportEncryptedAvb(snapshot, password)
            } else {
                BackupManager.exportUnencryptedAvb(snapshot)
            }
        }

    override suspend fun writeToDevice(uri: Uri, payload: String): Result<String> =
        withContext(ioDispatcher) {
            BackupFileStorageHelper.writeAvbFileAndEnsureExtension(
                contentResolver = context.contentResolver,
                uri = uri,
                payload = payload
            )
        }

    override suspend fun createShareUri(fileName: String, payload: String): Uri =
        withContext(ioDispatcher) {
            BackupFileStorageHelper.createShareableBackupUri(
                context = context,
                fileName = fileName,
                payload = payload
            )
        }
}

/**
 * Coordenador único de estado e exclusividade para exportação de backups (.avb).
 * Garante no máximo uma exportação ativa por vez, bloqueia acionamentos duplicados
 * e mantém a UI sincronizada com o estado real da operação.
 */
class BackupExportCoordinator(
    private val gateway: BackupExportGateway
) {
    constructor(
        context: Context,
        notesRepository: NotesRepository,
        preferencesRepository: UserPreferencesRepository
    ) : this(
        gateway = AppBackupExportGateway(
            context = context,
            notesRepository = notesRepository,
            preferencesRepository = preferencesRepository
        )
    )

    private val stateLock = Any()
    private val _state = MutableStateFlow(BackupExportUiState())
    val state: StateFlow<BackupExportUiState> = _state.asStateFlow()

    private var activeToken: Long = 0L
    private var nextTokenCounter: Long = 0L
    private var pendingSavePayload: String? = null
    private var pendingSaveFileName: String? = null

    fun defaultBackupFileName(nowMs: Long = System.currentTimeMillis()): String =
        "AnoteVoce_backup_$nowMs.avb"

    suspend fun prepareSaveExport(
        password: String,
        fileName: String = defaultBackupFileName()
    ): BackupExportPrepareResult {
        val token = synchronized(stateLock) {
            if (_state.value.isBusy) {
                return BackupExportPrepareResult.AlreadyInProgress
            }
            val issued = ++nextTokenCounter
            activeToken = issued
            pendingSavePayload = null
            pendingSaveFileName = null
            _state.value = BackupExportUiState(
                BackupExportPhase.PreparingPayload(
                    operation = BackupExportOperation.SAVE_TO_DEVICE,
                    encrypted = password.isNotBlank()
                )
            )
            issued
        }

        return try {
            val snapshot = gateway.captureSnapshot()
            val payload = gateway.buildAvbPayload(snapshot, password)
            val stored = synchronized(stateLock) {
                if (activeToken != token) {
                    false
                } else {
                    pendingSavePayload = payload
                    pendingSaveFileName = fileName
                    _state.value = BackupExportUiState(BackupExportPhase.AwaitingSaveDestination(fileName))
                    true
                }
            }
            if (!stored) {
                BackupExportPrepareResult.Failure("Exportação cancelada antes da conclusão.")
            } else {
                BackupExportPrepareResult.ReadyToPickDestination(token = token, fileName = fileName)
            }
        } catch (e: CancellationException) {
            resetIfActive(token)
            throw e
        } catch (e: Exception) {
            resetIfActive(token)
            BackupExportPrepareResult.Failure(
                userMessage = e.message ?: "Não foi possível preparar o arquivo .avb.",
                cause = e
            )
        }
    }

    fun cancelPendingSave(token: Long? = null): Boolean {
        return synchronized(stateLock) {
            if (_state.value.phase !is BackupExportPhase.AwaitingSaveDestination) {
                return@synchronized false
            }
            if (token != null && activeToken != token) {
                return@synchronized false
            }
            clearToIdleLocked()
            true
        }
    }

    suspend fun completeSaveToUri(uri: Uri?): BackupExportSaveResult {
        if (uri == null) {
            cancelPendingSave()
            return BackupExportSaveResult.CancelledOrUnavailable
        }

        val (token, payload) = synchronized(stateLock) {
            val currentPhase = _state.value.phase
            val payload = pendingSavePayload
            if (currentPhase !is BackupExportPhase.AwaitingSaveDestination || payload == null) {
                return BackupExportSaveResult.CancelledOrUnavailable
            }
            val currentToken = activeToken
            val targetName = pendingSaveFileName ?: currentPhase.fileName
            pendingSavePayload = null
            pendingSaveFileName = null
            _state.value = BackupExportUiState(BackupExportPhase.WritingToDevice(targetName))
            currentToken to payload
        }

        return try {
            val result = gateway.writeToDevice(uri, payload)
            result.fold(
                onSuccess = { savedName -> BackupExportSaveResult.Success(savedName) },
                onFailure = { err ->
                    if (err is CancellationException) throw err
                    BackupExportSaveResult.Failure(
                        userMessage = err.message ?: "Não foi possível gravar o arquivo de backup .avb no aparelho.",
                        cause = err
                    )
                }
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            BackupExportSaveResult.Failure(
                userMessage = e.message ?: "Não foi possível gravar o arquivo de backup .avb no aparelho.",
                cause = e
            )
        } finally {
            resetIfActive(token)
        }
    }

    suspend fun exportAndShare(
        password: String,
        fileName: String = defaultBackupFileName(),
        launchShare: suspend (Uri, String) -> Unit
    ): BackupExportShareResult {
        val token = synchronized(stateLock) {
            if (_state.value.isBusy) {
                return BackupExportShareResult.AlreadyInProgress
            }
            val issued = ++nextTokenCounter
            activeToken = issued
            pendingSavePayload = null
            pendingSaveFileName = null
            _state.value = BackupExportUiState(
                BackupExportPhase.PreparingPayload(
                    operation = BackupExportOperation.SHARE,
                    encrypted = password.isNotBlank()
                )
            )
            issued
        }

        return try {
            val snapshot = gateway.captureSnapshot()
            val payload = gateway.buildAvbPayload(snapshot, password)
            updatePhaseIfActive(token, BackupExportPhase.PreparingShare(fileName))
            val shareUri = gateway.createShareUri(fileName, payload)
            launchShare(shareUri, fileName)
            BackupExportShareResult.Launched
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            BackupExportShareResult.Failure(
                userMessage = e.message ?: "Não foi possível preparar o arquivo .avb para compartilhamento.",
                cause = e
            )
        } finally {
            resetIfActive(token)
        }
    }

    private fun updatePhaseIfActive(token: Long, phase: BackupExportPhase) {
        synchronized(stateLock) {
            if (activeToken == token) {
                _state.value = BackupExportUiState(phase)
            }
        }
    }

    private fun resetIfActive(token: Long) {
        synchronized(stateLock) {
            if (activeToken == token) {
                clearToIdleLocked()
            }
        }
    }

    private fun clearToIdleLocked() {
        pendingSavePayload = null
        pendingSaveFileName = null
        activeToken = 0L
        _state.value = BackupExportUiState(BackupExportPhase.Idle)
    }
}
