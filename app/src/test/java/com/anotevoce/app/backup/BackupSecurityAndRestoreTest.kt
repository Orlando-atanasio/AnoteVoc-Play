package com.anotevoce.app.backup

import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import org.robolectric.fakes.RoboCursor
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.anotevoce.app.AnoteVoceApp
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.preferences.AppPreferencesSnapshot
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.model.DraftCheckpoint
import com.anotevoce.app.domain.model.Folder
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import com.anotevoce.app.domain.repository.NotesRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
        notesRepository = NotesRepository(db)
        preferencesRepository = (context as AnoteVoceApp).userPreferencesRepository
        preventiveStore = FilePreventiveBackupStore(context)
        runBlocking {
            preventiveStore.clearRestoreInProgressAndCleanup()
            preferencesRepository.applyPreferencesSnapshot(
                AppPreferencesSnapshot(
                    theme = "day",
                    viewMode = "list",
                    defaultPaper = PaperTone.MINIMALIST_PRO.id,
                    fontSize = FontSize.NORMAL.id
                )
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

    // 2. Exportação e restauração completa criptografada (PBKDF2 120k + AES-256-GCM + AAD)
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
            override suspend fun saveAndVerifyPreventiveBackup(avbPayload: String, expected: BackupSnapshot): Result<Unit> {
                return Result.failure(IllegalStateException("Disco cheio durante backup preventivo"))
            }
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
            override suspend fun applyPreferencesSnapshot(snapshot: AppPreferencesSnapshot) {
                if (failNextApply) {
                    failNextApply = false
                    throw IllegalStateException("Erro simulado ao gravar DataStore")
                }
                realPrefsPort.applyPreferencesSnapshot(snapshot)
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
}
