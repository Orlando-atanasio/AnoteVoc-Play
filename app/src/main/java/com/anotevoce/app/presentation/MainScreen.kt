package com.anotevoce.app.presentation

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.FormatAlignLeft
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anotevoce.app.AnoteVoceApp
import com.anotevoce.app.R
import com.anotevoce.app.backup.BackupEnvelopeInspection
import com.anotevoce.app.backup.BackupExportPrepareResult
import com.anotevoce.app.backup.BackupExportSaveResult
import com.anotevoce.app.backup.BackupExportShareResult
import com.anotevoce.app.backup.BackupExportUiState
import com.anotevoce.app.backup.BackupFileStorageHelper
import com.anotevoce.app.backup.BackupManager
import com.anotevoce.app.backup.BackupValidationException
import com.anotevoce.app.backup.RestoreStage
import com.anotevoce.app.backup.SafeRestoreResult
import com.anotevoce.app.domain.model.*
import com.anotevoce.app.domain.search.AppSearch
import com.anotevoce.app.domain.search.NoteSearchIndex
import com.anotevoce.app.presentation.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun <T> collectStateWhileActive(
    flow: Flow<T>,
    active: Boolean,
    initial: T,
    onEmission: ((T) -> Unit)? = null
): State<T> {
    val state = remember { mutableStateOf(initial) }
    val currentOnEmission by rememberUpdatedState(onEmission)
    LaunchedEffect(flow, active) {
        if (active) {
            flow.collect { value ->
                state.value = value
                currentOnEmission?.invoke(value)
            }
        }
    }
    return state
}

internal fun PaperTone.gridWallpaperDrawableResOrNull(): Int? = when (this) {
    PaperTone.BOTANICO_FLORAL -> R.drawable.papel_floral
    PaperTone.LUA_NUVENS -> R.drawable.papel_lua
    PaperTone.SALVIA_BOTANICA -> R.drawable.papel_salvia
    PaperTone.AREIA_TERRACOTA -> R.drawable.papel_terracota
    else -> null
}

@Composable
internal fun rememberOnDemandGridPaperPainterLookup(
    isGridMode: Boolean,
    notes: List<Note>,
    painterLoader: @Composable (Int) -> Painter = { resId -> painterResource(id = resId) }
): (PaperTone) -> Painter? {
    val activeImageTonesInNotes = remember(isGridMode, notes) {
        if (!isGridMode || notes.isEmpty()) {
            emptySet()
        } else {
            buildSet {
                for (note in notes) {
                    if (note.paperTone.gridWallpaperDrawableResOrNull() != null) {
                        add(note.paperTone)
                        if (size == 4) break
                    }
                }
            }
        }
    }

    val previouslyLoadedTones = remember { HashSet<PaperTone>(4) }
    SideEffect {
        if (activeImageTonesInNotes.isNotEmpty()) {
            previouslyLoadedTones.addAll(activeImageTonesInNotes)
        }
    }

    val floralPainter = if (
        PaperTone.BOTANICO_FLORAL in activeImageTonesInNotes ||
        PaperTone.BOTANICO_FLORAL in previouslyLoadedTones
    ) {
        painterLoader(R.drawable.papel_floral)
    } else null

    val luaPainter = if (
        PaperTone.LUA_NUVENS in activeImageTonesInNotes ||
        PaperTone.LUA_NUVENS in previouslyLoadedTones
    ) {
        painterLoader(R.drawable.papel_lua)
    } else null

    val salviaPainter = if (
        PaperTone.SALVIA_BOTANICA in activeImageTonesInNotes ||
        PaperTone.SALVIA_BOTANICA in previouslyLoadedTones
    ) {
        painterLoader(R.drawable.papel_salvia)
    } else null

    val terracotaPainter = if (
        PaperTone.AREIA_TERRACOTA in activeImageTonesInNotes ||
        PaperTone.AREIA_TERRACOTA in previouslyLoadedTones
    ) {
        painterLoader(R.drawable.papel_terracota)
    } else null

    return remember(
        floralPainter,
        luaPainter,
        salviaPainter,
        terracotaPainter
    ) {
        { tone ->
            when (tone) {
                PaperTone.BOTANICO_FLORAL -> floralPainter
                PaperTone.LUA_NUVENS -> luaPainter
                PaperTone.SALVIA_BOTANICA -> salviaPainter
                PaperTone.AREIA_TERRACOTA -> terracotaPainter
                else -> null
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    app: AnoteVoceApp,
    currentTheme: String = "day",
    sharedNote: Pair<String, String>? = null,
    onClearSharedNote: () -> Unit = {},
    startupRecoveryNotice: String? = null,
    onClearStartupRecoveryNotice: () -> Unit = {}
) {
    val context = LocalContext.current
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    var activeView by remember { mutableStateOf("all") } // "all", "pinned", "trash", "folder:ID", "pro", "settings", "tips"
    var activeFolderId by remember { mutableStateOf<String?>(null) }
    var editingNoteId by remember { mutableStateOf<String?>(null) }
    var isCreatingNewNote by remember { mutableStateOf(false) }

    var targetFolderForNewNote by remember { mutableStateOf<String?>(null) }
    var sharedTitle by remember { mutableStateOf("") }
    var sharedContent by remember { mutableStateOf("") }
    var initialPaperToneForEditor by remember { mutableStateOf(PaperTone.MINIMALIST_PRO) }
    var showShareFolderPickerDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var isCreatingFolderFromShare by remember { mutableStateOf(false) }

    var recoveryDraftIdForEditor by remember { mutableStateOf<String?>(null) }
    var recoveryAsCopyForEditor by remember { mutableStateOf(false) }
    var snoozedRecoveryDraftIds by remember { mutableStateOf(setOf<String>()) }

    LaunchedEffect(startupRecoveryNotice) {
        if (!startupRecoveryNotice.isNullOrBlank()) {
            Toast.makeText(context, startupRecoveryNotice, Toast.LENGTH_LONG).show()
            onClearStartupRecoveryNotice()
        }
    }

    // Ao receber nota compartilhada de outro app, abre diálogo de escolha de pasta antes de salvar
    LaunchedEffect(sharedNote) {
        if (sharedNote != null) {
            if (isCreatingFolderFromShare) {
                isCreatingFolderFromShare = false
                showNewFolderDialog = false
            }
            sharedTitle = sharedNote.first
            sharedContent = sharedNote.second
            showShareFolderPickerDialog = true
            onClearSharedNote()
        }
    }

    val isEditorVisible = editingNoteId != null || isCreatingNewNote
    val shouldCollectFolders = !isEditorVisible || showShareFolderPickerDialog

    val activeFoldersFlow = remember(app) { app.notesRepository.getActiveFolders() }
    val deletedFoldersFlow = remember(app) { app.notesRepository.getDeletedFolders() }
    val activeNotesFlow = remember(app) { app.notesRepository.getAllActiveNotes() }
    val deletedNotesFlow = remember(app) { app.notesRepository.getDeletedNotes() }
    val recoverableDraftsFlow = remember(app) { app.notesRepository.observeRecoverableDrafts() }
    val viewModeFlow = remember(app) { app.userPreferencesRepository.viewMode }

    var isRecoverySnapshotFresh by remember { mutableStateOf(true) }
    LaunchedEffect(isEditorVisible) {
        if (isEditorVisible) {
            isRecoverySnapshotFresh = false
        }
    }

    val folders by collectStateWhileActive(
        flow = activeFoldersFlow,
        active = shouldCollectFolders,
        initial = emptyList()
    )
    val isTrashViewActive = !isEditorVisible && activeView == "trash"
    val deletedFolders by collectStateWhileActive(
        flow = deletedFoldersFlow,
        active = isTrashViewActive,
        initial = emptyList()
    )
    val allActiveNotes by collectStateWhileActive(
        flow = activeNotesFlow,
        active = !isEditorVisible,
        initial = emptyList()
    )
    val deletedNotes by collectStateWhileActive(
        flow = deletedNotesFlow,
        active = isTrashViewActive,
        initial = emptyList()
    )
    val recoverableDrafts by collectStateWhileActive(
        flow = recoverableDraftsFlow,
        active = !isEditorVisible,
        initial = emptyList(),
        onEmission = { isRecoverySnapshotFresh = true }
    )
    val pendingRecoveryDrafts = remember(recoverableDrafts, isEditorVisible, isRecoverySnapshotFresh) {
        if (isEditorVisible || !isRecoverySnapshotFresh) emptyList() else recoverableDrafts
    }
    val activeRecoveryDialogItem = remember(pendingRecoveryDrafts, snoozedRecoveryDraftIds) {
        pendingRecoveryDrafts.firstOrNull { it.checkpoint.draftId !in snoozedRecoveryDraftIds }
    }
    val pinnedNotes = remember(allActiveNotes) {
        allActiveNotes.filter { it.isPinned }
    }
    val folderNoteCounts = remember(allActiveNotes) {
        allActiveNotes.groupingBy { it.folderId }.eachCount()
    }
    val activeFoldersById = remember(folders) {
        folders.associateBy { it.id }
    }
    val viewMode by collectStateWhileActive(
        flow = viewModeFlow,
        active = !isEditorVisible,
        initial = "list"
    )

    val notes = remember(activeView, activeFolderId, allActiveNotes, pinnedNotes, deletedNotes) {
        when {
            activeView == "pinned" -> pinnedNotes
            activeView == "trash" -> deletedNotes
            activeFolderId != null -> allActiveNotes.filter { it.folderId == activeFolderId }
            else -> allActiveNotes
        }
    }

    var isSearchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var isSearchFiltering by remember { mutableStateOf(false) }

    fun closeNoteSearch() {
        isSearchOpen = false
        searchQuery = ""
        isSearchFiltering = false
    }

    // Fecha e limpa a busca de notas ao trocar de área/pasta ou entrar em Apagados
    LaunchedEffect(activeView, activeFolderId) {
        closeNoteSearch()
    }

    val isNoteSearchActive = isSearchOpen && activeView != "trash" && searchQuery.isNotBlank()

    // Índice em memória pré-normalizado para notas ativas, mantido inativo enquanto editor estiver aberto ou pesquisa fechada
    val noteSearchIndex by produceState(
        initialValue = NoteSearchIndex(emptyList(), emptyMap()),
        allActiveNotes,
        isEditorVisible,
        isSearchOpen,
        activeView
    ) {
        if (!isEditorVisible && isSearchOpen && activeView != "trash") {
            value = withContext(Dispatchers.Default) {
                AppSearch.buildNoteSearchIndex(allActiveNotes, value.cacheById)
            }
        }
    }

    // Lista de Notas Filtradas: busca global em todas as notas ativas via AppSearch com debounce (suspensa com editor aberto)
    val filteredNotes by produceState(
        initialValue = notes,
        notes,
        allActiveNotes,
        noteSearchIndex,
        isSearchOpen,
        searchQuery,
        activeView,
        isEditorVisible
    ) {
        if (isEditorVisible) {
            isSearchFiltering = false
            return@produceState
        }
        if (!isSearchOpen || activeView == "trash" || searchQuery.isBlank()) {
            isSearchFiltering = false
            value = notes
        } else {
            isSearchFiltering = true
            delay(150L)
            val result = withContext(Dispatchers.Default) {
                val indexToUse = if (noteSearchIndex.entries.size == allActiveNotes.size) {
                    noteSearchIndex
                } else {
                    AppSearch.buildNoteSearchIndex(allActiveNotes, noteSearchIndex.cacheById)
                }
                AppSearch.searchIndexedNotes(indexToUse, searchQuery)
            }
            value = result
            isSearchFiltering = false
        }
    }

    // Painters de papel de parede carregados sob demanda apenas quando a Grade realmente precisa deles
    val getPaperPainter = rememberOnDemandGridPaperPainterLookup(
        isGridMode = !isEditorVisible && viewMode == "grid",
        notes = filteredNotes
    )

    // Seleção múltipla de notas (para exclusão rápida, etc.)
    val selectedNoteIds = remember { mutableStateListOf<String>() }
    val isSelectionMode = selectedNoteIds.isNotEmpty()
    val visibleSelectedIds by remember {
        derivedStateOf { AppSearch.filterVisibleSelection(selectedNoteIds, filteredNotes) }
    }
    val visibleSelectedIdSet by remember {
        derivedStateOf { visibleSelectedIds.toHashSet() }
    }
    var showBatchDeleteConfirmDialog by remember { mutableStateOf(false) }

    // Mantém a seleção restrita apenas às notas atualmente visíveis na lista filtrada
    LaunchedEffect(filteredNotes) {
        if (selectedNoteIds.isNotEmpty()) {
            val visibleIds = filteredNotes.mapTo(HashSet(filteredNotes.size)) { it.id }
            selectedNoteIds.retainAll(visibleIds)
        }
    }

    // Botão Voltar fecha primeiro a busca de notas quando aberta, antes da navegação padrão
    BackHandler(enabled = isSearchOpen) {
        closeNoteSearch()
    }

    // Intercepta botão voltar do celular se o modo de seleção estiver ativo
    BackHandler(enabled = isSelectionMode) {
        selectedNoteIds.clear()
    }

    var showRenameFolderDialog by remember { mutableStateOf(false) }
    var folderToRename by remember { mutableStateOf<Folder?>(null) }

    var showDeleteFolderDialog by remember { mutableStateOf(false) }
    var folderToDelete by remember { mutableStateOf<Folder?>(null) }

    var showClearTrashDialog by remember { mutableStateOf(false) }
    var trashNoteSelectedForAction by remember { mutableStateOf<Note?>(null) }

    var showBackupDialog by remember { mutableStateOf(false) }
    var showRestorePasswordDialog by remember { mutableStateOf(false) }
    var showRestoreConfirmDialog by remember { mutableStateOf(false) }
    var pendingRestoreContent by remember { mutableStateOf("") }
    var pendingRestoreHeader by remember { mutableStateOf<BackupEnvelopeInspection?>(null) }
    var pendingRestoreDraftCount by remember { mutableStateOf(0) }
    var isRestoreRunning by remember { mutableStateOf(false) }
    var restoreFeedbackTitle by remember { mutableStateOf<String?>(null) }
    var restoreFeedbackMessage by remember { mutableStateOf<String?>(null) }

    fun formatRestoreSuccessMessage(result: SafeRestoreResult.Success): String {
        val base = "Backup restaurado com segurança: ${result.notesCount} ${if (result.notesCount == 1) "anotação" else "anotações"} e ${result.foldersCount} ${if (result.foldersCount == 1) "pasta" else "pastas"}."
        return if (result.preservedDraftsCount > 0) {
            "$base\n${result.preservedDraftsCount} ${if (result.preservedDraftsCount == 1) "rascunho local pendente foi preservado" else "rascunhos locais pendentes foram preservados"} para você revisar."
        } else {
            base
        }
    }

    val createBackupFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        if (uri == null) {
            app.backupExportCoordinator.cancelPendingSave()
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            when (val result = app.backupExportCoordinator.completeSaveToUri(uri)) {
                is BackupExportSaveResult.Success -> {
                    Toast.makeText(
                        context,
                        "Backup salvo com sucesso (${result.savedName}).",
                        Toast.LENGTH_LONG
                    ).show()
                }
                is BackupExportSaveResult.Failure -> {
                    restoreFeedbackTitle = "Falha ao Salvar Backup"
                    restoreFeedbackMessage = result.userMessage
                }
                BackupExportSaveResult.CancelledOrUnavailable -> Unit
            }
        }
    }

    val restoreFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                try {
                    val content = withContext(Dispatchers.IO) {
                        BackupFileStorageHelper.readAvbContentSafely(context.contentResolver, uri)
                    }.getOrThrow()

                    val header = withContext(Dispatchers.Default) {
                        BackupManager.inspectEnvelope(content)
                    }
                    val draftCount = withContext(Dispatchers.IO) {
                        app.backupRestoreCoordinator.getPendingDraftCount()
                    }

                    pendingRestoreContent = content
                    pendingRestoreHeader = header
                    pendingRestoreDraftCount = draftCount

                    if (header.encrypted) {
                        showRestorePasswordDialog = true
                    } else {
                        showRestoreConfirmDialog = true
                    }
                } catch (e: Exception) {
                    pendingRestoreContent = ""
                    pendingRestoreHeader = null
                    restoreFeedbackTitle = "Backup Incompatível ou Inválido"
                    restoreFeedbackMessage = e.message ?: "Não foi possível validar o arquivo selecionado. Nenhum dado foi alterado."
                }
            }
        }
    }

    // Diálogos Globais (renderizados no topo para nunca ficarem ocultos sob outras telas)
    if (showBackupDialog) {
        BackupLocalDialog(
            exportStateFlow = app.backupExportCoordinator.state,
            onSaveClick = { password ->
                scope.launch {
                    when (val result = app.backupExportCoordinator.prepareSaveExport(password)) {
                        is BackupExportPrepareResult.ReadyToPickDestination -> {
                            showBackupDialog = false
                            try {
                                createBackupFileLauncher.launch(result.fileName)
                            } catch (e: CancellationException) {
                                app.backupExportCoordinator.cancelPendingSave(result.token)
                                throw e
                            } catch (e: Exception) {
                                app.backupExportCoordinator.cancelPendingSave(result.token)
                                restoreFeedbackTitle = "Erro ao Gerar Backup"
                                restoreFeedbackMessage = e.message ?: "Não foi possível abrir o seletor de arquivos do aparelho."
                            }
                        }
                        BackupExportPrepareResult.AlreadyInProgress -> Unit
                        is BackupExportPrepareResult.Failure -> {
                            restoreFeedbackTitle = "Erro ao Gerar Backup"
                            restoreFeedbackMessage = result.userMessage
                        }
                    }
                }
            },
            onShareClick = { password ->
                scope.launch {
                    val result = app.backupExportCoordinator.exportAndShare(password) { shareUri, fileName ->
                        val shareIntent = BackupFileStorageHelper.createBackupShareIntent(
                            context = context,
                            shareUri = shareUri,
                            fileName = fileName
                        )
                        context.startActivity(
                            Intent.createChooser(shareIntent, "Compartilhar Backup AnoteVocê (.avb)")
                        )
                    }
                    when (result) {
                        BackupExportShareResult.Launched -> {
                            showBackupDialog = false
                        }
                        BackupExportShareResult.AlreadyInProgress -> Unit
                        is BackupExportShareResult.Failure -> {
                            restoreFeedbackTitle = "Erro ao Compartilhar Backup"
                            restoreFeedbackMessage = result.userMessage
                        }
                    }
                }
            },
            onRestoreClick = {
                showBackupDialog = false
                restoreFileLauncher.launch(arrayOf("*/*"))
            },
            onDismiss = { showBackupDialog = false }
        )
    }

    if (showRestoreConfirmDialog) {
        val header = pendingRestoreHeader
        AlertDialog(
            onDismissRequest = {
                if (!isRestoreRunning) {
                    showRestoreConfirmDialog = false
                    pendingRestoreContent = ""
                    pendingRestoreHeader = null
                }
            },
            title = { Text("Confirmar Restauração") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Um backup preventivo dos seus dados atuais será criado e validado antes da restauração. Em seguida, suas anotações, pastas e configurações atuais serão substituídas pelo arquivo selecionado.",
                        fontSize = 13.sp
                    )
                    if (header != null) {
                        val dateText = remember(header.createdAt) {
                            SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date(header.createdAt))
                        }
                        Text(
                            "Arquivo válido do ${header.product} criado em $dateText.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (pendingRestoreDraftCount > 0) {
                        Text(
                            "Aviso: você possui $pendingRestoreDraftCount ${if (pendingRestoreDraftCount == 1) "rascunho não finalizado" else "rascunhos não finalizados"}. Ele será preservado na lista de recuperação.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (isRestoreRunning) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isRestoreRunning,
                    onClick = {
                        scope.launch {
                            isRestoreRunning = true
                            val result = withContext(Dispatchers.IO) {
                                app.backupRestoreCoordinator.restoreSafely(pendingRestoreContent, null)
                            }
                            isRestoreRunning = false
                            showRestoreConfirmDialog = false
                            pendingRestoreContent = ""
                            pendingRestoreHeader = null
                            when (result) {
                                is SafeRestoreResult.Success -> {
                                    Toast.makeText(
                                        context,
                                        formatRestoreSuccessMessage(result),
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                                is SafeRestoreResult.Failure -> {
                                    restoreFeedbackTitle = "Restauração Não Concluída"
                                    restoreFeedbackMessage = result.userMessage
                                }
                            }
                        }
                    },
                    modifier = Modifier.testTag("confirm_restore_button")
                ) { Text("Restaurar com Segurança") }
            },
            dismissButton = {
                TextButton(
                    enabled = !isRestoreRunning,
                    onClick = {
                        showRestoreConfirmDialog = false
                        pendingRestoreContent = ""
                        pendingRestoreHeader = null
                    }
                ) { Text("Cancelar") }
            }
        )
    }

    if (showRestorePasswordDialog) {
        RestorePasswordDialog(
            pendingRestoreDraftCount = pendingRestoreDraftCount,
            onRestore = { password ->
                withContext(Dispatchers.IO) {
                    app.backupRestoreCoordinator.restoreSafely(pendingRestoreContent, password)
                }
            },
            onSuccess = { result ->
                showRestorePasswordDialog = false
                pendingRestoreContent = ""
                pendingRestoreHeader = null
                Toast.makeText(
                    context,
                    formatRestoreSuccessMessage(result),
                    Toast.LENGTH_LONG
                ).show()
            },
            onTerminalFailure = { userMessage ->
                showRestorePasswordDialog = false
                pendingRestoreContent = ""
                pendingRestoreHeader = null
                restoreFeedbackTitle = "Restauração Não Concluída"
                restoreFeedbackMessage = userMessage
            },
            onDismiss = {
                showRestorePasswordDialog = false
                pendingRestoreContent = ""
                pendingRestoreHeader = null
            }
        )
    }

    if (restoreFeedbackMessage != null) {
        AlertDialog(
            onDismissRequest = {
                restoreFeedbackTitle = null
                restoreFeedbackMessage = null
            },
            title = { Text(restoreFeedbackTitle ?: "Aviso de Backup") },
            text = { Text(restoreFeedbackMessage!!) },
            confirmButton = {
                Button(
                    onClick = {
                        restoreFeedbackTitle = null
                        restoreFeedbackMessage = null
                    },
                    modifier = Modifier.testTag("backup_feedback_ok_button")
                ) { Text("Entendi") }
            }
        )
    }

    if (showClearTrashDialog) {
        AlertDialog(
            onDismissRequest = { showClearTrashDialog = false },
            title = { Text("Esvaziar lixeira") },
            text = { Text("Deseja apagar definitivamente todas as notas e pastas da lixeira? Esta ação não pode ser desfeita.") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        scope.launch {
                            app.notesRepository.clearTrash()
                            showClearTrashDialog = false
                            Toast.makeText(context, "Lixeira esvaziada", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) { Text("Esvaziar tudo") }
            },
            dismissButton = {
                TextButton(onClick = { showClearTrashDialog = false }) { Text("Cancelar") }
            }
        )
    }

    if (showBatchDeleteConfirmDialog) {
        val dialogSelectedIds = visibleSelectedIds
        val count = dialogSelectedIds.size
        LaunchedEffect(count) {
            if (count == 0) {
                showBatchDeleteConfirmDialog = false
            }
        }
        if (count > 0) {
            AlertDialog(
                onDismissRequest = { showBatchDeleteConfirmDialog = false },
                title = { Text(if (activeView == "trash") "Excluir definitivamente" else "Mover para lixeira") },
                text = {
                    Text(
                        if (activeView == "trash")
                            "Deseja excluir definitivamente $count ${if (count == 1) "nota" else "notas"}? Esta ação não pode ser desfeita."
                        else
                            "Deseja mover $count ${if (count == 1) "nota selecionada" else "notas selecionadas"} para a lixeira?"
                    )
                },
                confirmButton = {
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            val idsToDelete = dialogSelectedIds.toList()
                            if (idsToDelete.isEmpty()) {
                                showBatchDeleteConfirmDialog = false
                                return@Button
                            }
                            val deletedCount = idsToDelete.size
                            scope.launch {
                                if (activeView == "trash") {
                                    app.notesRepository.deletePermanentlyBatch(idsToDelete)
                                    Toast.makeText(context, "$deletedCount ${if (deletedCount == 1) "nota excluída" else "notas excluídas"} definitivamente", Toast.LENGTH_SHORT).show()
                                } else {
                                    app.notesRepository.moveToTrashBatch(idsToDelete)
                                    Toast.makeText(context, "$deletedCount ${if (deletedCount == 1) "nota movida" else "notas movidas"} para a lixeira", Toast.LENGTH_SHORT).show()
                                }
                                selectedNoteIds.clear()
                                showBatchDeleteConfirmDialog = false
                            }
                        }
                    ) {
                        Text(if (activeView == "trash") "Excluir de vez" else "Mover para lixeira")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showBatchDeleteConfirmDialog = false }) { Text("Cancelar") }
                }
            )
        }
    }

    if (trashNoteSelectedForAction != null) {
        AlertDialog(
            onDismissRequest = { trashNoteSelectedForAction = null },
            title = { Text(trashNoteSelectedForAction!!.displayTitle) },
            text = { Text("Escolha o que deseja fazer com esta nota apagada:") },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            val id = trashNoteSelectedForAction!!.id
                            scope.launch {
                                app.notesRepository.deletePermanently(id)
                                trashNoteSelectedForAction = null
                                Toast.makeText(context, "Nota excluída definitivamente", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Text("Excluir de vez", color = MaterialTheme.colorScheme.error)
                    }
                    Button(
                        onClick = {
                            val id = trashNoteSelectedForAction!!.id
                            scope.launch {
                                app.notesRepository.restoreNote(id)
                                trashNoteSelectedForAction = null
                                Toast.makeText(context, "Nota restaurada!", Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) {
                        Text("Restaurar")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { trashNoteSelectedForAction = null }) { Text("Voltar") }
            }
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
        ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            MainNavigationDrawerContent(
                drawerState = drawerState,
                folders = folders,
                activeView = activeView,
                activeFolderId = activeFolderId,
                allActiveNotesCount = allActiveNotes.size,
                pinnedNotesCount = pinnedNotes.size,
                folderNoteCounts = folderNoteCounts,
                onOpenSettings = {
                    closeNoteSearch()
                    scope.launch { drawerState.close() }
                    activeView = "settings"
                },
                onOpenTrash = {
                    closeNoteSearch()
                    scope.launch { drawerState.close() }
                    activeView = "trash"
                    activeFolderId = null
                },
                onSelectAll = {
                    closeNoteSearch()
                    activeView = "all"
                    activeFolderId = null
                    scope.launch { drawerState.close() }
                },
                onSelectPinned = {
                    closeNoteSearch()
                    activeView = "pinned"
                    activeFolderId = null
                    scope.launch { drawerState.close() }
                },
                onSelectFolder = { folder ->
                    closeNoteSearch()
                    activeFolderId = folder.id
                    activeView = "folder:${folder.id}"
                    scope.launch { drawerState.close() }
                },
                onRenameFolder = { folder ->
                    folderToRename = folder
                    showRenameFolderDialog = true
                },
                onDeleteFolder = { folder ->
                    folderToDelete = folder
                    showDeleteFolderDialog = true
                },
                onOpenPro = {
                    closeNoteSearch()
                    activeView = "pro"
                    scope.launch { drawerState.close() }
                },
                onNewFolder = {
                    isCreatingFolderFromShare = false
                    showNewFolderDialog = true
                },
                onCreateNewNote = {
                    targetFolderForNewNote = activeFolderId
                    initialPaperToneForEditor = PaperTone.MINIMALIST_PRO
                    isCreatingNewNote = true
                    scope.launch { drawerState.close() }
                }
            )
        }
    ) {
        Scaffold(
            topBar = {
                if (isSelectionMode) {
                    val visibleSelectedCount = visibleSelectedIds.size
                    TopAppBar(
                        title = {
                            Text(
                                text = "$visibleSelectedCount selecionada${if (visibleSelectedCount > 1) "s" else ""}",
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { selectedNoteIds.clear() }) {
                                Icon(Icons.Default.Close, contentDescription = "Cancelar seleção")
                            }
                        },
                        actions = {
                            // Selecionar tudo / Desmarcar tudo
                            val allVisibleSelected = filteredNotes.isNotEmpty() && visibleSelectedCount == filteredNotes.size
                            IconButton(
                                enabled = filteredNotes.isNotEmpty() && !isSearchFiltering,
                                onClick = {
                                    if (allVisibleSelected) {
                                        selectedNoteIds.clear()
                                    } else {
                                        selectedNoteIds.clear()
                                        selectedNoteIds.addAll(filteredNotes.map { it.id })
                                    }
                                }
                            ) {
                                Icon(
                                    if (allVisibleSelected) Icons.Default.Deselect else Icons.Default.SelectAll,
                                    contentDescription = "Selecionar tudo"
                                )
                            }

                            // Botão Lixeira
                            IconButton(
                                onClick = { showBatchDeleteConfirmDialog = true },
                                enabled = visibleSelectedCount > 0 && !isSearchFiltering
                            ) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = "Excluir selecionadas",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        )
                    )
                } else {
                    TopAppBar(
                        title = {
                            Text(
                                text = when {
                                    activeView == "pinned" -> "Fixadas"
                                    activeView == "trash" -> "Apagados"
                                    activeFolderId != null -> activeFoldersById[activeFolderId]?.name ?: "Pasta"
                                    else -> "Todas no meu phone"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                Icon(Icons.Default.Menu, contentDescription = "Menu")
                            }
                        },
                        actions = {
                            if (activeView == "trash" && (notes.isNotEmpty() || deletedFolders.isNotEmpty())) {
                                IconButton(onClick = { showClearTrashDialog = true }) {
                                    Icon(Icons.Default.DeleteSweep, contentDescription = "Esvaziar lixeira", tint = MaterialTheme.colorScheme.error)
                                }
                            }
                            if (activeView != "trash") {
                                IconButton(
                                    onClick = {
                                        if (isSearchOpen) {
                                            closeNoteSearch()
                                        } else {
                                            isSearchOpen = true
                                        }
                                    },
                                    modifier = Modifier.testTag("notes_search_toggle")
                                ) {
                                    Icon(Icons.Default.Search, contentDescription = "Pesquisar")
                                }
                            }
                            IconButton(onClick = {
                                closeNoteSearch()
                                activeView = "settings"
                            }) {
                                Icon(Icons.Default.Settings, contentDescription = "Configurações")
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )
                }
            },
            floatingActionButton = {
                if (activeView != "trash") {
                    FloatingActionButton(
                        onClick = {
                            recoveryDraftIdForEditor = null
                            recoveryAsCopyForEditor = false
                            targetFolderForNewNote = activeFolderId
                            initialPaperToneForEditor = PaperTone.MINIMALIST_PRO
                            isCreatingNewNote = true
                        },
                        containerColor = DarkBrand,
                        contentColor = GreenBrand,
                        shape = RoundedCornerShape(18.dp)
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = "Criar nota")
                    }
                }
            }
        ) { paddingValues ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .consumeWindowInsets(paddingValues)
                    .imePadding()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                // Barra de busca expansível na tela principal (indisponível na área Apagados)
                if (isSearchOpen && activeView != "trash") {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .testTag("notes_search_input"),
                        placeholder = { Text("Buscar nas suas notas...") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = { searchQuery = "" },
                                    modifier = Modifier.testTag("notes_search_clear")
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = "Limpar")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )
                }

                // Banner discreto para rascunhos recuperáveis pendentes (mesmo se o diálogo inicial foi adiado)
                if (pendingRecoveryDrafts.isNotEmpty() && activeView != "trash") {
                    val topDraftItem = pendingRecoveryDrafts.first()
                    val topDraft = topDraftItem.checkpoint
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .testTag("draft_recovery_banner"),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.History,
                                    contentDescription = "Rascunho recuperável",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = if (pendingRecoveryDrafts.size == 1) {
                                        "Rascunho não salvo: ${topDraft.displayTitle}"
                                    } else {
                                        "${pendingRecoveryDrafts.size} rascunhos não salvos disponíveis"
                                    },
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            app.notesRepository.discardDraftCheckpoint(
                                                draftId = topDraft.draftId,
                                                sessionId = topDraft.sessionId
                                            )
                                        }
                                    },
                                    modifier = Modifier.testTag("banner_discard_draft_button")
                                ) {
                                    Text("Descartar", color = MaterialTheme.colorScheme.error)
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                Button(
                                    onClick = {
                                        snoozedRecoveryDraftIds = snoozedRecoveryDraftIds - topDraft.draftId
                                    },
                                    modifier = Modifier.testTag("banner_review_draft_button")
                                ) {
                                    Text("Revisar")
                                }
                            }
                        }
                    }
                }

                // Seção de Pastas Apagadas (quando na lixeira)
                if (activeView == "trash" && deletedFolders.isNotEmpty()) {
                    Text(
                        "PASTAS NA LIXEIRA (${deletedFolders.size})",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                    )
                    deletedFolders.forEach { df ->
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 3.dp),
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(df.name, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                app.notesRepository.restoreFolderWithConflictCheck(df.id)
                                                Toast.makeText(context, "Pasta restaurada!", Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    ) {
                                        Text("Restaurar")
                                    }
                                    IconButton(
                                        onClick = {
                                            scope.launch {
                                                app.notesRepository.deleteFolderPermanently(df.id)
                                                Toast.makeText(context, "Pasta excluída definitivamente", Toast.LENGTH_SHORT).show()
                                            }
                                        },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(Icons.Default.DeleteForever, contentDescription = "Excluir pasta definitivamente", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                }

                // Seletor de Modo de Visualização (3 Modos: Lista Normal, Lista Compacta, Grade)
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val countLabel = if (activeView == "trash" && deletedFolders.isNotEmpty()) {
                        "${deletedFolders.size} ${if (deletedFolders.size == 1) "pasta" else "pastas"} · ${filteredNotes.size} ${if (filteredNotes.size == 1) "nota" else "notas"}"
                    } else {
                        "${filteredNotes.size} ${if (filteredNotes.size == 1) "nota" else "notas"}"
                    }
                    Text(
                        text = countLabel,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row {
                        IconButton(onClick = { scope.launch { app.userPreferencesRepository.setViewMode("list") } }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ViewList,
                                contentDescription = "Lista Normal",
                                tint = if (viewMode == "list") MaterialTheme.colorScheme.primary else LightMuted
                            )
                        }
                        IconButton(onClick = { scope.launch { app.userPreferencesRepository.setViewMode("compact") } }) {
                            Icon(
                                Icons.AutoMirrored.Filled.FormatAlignLeft,
                                contentDescription = "Lista Compacta",
                                tint = if (viewMode == "compact") MaterialTheme.colorScheme.primary else LightMuted
                            )
                        }
                        IconButton(onClick = { scope.launch { app.userPreferencesRepository.setViewMode("grid") } }) {
                            Icon(
                                Icons.Default.GridView,
                                contentDescription = "Grade",
                                tint = if (viewMode == "grid") MaterialTheme.colorScheme.primary else LightMuted
                            )
                        }
                    }
                }

                if (filteredNotes.isEmpty() && (activeView != "trash" || deletedFolders.isEmpty())) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = if (isNoteSearchActive) "Nenhuma nota encontrada" else "Nenhuma nota por aqui",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp,
                            modifier = Modifier.testTag("empty_notes_message")
                        )
                    }
                } else if (viewMode == "grid") {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 88.dp),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(
                            items = filteredNotes,
                            key = { it.id },
                            contentType = { "grid" }
                        ) { note ->
                            val isSelected = note.id in visibleSelectedIdSet
                            val originFolderName = AppSearch.resolveOriginFolderName(note.folderId, activeFoldersById)
                            NoteCard(
                                note = note,
                                mode = "grid",
                                originFolderName = originFolderName,
                                isSelected = isSelected,
                                isSelectionMode = isSelectionMode,
                                paperPainter = getPaperPainter(note.paperTone),
                                onLongClick = {
                                    if (!isSelectionMode) {
                                        selectedNoteIds.add(note.id)
                                    }
                                },
                                onClick = {
                                    if (isSelectionMode) {
                                        if (isSelected) {
                                            selectedNoteIds.remove(note.id)
                                        } else {
                                            selectedNoteIds.add(note.id)
                                        }
                                    } else {
                                        if (activeView == "trash") {
                                            trashNoteSelectedForAction = note
                                        } else {
                                            recoveryDraftIdForEditor = null
                                            recoveryAsCopyForEditor = false
                                            initialPaperToneForEditor = note.paperTone
                                            editingNoteId = note.id
                                        }
                                    }
                                }
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 88.dp),
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(
                            items = filteredNotes,
                            key = { it.id },
                            contentType = { viewMode }
                        ) { note ->
                            val isSelected = note.id in visibleSelectedIdSet
                            val originFolderName = AppSearch.resolveOriginFolderName(note.folderId, activeFoldersById)
                            NoteCard(
                                note = note,
                                mode = viewMode,
                                originFolderName = originFolderName,
                                isSelected = isSelected,
                                isSelectionMode = isSelectionMode,
                                onLongClick = {
                                    if (!isSelectionMode) {
                                        selectedNoteIds.add(note.id)
                                    }
                                },
                                onClick = {
                                    if (isSelectionMode) {
                                        if (isSelected) {
                                            selectedNoteIds.remove(note.id)
                                        } else {
                                            selectedNoteIds.add(note.id)
                                        }
                                    } else {
                                        if (activeView == "trash") {
                                            trashNoteSelectedForAction = note
                                        } else {
                                            recoveryDraftIdForEditor = null
                                            recoveryAsCopyForEditor = false
                                            initialPaperToneForEditor = note.paperTone
                                            editingNoteId = note.id
                                        }
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

        // Sobreposições de tela (mantêm MainScreen e posição de rolagem vivas em segundo plano)
        if (editingNoteId != null || isCreatingNewNote) {
            Surface(modifier = Modifier.fillMaxSize()) {
                EditorScreen(
                    app = app,
                    noteId = editingNoteId,
                    initialFolderId = targetFolderForNewNote ?: activeFolderId,
                    initialTitle = if (editingNoteId == null) sharedTitle else "",
                    initialContent = if (editingNoteId == null) sharedContent else "",
                    initialPaperTone = initialPaperToneForEditor,
                    recoveryDraftId = recoveryDraftIdForEditor,
                    recoveryAsCopy = recoveryAsCopyForEditor,
                    availableFolders = folders,
                    onClose = {
                        editingNoteId = null
                        isCreatingNewNote = false
                        targetFolderForNewNote = null
                        sharedTitle = ""
                        sharedContent = ""
                        initialPaperToneForEditor = PaperTone.MINIMALIST_PRO
                        recoveryDraftIdForEditor = null
                        recoveryAsCopyForEditor = false
                    }
                )
            }
        } else if (activeView == "settings") {
            Surface(modifier = Modifier.fillMaxSize()) {
                SettingsScreen(
                    currentTheme = currentTheme,
                    onThemeChange = { newTheme ->
                        scope.launch { app.userPreferencesRepository.setTheme(newTheme) }
                    },
                    onOpenTips = { activeView = "tips" },
                    onOpenPro = { activeView = "pro" },
                    onOpenBackup = { showBackupDialog = true },
                    onBack = { activeView = "all" }
                )
            }
        } else if (activeView == "tips") {
            Surface(modifier = Modifier.fillMaxSize()) {
                TipsScreen(onBack = { activeView = "settings" })
            }
        } else if (activeView == "pro") {
            Surface(modifier = Modifier.fillMaxSize()) {
                ProScreen(onBack = { activeView = "all" })
            }
        }
    }

    // Diálogo Escolha de Pasta para Nota Compartilhada de Outro Bloco
    if (showShareFolderPickerDialog) {
        AlertDialog(
            onDismissRequest = {
                recoveryDraftIdForEditor = null
                recoveryAsCopyForEditor = false
                targetFolderForNewNote = null
                initialPaperToneForEditor = PaperTone.MINIMALIST_PRO
                isCreatingNewNote = true
                showShareFolderPickerDialog = false
            },
            title = { Text("Salvar nota compartilhada") },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Escolha para onde deseja mover esta nota recebida:", fontSize = 13.sp, color = LightMuted)

                    Surface(
                        onClick = {
                            recoveryDraftIdForEditor = null
                            recoveryAsCopyForEditor = false
                            targetFolderForNewNote = null
                            initialPaperToneForEditor = PaperTone.MINIMALIST_PRO
                            isCreatingNewNote = true
                            showShareFolderPickerDialog = false
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.AutoMirrored.Filled.Notes, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("Sem pasta (Todas no meu phone)", fontWeight = FontWeight.SemiBold)
                        }
                    }

                    folders.forEach { f ->
                        Surface(
                            onClick = {
                                recoveryDraftIdForEditor = null
                                recoveryAsCopyForEditor = false
                                targetFolderForNewNote = f.id
                                initialPaperToneForEditor = PaperTone.MINIMALIST_PRO
                                isCreatingNewNote = true
                                showShareFolderPickerDialog = false
                            },
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Folder, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(f.name, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    TextButton(
                        onClick = {
                            showShareFolderPickerDialog = false
                            isCreatingFolderFromShare = true
                            showNewFolderDialog = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Criar nova pasta")
                    }
                }
            },
            confirmButton = {}
        )
    }

    // Diálogo Nova Pasta
    if (showNewFolderDialog) {
        NewFolderDialog(
            onCreateFolder = { name -> app.notesRepository.createFolder(name) },
            onFolderCreated = { newId ->
                val shouldConsumeShare = isCreatingFolderFromShare &&
                    (sharedTitle.isNotBlank() || sharedContent.isNotBlank())
                isCreatingFolderFromShare = false
                showNewFolderDialog = false
                if (shouldConsumeShare) {
                    recoveryDraftIdForEditor = null
                    recoveryAsCopyForEditor = false
                    targetFolderForNewNote = newId
                    initialPaperToneForEditor = PaperTone.MINIMALIST_PRO
                    isCreatingNewNote = true
                }
            },
            onError = { message ->
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            },
            onDismiss = {
                showNewFolderDialog = false
                if (isCreatingFolderFromShare) {
                    isCreatingFolderFromShare = false
                    sharedTitle = ""
                    sharedContent = ""
                }
            }
        )
    }

    // Diálogo Renomear Pasta
    val renameTarget = folderToRename
    if (showRenameFolderDialog && renameTarget != null) {
        RenameFolderDialog(
            folder = renameTarget,
            onRenameFolder = { id, newName -> app.notesRepository.renameFolder(id, newName) },
            onRenamed = {
                showRenameFolderDialog = false
                folderToRename = null
            },
            onError = { message ->
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            },
            onDismiss = { showRenameFolderDialog = false }
        )
    }

    // Diálogo Excluir Pasta
    if (showDeleteFolderDialog && folderToDelete != null) {
        AlertDialog(
            onDismissRequest = { showDeleteFolderDialog = false },
            title = { Text("Excluir pasta") },
            text = {
                Text("Deseja excluir a pasta \"${folderToDelete!!.name}\"? Escolha o que fazer com as notas contidas nela.")
            },
            confirmButton = {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                app.notesRepository.deleteFolderOnly(folderToDelete!!.id)
                                if (activeFolderId == folderToDelete?.id) {
                                    activeFolderId = null
                                    activeView = "all"
                                }
                                showDeleteFolderDialog = false
                                folderToDelete = null
                            }
                        }
                    ) {
                        Text("Excluir só a pasta (manter notas)")
                    }
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            scope.launch {
                                app.notesRepository.deleteFolderAndContent(folderToDelete!!.id)
                                if (activeFolderId == folderToDelete?.id) {
                                    activeFolderId = null
                                    activeView = "all"
                                }
                                showDeleteFolderDialog = false
                                folderToDelete = null
                            }
                        }
                    ) {
                        Text("Excluir pasta e todas as notas")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteFolderDialog = false }) { Text("Cancelar") }
            }
        )
    }

    // Diálogo de Recuperação de Rascunho (com detecção de conflito e fallback de pasta)
    if (activeRecoveryDialogItem != null && !showShareFolderPickerDialog) {
        val item = activeRecoveryDialogItem
        val checkpoint = item.checkpoint
        val formattedDate = remember(checkpoint.updatedAt) {
            SimpleDateFormat("dd/MM HH:mm", Locale.getDefault()).format(Date(checkpoint.updatedAt))
        }
        val openRecoveredDraft: (asCopy: Boolean) -> Unit = { asCopy ->
            recoveryDraftIdForEditor = checkpoint.draftId
            recoveryAsCopyForEditor = asCopy
            targetFolderForNewNote = item.resolvedFolderId
            initialPaperToneForEditor = checkpoint.paperTone
            if (asCopy || checkpoint.isNewNote) {
                editingNoteId = null
                isCreatingNewNote = true
            } else {
                editingNoteId = checkpoint.targetNoteId
                isCreatingNewNote = checkpoint.targetNoteId == null
            }
        }

        AlertDialog(
            onDismissRequest = {
                snoozedRecoveryDraftIds = snoozedRecoveryDraftIds + checkpoint.draftId
            },
            title = {
                Text(
                    text = when (item.conflict) {
                        DraftRecoveryConflict.TARGET_NOTE_IDENTITY_MISMATCH -> "Conflito de identidade após restauração"
                        DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY -> "Conflito ao recuperar rascunho"
                        DraftRecoveryConflict.ORIGINAL_TRASHED,
                        DraftRecoveryConflict.ORIGINAL_DELETED -> "Nota original indisponível"
                        DraftRecoveryConflict.NONE -> "Rascunho não salvo encontrado"
                    }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (checkpoint.isNewNote) {
                            "Nova anotação não finalizada · $formattedDate"
                        } else {
                            "Edição em anotação existente · $formattedDate"
                        },
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (item.isPreRestoreDraft) {
                        Text(
                            text = "Este rascunho foi criado antes de uma restauração de backup.",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    if (item.siblingDraftsCountForTarget > 1) {
                        Text(
                            text = "Existem ${item.siblingDraftsCountForTarget} rascunhos ativos vinculados a esta mesma anotação.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = checkpoint.displayTitle,
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = checkpoint.displaySnippet,
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    when (item.folderConflict) {
                        DraftFolderConflict.FOLDER_REPLACED -> {
                            Text(
                                text = "A pasta original foi substituída por outra durante a restauração; para evitar associação incorreta, o rascunho será recuperado em \"Todas no meu phone\".",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        DraftFolderConflict.FOLDER_MISSING -> {
                            Text(
                                text = "A pasta original não está mais disponível; o rascunho será recuperado em \"Todas no meu phone\".",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DraftFolderConflict.NONE -> Unit
                    }
                    when (item.conflict) {
                        DraftRecoveryConflict.TARGET_NOTE_IDENTITY_MISMATCH -> {
                            Text(
                                text = "A anotação atual com este ID não corresponde à nota ou versão original deste rascunho. A sobrescrita automática foi bloqueada para proteger seus dados; recupere como uma nova nota ou descarte.",
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY -> {
                            Text(
                                text = if (checkpoint.isNewNote) {
                                    "Já existe uma anotação com este mesmo identificador após a restauração. Recupere este rascunho como uma nova nota segura."
                                } else {
                                    "A nota original difere da base deste rascunho. Escolha recuperar como uma nova cópia segura ou substituir a nota original."
                                },
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        DraftRecoveryConflict.ORIGINAL_TRASHED -> {
                            Text(
                                text = "A nota original está em Apagados. Você pode recuperar este rascunho como uma nova nota sem perder seu conteúdo.",
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        DraftRecoveryConflict.ORIGINAL_DELETED -> {
                            Text(
                                text = "A nota original não existe mais. Você pode recuperar este rascunho como uma nova nota.",
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        DraftRecoveryConflict.NONE -> Unit
                    }
                }
            },
            confirmButton = {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    when {
                        item.requiresCopyRecovery -> {
                            Button(
                                onClick = { openRecoveredDraft(true) },
                                modifier = Modifier.testTag("dialog_recover_as_new_button")
                            ) {
                                Text("Recuperar como nova nota")
                            }
                        }
                        item.conflict == DraftRecoveryConflict.NONE -> {
                            Button(
                                onClick = { openRecoveredDraft(false) },
                                modifier = Modifier.testTag("dialog_recover_draft_button")
                            ) {
                                Text("Recuperar")
                            }
                            if (item.siblingDraftsCountForTarget > 1) {
                                TextButton(
                                    onClick = { openRecoveredDraft(true) },
                                    modifier = Modifier.testTag("dialog_recover_copy_button")
                                ) {
                                    Text("Recuperar como cópia")
                                }
                            }
                        }
                        item.conflict == DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY -> {
                            Button(
                                onClick = { openRecoveredDraft(true) },
                                modifier = Modifier.testTag("dialog_recover_copy_button")
                            ) {
                                Text("Recuperar como cópia")
                            }
                            TextButton(
                                onClick = { openRecoveredDraft(false) },
                                modifier = Modifier.testTag("dialog_recover_overwrite_button")
                            ) {
                                Text("Substituir original")
                            }
                        }
                    }
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = {
                            snoozedRecoveryDraftIds = snoozedRecoveryDraftIds + checkpoint.draftId
                        },
                        modifier = Modifier.testTag("dialog_snooze_draft_button")
                    ) {
                        Text("Depois")
                    }
                    TextButton(
                        onClick = {
                            scope.launch {
                                app.notesRepository.discardDraftCheckpoint(
                                    draftId = checkpoint.draftId,
                                    sessionId = checkpoint.sessionId
                                )
                            }
                        },
                        modifier = Modifier.testTag("dialog_discard_draft_button")
                    ) {
                        Text("Descartar", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun NoteCard(
    note: Note,
    mode: String,
    originFolderName: String = AppSearch.DEFAULT_ORIGIN_FOLDER_LABEL,
    isSelected: Boolean = false,
    isSelectionMode: Boolean = false,
    paperPainter: Painter? = null,
    onLongClick: () -> Unit = {},
    onClick: () -> Unit
) {
    val isGrid = mode == "grid"
    val isCompact = mode == "compact"
    val cardShape = remember(isGrid) { RoundedCornerShape(if (isGrid) 10.dp else 14.dp) }
    val cardBorder = if (isSelected) {
        BorderStroke(2.5.dp, GreenBrand)
    } else if (isGrid) {
        BorderStroke(0.6.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.25f))
    } else {
        null
    }

    // Cores e recursos do papel de parede da nota
    val isDarkPaper = note.paperTone == PaperTone.ELEGANCE_NOIR || note.paperTone == PaperTone.TECH_DARK

    val solidColor: Color? = when (note.paperTone) {
        PaperTone.ELEGANCE_NOIR -> Color(0xFF1B1E1C)
        PaperTone.MINIMALIST_PRO -> Color(0xFFFAF8F2)
        PaperTone.TROPICAL_VIBES -> Color(0xFFE8F4EC)
        PaperTone.TECH_DARK -> Color(0xFF121417)
        PaperTone.ARCTIC_FRESH -> Color(0xFFEBF3FA)
        else -> null
    }

    // Cor do card: se for grade, usa o tom do papel (ou transparente se tiver imagem); se for lista, usa a superfície padrão
    val cardBackground = if (isSelected) {
        GreenBrand.copy(alpha = 0.18f)
    } else if (isGrid) {
        solidColor ?: Color.Transparent
    } else {
        MaterialTheme.colorScheme.surface
    }

    // Ajuste fino da cor do texto na grade para manter legibilidade sobre papéis escuros/claros
    val titleTextColor = if (isGrid) {
        if (isDarkPaper) Color(0xFFF5F3EF) else Color(0xFF1F211D)
    } else {
        MaterialTheme.colorScheme.onSurface
    }

    val snippetTextColor = if (isGrid) {
        if (isDarkPaper) Color(0xFFCCCCCC) else Color(0xFF555750)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val accentBarColor = if (isSelected) GreenBrand else note.paperTone.accentColor

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (isGrid) Modifier.aspectRatio(0.86f) else Modifier)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .testTag("note_card_${note.id}"),
        shape = cardShape,
        border = cardBorder,
        colors = CardDefaults.cardColors(containerColor = cardBackground)
    ) {
        Box(
            modifier = if (isGrid) {
                Modifier.fillMaxSize()
            } else {
                Modifier
                    .fillMaxWidth()
                    .drawBehind {
                        drawRect(
                            color = accentBarColor,
                            size = Size(4.dp.toPx(), size.height)
                        )
                    }
            }
        ) {
            // Se for na grade e for papel com imagem, renderiza estampa de fundo via painter compartilhado
            if (isGrid && paperPainter != null) {
                Image(
                    painter = paperPainter,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                // Película bem sutil para manter o texto 100% nítido
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.White.copy(alpha = 0.12f))
                )
            }

            // Realce quando selecionado
            if (isSelected) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(GreenBrand.copy(alpha = 0.20f))
                )
            }

            // Bordinha vertical colorida na grade
            if (isGrid) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .background(accentBarColor)
                )
            }

            Column(
                modifier = Modifier
                    .then(if (isGrid) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                    .padding(
                        start = if (isGrid) 11.dp else 16.dp,
                        end = if (isCompact || isGrid) 9.dp else 14.dp,
                        top = if (isCompact || isGrid) 9.dp else 14.dp,
                        bottom = if (isCompact || isGrid) 8.dp else 12.dp
                    )
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = note.displayTitle,
                        fontWeight = FontWeight.Bold,
                        fontSize = when {
                            isGrid -> 12.5.sp
                            isCompact -> 13.sp
                            else -> 15.sp
                        },
                        lineHeight = if (isGrid) 15.5.sp else 18.sp,
                        maxLines = if (isGrid) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                        color = titleTextColor,
                        modifier = Modifier.weight(1f)
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (note.isPinned) {
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(
                                Icons.Default.PushPin,
                                contentDescription = "Fixada",
                                modifier = Modifier.size(13.dp),
                                tint = if (isGrid && isDarkPaper) Color.White else MaterialTheme.colorScheme.primary
                            )
                        }
                        if (isSelectionMode) {
                            Spacer(modifier = Modifier.width(6.dp))
                            Icon(
                                if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                contentDescription = if (isSelected) "Selecionada" else "Não selecionada",
                                modifier = Modifier.size(17.dp),
                                tint = if (isSelected) GreenBrand else LightMuted
                            )
                        }
                    }
                }

                if (!isCompact) {
                    Spacer(modifier = Modifier.height(if (isGrid) 4.dp else 6.dp))
                    Text(
                        text = note.displaySnippet,
                        fontSize = if (isGrid) 11.sp else 12.sp,
                        lineHeight = if (isGrid) 13.5.sp else 16.sp,
                        color = snippetTextColor,
                        maxLines = if (isGrid) 3 else 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (isGrid) Modifier.weight(1f, fill = true) else Modifier.fillMaxWidth()
                    )
                }

                Spacer(modifier = Modifier.height(if (isGrid) 4.dp else if (isCompact) 4.dp else 7.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("note_origin_folder_${note.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        modifier = Modifier.size(if (isGrid) 10.dp else if (isCompact) 11.dp else 12.dp),
                        tint = snippetTextColor
                    )
                    Text(
                        text = originFolderName,
                        fontSize = if (isGrid) 10.sp else if (isCompact) 10.5.sp else 11.sp,
                        lineHeight = if (isGrid) 12.sp else 14.sp,
                        color = snippetTextColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    currentTheme: String,
    onThemeChange: (String) -> Unit,
    onOpenTips: () -> Unit,
    onOpenPro: () -> Unit,
    onOpenBackup: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Configurações", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Card de Aparência (Dia / Noite)
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.WbSunny, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(10.dp))
                        Column {
                            Text("Aparência", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("Escolha a atmosfera do seu espaço.", fontSize = 12.sp, color = LightMuted)
                        }
                    }
                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = { onThemeChange("day") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (currentTheme == "day") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = if (currentTheme == "day") Color.White else MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            Text("☀️ Modo Dia", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { onThemeChange("night") },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (currentTheme == "night") MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = if (currentTheme == "night") Color.White else MaterialTheme.colorScheme.onSurface
                            )
                        ) {
                            Text("🌙 Modo Noite", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // Card Dicas e Orientações
            Card(
                modifier = Modifier.fillMaxWidth().clickable { onOpenTips() },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.AutoMirrored.Filled.HelpOutline, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text("Dicas e Orientações", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("Atalhos para aproveitar melhor seu caderno.", fontSize = 12.sp, color = LightMuted)
                        }
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = LightMuted)
                }
            }

            // Card Dados e Proteção (Backup) - abre instantaneamente o diálogo
            Card(
                modifier = Modifier.fillMaxWidth().clickable { onOpenBackup() },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text("Dados e Proteção", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("Crie ou restaure seu backup local .avb.", fontSize = 12.sp, color = LightMuted)
                        }
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = LightMuted)
                }
            }

            // Card Conhecer AnoteVocê Pro
            Card(
                modifier = Modifier.fillMaxWidth().clickable { onOpenPro() },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = ProGold)
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text("Conhecer AnoteVocê Pro", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                            Text("Uma visão do que está por vir.", fontSize = 12.sp, color = LightMuted)
                        }
                    }
                    Icon(Icons.Default.ChevronRight, contentDescription = null, tint = LightMuted)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TipsScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Dicas e Orientações", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("GUIA RÁPIDO", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = LightMuted)
            Text("Pequenos gestos, boas ideias.", fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Text("Algumas maneiras de aproveitar ao máximo seu caderno.", fontSize = 13.sp, color = LightMuted)
            Spacer(modifier = Modifier.height(6.dp))

            val tips = listOf(
                Pair("Capturar", "Toque no lápis flutuante para começar uma nova nota. O título é opcional."),
                Pair("Encontrar", "Busque qualquer trecho de palavra — até no meio dela — na lupa da tela inicial ou use a lupa no topo da barra lateral para localizar pastas."),
                Pair("Organizar Pastas", "Suas pastas na barra lateral são organizadas automaticamente em ordem alfabética (A–Z) e exibem a contagem de notas de cada uma. Você também pode fixar notas importantes no topo."),
                Pair("Listas e Checklists", "No checklist, o cursor permanece na linha e só avança com Enter quando houver texto. Ao concluir um item, ele desce automaticamente para o fim da lista."),
                Pair("Mover", "Mova notas entre pastas com rapidez pelo editor ou ao receber notas compartilhadas de outros aplicativos."),
                Pair("Cuidar", "A pasta Apagados guarda o que você excluiu até você decidir restaurar ou remover definitivamente."),
                Pair("Proteger", "Em Configurações, acesse Dados e Proteção para criar ou restaurar um backup local .avb com total privacidade.")
            )

            tips.forEach { (title, desc) ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(desc, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface, lineHeight = 18.sp)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProScreen(onBack: () -> Unit) {
    BackHandler { onBack() }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Conhecer AnoteVocê Pro", fontWeight = FontWeight.Bold, fontSize = 16.sp) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = DarkBrand)
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Text("FEITO PARA QUEM AMA ANOTAR", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = ProGold)
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("Mais espaço para suas ideias.", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Spacer(modifier = Modifier.height(6.dp))
                    Text("O Pro está sendo pensado com o mesmo cuidado: sem assinaturas e sem surpresas.", fontSize = 12.sp, color = Color(0xFFD2D0C8))
                }
            }

            Text("UM FUTURO COM MAIS POSSIBILIDADES", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = LightMuted)

            val features = listOf(
                Pair("Ferramentas criativas", "Recursos futuros de desenho e marcação para deixar suas notas ainda mais expressivas."),
                Pair("Organização avançada", "Novas possibilidades de organização, como subpastas, etiquetas, filtros e consultas salvas."),
                Pair("Suas nuvens, suas escolhas", "Opções futuras de backup e sincronização usando as contas e os serviços que você escolher.")
            )

            features.forEach { (title, desc) ->
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Icon(Icons.Default.CheckCircle, contentDescription = null, tint = GreenBrand, modifier = Modifier.size(20.dp))
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(title, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                        Text(desc, fontSize = 12.sp, color = LightMuted)
                    }
                }
            }

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Text(
                    text = "O modelo planejado é uma compra única, vitalícia — sem mensalidade ou anuidade. A proposta é oferecer acesso aos recursos Pro incluídos na oferta, com atualizações gratuitas desses benefícios. Esta página é apenas informativa; não há cobrança ativa na versão 1.0.",
                    fontSize = 11.5.sp,
                    color = LightMuted,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(14.dp)
                )
            }

            Text("O QUE VOCÊ JÁ TEM NO ANOTEVOCÊ FREE", fontSize = 10.sp, fontWeight = FontWeight.Bold, color = LightMuted)
            Text("• Notas ilimitadas", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text("• Sem limite de pastas", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text("• Seu caderno funciona 100% offline", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text("• Sem cadastro e sem anúncios", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text("• Backup e restauração local a qualquer momento", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }
    }
}

@Composable
internal fun MainNavigationDrawerContent(
    drawerState: DrawerState,
    folders: List<Folder>,
    activeView: String,
    activeFolderId: String?,
    allActiveNotesCount: Int,
    pinnedNotesCount: Int,
    folderNoteCounts: Map<String?, Int>,
    onOpenSettings: () -> Unit,
    onOpenTrash: () -> Unit,
    onSelectAll: () -> Unit,
    onSelectPinned: () -> Unit,
    onSelectFolder: (Folder) -> Unit,
    onRenameFolder: (Folder) -> Unit,
    onDeleteFolder: (Folder) -> Unit,
    onOpenPro: () -> Unit,
    onNewFolder: () -> Unit,
    onCreateNewNote: () -> Unit
) {
    var isDrawerSearchVisible by remember { mutableStateOf(false) }
    var drawerFolderQuery by remember { mutableStateOf("") }

    fun closeDrawerSearch() {
        isDrawerSearchVisible = false
        drawerFolderQuery = ""
    }

    // Fecha e limpa a busca de pastas sempre que a gaveta lateral for fechada, sem ler drawerState.isClosed na composição
    LaunchedEffect(drawerState) {
        snapshotFlow { drawerState.isClosed }
            .distinctUntilChanged()
            .collect { isClosed ->
                if (isClosed) {
                    closeDrawerSearch()
                }
            }
    }

    val visibleFolders = remember(folders, drawerFolderQuery) {
        AppSearch.searchActiveFolders(folders, drawerFolderQuery)
    }

    ModalDrawerSheet(
        modifier = Modifier.width(320.dp),
        drawerContainerColor = MaterialTheme.colorScheme.surface
    ) {
        // Header Drawer sem X, com Logo Oficial, AnoteVocê (Você em verde) e Lupa/Engrenagem/Lixeira no topo
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Image(
                    painter = painterResource(id = R.drawable.ic_launcher),
                    contentDescription = "Logo AnoteVocê",
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(9.dp))
                )
                Spacer(modifier = Modifier.width(6.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "Anote",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "Você",
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = GreenBrand
                        )
                    }
                    Text(
                        text = "Seu espaço, do seu jeito.",
                        fontSize = 10.sp,
                        color = LightMuted
                    )
                }
            }

            // Ações no cabeçalho: Lupa, Engrenagem, Lixeira (tamanho aumentado mantendo o encaixe)
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        if (isDrawerSearchVisible) {
                            drawerFolderQuery = ""
                        }
                        isDrawerSearchVisible = !isDrawerSearchVisible
                    },
                    modifier = Modifier
                        .size(38.dp)
                        .testTag("drawer_folder_search_toggle")
                ) {
                    Icon(Icons.Default.Search, contentDescription = "Pesquisar pasta", tint = LightMuted, modifier = Modifier.size(23.dp))
                }
                IconButton(
                    onClick = {
                        closeDrawerSearch()
                        onOpenSettings()
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(Icons.Default.Settings, contentDescription = "Configurações", tint = LightMuted, modifier = Modifier.size(23.dp))
                }
                IconButton(
                    onClick = {
                        closeDrawerSearch()
                        onOpenTrash()
                    },
                    modifier = Modifier.size(38.dp)
                ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Apagados", tint = LightMuted, modifier = Modifier.size(23.dp))
                }
            }
        }

        // Campo expansível para buscar pastas (aparece ao tocar na lupa)
        if (isDrawerSearchVisible) {
            OutlinedTextField(
                value = drawerFolderQuery,
                onValueChange = { drawerFolderQuery = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
                    .testTag("drawer_folder_search_input"),
                placeholder = { Text("Pesquisar pasta...", fontSize = 12.sp) },
                leadingIcon = {
                    Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp), tint = LightMuted)
                },
                trailingIcon = {
                    if (drawerFolderQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { drawerFolderQuery = "" },
                            modifier = Modifier.testTag("drawer_folder_search_clear")
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Limpar", modifier = Modifier.size(14.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(10.dp)
            )
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f), modifier = Modifier.padding(top = 4.dp))

        // Lista de Navegação
        LazyColumn(
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp)
        ) {
            item {
                Spacer(modifier = Modifier.height(6.dp))
                NavigationDrawerItem(
                    icon = { Icon(Icons.AutoMirrored.Filled.Notes, contentDescription = null) },
                    label = { Text("Todas no meu phone") },
                    badge = {
                        Text(
                            text = "$allActiveNotesCount",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = LightMuted
                        )
                    },
                    selected = activeView == "all" && activeFolderId == null,
                    onClick = {
                        closeDrawerSearch()
                        onSelectAll()
                    }
                )
            }
            item {
                NavigationDrawerItem(
                    icon = { Icon(Icons.Default.PushPin, contentDescription = null) },
                    label = { Text("Fixadas") },
                    badge = {
                        if (pinnedNotesCount > 0) {
                            Text(
                                text = "$pinnedNotesCount",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = LightMuted
                            )
                        }
                    },
                    selected = activeView == "pinned",
                    onClick = {
                        closeDrawerSearch()
                        onSelectPinned()
                    }
                )
            }

            item {
                Text(
                    "MINHAS PASTAS (${visibleFolders.size})",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    color = LightMuted,
                    modifier = Modifier.padding(12.dp)
                )
            }
            items(visibleFolders, key = { it.id }) { folder ->
                var showFolderMenu by remember { mutableStateOf(false) }
                NavigationDrawerItem(
                    icon = { Icon(Icons.Outlined.Folder, contentDescription = null) },
                    label = { Text(folder.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    selected = activeFolderId == folder.id,
                    onClick = {
                        closeDrawerSearch()
                        onSelectFolder(folder)
                    },
                    badge = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "${folderNoteCounts[folder.id] ?: 0}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = LightMuted
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Box {
                                IconButton(
                                    onClick = { showFolderMenu = true },
                                    modifier = Modifier.size(30.dp)
                                ) {
                                    Icon(
                                        Icons.Default.MoreVert,
                                        contentDescription = "Opções da pasta",
                                        modifier = Modifier.size(16.dp),
                                        tint = LightMuted
                                    )
                                }
                                DropdownMenu(
                                    expanded = showFolderMenu,
                                    onDismissRequest = { showFolderMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Renomear pasta") },
                                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                                        onClick = {
                                            showFolderMenu = false
                                            onRenameFolder(folder)
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Excluir pasta", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp)) },
                                        onClick = {
                                            showFolderMenu = false
                                            onDeleteFolder(folder)
                                        }
                                    )
                                }
                            }
                        }
                    }
                )
            }
            if (visibleFolders.isEmpty() && drawerFolderQuery.isNotBlank()) {
                item(key = "drawer_empty_folder_search") {
                    Text(
                        text = "Nenhuma pasta encontrada",
                        fontSize = 12.sp,
                        color = LightMuted,
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .testTag("drawer_empty_folder_search")
                    )
                }
            }
        }

        // Rodapé fixo com Conhecer AnoteVocê Pro e Nova Nota
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        closeDrawerSearch()
                        onOpenPro()
                    }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = ProGold, modifier = Modifier.size(20.dp))
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Conhecer AnoteVocê Pro",
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            Spacer(modifier = Modifier.height(8.dp))
            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f))
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onNewFolder,
                    shape = RoundedCornerShape(12.dp),
                    color = Color.Transparent
                ) {
                    Row(
                        modifier = Modifier.padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .background(DarkBrand)
                                .border(1.5.dp, GreenBrand, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Add,
                                contentDescription = "Criar pasta",
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("${folders.size} pastas", fontSize = 12.sp, color = LightMuted)
                    }
                }

                Button(
                    onClick = onCreateNewNote,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = DarkBrand,
                        contentColor = GreenBrand
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Nova nota", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun NewFolderDialog(
    onCreateFolder: suspend (String) -> Result<String>,
    onFolderCreated: (String?) -> Unit,
    onError: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var newFolderName by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = {
            if (!isSubmitting) {
                onDismiss()
            }
        },
        title = { Text("Uma pasta nova") },
        text = {
            OutlinedTextField(
                value = newFolderName,
                onValueChange = { newFolderName = it },
                placeholder = { Text("Nome da pasta") },
                singleLine = true,
                enabled = !isSubmitting
            )
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting,
                onClick = {
                    if (isSubmitting) return@Button
                    isSubmitting = true
                    scope.launch {
                        try {
                            val res = onCreateFolder(newFolderName)
                            if (res.isSuccess) {
                                newFolderName = ""
                                onFolderCreated(res.getOrNull())
                            } else {
                                onError(res.exceptionOrNull()?.message ?: "Erro ao criar pasta")
                            }
                        } finally {
                            isSubmitting = false
                        }
                    }
                }
            ) { Text("Criar pasta") }
        },
        dismissButton = {
            TextButton(
                enabled = !isSubmitting,
                onClick = {
                    if (!isSubmitting) {
                        onDismiss()
                    }
                }
            ) { Text("Cancelar") }
        }
    )
}

@Composable
private fun RenameFolderDialog(
    folder: Folder,
    onRenameFolder: suspend (String, String) -> Result<Unit>,
    onRenamed: () -> Unit,
    onError: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var renameFolderName by remember(folder.id) { mutableStateOf(folder.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Renomear pasta") },
        text = {
            OutlinedTextField(
                value = renameFolderName,
                onValueChange = { renameFolderName = it },
                placeholder = { Text("Nome da pasta") },
                singleLine = true
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    scope.launch {
                        val res = onRenameFolder(folder.id, renameFolderName)
                        if (res.isSuccess) {
                            onRenamed()
                        } else {
                            onError(res.exceptionOrNull()?.message ?: "Erro ao renomear pasta")
                        }
                    }
                }
            ) { Text("Salvar") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancelar") }
        }
    )
}

@Composable
private fun RestorePasswordDialog(
    pendingRestoreDraftCount: Int,
    onRestore: suspend (String) -> SafeRestoreResult,
    onSuccess: (SafeRestoreResult.Success) -> Unit,
    onTerminalFailure: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var restorePassword by remember { mutableStateOf("") }
    var restorePasswordError by remember { mutableStateOf<String?>(null) }
    var isRestoreRunning by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = {
            if (!isRestoreRunning) {
                onDismiss()
            }
        },
        title = { Text("Backup Criptografado") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Este backup está protegido por senha. Um backup preventivo será criado antes de substituir suas anotações, pastas e configurações.",
                    fontSize = 13.sp
                )
                if (pendingRestoreDraftCount > 0) {
                    Text(
                        "Aviso: $pendingRestoreDraftCount ${if (pendingRestoreDraftCount == 1) "rascunho local pendente será preservado" else "rascunhos locais pendentes serão preservados"}.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                OutlinedTextField(
                    value = restorePassword,
                    onValueChange = {
                        restorePassword = it
                        restorePasswordError = null
                    },
                    label = { Text("Senha do backup") },
                    singleLine = true,
                    enabled = !isRestoreRunning,
                    isError = restorePasswordError != null,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("restore_password_input")
                )
                if (restorePasswordError != null) {
                    Text(
                        text = restorePasswordError ?: "",
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 12.sp
                    )
                }
                if (isRestoreRunning) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isRestoreRunning,
                onClick = {
                    if (restorePassword.isEmpty()) {
                        restorePasswordError = "Digite a senha para descriptografar o backup."
                        return@Button
                    }
                    scope.launch {
                        isRestoreRunning = true
                        val result = onRestore(restorePassword)
                        isRestoreRunning = false
                        when (result) {
                            is SafeRestoreResult.Success -> onSuccess(result)
                            is SafeRestoreResult.Failure -> {
                                if (result.stage == RestoreStage.VALIDATION &&
                                    result.cause is BackupValidationException.InvalidPasswordOrAuth
                                ) {
                                    restorePasswordError = result.userMessage
                                } else {
                                    onTerminalFailure(result.userMessage)
                                }
                            }
                        }
                    }
                },
                modifier = Modifier.testTag("confirm_decrypt_restore_button")
            ) { Text("Descriptografar e Restaurar") }
        },
        dismissButton = {
            TextButton(
                enabled = !isRestoreRunning,
                onClick = onDismiss
            ) { Text("Cancelar") }
        }
    )
}

@Composable
internal fun BackupLocalDialog(
    exportStateFlow: StateFlow<BackupExportUiState>,
    onSaveClick: (String) -> Unit,
    onShareClick: (String) -> Unit,
    onRestoreClick: () -> Unit,
    onDismiss: () -> Unit
) {
    val exportUiState by exportStateFlow.collectAsState()
    val isExportBusy = exportUiState.isBusy
    var backupPassword by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = {
            if (!isExportBusy) {
                onDismiss()
            }
        },
        title = { Text("Backup Local do Dispositivo") },
        text = {
            BackupLocalDialogBody(
                exportUiState = exportUiState,
                backupPassword = backupPassword,
                onBackupPasswordChange = { backupPassword = it },
                onSaveClick = onSaveClick,
                onShareClick = onShareClick,
                onRestoreClick = onRestoreClick
            )
        },
        confirmButton = {
            BackupLocalDialogCloseButton(
                isExportBusy = isExportBusy,
                onDismiss = onDismiss
            )
        }
    )
}

@Composable
internal fun BackupLocalDialogBody(
    exportUiState: BackupExportUiState,
    backupPassword: String,
    onBackupPasswordChange: (String) -> Unit,
    onSaveClick: (String) -> Unit,
    onShareClick: (String) -> Unit,
    onRestoreClick: () -> Unit,
    progressIndicator: @Composable () -> Unit = {
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("backup_export_progress")
        )
    }
) {
    val isExportBusy = exportUiState.isBusy

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Backup 100% offline em formato .avb exclusivo do AnoteVocê. Sem senha, o checksum SHA-256 detecta apenas corrupção acidental; defina uma senha para criptografia autenticada (AES-256-GCM).",
            fontSize = 12.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedTextField(
            value = backupPassword,
            onValueChange = {
                if (!isExportBusy) {
                    onBackupPasswordChange(it)
                }
            },
            label = { Text("Senha para criptografar (opcional)") },
            singleLine = true,
            enabled = !isExportBusy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("backup_password_input")
        )

        if (isExportBusy) {
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                progressIndicator()
                Text(
                    text = exportUiState.statusMessage ?: "Processando backup (.avb)...",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.testTag("backup_export_status_text")
                )
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        Button(
            enabled = !isExportBusy,
            onClick = { onSaveClick(backupPassword) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("save_backup_button")
        ) {
            Icon(Icons.Default.Save, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Salvar no Aparelho (.avb)")
        }

        OutlinedButton(
            enabled = !isExportBusy,
            onClick = { onShareClick(backupPassword) },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("share_backup_button")
        ) {
            Icon(Icons.Default.Share, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Compartilhar Backup (.avb)")
        }

        OutlinedButton(
            enabled = !isExportBusy,
            onClick = onRestoreClick,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("restore_backup_button")
        ) {
            Icon(Icons.Default.CloudUpload, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("Restaurar Arquivo de Backup (.avb)")
        }
    }
}

@Composable
internal fun BackupLocalDialogCloseButton(
    isExportBusy: Boolean,
    onDismiss: () -> Unit
) {
    TextButton(
        enabled = !isExportBusy,
        onClick = {
            if (!isExportBusy) {
                onDismiss()
            }
        },
        modifier = Modifier.testTag("close_backup_dialog_button")
    ) { Text("Fechar") }
}
