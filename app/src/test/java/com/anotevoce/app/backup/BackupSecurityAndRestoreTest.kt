package com.anotevoce.app.backup

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.OpenableColumns
import org.robolectric.fakes.RoboCursor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.AnoteVoceApp
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.preferences.AppPreferencesSnapshot
import com.anotevoce.app.data.preferences.PreRestoreDraftRecord
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.DraftFolderConflict
import com.anotevoce.app.domain.model.DraftRecoveryConflict
import com.anotevoce.app.domain.model.Folder
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.repository.NotesRepository
import com.anotevoce.app.presentation.editor.CloseFlushResult
import com.anotevoce.app.presentation.editor.NoteEditorViewModel
import com.anotevoce.app.presentation.editor.NotesRepositoryPersistenceGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.system.measureTimeMillis

@OptIn(ExperimentalCoroutinesApi::class)

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupSecurityAndRestoreTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var notesRepository: NotesRepository
    private lateinit var preferencesRepository: UserPreferencesRepository
    private lateinit var preventiveStore: FilePreventiveBackupStore
    private lateinit var coordinator: BackupRestoreCoordinator

    private val baseTime = 1_700_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        preferencesRepository = (context as AnoteVoceApp).userPreferencesRepository
        notesRepository = NotesRepository(db, preferencesRepository)
        preventiveStore = FilePreventiveBackupStore(context)
        runBlocking {
            preventiveStore.clearRestoreInProgressAndCleanup()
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
        coordinator = BackupRestoreCoordinator(context, notesRepository, preferencesRepository)
    }

    @After
    fun tearDown() {
        runBlocking {
            preventiveStore.clearRestoreInProgressAndCleanup()
        }
        db.close()
    }

    private fun sampleSnapshot(
        folderId: String = "f_work",
        folderName: String = "Trabalho",
        noteId: String = "n_1",
        noteTitle: String = "Ata de Reunião",
        noteContent: String = "Conteúdo completo preservado no backup.",
        theme: String = "night",
        viewMode: String = "grid",
        defaultPaper: String = PaperTone.TECH_DARK.id,
        fontSize: String = FontSize.GRANDE.id
    ): BackupSnapshot {
        val folder = Folder(
            id = folderId,
            name = folderName,
            normalizedName = folderName.lowercase(),
            createdAt = baseTime,
            updatedAt = baseTime + 100,
            deletedAt = null
        )
        val note = Note(
            id = noteId,
            folderId = folderId,
            title = noteTitle,
            content = noteContent,
            paperTone = PaperTone.TECH_DARK,
            paperPattern = PaperPattern.PONTILHADO,
            fontSize = FontSize.MEDIO,
            isPinned = true,
            createdAt = baseTime,
            updatedAt = baseTime + 200,
            deletedAt = null,
            deletedWithFolder = false
        )
        return BackupSnapshot(
            notes = listOf(note),
            folders = listOf(folder),
            theme = theme,
            viewMode = viewMode,
            defaultPaper = defaultPaper,
            fontSize = fontSize,
            createdAt = baseTime + 500
        )
    }

    private suspend fun seedLocalState(
        folderId: String = "f_local",
        folderName: String = "Pessoal",
        noteId: String = "n_local",
        noteTitle: String = "Nota Local Original",
        noteContent: String = "Texto original que não pode ser perdido.",
        prefs: AppPreferencesSnapshot = AppPreferencesSnapshot(
            theme = "day",
            viewMode = "compact",
            defaultPaper = PaperTone.ARCTIC_FRESH.id,
            fontSize = FontSize.NORMAL.id
        )
    ): BackupSnapshot {
        val localSnapshot = BackupSnapshot(
            folders = listOf(
                Folder(
                    id = folderId,
                    name = folderName,
                    normalizedName = folderName.lowercase(),
                    createdAt = baseTime,
                    updatedAt = baseTime + 10,
                    deletedAt = null
                )
            ),
            notes = listOf(
                Note(
                    id = noteId,
                    folderId = folderId,
                    title = noteTitle,
                    content = noteContent,
                    paperTone = PaperTone.ARCTIC_FRESH,
                    paperPattern = PaperPattern.LINHAS,
                    fontSize = FontSize.NORMAL,
                    isPinned = false,
                    createdAt = baseTime,
                    updatedAt = baseTime + 20,
                    deletedAt = null,
                    deletedWithFolder = false
                )
            ),
            theme = prefs.theme,
            viewMode = prefs.viewMode,
            defaultPaper = prefs.defaultPaper,
            fontSize = prefs.fontSize,
            createdAt = baseTime + 30
        )
        notesRepository.replaceDatabaseWithBackup(localSnapshot).getOrThrow()
        preferencesRepository.applyPreferencesSnapshot(prefs)
        return localSnapshot
    }

    // 1. Exportação e restauração completa sem senha (.avb v2)
    @Test
    fun scenario01_exportAndRestoreUnencryptedAvb_replacesFullStateAccurately() = runBlocking {
        seedLocalState()
        val target = sampleSnapshot()
        val avb = BackupManager.exportUnencryptedAvb(target)

        val result = coordinator.restoreSafely(avb, password = null)
        assertTrue(result is SafeRestoreResult.Success)
        val success = result as SafeRestoreResult.Success
        assertEquals(1, success.foldersCount)
        assertEquals(1, success.notesCount)

        val restoredFolders = notesRepository.getAllFoldersList()
        val restoredNotes = notesRepository.getAllNotesList()
        val restoredPrefs = preferencesRepository.readPreferencesSnapshot()

        assertEquals(listOf("f_work"), restoredFolders.map { it.id })
        assertEquals("Trabalho", restoredFolders.single().name)
        assertEquals(listOf("n_1"), restoredNotes.map { it.id })
        assertEquals("Conteúdo completo preservado no backup.", restoredNotes.single().content)
        assertEquals("night", restoredPrefs.theme)
        assertEquals("grid", restoredPrefs.viewMode)
        assertEquals(PaperTone.TECH_DARK.id, restoredPrefs.defaultPaper)
        assertEquals(FontSize.GRANDE.id, restoredPrefs.fontSize)
    }

    // 2. Exportação e restauração completa criptografada (PBKDF2 600k + AES-256-GCM + AAD)
    @Test
    fun scenario02_exportAndRestoreEncryptedAvb_verifiesKdfAndRoundTrip() = runBlocking {
        seedLocalState()
        val target = sampleSnapshot()
        val encryptedAvb = BackupManager.exportEncryptedAvb(target, "SenhaUltraSegura#2026")

        val envelopeJson = JSONObject(encryptedAvb)
        assertEquals(BackupManager.APP_FAMILY_ID, envelopeJson.getString("appFamilyId"))
        assertEquals(BackupManager.FORMAT_VERSION, envelopeJson.getInt("formatVersion"))
        assertTrue(envelopeJson.getBoolean("encrypted"))
        val crypto = envelopeJson.getJSONObject("crypto")
        assertEquals(BackupManager.KDF_ALGORITHM, crypto.getString("kdf"))
        assertEquals(600_000, crypto.getInt("iterations"))
        assertEquals(BackupManager.ITERATIONS, crypto.getInt("iterations"))
        assertEquals(BackupManager.CIPHER_ALGORITHM, crypto.getString("cipher"))

        val result = coordinator.restoreSafely(encryptedAvb, "SenhaUltraSegura#2026")
        assertTrue(result is SafeRestoreResult.Success)
        val restoredNote = notesRepository.getNote("n_1")
        assertNotNull(restoredNote)
        assertEquals("Conteúdo completo preservado no backup.", restoredNote?.content)
    }

    // 3. Rejeição de senha incorreta preservando dados locais
    @Test
    fun scenario03_wrongPassword_rejectedAndPreservesLocalState() = runBlocking {
        val local = seedLocalState()
        val encryptedAvb = BackupManager.exportEncryptedAvb(sampleSnapshot(), "SenhaCorreta!")

        val result = coordinator.restoreSafely(encryptedAvb, "SenhaErrada!")
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.VALIDATION, failure.stage)
        assertTrue(failure.cause is BackupValidationException.InvalidPasswordOrAuth)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
        assertEquals("compact", preferencesRepository.readPreferencesSnapshot().viewMode)
    }

    // 4. Rejeição de payload/tag/AAD criptografado adulterado
    @Test
    fun scenario04_tamperedCiphertextOrHeaderAad_rejected() = runBlocking {
        val local = seedLocalState()
        val encryptedAvb = BackupManager.exportEncryptedAvb(sampleSnapshot(), "SenhaForte")
        val tamperedJson = JSONObject(encryptedAvb).apply {
            // Altera timestamp do header coberto pelo AAD sem alterar o ciphertext
            put("createdAt", getLong("createdAt") + 999L)
        }.toString()

        val result = coordinator.restoreSafely(tamperedJson, "SenhaForte")
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.VALIDATION, failure.stage)
        assertTrue(failure.cause is BackupValidationException.InvalidPasswordOrAuth)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
    }

    // 5. Rejeição de backup não criptografado com conteúdo ou checksum corrompido
    @Test
    fun scenario05_corruptedUnencryptedPayload_rejectedBeforeAnyMutation() = runBlocking {
        val local = seedLocalState()
        val avb = BackupManager.exportUnencryptedAvb(sampleSnapshot())
        val tamperedAvb = avb.replace("Conteúdo completo preservado no backup.", "Conteúdo adulterado malicioso")

        val result = coordinator.restoreSafely(tamperedAvb, null)
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.VALIDATION, failure.stage)
        assertTrue(failure.cause is BackupValidationException.CorruptedIntegrity)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
    }

    // 6. Rejeição de arquivo de outro aplicativo também chamado "AnoteVocê"
    @Test
    fun scenario06_otherAppNamedAnoteVoce_withDifferentAppFamilyId_rejected() = runBlocking {
        val local = seedLocalState()
        val validAvb = BackupManager.exportUnencryptedAvb(sampleSnapshot())
        val foreignAppAvb = JSONObject(validAvb).apply {
            put("appFamilyId", "com.clone.anotevoce.terceiro")
            put("product", "AnoteVocê")
        }.toString()

        val result = coordinator.restoreSafely(foreignAppAvb, null)
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.VALIDATION, failure.stage)
        assertTrue(failure.cause is BackupValidationException.IncompatibleIdentity)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
    }

    // 7. Rejeição explícita de arquivo legado v1 sem appFamilyId
    @Test
    fun scenario07_legacyV1FormatWithoutFamilyIdentity_rejected() = runBlocking {
        val local = seedLocalState()
        val legacyV1 = JSONObject().apply {
            put("format", "AVB")
            put("version", 1)
            put("product", "AnoteVocê")
            put("encrypted", false)
            put("folders", JSONArray())
            put("notes", JSONArray().put(JSONObject().put("id", "n1").put("title", "Sem conteúdo")))
        }.toString()

        val result = coordinator.restoreSafely(legacyV1, null)
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.VALIDATION, failure.stage)
        assertTrue(failure.cause is BackupValidationException.UnsupportedVersion)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
    }

    // 8. Rejeição de schemaVersion futuro ou minAppVersion incompatível
    @Test
    fun scenario08_unsupportedFutureSchemaOrMinAppVersion_rejected() = runBlocking {
        val validAvb = BackupManager.exportUnencryptedAvb(sampleSnapshot())
        val futureSchema = JSONObject(validAvb).apply {
            put("schemaVersion", BackupManager.DATA_SCHEMA_VERSION + 5)
        }.toString()
        val futureMinApp = JSONObject(validAvb).apply {
            put("minAppVersion", BackupManager.CURRENT_APP_VERSION + 2)
        }.toString()

        try {
            BackupManager.validateAndDecodeAvb(futureSchema)
            fail("Deveria rejeitar schemaVersion futuro")
        } catch (e: BackupValidationException.UnsupportedVersion) {
            assertTrue(e.message!!.contains("esquema"))
        }

        try {
            BackupManager.validateAndDecodeAvb(futureMinApp)
            fail("Deveria rejeitar minAppVersion superior")
        } catch (e: BackupValidationException.UnsupportedVersion) {
            assertTrue(e.message!!.contains("versão mais recente"))
        }
    }

    // 9. Rejeição de nota sem campo "content" / content null / pasta referenciada inexistente
    @Test
    fun scenario09_noteMissingContentOrBrokenReferences_rejectedWithoutPartialRestore() = runBlocking {
        val local = seedLocalState()
        val target = sampleSnapshot()
        val validAvb = BackupManager.exportUnencryptedAvb(target)
        val root = JSONObject(validAvb)
        val innerPayload = JSONObject(root.getString("payload"))
        // Remove o campo "content" da nota (cenário exato do defeito real relatado)
        innerPayload.getJSONArray("notes").getJSONObject(0).remove("content")
        val updatedPayloadStr = innerPayload.toString()

        // Mesmo que o remetente recalcule um JSON sem "content", o schema estrito DEVE rejeitar
        val method = BackupManager::class.java.getDeclaredMethod(
            "computeIntegrityDigest",
            BackupEnvelopeInspection::class.java,
            String::class.java
        ).apply { isAccessible = true }
        val header = BackupManager.inspectEnvelope(validAvb)
        val newDigest = method.invoke(BackupManager, header, updatedPayloadStr) as ByteArray
        root.getJSONObject("integrity").put("digest", java.util.Base64.getEncoder().encodeToString(newDigest))
        root.put("payload", updatedPayloadStr)

        val result = coordinator.restoreSafely(root.toString(), null)
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.VALIDATION, failure.stage)
        assertTrue(failure.cause is BackupValidationException.InvalidStructure)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
    }

    // 10. Rejeição de extensão diferente de .avb no seletor SAF
    @Test
    fun scenario10_nonAvbExtension_rejectedBeforeReadingOrRestoring() {
        assertFalse(BackupManager.isValidAvbFileName("backup.json"))
        assertFalse(BackupManager.isValidAvbFileName("anotacoes.txt"))
        assertFalse(BackupManager.isValidAvbFileName(""))
        assertTrue(BackupManager.isValidAvbFileName("AnoteVoce_backup.avb"))
        assertTrue(BackupManager.isValidAvbFileName("BACKUP.AVB"))

        val fakeUri = Uri.parse("content://com.anotevoce.test/document/wrong.json")
        val cursor = RoboCursor().apply {
            setColumnNames(listOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            setResults(arrayOf(arrayOf<Any?>("backup_estranho.json", 128L)))
        }
        Shadows.shadowOf(context.contentResolver).setCursor(fakeUri, cursor)

        val readResult = BackupFileStorageHelper.readAvbContentSafely(context.contentResolver, fakeUri)
        assertTrue(readResult.isFailure)
        assertTrue(readResult.exceptionOrNull() is BackupValidationException.InvalidStructure)
    }

    // 11. Pré-inspeção de envelope bloqueia arquivo estrangeiro antes do prompt de senha
    @Test
    fun scenario11_inspectEnvelope_rejectsForeignEncryptedBackupBeforePasswordPrompt() {
        val foreignEncrypted = JSONObject(
            BackupManager.exportEncryptedAvb(sampleSnapshot(), "123456")
        ).apply {
            put("appFamilyId", "com.outro.app")
        }.toString()

        try {
            BackupManager.inspectEnvelope(foreignEncrypted)
            fail("inspectEnvelope deveria rejeitar arquivo estrangeiro antes do prompt de senha")
        } catch (e: BackupValidationException.IncompatibleIdentity) {
            assertTrue(e.message!!.contains("com.outro.app"))
        }

        val validEncrypted = BackupManager.exportEncryptedAvb(sampleSnapshot(), "123456")
        val inspected = BackupManager.inspectEnvelope(validEncrypted)
        assertTrue(inspected.encrypted)
        assertEquals(BackupManager.APP_FAMILY_ID, inspected.appFamilyId)
    }

    // 12. Falha ao criar/validar backup preventivo aborta antes de tocar Room ou DataStore
    @Test
    fun scenario12_preventiveBackupFailure_abortsBeforeAnyDatabaseOrPrefsChange() = runBlocking {
        val local = seedLocalState()
        val failingPreventiveStore = object : PreventiveBackupStore {
            override fun hasPendingInterruptedRestoreSync(): Boolean = false
            override suspend fun saveAndVerifyPreventiveBackup(avbPayload: String, expected: BackupSnapshot): Result<Unit> {
                return Result.failure(IllegalStateException("Disco cheio durante backup preventivo"))
            }
            override suspend fun savePreventivePreRestoreContext(records: List<PreRestoreDraftRecord>) {}
            override suspend fun readPreventivePreRestoreContext(): List<PreRestoreDraftRecord> = emptyList()
            override suspend fun markRestoreInProgress() {}
            override suspend fun clearRestoreInProgressAndCleanup() {}
            override suspend fun readPreventiveBackupPayload(): String? = null
            override suspend fun isRestoreInProgress(): Boolean = false
        }

        val failingCoordinator = BackupRestoreCoordinator(
            roomPort = RepositoryRoomBackupPort(notesRepository),
            preferencesPort = DataStorePreferencesBackupPort(preferencesRepository),
            preventiveStore = failingPreventiveStore
        )

        val validAvb = BackupManager.exportUnencryptedAvb(sampleSnapshot())
        val result = failingCoordinator.restoreSafely(validAvb, null)

        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.PREVENTIVE_BACKUP, failure.stage)
        assertFalse(failure.rollbackAttempted)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
        assertEquals("compact", preferencesRepository.readPreferencesSnapshot().viewMode)
    }

    // 13. Falha na etapa do Room preserva o estado anterior sem corromper DataStore
    @Test
    fun scenario13_roomReplaceFailure_preservesPreviousDatabaseAndPreferences() = runBlocking {
        val local = seedLocalState()
        val realRoomPort = RepositoryRoomBackupPort(notesRepository)
        val failingRoomPort = object : RoomBackupPort by realRoomPort {
            override suspend fun replaceDatabaseWithBackup(snapshot: BackupSnapshot): Result<Unit> {
                return Result.failure(IllegalStateException("Erro simulado na transação SQLite"))
            }
        }

        val customCoordinator = BackupRestoreCoordinator(
            roomPort = failingRoomPort,
            preferencesPort = DataStorePreferencesBackupPort(preferencesRepository),
            preventiveStore = preventiveStore
        )

        val result = customCoordinator.restoreSafely(BackupManager.exportUnencryptedAvb(sampleSnapshot()), null)
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.DATABASE_REPLACE, failure.stage)
        assertTrue(failure.rollbackSucceeded)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
        assertEquals("compact", preferencesRepository.readPreferencesSnapshot().viewMode)
    }

    // 14. Falha na atualização de DataStore aciona rollback completo do Room e das preferências
    @Test
    fun scenario14_preferencesFailure_rollsBackRoomAndDataStoreToPreviousState() = runBlocking {
        val local = seedLocalState()
        val realPrefsPort = DataStorePreferencesBackupPort(preferencesRepository)
        var failNextApply = true
        val flakyPrefsPort = object : PreferencesBackupPort by realPrefsPort {
            override suspend fun applyPreferencesAndPreRestoreContext(
                snapshot: AppPreferencesSnapshot,
                preRestoreRecords: List<PreRestoreDraftRecord>
            ) {
                if (failNextApply) {
                    failNextApply = false
                    throw IllegalStateException("Erro simulado ao gravar DataStore")
                }
                realPrefsPort.applyPreferencesAndPreRestoreContext(snapshot, preRestoreRecords)
            }
        }

        val customCoordinator = BackupRestoreCoordinator(
            roomPort = RepositoryRoomBackupPort(notesRepository),
            preferencesPort = flakyPrefsPort,
            preventiveStore = preventiveStore
        )

        val result = customCoordinator.restoreSafely(BackupManager.exportUnencryptedAvb(sampleSnapshot()), null)
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.PREFERENCES_UPDATE, failure.stage)
        assertTrue(failure.rollbackAttempted)
        assertTrue(failure.rollbackSucceeded)

        assertTrue(notesRepository.verifyDatabaseMatches(local))
        assertNull(notesRepository.getNote("n_1"))
        assertEquals("Nota Local Original", notesRepository.getNote("n_local")?.title)
        assertEquals("compact", preferencesRepository.readPreferencesSnapshot().viewMode)
        assertFalse(preventiveStore.isRestoreInProgress())
    }

    // 15. Falha na verificação pós-restauração dispara rollback automático
    @Test
    fun scenario15_postRestoreVerificationMismatch_rollsBackEntireRestore() = runBlocking {
        val local = seedLocalState()
        val realRoomPort = RepositoryRoomBackupPort(notesRepository)
        var firstVerify = true
        val verifyingRoomPort = object : RoomBackupPort by realRoomPort {
            override suspend fun verifyDatabaseMatches(expected: BackupSnapshot): Boolean {
                if (firstVerify) {
                    firstVerify = false
                    return false // Simula divergência detectada na auditoria pós-gravação
                }
                return realRoomPort.verifyDatabaseMatches(expected)
            }
        }

        val customCoordinator = BackupRestoreCoordinator(
            roomPort = verifyingRoomPort,
            preferencesPort = DataStorePreferencesBackupPort(preferencesRepository),
            preventiveStore = preventiveStore
        )

        val result = customCoordinator.restoreSafely(BackupManager.exportUnencryptedAvb(sampleSnapshot()), null)
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertEquals(RestoreStage.POST_RESTORE_VERIFICATION, failure.stage)
        assertTrue(failure.rollbackAttempted)
        assertTrue(failure.rollbackSucceeded)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
        assertEquals("compact", preferencesRepository.readPreferencesSnapshot().viewMode)
    }

    // 16. Recuperação automática na inicialização quando restauração foi interrompida com marcador ativo
    @Test
    fun scenario16_startupRecovery_revertsInterruptedRestoreFromPreventiveBackup() = runBlocking {
        val local = seedLocalState()
        val preventivePayload = BackupManager.exportUnencryptedAvb(local)
        preventiveStore.saveAndVerifyPreventiveBackup(preventivePayload, local).getOrThrow()
        preventiveStore.markRestoreInProgress()

        // Simula estado parcialmente alterado antes de um crash do processo
        notesRepository.replaceDatabaseWithBackup(sampleSnapshot()).getOrThrow()
        assertNull(notesRepository.getNote("n_local"))

        val recovered = coordinator.recoverInterruptedRestoreIfNeeded()
        assertTrue(recovered)
        assertFalse(preventiveStore.isRestoreInProgress())
        assertTrue(notesRepository.verifyDatabaseMatches(local))
        assertEquals("compact", preferencesRepository.readPreferencesSnapshot().viewMode)
    }

    // 17. Integração com Etapa 3: rascunhos locais (draft_checkpoint) não são incluídos no backup nem apagados na restauração
    @Test
    fun scenario17_etapa3DraftCheckpoints_notExportedAndPreservedAcrossRestore() = runBlocking {
        seedLocalState()
        val draft = DraftCheckpoint(
            draftId = "draft_pending_1",
            sessionId = "sess_1",
            targetNoteId = "n_local",
            isNewNote = false,
            title = "Rascunho não consolidado",
            content = "Texto digitado antes do backup",
            folderId = "f_local",
            paperTone = PaperTone.ARCTIC_FRESH,
            paperPattern = PaperPattern.LINHAS,
            fontSize = FontSize.NORMAL,
            isPinned = false,
            initialFolderId = "f_local",
            fallbackSourceFolderId = null,
            initialPaperTone = PaperTone.ARCTIC_FRESH,
            initialPaperPattern = PaperPattern.LINHAS,
            initialFontSize = FontSize.NORMAL,
            baseNoteUpdatedAt = baseTime + 20,
            noteCreatedAt = baseTime,
            checkpointRevision = 4L,
            createdAt = baseTime + 40,
            updatedAt = baseTime + 50
        )
        assertTrue(notesRepository.saveDraftCheckpoint(draft).getOrThrow())

        // Exportação do backup NÃO inclui draft_checkpoint
        val livePrefs = preferencesRepository.readPreferencesSnapshot()
        val liveSnapshot = notesRepository.captureCurrentDatabaseSnapshot(livePrefs)
        val exportedAvb = BackupManager.exportUnencryptedAvb(liveSnapshot)
        assertFalse(exportedAvb.contains("draft_pending_1"))

        // Restauração substitui notas e pastas, mas PRESERVA draft_checkpoint existente
        val restoreResult = coordinator.restoreSafely(BackupManager.exportUnencryptedAvb(sampleSnapshot()), null)
        assertTrue(restoreResult is SafeRestoreResult.Success)
        assertEquals(1, (restoreResult as SafeRestoreResult.Success).preservedDraftsCount)

        val preservedDraft = notesRepository.getDraftCheckpoint("draft_pending_1")
        assertNotNull(preservedDraft)
        assertEquals("Texto digitado antes do backup", preservedDraft?.content)
        val recoverable = notesRepository.observeRecoverableDrafts().first()
        assertEquals(1, recoverable.size)
        assertEquals("draft_pending_1", recoverable.single().checkpoint.draftId)
    }

    // 18. Compartilhamento seguro via FileProvider + EXTRA_STREAM (nunca EXTRA_TEXT) e preservação de extensão .avb
    @Test
    fun scenario18_shareUsesFileProviderStreamNotExtraText_andEnsuresAvbExtension() {
        val avb = BackupManager.exportUnencryptedAvb(sampleSnapshot())
        val ensuredName = BackupFileStorageHelper.ensureAvbExtension("meu_backup_sem_extensao")
        assertEquals("meu_backup_sem_extensao.avb", ensuredName)

        val uri = BackupFileStorageHelper.createShareableBackupUri(context, ensuredName, avb)
        assertTrue(uri.toString().contains(".avb"))
        assertEquals(ContentResolver.SCHEME_CONTENT, uri.scheme)

        val sharedFile = File(File(context.cacheDir, "shared_backups"), ensuredName)
        assertTrue(sharedFile.exists())
        assertTrue(sharedFile.length() > 0L)
        assertEquals(avb, sharedFile.readText())

        val shareIntent = BackupFileStorageHelper.createBackupShareIntent(context, uri, ensuredName)
        assertEquals(Intent.ACTION_SEND, shareIntent.action)
        assertEquals("application/octet-stream", shareIntent.type)
        assertNull(shareIntent.getStringExtra(Intent.EXTRA_TEXT))
        val streamUri = shareIntent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        assertEquals(uri, streamUri)
        assertTrue((shareIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        val clip: ClipData? = shareIntent.clipData
        assertNotNull(clip)
        assertEquals(uri, clip?.getItemAt(0)?.uri)
    }

    // 19. Correspondência real entre Room v5 (draft_checkpoint + índices v5) e contrato desacoplado de backup (DATA_SCHEMA_VERSION = 1)
    @Test
    fun scenario19_roomVersion5AndBackupSchemaDecoupling_verifiedAgainstOpenDb() = runBlocking {
        val openDb = db.openHelper.writableDatabase
        assertEquals(5, openDb.version)
        val draftTableCursor = openDb.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'draft_checkpoint'"
        )
        draftTableCursor.use { assertTrue(it.moveToFirst()) }

        val legacyDraftTableCursor = openDb.query(
            "SELECT name FROM sqlite_master WHERE type = 'table' AND name = 'note_draft'"
        )
        legacyDraftTableCursor.use { assertFalse(it.moveToFirst()) }

        // Backup usa versão própria de contrato de dados (= 1), independente do versionamento interno do Room (= 5)
        assertEquals(1, BackupManager.DATA_SCHEMA_VERSION)
        val header = BackupManager.inspectEnvelope(BackupManager.exportUnencryptedAvb(sampleSnapshot()))
        assertEquals(1, header.schemaVersion)
        assertEquals(2, header.formatVersion)
    }

    // 20. Rascunho de nota existente cujo targetNoteId não existe após restauração obriga cópia segura
    @Test
    fun scenario20_postRestoreDraft_missingTargetNote_requiresSafeCopyAndBlocksOverwrite() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            seedLocalState()
            val draft = DraftCheckpoint(
                draftId = "draft_orphan_target",
                sessionId = "sess_orphan",
                targetNoteId = "n_local",
                isNewNote = false,
                title = "Edição antes da restauração",
                content = "Conteúdo importante do rascunho",
                folderId = "f_local",
                paperTone = PaperTone.ARCTIC_FRESH,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                initialFolderId = "f_local",
                fallbackSourceFolderId = "f_local",
                initialPaperTone = PaperTone.ARCTIC_FRESH,
                initialPaperPattern = PaperPattern.LINHAS,
                initialFontSize = FontSize.NORMAL,
                baseNoteUpdatedAt = baseTime + 20,
                noteCreatedAt = baseTime,
                checkpointRevision = 2L,
                createdAt = baseTime + 40,
                updatedAt = baseTime + 50
            )
            notesRepository.saveDraftCheckpoint(draft).getOrThrow()

            // Restaura backup que não possui n_local nem f_local
            val result = coordinator.restoreSafely(BackupManager.exportUnencryptedAvb(sampleSnapshot()), null)
            assertTrue(result is SafeRestoreResult.Success)

            val item = notesRepository.getRecoverableDraftItem("draft_orphan_target")!!
            assertTrue(item.isPreRestoreDraft)
            assertEquals(DraftRecoveryConflict.ORIGINAL_DELETED, item.conflict)
            assertTrue(item.requiresCopyRecovery)
            assertEquals(DraftFolderConflict.FOLDER_MISSING, item.folderConflict)
            assertNull(item.resolvedFolderId)

            val vm = NoteEditorViewModel(NotesRepositoryPersistenceGateway(notesRepository), persistenceScope)
            val loaded = CompletableDeferred<Note?>()
            vm.ensureSession(
                sessionNonce = "nonce-orphan",
                requestedNoteId = null,
                initialFolderId = item.resolvedFolderId,
                initialHasUnsavedContent = true,
                recoveryDraftId = "draft_orphan_target",
                recoveryAsCopy = false
            ) { loaded.complete(it) }

            val restoredDisplay = loaded.await()!!
            assertNotEquals("n_local", restoredDisplay.id)
            assertNull(restoredDisplay.folderId)

            val closeResult = CompletableDeferred<CloseFlushResult>()
            vm.closeSession(
                sessionNonce = "nonce-orphan",
                title = restoredDisplay.title,
                content = restoredDisplay.content,
                folderId = null,
                paperTone = restoredDisplay.paperTone,
                paperPattern = restoredDisplay.paperPattern,
                fontSize = restoredDisplay.fontSize,
                isPinned = restoredDisplay.isPinned,
                createdAt = restoredDisplay.createdAt,
                isEffectivelyEmpty = false
            ) { closeResult.complete(it) }
            assertEquals(CloseFlushResult.Success, closeResult.await())

            val notes = notesRepository.getAllNotesList()
            assertEquals(2, notes.size)
            assertNotNull(notes.firstOrNull { it.id == "n_1" })
            assertNotNull(notes.firstOrNull { it.title == "Edição antes da restauração" })
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    // 21. Mesmo targetNoteId reutilizado por outra anotação após restauração bloqueia sobrescrita
    @Test
    fun scenario21_postRestoreDraft_reusedNoteIdDifferentOrigin_blocksOverwriteEvenIfProgrammatic() = runBlocking {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            seedLocalState(noteId = "shared_id_1", noteTitle = "Nota Original", noteContent = "Texto original")
            notesRepository.saveDraftCheckpoint(
                DraftCheckpoint(
                    draftId = "draft_reused_id",
                    sessionId = "sess_reused",
                    targetNoteId = "shared_id_1",
                    isNewNote = false,
                    title = "Rascunho antigo",
                    content = "Conteúdo antigo sobre shared_id_1",
                    folderId = null,
                    paperTone = PaperTone.MINIMALIST_PRO,
                    paperPattern = PaperPattern.LINHAS,
                    fontSize = FontSize.NORMAL,
                    isPinned = false,
                    initialFolderId = null,
                    fallbackSourceFolderId = null,
                    initialPaperTone = PaperTone.MINIMALIST_PRO,
                    initialPaperPattern = PaperPattern.LINHAS,
                    initialFontSize = FontSize.NORMAL,
                    baseNoteUpdatedAt = baseTime + 20,
                    noteCreatedAt = baseTime,
                    checkpointRevision = 3L,
                    createdAt = baseTime + 30,
                    updatedAt = baseTime + 40
                )
            ).getOrThrow()

            // Backup traz OUTRA anotação distinta (createdAt diferente) com o mesmo id "shared_id_1"
            val otherNoteSameId = BackupSnapshot(
                folders = emptyList(),
                notes = listOf(
                    Note(
                        id = "shared_id_1",
                        folderId = null,
                        title = "Outra Anotação Totalmente Diferente",
                        content = "Conteúdo restaurado que NÃO pode ser sobrescrito",
                        paperTone = PaperTone.TECH_DARK,
                        paperPattern = PaperPattern.PONTILHADO,
                        fontSize = FontSize.NORMAL,
                        isPinned = true,
                        createdAt = baseTime + 999_999L,
                        updatedAt = baseTime + 999_999L,
                        deletedAt = null,
                        deletedWithFolder = false
                    )
                ),
                theme = "day",
                viewMode = "list",
                defaultPaper = PaperTone.MINIMALIST_PRO.id,
                fontSize = FontSize.NORMAL.id,
                createdAt = baseTime + 1_000_000L
            )
            val result = coordinator.restoreSafely(BackupManager.exportUnencryptedAvb(otherNoteSameId), null)
            assertTrue(result is SafeRestoreResult.Success)

            val item = notesRepository.getRecoverableDraftItem("draft_reused_id")!!
            assertTrue(item.isPreRestoreDraft)
            assertEquals(DraftRecoveryConflict.TARGET_NOTE_IDENTITY_MISMATCH, item.conflict)
            assertTrue(item.requiresCopyRecovery)

            // Mesmo que um chamador passe recoveryAsCopy = false, o ViewModel deve forçar cópia com novo UUID
            val vm = NoteEditorViewModel(NotesRepositoryPersistenceGateway(notesRepository), persistenceScope)
            val loaded = CompletableDeferred<Note?>()
            vm.ensureSession(
                sessionNonce = "nonce-reused",
                requestedNoteId = "shared_id_1",
                initialFolderId = item.resolvedFolderId,
                initialHasUnsavedContent = true,
                recoveryDraftId = "draft_reused_id",
                recoveryAsCopy = false
            ) { loaded.complete(it) }
            val loadedDisplay = loaded.await()!!
            assertNotEquals("shared_id_1", loadedDisplay.id)

            val closeResult = CompletableDeferred<CloseFlushResult>()
            vm.closeSession(
                sessionNonce = "nonce-reused",
                title = loadedDisplay.title,
                content = loadedDisplay.content,
                folderId = null,
                paperTone = loadedDisplay.paperTone,
                paperPattern = loadedDisplay.paperPattern,
                fontSize = loadedDisplay.fontSize,
                isPinned = loadedDisplay.isPinned,
                createdAt = loadedDisplay.createdAt,
                isEffectivelyEmpty = false
            ) { closeResult.complete(it) }
            assertEquals(CloseFlushResult.Success, closeResult.await())

            // Nota restaurada "shared_id_1" permanece 100% intacta e o rascunho virou uma nova nota separada
            val restoredTarget = notesRepository.getNote("shared_id_1")!!
            assertEquals("Outra Anotação Totalmente Diferente", restoredTarget.title)
            assertEquals("Conteúdo restaurado que NÃO pode ser sobrescrito", restoredTarget.content)
            assertEquals(2, notesRepository.getAllNotesList().size)
        } finally {
            persistenceScope.cancel()
            Dispatchers.resetMain()
        }
    }

    // 22. Pasta do rascunho substituída por outra com mesmo ID durante restauração é detectada e neutralizada
    @Test
    fun scenario22_postRestoreDraft_folderReplacedWithSameId_resetsFolderToUnassigned() = runBlocking {
        seedLocalState(folderId = "f_same_id", folderName = "Trabalho")
        notesRepository.saveDraftCheckpoint(
            DraftCheckpoint(
                draftId = "draft_folder_replaced",
                sessionId = "sess_folder",
                targetNoteId = "new_note_draft_uuid",
                isNewNote = true,
                title = "Nova nota em Trabalho",
                content = "Texto da nova nota",
                folderId = "f_same_id",
                paperTone = PaperTone.MINIMALIST_PRO,
                paperPattern = PaperPattern.LINHAS,
                fontSize = FontSize.NORMAL,
                isPinned = false,
                initialFolderId = "f_same_id",
                fallbackSourceFolderId = "f_same_id",
                initialPaperTone = PaperTone.MINIMALIST_PRO,
                initialPaperPattern = PaperPattern.LINHAS,
                initialFontSize = FontSize.NORMAL,
                baseNoteUpdatedAt = null,
                noteCreatedAt = baseTime + 50,
                checkpointRevision = 1L,
                createdAt = baseTime + 50,
                updatedAt = baseTime + 60
            )
        ).getOrThrow()

        // Backup possui outra pasta ("Receitas", createdAt distinto) usando o mesmo ID "f_same_id"
        val replacedFolderBackup = sampleSnapshot(
            folderId = "f_same_id",
            folderName = "Receitas",
            noteId = "n_recipe",
            noteTitle = "Bolo",
            noteContent = "Ingredientes"
        ).let { snap ->
            snap.copy(
                folders = listOf(snap.folders.single().copy(createdAt = baseTime + 77_777L))
            )
        }
        val restoreResult = coordinator.restoreSafely(BackupManager.exportUnencryptedAvb(replacedFolderBackup), null)
        assertTrue(restoreResult is SafeRestoreResult.Success)

        val item = notesRepository.getRecoverableDraftItem("draft_folder_replaced")!!
        assertEquals(DraftRecoveryConflict.NONE, item.conflict)
        assertEquals(DraftFolderConflict.FOLDER_REPLACED, item.folderConflict)
        assertTrue(item.folderMissingFallback)
        assertNull(item.resolvedFolderId)
        assertNull(item.folderDisplayName)
    }

    // 23. Rascunho de nova anotação + múltiplos rascunhos ativos para a mesma anotação após restauração
    @Test
    fun scenario23_postRestoreDraft_newNoteAndMultipleActiveDraftsForSameNote_trackedAndIsolated() = runBlocking {
        seedLocalState(noteId = "n_multi", noteTitle = "Nota Multi")
        val draftNew = DraftCheckpoint(
            draftId = "draft_new_unconsolidated",
            sessionId = "sess_new",
            targetNoteId = "uuid_new_local_note",
            isNewNote = true,
            title = "Ideia Nova",
            content = "Ainda não consolidada antes da restauração",
            folderId = null,
            paperTone = PaperTone.MINIMALIST_PRO,
            paperPattern = PaperPattern.LINHAS,
            fontSize = FontSize.NORMAL,
            isPinned = false,
            initialFolderId = null,
            fallbackSourceFolderId = null,
            initialPaperTone = PaperTone.MINIMALIST_PRO,
            initialPaperPattern = PaperPattern.LINHAS,
            initialFontSize = FontSize.NORMAL,
            baseNoteUpdatedAt = null,
            noteCreatedAt = baseTime + 10,
            checkpointRevision = 1L,
            createdAt = baseTime + 10,
            updatedAt = baseTime + 20
        )
        val draftExisting1 = draftNew.copy(
            draftId = "draft_multi_1",
            sessionId = "sess_m1",
            targetNoteId = "n_multi",
            isNewNote = false,
            title = "Rascunho 1",
            baseNoteUpdatedAt = baseTime + 20,
            noteCreatedAt = baseTime,
            updatedAt = baseTime + 30
        )
        val draftExisting2 = draftExisting1.copy(
            draftId = "draft_multi_2",
            sessionId = "sess_m2",
            title = "Rascunho 2",
            updatedAt = baseTime + 40
        )
        notesRepository.saveDraftCheckpoint(draftNew).getOrThrow()
        notesRepository.saveDraftCheckpoint(draftExisting1).getOrThrow()
        notesRepository.saveDraftCheckpoint(draftExisting2).getOrThrow()

        // Restaura um backup que contém exatamente n_multi na mesma versão base
        val sameNoteBackup = BackupSnapshot(
            folders = notesRepository.getAllFoldersList(),
            notes = listOf(notesRepository.getNote("n_multi")!!),
            theme = "day",
            viewMode = "list",
            defaultPaper = PaperTone.MINIMALIST_PRO.id,
            fontSize = FontSize.NORMAL.id,
            createdAt = baseTime + 100
        )
        val res = coordinator.restoreSafely(BackupManager.exportUnencryptedAvb(sameNoteBackup), null)
        assertTrue(res is SafeRestoreResult.Success)

        val recoverable = notesRepository.observeRecoverableDrafts().first().associateBy { it.checkpoint.draftId }
        assertEquals(3, recoverable.size)

        val newItem = recoverable["draft_new_unconsolidated"]!!
        assertEquals(DraftRecoveryConflict.NONE, newItem.conflict)
        assertFalse(newItem.requiresCopyRecovery)
        assertEquals(1, newItem.siblingDraftsCountForTarget)

        val multi1 = recoverable["draft_multi_1"]!!
        val multi2 = recoverable["draft_multi_2"]!!
        assertTrue(multi1.isPreRestoreDraft)
        assertTrue(multi2.isPreRestoreDraft)
        assertEquals(2, multi1.siblingDraftsCountForTarget)
        assertEquals(2, multi2.siblingDraftsCountForTarget)
        assertEquals(DraftRecoveryConflict.ORIGINAL_MODIFIED_EXTERNALLY, multi1.conflict)
    }

    // 24. Interrupção abrupta entre Room e DataStore + falha no rollback mantém trava e recupera na reinicialização
    @Test
    fun scenario24_crashBetweenRoomAndDataStore_andRollbackRetryOnStartup() = runBlocking {
        val local = seedLocalState()
        val draft = DraftCheckpoint(
            draftId = "draft_crash_window",
            sessionId = "sess_cw",
            targetNoteId = "n_local",
            isNewNote = false,
            title = "Rascunho antes da interrupção",
            content = "Conteúdo local",
            folderId = "f_local",
            paperTone = PaperTone.ARCTIC_FRESH,
            paperPattern = PaperPattern.LINHAS,
            fontSize = FontSize.NORMAL,
            isPinned = false,
            initialFolderId = "f_local",
            fallbackSourceFolderId = "f_local",
            initialPaperTone = PaperTone.ARCTIC_FRESH,
            initialPaperPattern = PaperPattern.LINHAS,
            initialFontSize = FontSize.NORMAL,
            baseNoteUpdatedAt = baseTime + 20,
            noteCreatedAt = baseTime,
            checkpointRevision = 1L,
            createdAt = baseTime + 25,
            updatedAt = baseTime + 30
        )
        notesRepository.saveDraftCheckpoint(draft).getOrThrow()

        // Simula falha dupla (apply falha E rollback inicial falha no DataStore -> marcador deve permanecer!)
        val realPrefsPort = DataStorePreferencesBackupPort(preferencesRepository)
        var failAllPrefsWrites = true
        val brokenPrefsPort = object : PreferencesBackupPort by realPrefsPort {
            override suspend fun applyPreferencesAndPreRestoreContext(
                snapshot: AppPreferencesSnapshot,
                preRestoreRecords: List<PreRestoreDraftRecord>
            ) {
                if (failAllPrefsWrites) {
                    throw IllegalStateException("Falha simulada persistente no DataStore")
                }
                realPrefsPort.applyPreferencesAndPreRestoreContext(snapshot, preRestoreRecords)
            }
        }
        val failingCoordinator = BackupRestoreCoordinator(
            roomPort = RepositoryRoomBackupPort(notesRepository),
            preferencesPort = brokenPrefsPort,
            preventiveStore = preventiveStore
        )

        val result = failingCoordinator.restoreSafely(BackupManager.exportUnencryptedAvb(sampleSnapshot()), null)
        assertTrue(result is SafeRestoreResult.Failure)
        val failure = result as SafeRestoreResult.Failure
        assertFalse(failure.rollbackSucceeded)
        // Marcador e backup preventivo DEVEM permanecer no disco para recuperação no próximo boot
        assertTrue(coordinator.hasPendingInterruptedRestoreSync())
        assertTrue(preventiveStore.isRestoreInProgress())

        // Simula reinicialização do app com o DataStore novamente operacional (gate de MainActivity)
        failAllPrefsWrites = false
        val recovered = coordinator.recoverInterruptedRestoreIfNeeded()
        assertTrue(recovered)
        assertFalse(coordinator.hasPendingInterruptedRestoreSync())
        assertTrue(notesRepository.verifyDatabaseMatches(local))
        assertEquals("compact", preferencesRepository.readPreferencesSnapshot().viewMode)
        assertTrue(preferencesRepository.readPreRestoreDraftRecords().isEmpty())
        assertFalse(notesRepository.getRecoverableDraftItem("draft_crash_window")!!.isPreRestoreDraft)
    }

    private fun buildEncryptedV2EnvelopeWithIterations(
        snapshot: BackupSnapshot,
        password: String,
        iterations: Int
    ): JSONObject {
        val unencrypted = JSONObject(BackupManager.exportUnencryptedAvb(snapshot))
        val payloadJson = unencrypted.getString("payload")
        val header = BackupManager.inspectEnvelope(unencrypted.toString())
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, 256)
        val keyBytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
        val aad = "${header.appFamilyId}|${header.product}|${header.format}|${header.formatVersion}|${header.schemaVersion}|${header.minAppVersion}|${header.createdAt}|true|${BackupManager.KDF_ALGORITHM}|$iterations|256|${BackupManager.CIPHER_ALGORITHM}|128"
            .toByteArray(StandardCharsets.UTF_8)
        cipher.updateAAD(aad)
        val ciphertext = cipher.doFinal(payloadJson.toByteArray(StandardCharsets.UTF_8))

        return JSONObject().apply {
            put("appFamilyId", header.appFamilyId)
            put("product", header.product)
            put("format", header.format)
            put("formatVersion", header.formatVersion)
            put("schemaVersion", header.schemaVersion)
            put("minAppVersion", header.minAppVersion)
            put("createdAt", header.createdAt)
            put("encrypted", true)
            put("crypto", JSONObject().apply {
                put("kdf", BackupManager.KDF_ALGORITHM)
                put("iterations", iterations)
                put("keyLengthBits", 256)
                put("cipher", BackupManager.CIPHER_ALGORITHM)
                put("tagLengthBits", 128)
                put("salt", Base64.getEncoder().encodeToString(salt))
                put("iv", Base64.getEncoder().encodeToString(iv))
                put("ciphertext", Base64.getEncoder().encodeToString(ciphertext))
            })
        }
    }

    // 25. Compatibilidade retroativa PBKDF2 (120.000 e 210.000 iterações) + nova configuração (600.000) + AAD
    @Test
    fun scenario25_pbkdf2Legacy120kAnd210kAndModern600k_decryptAndAuthenticateIterationsAad() = runBlocking {
        val local = seedLocalState()
        val snapshot = sampleSnapshot()

        // Configuração atual OWASP (600.000 iterações)
        val modernEnvelope = JSONObject(BackupManager.exportEncryptedAvb(snapshot, "SenhaCompat123"))
        assertEquals(600_000, modernEnvelope.getJSONObject("crypto").getInt("iterations"))
        val modernDecoded = BackupManager.validateAndDecodeAvb(modernEnvelope.toString(), "SenhaCompat123")
        assertEquals(snapshot.notes.single().content, modernDecoded.notes.single().content)

        // Envelopes v2 legados válidos com 120.000 e 210.000 iterações continuam legíveis
        for (legacyIterations in listOf(120_000, 210_000)) {
            val legacyEnvelope = buildEncryptedV2EnvelopeWithIterations(snapshot, "SenhaCompat123", legacyIterations)
            val decoded = BackupManager.validateAndDecodeAvb(legacyEnvelope.toString(), "SenhaCompat123")
            assertEquals(snapshot.notes.single().content, decoded.notes.single().content)

            // Adulterar o campo iterations no JSON deve falhar na verificação AAD/GCM e preservar dados locais
            val tamperedEnvelope = JSONObject(legacyEnvelope.toString()).apply {
                getJSONObject("crypto").put("iterations", 100_000)
            }.toString()
            val tamperedResult = coordinator.restoreSafely(tamperedEnvelope, "SenhaCompat123")
            assertTrue(tamperedResult is SafeRestoreResult.Failure)
            val failure = tamperedResult as SafeRestoreResult.Failure
            assertEquals(RestoreStage.VALIDATION, failure.stage)
            assertTrue(failure.cause is BackupValidationException.InvalidPasswordOrAuth)
            assertTrue(notesRepository.verifyDatabaseMatches(local))
            assertEquals("compact", preferencesRepository.readPreferencesSnapshot().viewMode)
        }
    }

    // 26. Adulteração do checksum SHA-256 ou cabeçalho em backup sem senha é rejeitada sem alterar dados locais
    @Test
    fun scenario26_tamperedUnencryptedChecksumOrHeader_rejectedWithoutLocalMutation() = runBlocking {
        val local = seedLocalState()
        val validAvb = BackupManager.exportUnencryptedAvb(sampleSnapshot())

        // Caso A: checksum SHA-256 alterado (1 byte invertido mantendo 32 bytes válidos em Base64)
        val alteredDigestRoot = JSONObject(validAvb)
        val originalDigestBytes = Base64.getDecoder().decode(
            alteredDigestRoot.getJSONObject("integrity").getString("digest")
        )
        originalDigestBytes[0] = (originalDigestBytes[0].toInt() xor 0xFF).toByte()
        alteredDigestRoot.getJSONObject("integrity").put(
            "digest",
            Base64.getEncoder().encodeToString(originalDigestBytes)
        )

        val digestFailure = coordinator.restoreSafely(alteredDigestRoot.toString(), null)
        assertTrue(digestFailure is SafeRestoreResult.Failure)
        assertEquals(RestoreStage.VALIDATION, (digestFailure as SafeRestoreResult.Failure).stage)
        assertTrue(digestFailure.cause is BackupValidationException.CorruptedIntegrity)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
        assertEquals("compact", preferencesRepository.readPreferencesSnapshot().viewMode)

        // Caso B: checksum com tamanho inválido (truncado)
        val shortDigestRoot = JSONObject(validAvb).apply {
            getJSONObject("integrity").put("digest", Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3)))
        }
        val shortFailure = coordinator.restoreSafely(shortDigestRoot.toString(), null)
        assertTrue(shortFailure is SafeRestoreResult.Failure)
        assertTrue((shortFailure as SafeRestoreResult.Failure).cause is BackupValidationException.CorruptedIntegrity)
        assertTrue(notesRepository.verifyDatabaseMatches(local))

        // Caso C: metadado do cabeçalho alterado sem atualizar checksum
        val headerTamperedRoot = JSONObject(validAvb).apply {
            put("createdAt", getLong("createdAt") + 1000L)
        }
        val headerFailure = coordinator.restoreSafely(headerTamperedRoot.toString(), null)
        assertTrue(headerFailure is SafeRestoreResult.Failure)
        assertTrue((headerFailure as SafeRestoreResult.Failure).cause is BackupValidationException.CorruptedIntegrity)
        assertTrue(notesRepository.verifyDatabaseMatches(local))
    }

    // 27. Medição simples de desempenho do PBKDF2-HMAC-SHA256 (600.000 iterações) fora da main thread
    @Test
    fun scenario27_pbkdf2_600k_offMainThreadPerformanceMeasurement() = runBlocking {
        val snapshot = sampleSnapshot()
        var exported = ""
        var ranOffMainExport = false
        var ranOffMainDecrypt = false
        val mainThread = Looper.getMainLooper().thread

        val exportMs = withContext(Dispatchers.Default) {
            ranOffMainExport = Thread.currentThread() !== mainThread
            measureTimeMillis {
                exported = BackupManager.exportEncryptedAvb(snapshot, "SenhaBenchmark#2026")
            }
        }
        val decryptMs = withContext(Dispatchers.Default) {
            ranOffMainDecrypt = Thread.currentThread() !== mainThread
            measureTimeMillis {
                val decoded = BackupManager.validateAndDecodeAvb(exported, "SenhaBenchmark#2026")
                assertEquals(snapshot.notes.single().id, decoded.notes.single().id)
            }
        }

        assertTrue(ranOffMainExport)
        assertTrue(ranOffMainDecrypt)
        println("BENCHMARK_PBKDF2_600K: exportMs=$exportMs decryptMs=$decryptMs")
    }
}
