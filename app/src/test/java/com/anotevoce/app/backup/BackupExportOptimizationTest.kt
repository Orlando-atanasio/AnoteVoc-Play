package com.anotevoce.app.backup

import android.content.Context
import android.net.Uri
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.AnoteVoceApp
import com.anotevoce.app.data.preferences.AppPreferencesSnapshot
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.repository.NotesRepository
import com.anotevoce.app.presentation.BackupLocalDialogBody
import com.anotevoce.app.presentation.BackupLocalDialogCloseButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupExportOptimizationTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var notesRepository: NotesRepository
    private lateinit var preferencesRepository: UserPreferencesRepository

    private val baseTime = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferencesRepository = (context as AnoteVoceApp).userPreferencesRepository
        notesRepository = NotesRepository(db, preferencesRepository)
        clearFileProviderCache()
        runBlocking {
            preferencesRepository.applyPreferencesAndPreRestoreContext(
                snapshot = AppPreferencesSnapshot(
                    theme = "day",
                    viewMode = "list",
                    defaultPaper = PaperTone.MINIMALIST_PRO.id,
                    fontSize = FontSize.NORMAL.id
                ),
                preRestoreRecords = emptyList()
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        clearFileProviderCache()
    }

    private fun clearFileProviderCache() {
        androidx.core.content.FileProvider::class.java.declaredFields
            .filter {
                java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                    MutableMap::class.java.isAssignableFrom(it.type)
            }
            .forEach { field ->
                field.isAccessible = true
                val map = field.get(null) as? MutableMap<*, *>
                if (map != null) {
                    synchronized(map) { map.clear() }
                }
            }
    }

    private fun sampleSnapshot() = BackupSnapshot(
        notes = listOf(
            Note(
                id = "n_export_1",
                folderId = null,
                title = "Nota importante",
                content = "Conteúdo protegido no backup .avb",
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = true,
                createdAt = baseTime,
                updatedAt = baseTime + 100,
                deletedAt = null,
                deletedWithFolder = false
            )
        ),
        folders = emptyList(),
        theme = "day",
        viewMode = "list",
        defaultPaper = PaperTone.MINIMALIST_PRO.id,
        fontSize = FontSize.NORMAL.id,
        createdAt = baseTime + 200
    )

    private class FakeBackupExportGateway(
        private val snapshot: BackupSnapshot
    ) : BackupExportGateway {
        val captureCalls = AtomicInteger(0)
        val buildCalls = AtomicInteger(0)
        val writeCalls = AtomicInteger(0)
        val shareUriCalls = AtomicInteger(0)

        var captureGate: CompletableDeferred<Unit>? = null
        var buildGate: CompletableDeferred<Unit>? = null
        var writeGate: CompletableDeferred<Unit>? = null
        var shareGate: CompletableDeferred<Unit>? = null

        var captureError: Throwable? = null
        var buildError: Throwable? = null
        var writeResultProvider: ((Uri, String) -> Result<String>)? = null
        var shareError: Throwable? = null

        override suspend fun captureSnapshot(): BackupSnapshot {
            captureCalls.incrementAndGet()
            captureGate?.await()
            captureError?.let { throw it }
            return snapshot
        }

        override suspend fun buildAvbPayload(snapshot: BackupSnapshot, password: String): String {
            buildCalls.incrementAndGet()
            buildGate?.await()
            buildError?.let { throw it }
            return BackupManager.exportUnencryptedAvb(snapshot)
        }

        override suspend fun writeToDevice(uri: Uri, payload: String): Result<String> {
            writeCalls.incrementAndGet()
            writeGate?.await()
            return writeResultProvider?.invoke(uri, payload) ?: Result.success("backup_teste.avb")
        }

        override suspend fun createShareUri(fileName: String, payload: String): Uri {
            shareUriCalls.incrementAndGet()
            shareGate?.await()
            shareError?.let { throw it }
            return Uri.parse("content://com.anotevoce.app.fileprovider/shared_backups/$fileName")
        }
    }

    private fun findComposeSemanticsRoots(root: View): List<SemanticsNode> {
        val roots = mutableListOf<SemanticsNode>()
        fun walk(view: View) {
            if (view is ViewRootForTest) {
                roots.add(view.semanticsOwner.unmergedRootSemanticsNode)
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    walk(view.getChildAt(i))
                }
            }
        }
        walk(root)
        return roots
    }

    private fun findSemanticsNodeByTag(roots: List<SemanticsNode>, tag: String): SemanticsNode? {
        fun search(node: SemanticsNode): SemanticsNode? {
            if (node.config.getOrNull(SemanticsProperties.TestTag) == tag) {
                return node
            }
            for (child in node.children) {
                search(child)?.let { return it }
            }
            return null
        }
        for (root in roots) {
            search(root)?.let { return it }
        }
        return null
    }

    @Test
    fun duplicateTriggers_areBlockedAcrossSaveAndShare_onlyOneExportExecutesAtATime() = runBlocking {
        val gateway = FakeBackupExportGateway(sampleSnapshot())
        val coordinator = BackupExportCoordinator(gateway)
        val buildGate = CompletableDeferred<Unit>()
        gateway.buildGate = buildGate

        assertFalse(coordinator.state.value.isBusy)

        val firstSave = async(Dispatchers.Default) {
            coordinator.prepareSaveExport(password = "SenhaForte#123", fileName = "b1.avb")
        }

        // Aguarda primeira operação entrar na geração criptográfica
        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline && gateway.buildCalls.get() == 0) {
            kotlinx.coroutines.delay(5L)
        }
        assertEquals(1, gateway.buildCalls.get())
        val activeState = coordinator.state.value
        assertTrue(activeState.isBusy)
        assertTrue(activeState.phase is BackupExportPhase.PreparingPayload)
        assertEquals("Criptografando e preparando backup (.avb)...", activeState.statusMessage)

        // Cliques repetidos/chamadas concorrentes de Salvar e Compartilhar devem ser bloqueados imediatamente
        val duplicateSaves = (1..5).map { idx ->
            async(Dispatchers.Default) {
                coordinator.prepareSaveExport(password = "SenhaForte#123", fileName = "dup_$idx.avb")
            }
        }.awaitAll()
        assertTrue(duplicateSaves.all { it is BackupExportPrepareResult.AlreadyInProgress })

        val concurrentShare = coordinator.exportAndShare(password = "OutraSenha") { _, _ ->
            error("Não deveria disparar compartilhamento durante exportação ativa")
        }
        assertTrue(concurrentShare is BackupExportShareResult.AlreadyInProgress)

        // Ainda apenas 1 captura e 1 build executados
        assertEquals(1, gateway.captureCalls.get())
        assertEquals(1, gateway.buildCalls.get())

        // Libera geração e confirma transição para AwaitingSaveDestination
        buildGate.complete(Unit)
        val prepareResult = firstSave.await()
        assertTrue(prepareResult is BackupExportPrepareResult.ReadyToPickDestination)
        assertTrue(coordinator.state.value.isBusy)
        assertTrue(coordinator.state.value.phase is BackupExportPhase.AwaitingSaveDestination)

        // Mesmo enquanto aguarda seleção de destino ou gravação SAF, novas exportações continuam bloqueadas
        assertTrue(
            coordinator.prepareSaveExport("", "extra.avb") is BackupExportPrepareResult.AlreadyInProgress
        )

        // Simula entrega duplicada de callback SAF com gravação concorrente
        val writeGate = CompletableDeferred<Unit>()
        gateway.writeGate = writeGate
        val targetUri = Uri.parse("content://docs/tree/1")
        val firstWrite = async(Dispatchers.Default) { coordinator.completeSaveToUri(targetUri) }

        val writeDeadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < writeDeadline && gateway.writeCalls.get() == 0) {
            kotlinx.coroutines.delay(5L)
        }
        assertTrue(coordinator.state.value.phase is BackupExportPhase.WritingToDevice)
        val secondWrite = coordinator.completeSaveToUri(targetUri)
        assertTrue(secondWrite is BackupExportSaveResult.CancelledOrUnavailable)

        writeGate.complete(Unit)
        val saveResult = firstWrite.await()
        assertTrue(saveResult is BackupExportSaveResult.Success)
        assertEquals("backup_teste.avb", (saveResult as BackupExportSaveResult.Success).savedName)
        assertEquals(1, gateway.writeCalls.get())
        assertFalse(coordinator.state.value.isBusy)
        assertEquals(BackupExportPhase.Idle, coordinator.state.value.phase)
    }

    @Test
    fun duplicateShareTriggers_areBlockedAndStateResetsAfterShareLaunch() = runBlocking {
        val gateway = FakeBackupExportGateway(sampleSnapshot())
        val coordinator = BackupExportCoordinator(gateway)
        val shareGate = CompletableDeferred<Unit>()
        gateway.shareGate = shareGate

        val launchedUris = mutableListOf<Uri>()
        val firstShare = async(Dispatchers.Default) {
            coordinator.exportAndShare(password = "", fileName = "share1.avb") { uri, _ ->
                launchedUris.add(uri)
            }
        }

        val deadline = System.currentTimeMillis() + 2_000L
        while (System.currentTimeMillis() < deadline && gateway.shareUriCalls.get() == 0) {
            kotlinx.coroutines.delay(5L)
        }
        assertTrue(coordinator.state.value.isBusy)
        assertTrue(coordinator.state.value.phase is BackupExportPhase.PreparingShare)

        val dupShare = coordinator.exportAndShare(password = "123", fileName = "share2.avb") { _, _ ->
            error("Compartilhamento duplicado não deve executar")
        }
        assertTrue(dupShare is BackupExportShareResult.AlreadyInProgress)

        shareGate.complete(Unit)
        val result = firstShare.await()
        assertTrue(result is BackupExportShareResult.Launched)
        assertEquals(1, launchedUris.size)
        assertFalse(coordinator.state.value.isBusy)
        assertEquals(BackupExportPhase.Idle, coordinator.state.value.phase)

        // Após término, novo compartilhamento volta a ser permitido normalmente
        val secondResult = coordinator.exportAndShare(password = "", fileName = "share3.avb") { uri, _ ->
            launchedUris.add(uri)
        }
        assertTrue(secondResult is BackupExportShareResult.Launched)
        assertEquals(2, launchedUris.size)
        assertFalse(coordinator.state.value.isBusy)
    }

    @Test
    fun failuresInPrepareWriteAndShare_releaseStateBackToIdleAndReturnCoherentMessages() = runBlocking {
        val gateway = FakeBackupExportGateway(sampleSnapshot())
        val coordinator = BackupExportCoordinator(gateway)

        // 1. Falha durante geração do payload
        gateway.buildError = IllegalStateException("Falha criptográfica simulada")
        val prepFailure = coordinator.prepareSaveExport("senha")
        assertTrue(prepFailure is BackupExportPrepareResult.Failure)
        assertEquals("Falha criptográfica simulada", (prepFailure as BackupExportPrepareResult.Failure).userMessage)
        assertFalse(coordinator.state.value.isBusy)

        // 2. Recupera normalmente na tentativa seguinte, mas falha ao gravar arquivo SAF
        gateway.buildError = null
        val prepOk = coordinator.prepareSaveExport("", "ok.avb")
        assertTrue(prepOk is BackupExportPrepareResult.ReadyToPickDestination)
        assertTrue(coordinator.state.value.isBusy)

        gateway.writeResultProvider = { _, _ -> Result.failure(IllegalStateException("Disco sem espaço")) }
        val writeFailure = coordinator.completeSaveToUri(Uri.parse("content://docs/fail"))
        assertTrue(writeFailure is BackupExportSaveResult.Failure)
        assertEquals("Disco sem espaço", (writeFailure as BackupExportSaveResult.Failure).userMessage)
        assertFalse(coordinator.state.value.isBusy)
        assertEquals(BackupExportPhase.Idle, coordinator.state.value.phase)

        // 3. Falha ao lançar Activity de compartilhamento também libera estado
        val shareFailure = coordinator.exportAndShare("", "fail_share.avb") { _, _ ->
            throw IllegalStateException("Nenhum app de compartilhamento disponível")
        }
        assertTrue(shareFailure is BackupExportShareResult.Failure)
        assertEquals(
            "Nenhum app de compartilhamento disponível",
            (shareFailure as BackupExportShareResult.Failure).userMessage
        )
        assertFalse(coordinator.state.value.isBusy)
        assertEquals(BackupExportPhase.Idle, coordinator.state.value.phase)
    }

    @Test
    fun safDestinationCancelAndCoroutineCancellation_cleanlyRestoreIdleState() = runBlocking {
        val gateway = FakeBackupExportGateway(sampleSnapshot())
        val coordinator = BackupExportCoordinator(gateway)

        // 1. Cancelamento do seletor SAF (uri == null) libera estado e não grava arquivo
        val prepOk = coordinator.prepareSaveExport("Senha123", "cancelado.avb")
        assertTrue(prepOk is BackupExportPrepareResult.ReadyToPickDestination)
        assertTrue(coordinator.state.value.isBusy)

        val cancelResult = coordinator.completeSaveToUri(null)
        assertTrue(cancelResult is BackupExportSaveResult.CancelledOrUnavailable)
        assertEquals(0, gateway.writeCalls.get())
        assertFalse(coordinator.state.value.isBusy)
        assertEquals(BackupExportPhase.Idle, coordinator.state.value.phase)

        // 2. Cancelamento de corrotina durante preparação reseta estado sem vazar trava
        val started = CompletableDeferred<Unit>()
        val suspendedGateway = object : BackupExportGateway by gateway {
            override suspend fun buildAvbPayload(snapshot: BackupSnapshot, password: String): String {
                started.complete(Unit)
                kotlinx.coroutines.delay(10_000L)
                return ""
            }
        }
        val cancelCoordinator = BackupExportCoordinator(suspendedGateway)
        var capturedCancellation: CancellationException? = null
        val job = launch(Dispatchers.Default) {
            try {
                cancelCoordinator.prepareSaveExport("Senha123", "abortado.avb")
            } catch (e: CancellationException) {
                capturedCancellation = e
                throw e
            }
        }
        started.await()
        assertTrue(cancelCoordinator.state.value.isBusy)
        job.cancelAndJoin()

        assertNotNull(capturedCancellation)
        assertFalse(cancelCoordinator.state.value.isBusy)
        assertEquals(BackupExportPhase.Idle, cancelCoordinator.state.value.phase)

        // Nova exportação funciona normalmente após cancelamento
        assertTrue(coordinator.prepareSaveExport("", "pos_cancel.avb") is BackupExportPrepareResult.ReadyToPickDestination)
        assertTrue(coordinator.cancelPendingSave())
        assertFalse(coordinator.state.value.isBusy)
    }

    @Test
    fun realEndToEndExport_runsOffMainThread_andPreservesEncryptedAndUnencryptedAvbCompatibility() = runBlocking {
        val note = sampleSnapshot().notes.single()
        notesRepository.saveNote(note)

        val observedMainThreadFlags = mutableListOf<Boolean>()
        fun wrapDispatcher(delegate: kotlinx.coroutines.CoroutineDispatcher) =
            object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                    delegate.dispatch(context, Runnable {
                        observedMainThreadFlags.add(Looper.getMainLooper().thread == Thread.currentThread())
                        block.run()
                    })
                }
            }

        val realGateway = AppBackupExportGateway(
            context = context,
            notesRepository = notesRepository,
            preferencesRepository = preferencesRepository,
            ioDispatcher = wrapDispatcher(Dispatchers.IO),
            defaultDispatcher = wrapDispatcher(Dispatchers.Default)
        )

        val coordinator = BackupExportCoordinator(realGateway)
        val destFile = File(context.cacheDir, "exported_e2e_test.avb").apply { delete() }
        try {
            assertEquals(Looper.getMainLooper().thread, Thread.currentThread())
            val password = "SenhaExportacao#2026"
            val prep = coordinator.prepareSaveExport(password, destFile.name)
            assertTrue(prep is BackupExportPrepareResult.ReadyToPickDestination)

            val saveRes = coordinator.completeSaveToUri(Uri.fromFile(destFile))
            assertTrue(saveRes is BackupExportSaveResult.Success)
            assertTrue(destFile.exists())
            assertFalse(coordinator.state.value.isBusy)

            // Formato AVB criptografado e compatibilidade PBKDF2 600.000 + AES-256-GCM 100% preservados
            val rawSaved = destFile.readText()
            val header = BackupManager.inspectEnvelope(rawSaved)
            assertTrue(header.encrypted)
            val decoded = BackupManager.validateAndDecodeAvb(rawSaved, password)
            assertEquals(1, decoded.notes.size)
            assertEquals(note.id, decoded.notes.single().id)
            assertEquals(note.content, decoded.notes.single().content)

            // Compartilhamento sem senha também executa fora da Main Thread e gera arquivo válido
            var sharedUri: Uri? = null
            val shareRes = coordinator.exportAndShare(password = "", fileName = "share_e2e.avb") { uri, _ ->
                sharedUri = uri
            }
            assertTrue(shareRes is BackupExportShareResult.Launched)
            assertNotNull(sharedUri)
            val sharedFile = File(File(context.cacheDir, "shared_backups"), "share_e2e.avb")
            assertTrue(sharedFile.exists())
            val decodedShared = BackupManager.validateAndDecodeAvb(sharedFile.readText(), null)
            assertEquals(note.id, decodedShared.notes.single().id)

            // Todas as etapas pesadas (Room capture, PBKDF2/AES/JSON, gravação SAF e gravação share) executaram fora da Main Thread
            assertTrue(observedMainThreadFlags.size >= 6)
            assertTrue("Nenhuma etapa de I/O ou criptografia deve rodar na Main Thread", observedMainThreadFlags.all { !it })
        } finally {
            destFile.delete()
            File(File(context.cacheDir, "shared_backups"), "share_e2e.avb").delete()
        }
    }

    @Test(timeout = 15_000L)
    fun backupDialogUi_displaysProgress_disablesRepeatedTriggersDuringExport_andRestoresControlsAfterCompletion() {
        val gateway = FakeBackupExportGateway(sampleSnapshot())
        val coordinator = BackupExportCoordinator(gateway)
        val buildGate = CompletableDeferred<Unit>()
        gateway.buildGate = buildGate

        var backupPassword by mutableStateOf("SenhaSegura")
        val saveLaunchCount = AtomicInteger(0)
        val shareLaunchCount = AtomicInteger(0)
        val restoreClickCount = AtomicInteger(0)
        val dismissCount = AtomicInteger(0)

        val activityController = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = activityController.get()
        var composeView: ComposeView? = null
        try {
            var dialogScope: CoroutineScope? = null
            composeView = ComposeView(activity).apply {
                setContent {
                    val scope = rememberCoroutineScope()
                    dialogScope = scope
                    val exportUiState by coordinator.state.collectAsState()
                    MaterialTheme {
                        Column {
                            BackupLocalDialogBody(
                                exportUiState = exportUiState,
                                backupPassword = backupPassword,
                                onBackupPasswordChange = { backupPassword = it },
                                onSaveClick = { pwd ->
                                    scope.launch {
                                        when (val res = coordinator.prepareSaveExport(pwd, "ui_test.avb")) {
                                            is BackupExportPrepareResult.ReadyToPickDestination -> {
                                                saveLaunchCount.incrementAndGet()
                                                coordinator.cancelPendingSave(res.token)
                                            }
                                            else -> Unit
                                        }
                                    }
                                },
                                onShareClick = { pwd ->
                                    scope.launch {
                                        coordinator.exportAndShare(pwd, "ui_share.avb") { _, _ ->
                                            shareLaunchCount.incrementAndGet()
                                        }
                                    }
                                },
                                onRestoreClick = { restoreClickCount.incrementAndGet() },
                                progressIndicator = {
                                    LinearProgressIndicator(
                                        progress = { 0.5f },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("backup_export_progress")
                                    )
                                }
                            )
                            BackupLocalDialogCloseButton(
                                isExportBusy = exportUiState.isBusy,
                                onDismiss = { dismissCount.incrementAndGet() }
                            )
                        }
                    }
                }
            }
            activity.setContentView(composeView)

            fun pumpUi() {
                Snapshot.sendApplyNotifications()
                ShadowLooper.runUiThreadTasks()
            }

            pumpUi()
            var roots = findComposeSemanticsRoots(composeView)

            // Estado inicial (Idle): sem progresso, controles habilitados
            assertNull(findSemanticsNodeByTag(roots, "backup_export_progress"))
            val saveBtn = findSemanticsNodeByTag(roots, "save_backup_button")!!
            val shareBtn = findSemanticsNodeByTag(roots, "share_backup_button")!!
            val restoreBtn = findSemanticsNodeByTag(roots, "restore_backup_button")!!
            val closeBtn = findSemanticsNodeByTag(roots, "close_backup_dialog_button")!!
            val passwordInput = findSemanticsNodeByTag(roots, "backup_password_input")!!
            assertNull(saveBtn.config.getOrNull(SemanticsProperties.Disabled))
            assertNull(shareBtn.config.getOrNull(SemanticsProperties.Disabled))
            assertNull(restoreBtn.config.getOrNull(SemanticsProperties.Disabled))
            assertNull(closeBtn.config.getOrNull(SemanticsProperties.Disabled))
            assertNull(passwordInput.config.getOrNull(SemanticsProperties.Disabled))

            // Aciona clique no botão Salvar
            saveBtn.config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
            val deadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < deadline && !coordinator.state.value.isBusy) {
                pumpUi()
                Thread.sleep(10L)
            }
            pumpUi()
            assertTrue(coordinator.state.value.isBusy)

            // Durante a exportação: barra de progresso e texto visíveis, todos os botões e campo desabilitados
            roots = findComposeSemanticsRoots(composeView)
            assertNotNull(findSemanticsNodeByTag(roots, "backup_export_progress"))
            val statusNode = findSemanticsNodeByTag(roots, "backup_export_status_text")
            assertNotNull(statusNode)
            val statusText = statusNode!!.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }
            assertEquals("Criptografando e preparando backup (.avb)...", statusText)

            assertNotNull(findSemanticsNodeByTag(roots, "save_backup_button")!!.config.getOrNull(SemanticsProperties.Disabled))
            assertNotNull(findSemanticsNodeByTag(roots, "share_backup_button")!!.config.getOrNull(SemanticsProperties.Disabled))
            assertNotNull(findSemanticsNodeByTag(roots, "restore_backup_button")!!.config.getOrNull(SemanticsProperties.Disabled))
            assertNotNull(findSemanticsNodeByTag(roots, "close_backup_dialog_button")!!.config.getOrNull(SemanticsProperties.Disabled))
            assertNotNull(findSemanticsNodeByTag(roots, "backup_password_input")!!.config.getOrNull(SemanticsProperties.Disabled))

            // Tentativa de fechar ou iniciar nova exportação enquanto ocupado não fecha nem inicia segunda exportação
            findSemanticsNodeByTag(roots, "close_backup_dialog_button")!!
                .config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
            assertEquals(0, dismissCount.get())

            assertNotNull(dialogScope)
            dialogScope!!.launch {
                coordinator.exportAndShare(backupPassword, "dup.avb") { _, _ ->
                    shareLaunchCount.incrementAndGet()
                }
            }
            pumpUi()
            assertEquals(1, gateway.buildCalls.get())
            assertEquals(0, shareLaunchCount.get())

            // Conclui operação: progresso desaparece e botões retornam ao estado habilitado
            buildGate.complete(Unit)
            val finishDeadline = System.currentTimeMillis() + 2_000L
            while (System.currentTimeMillis() < finishDeadline && coordinator.state.value.isBusy) {
                pumpUi()
                Thread.sleep(10L)
            }
            pumpUi()

            assertFalse(coordinator.state.value.isBusy)
            assertEquals(1, saveLaunchCount.get())
            assertEquals(0, shareLaunchCount.get())
            assertEquals(0, restoreClickCount.get())

            roots = findComposeSemanticsRoots(composeView)
            assertNull(findSemanticsNodeByTag(roots, "backup_export_progress"))
            assertNull(findSemanticsNodeByTag(roots, "save_backup_button")!!.config.getOrNull(SemanticsProperties.Disabled))
            assertNull(findSemanticsNodeByTag(roots, "share_backup_button")!!.config.getOrNull(SemanticsProperties.Disabled))
            assertNull(findSemanticsNodeByTag(roots, "restore_backup_button")!!.config.getOrNull(SemanticsProperties.Disabled))
            assertNull(findSemanticsNodeByTag(roots, "close_backup_dialog_button")!!.config.getOrNull(SemanticsProperties.Disabled))

            // Após término, botão Fechar volta a responder normalmente
            findSemanticsNodeByTag(roots, "close_backup_dialog_button")!!
                .config.getOrNull(SemanticsActions.OnClick)?.action?.invoke()
            pumpUi()
            assertEquals(1, dismissCount.get())
        } finally {
            (composeView?.parent as? ViewGroup)?.removeView(composeView)
            composeView?.disposeComposition()
            activityController.pause().stop().destroy()
            ShadowLooper.runUiThreadTasks()
        }
    }
}
