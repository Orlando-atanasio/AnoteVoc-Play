package com.anotevoce.app.backup

import com.anotevoce.app.domain.model.Folder
import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Arrays
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupSnapshot(
    val notes: List<Note>,
    val folders: List<Folder>,
    val theme: String,
    val viewMode: String,
    val defaultPaper: String,
    val fontSize: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class BackupEnvelopeInspection(
    val appFamilyId: String,
    val product: String,
    val format: String,
    val formatVersion: Int,
    val schemaVersion: Int,
    val minAppVersion: Int,
    val createdAt: Long,
    val encrypted: Boolean
)

sealed class BackupValidationException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause) {
    class IncompatibleIdentity(message: String) : BackupValidationException(message)
    class UnsupportedVersion(message: String) : BackupValidationException(message)
    class CorruptedIntegrity(message: String, cause: Throwable? = null) : BackupValidationException(message, cause)
    class InvalidPasswordOrAuth(message: String, cause: Throwable? = null) : BackupValidationException(message, cause)
    class InvalidStructure(message: String, cause: Throwable? = null) : BackupValidationException(message, cause)
}

object BackupManager {
    const val APP_FAMILY_ID = "com.anotevoce.app.family.v1"
    const val PRODUCT_NAME = "AnoteVocê"
    const val FORMAT_ID = "ANOTEVOCE_AVB"
    const val FORMAT_VERSION = 2

    /**
     * Versão própria do contrato lógico de dados exportados no .avb (pastas, notas e preferências).
     * É propositalmente desacoplada da versão interna do banco Room (AppDatabase version = 4),
     * pois tabelas locais como `draft_checkpoint` e índices SQLite não fazem parte do backup.
     */
    const val DATA_SCHEMA_VERSION = 1
    const val MIN_APP_VERSION = 1
    const val CURRENT_APP_VERSION = 1
    const val FILE_EXTENSION = ".avb"

    const val KDF_ALGORITHM = "PBKDF2-HMAC-SHA256"
    private const val KDF_JCA_ALGORITHM = "PBKDF2WithHmacSHA256"
    const val CIPHER_ALGORITHM = "AES-256-GCM"
    private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"

    /**
     * Checksum SHA-256 sem chave usado apenas nos arquivos .avb sem senha para detectar
     * corrupção acidental (truncamento, erro de E/S ou alteração simples).
     * Limitação conhecida: sem chave secreta compartilhada, um SHA-256 não impede nem detecta
     * adulteração maliciosa se um agente alterar o payload e recalcular o digest.
     * Não embutimos chave fixa no APK (seria extraível por engenharia reversa).
     * Autenticidade criptográfica contra adulteração é garantida apenas no modo com senha
     * via AES-256-GCM + AAD.
     */
    const val INTEGRITY_ALGORITHM = "SHA-256"

    /**
     * Alinhado à recomendação da OWASP Password Storage Cheat Sheet para PBKDF2-HMAC-SHA256
     * (600.000 iterações). Mantemos compatibilidade retroativa na leitura de envelopes v2
     * já exportados anteriormente com 120.000 e 210.000 iterações via faixa [MIN_ACCEPTED_ITERATIONS, MAX_ACCEPTED_ITERATIONS].
     */
    const val ITERATIONS = 600_000
    const val MIN_ACCEPTED_ITERATIONS = 100_000
    const val MAX_ACCEPTED_ITERATIONS = 1_000_000
    const val KEY_LENGTH_BITS = 256
    const val SALT_LENGTH_BYTES = 16
    const val IV_LENGTH_BYTES = 12
    const val TAG_LENGTH_BITS = 128

    private val VALID_THEMES = setOf("day", "night")
    private val VALID_VIEW_MODES = setOf("list", "compact", "grid")
    private val VALID_PAPER_TONES = PaperTone.entries.map { it.id }.toSet()
    private val VALID_PAPER_PATTERNS = PaperPattern.entries.map { it.id }.toSet()
    private val VALID_FONT_SIZES = FontSize.entries.map { it.id }.toSet()

    fun isValidAvbFileName(fileName: String?): Boolean {
        if (fileName.isNullOrBlank()) return false
        return fileName.trim().lowercase().endsWith(FILE_EXTENSION)
    }

    fun exportUnencryptedAvb(snapshot: BackupSnapshot): String {
        val validatedSnapshot = validateSnapshotModel(snapshot)
        val payloadJson = buildInnerPayloadJson(validatedSnapshot)
        val header = BackupEnvelopeInspection(
            appFamilyId = APP_FAMILY_ID,
            product = PRODUCT_NAME,
            format = FORMAT_ID,
            formatVersion = FORMAT_VERSION,
            schemaVersion = DATA_SCHEMA_VERSION,
            minAppVersion = MIN_APP_VERSION,
            createdAt = validatedSnapshot.createdAt,
            encrypted = false
        )
        val digest = computeIntegrityDigest(header, payloadJson)

        val root = JSONObject().apply {
            put("appFamilyId", header.appFamilyId)
            put("product", header.product)
            put("format", header.format)
            put("formatVersion", header.formatVersion)
            put("schemaVersion", header.schemaVersion)
            put("minAppVersion", header.minAppVersion)
            put("createdAt", header.createdAt)
            put("encrypted", false)
            put("integrity", JSONObject().apply {
                put("algorithm", INTEGRITY_ALGORITHM)
                put("digest", Base64.getEncoder().encodeToString(digest))
            })
            put("payload", payloadJson)
        }
        return root.toString()
    }

    fun exportEncryptedAvb(snapshot: BackupSnapshot, password: String): String {
        if (password.isEmpty()) {
            throw BackupValidationException.InvalidStructure("Informe uma senha válida para criptografar o backup.")
        }
        val validatedSnapshot = validateSnapshotModel(snapshot)
        val payloadJson = buildInnerPayloadJson(validatedSnapshot)
        val header = BackupEnvelopeInspection(
            appFamilyId = APP_FAMILY_ID,
            product = PRODUCT_NAME,
            format = FORMAT_ID,
            formatVersion = FORMAT_VERSION,
            schemaVersion = DATA_SCHEMA_VERSION,
            minAppVersion = MIN_APP_VERSION,
            createdAt = validatedSnapshot.createdAt,
            encrypted = true
        )

        val random = SecureRandom()
        val salt = ByteArray(SALT_LENGTH_BYTES).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LENGTH_BYTES).also { random.nextBytes(it) }

        val passwordChars = password.toCharArray()
        var keyBytes: ByteArray? = null
        val encryptedBytes: ByteArray
        try {
            keyBytes = deriveKey(passwordChars, salt, ITERATIONS, KEY_LENGTH_BITS)
            val secretKey = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            val gcmSpec = GCMParameterSpec(TAG_LENGTH_BITS, iv)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, gcmSpec)
            cipher.updateAAD(
                buildCryptoAad(
                    header = header,
                    kdf = KDF_ALGORITHM,
                    iterations = ITERATIONS,
                    keyLengthBits = KEY_LENGTH_BITS,
                    cipherName = CIPHER_ALGORITHM,
                    tagLengthBits = TAG_LENGTH_BITS
                )
            )
            encryptedBytes = cipher.doFinal(payloadJson.toByteArray(StandardCharsets.UTF_8))
        } finally {
            Arrays.fill(passwordChars, '\u0000')
            keyBytes?.let { Arrays.fill(it, 0.toByte()) }
        }

        val envelope = JSONObject().apply {
            put("appFamilyId", header.appFamilyId)
            put("product", header.product)
            put("format", header.format)
            put("formatVersion", header.formatVersion)
            put("schemaVersion", header.schemaVersion)
            put("minAppVersion", header.minAppVersion)
            put("createdAt", header.createdAt)
            put("encrypted", true)
            put("crypto", JSONObject().apply {
                put("kdf", KDF_ALGORITHM)
                put("iterations", ITERATIONS)
                put("keyLengthBits", KEY_LENGTH_BITS)
                put("cipher", CIPHER_ALGORITHM)
                put("tagLengthBits", TAG_LENGTH_BITS)
                put("salt", Base64.getEncoder().encodeToString(salt))
                put("iv", Base64.getEncoder().encodeToString(iv))
                put("ciphertext", Base64.getEncoder().encodeToString(encryptedBytes))
            })
        }
        return envelope.toString()
    }

    fun inspectEnvelope(avbContent: String): BackupEnvelopeInspection {
        if (avbContent.isBlank()) {
            throw BackupValidationException.InvalidStructure("O arquivo de backup está vazio.")
        }
        val root = try {
            JSONObject(avbContent)
        } catch (e: Exception) {
            throw BackupValidationException.InvalidStructure("O arquivo não possui estrutura JSON .avb válida.", e)
        }

        // Rejeita explicitamente formato legado v1 ou arquivos sem identidade exclusiva de família
        if (!root.has("appFamilyId") || root.isNull("appFamilyId")) {
            val legacyFormat = root.optString("format", "")
            val legacyVersion = root.optInt("version", -1)
            if (legacyFormat == "AVB" && legacyVersion == 1) {
                throw BackupValidationException.UnsupportedVersion(
                    "Formato legado v1 sem identidade de família e verificação de integridade não é aceito por segurança."
                )
            }
            throw BackupValidationException.IncompatibleIdentity(
                "Arquivo incompatível: identificador exclusivo da família AnoteVocê ausente."
            )
        }

        val appFamilyId = root.requireStrictString("appFamilyId", allowEmpty = false)
        if (appFamilyId != APP_FAMILY_ID) {
            throw BackupValidationException.IncompatibleIdentity(
                "Este backup pertence a outro aplicativo ($appFamilyId) e não é compatível com o AnoteVocê."
            )
        }

        val product = root.requireStrictString("product", allowEmpty = false)
        val format = root.requireStrictString("format", allowEmpty = false)
        if (format != FORMAT_ID) {
            throw BackupValidationException.IncompatibleIdentity(
                "Identificador de formato inválido: esperado $FORMAT_ID, encontrado $format."
            )
        }

        val formatVersion = root.requireStrictLong("formatVersion", minValue = 1L).toInt()
        if (formatVersion != FORMAT_VERSION) {
            throw BackupValidationException.UnsupportedVersion(
                "Versão de formato .avb não suportada: $formatVersion."
            )
        }

        val schemaVersion = root.requireStrictLong("schemaVersion", minValue = 1L).toInt()
        if (schemaVersion > DATA_SCHEMA_VERSION || schemaVersion < 1) {
            throw BackupValidationException.UnsupportedVersion(
                "Versão de esquema incompatível: $schemaVersion."
            )
        }

        val minAppVersion = root.requireStrictLong("minAppVersion", minValue = 1L).toInt()
        if (minAppVersion > CURRENT_APP_VERSION) {
            throw BackupValidationException.UnsupportedVersion(
                "Este backup exige uma versão mais recente do AnoteVocê (versão mínima $minAppVersion)."
            )
        }

        val createdAt = root.requireStrictLong("createdAt", minValue = 1L)
        val encrypted = root.requireStrictBoolean("encrypted")

        if (encrypted) {
            if (!root.has("crypto") || root.isNull("crypto") || root.get("crypto") !is JSONObject) {
                throw BackupValidationException.InvalidStructure("Metadados criptográficos obrigatórios ausentes.")
            }
        } else {
            if (!root.has("integrity") || root.isNull("integrity") || root.get("integrity") !is JSONObject) {
                throw BackupValidationException.InvalidStructure("Bloco de integridade obrigatório ausente.")
            }
            if (!root.has("payload") || root.isNull("payload") || root.get("payload") !is String) {
                throw BackupValidationException.InvalidStructure("Conteúdo obrigatório do backup ausente ou inválido.")
            }
        }

        return BackupEnvelopeInspection(
            appFamilyId = appFamilyId,
            product = product,
            format = format,
            formatVersion = formatVersion,
            schemaVersion = schemaVersion,
            minAppVersion = minAppVersion,
            createdAt = createdAt,
            encrypted = encrypted
        )
    }

    fun validateAndDecodeAvb(avbContent: String, password: String? = null): BackupSnapshot {
        val header = inspectEnvelope(avbContent)
        val root = JSONObject(avbContent)

        val payloadJson: String = if (header.encrypted) {
            if (password.isNullOrEmpty()) {
                throw BackupValidationException.InvalidPasswordOrAuth("Senha obrigatória para restaurar este backup criptografado.")
            }
            decryptAndAuthenticatePayload(root, header, password)
        } else {
            verifyIntegrityAndExtractPayload(root, header)
        }

        return parseAndValidateInnerPayload(payloadJson, expectedHeader = header)
    }

    // Métodos auxiliares compatíveis usando estritamente o formato v2 validado
    fun createJsonSnapshot(snapshot: BackupSnapshot): String = exportUnencryptedAvb(snapshot)

    fun encryptPayload(unencryptedAvb: String, password: String): String {
        val snapshot = validateAndDecodeAvb(unencryptedAvb)
        return exportEncryptedAvb(snapshot, password)
    }

    fun decryptPayload(envelopeJson: String, password: String): String {
        val snapshot = validateAndDecodeAvb(envelopeJson, password)
        return exportUnencryptedAvb(snapshot)
    }

    fun parseJsonSnapshot(avbContent: String): BackupSnapshot = validateAndDecodeAvb(avbContent)

    private fun verifyIntegrityAndExtractPayload(
        root: JSONObject,
        header: BackupEnvelopeInspection
    ): String {
        val integrity = root.getJSONObject("integrity")
        val algorithm = integrity.requireStrictString("algorithm", allowEmpty = false)
        if (algorithm != INTEGRITY_ALGORITHM) {
            throw BackupValidationException.UnsupportedVersion("Algoritmo de integridade não suportado: $algorithm.")
        }
        val expectedDigestBase64 = integrity.requireStrictString("digest", allowEmpty = false)
        val expectedDigest = decodeBase64Strict(expectedDigestBase64, "digest")
        if (expectedDigest.size != 32) {
            throw BackupValidationException.CorruptedIntegrity("Tamanho de checksum SHA-256 inválido.")
        }

        val payloadJson = root.requireStrictString("payload", allowEmpty = false)
        val actualDigest = computeIntegrityDigest(header, payloadJson)
        if (!MessageDigest.isEqual(actualDigest, expectedDigest)) {
            throw BackupValidationException.CorruptedIntegrity(
                "Falha na verificação de integridade: o arquivo está corrompido ou foi alterado."
            )
        }
        return payloadJson
    }

    private fun decryptAndAuthenticatePayload(
        root: JSONObject,
        header: BackupEnvelopeInspection,
        password: String
    ): String {
        val crypto = root.getJSONObject("crypto")
        val kdf = crypto.requireStrictString("kdf", allowEmpty = false)
        if (kdf != KDF_ALGORITHM) {
            throw BackupValidationException.UnsupportedVersion("Derivação de chave não suportada: $kdf.")
        }
        val iterations = crypto.requireStrictLong(
            "iterations",
            minValue = MIN_ACCEPTED_ITERATIONS.toLong()
        ).toInt()
        if (iterations > MAX_ACCEPTED_ITERATIONS) {
            throw BackupValidationException.UnsupportedVersion("Parâmetro de iterações KDF fora do limite seguro.")
        }
        val keyLengthBits = crypto.requireStrictLong("keyLengthBits", minValue = 1L).toInt()
        if (keyLengthBits != KEY_LENGTH_BITS) {
            throw BackupValidationException.UnsupportedVersion("Tamanho de chave não suportado: $keyLengthBits bits.")
        }
        val cipherName = crypto.requireStrictString("cipher", allowEmpty = false)
        if (cipherName != CIPHER_ALGORITHM) {
            throw BackupValidationException.UnsupportedVersion("Cifra não suportada: $cipherName.")
        }
        val tagLengthBits = crypto.requireStrictLong("tagLengthBits", minValue = 1L).toInt()
        if (tagLengthBits != TAG_LENGTH_BITS) {
            throw BackupValidationException.UnsupportedVersion("Tamanho da tag de autenticação inválido.")
        }

        val salt = decodeBase64Strict(crypto.requireStrictString("salt", allowEmpty = false), "salt")
        if (salt.size < SALT_LENGTH_BYTES) {
            throw BackupValidationException.CorruptedIntegrity("Salt criptográfico inválido.")
        }
        val iv = decodeBase64Strict(crypto.requireStrictString("iv", allowEmpty = false), "iv")
        if (iv.size != IV_LENGTH_BYTES) {
            throw BackupValidationException.CorruptedIntegrity("Nonce/IV criptográfico inválido.")
        }
        val ciphertext = decodeBase64Strict(crypto.requireStrictString("ciphertext", allowEmpty = false), "ciphertext")
        if (ciphertext.size <= (TAG_LENGTH_BITS / 8)) {
            throw BackupValidationException.CorruptedIntegrity("Conteúdo criptografado truncado ou inválido.")
        }

        val passwordChars = password.toCharArray()
        var keyBytes: ByteArray? = null
        return try {
            keyBytes = deriveKey(passwordChars, salt, iterations, keyLengthBits)
            val secretKey = SecretKeySpec(keyBytes, "AES")
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(tagLengthBits, iv))
            cipher.updateAAD(
                buildCryptoAad(
                    header = header,
                    kdf = kdf,
                    iterations = iterations,
                    keyLengthBits = keyLengthBits,
                    cipherName = cipherName,
                    tagLengthBits = tagLengthBits
                )
            )
            val plaintextBytes = cipher.doFinal(ciphertext)
            String(plaintextBytes, StandardCharsets.UTF_8)
        } catch (e: AEADBadTagException) {
            throw BackupValidationException.InvalidPasswordOrAuth(
                "Senha incorreta ou falha na autenticação criptográfica do arquivo.",
                e
            )
        } catch (e: BackupValidationException) {
            throw e
        } catch (e: Exception) {
            throw BackupValidationException.CorruptedIntegrity(
                "Não foi possível descriptografar o arquivo com segurança.",
                e
            )
        } finally {
            Arrays.fill(passwordChars, '\u0000')
            keyBytes?.let { Arrays.fill(it, 0.toByte()) }
        }
    }

    private fun parseAndValidateInnerPayload(
        payloadJson: String,
        expectedHeader: BackupEnvelopeInspection
    ): BackupSnapshot {
        val root = try {
            JSONObject(payloadJson)
        } catch (e: Exception) {
            throw BackupValidationException.InvalidStructure("Conteúdo interno do backup não é um JSON válido.", e)
        }

        val innerFamily = root.requireStrictString("appFamilyId", allowEmpty = false)
        if (innerFamily != expectedHeader.appFamilyId) {
            throw BackupValidationException.IncompatibleIdentity("Identidade interna divergente do envelope do backup.")
        }
        val innerFormatVersion = root.requireStrictLong("formatVersion", minValue = 1L).toInt()
        if (innerFormatVersion != expectedHeader.formatVersion) {
            throw BackupValidationException.UnsupportedVersion("Versão interna divergente do envelope.")
        }
        val innerSchemaVersion = root.requireStrictLong("schemaVersion", minValue = 1L).toInt()
        if (innerSchemaVersion != expectedHeader.schemaVersion) {
            throw BackupValidationException.UnsupportedVersion("Versão de esquema interna divergente.")
        }
        val innerCreatedAt = root.requireStrictLong("createdAt", minValue = 1L)
        if (innerCreatedAt != expectedHeader.createdAt) {
            throw BackupValidationException.CorruptedIntegrity("Timestamp interno divergente do envelope.")
        }

        val foldersArray = root.requireJsonArray("folders")
        val folders = ArrayList<Folder>(foldersArray.length())
        val folderIds = HashSet<String>(foldersArray.length())
        val folderDeletedById = HashMap<String, Boolean>(foldersArray.length())

        for (i in 0 until foldersArray.length()) {
            val item = foldersArray.opt(i) as? JSONObject
                ?: throw BackupValidationException.InvalidStructure("Registro de pasta #$i inválido.")
            val id = item.requireStrictString("id", allowEmpty = false)
            if (!folderIds.add(id)) {
                throw BackupValidationException.InvalidStructure("ID de pasta duplicado encontrado no backup: '$id'.")
            }
            val name = item.requireStrictString("name", allowEmpty = false)
            val normalizedName = item.requireStrictString("normalizedName", allowEmpty = false)
            val createdAt = item.requireStrictLong("createdAt", minValue = 1L)
            val updatedAt = item.requireStrictLong("updatedAt", minValue = 1L)
            val deletedAt = item.requireNullableLong("deletedAt", minValue = 1L)

            folderDeletedById[id] = deletedAt != null
            folders.add(
                Folder(
                    id = id,
                    name = name,
                    normalizedName = normalizedName,
                    createdAt = createdAt,
                    updatedAt = updatedAt,
                    deletedAt = deletedAt
                )
            )
        }

        val notesArray = root.requireJsonArray("notes")
        val notes = ArrayList<Note>(notesArray.length())
        val noteIds = HashSet<String>(notesArray.length())

        for (i in 0 until notesArray.length()) {
            val item = notesArray.opt(i) as? JSONObject
                ?: throw BackupValidationException.InvalidStructure("Registro de anotação #$i inválido.")
            val id = item.requireStrictString("id", allowEmpty = false)
            if (!noteIds.add(id)) {
                throw BackupValidationException.InvalidStructure("ID de anotação duplicado encontrado no backup: '$id'.")
            }
            val folderId = item.requireNullableString("folderId")
            if (folderId != null && !folderIds.contains(folderId)) {
                throw BackupValidationException.InvalidStructure(
                    "Anotação '$id' referencia pasta inexistente: '$folderId'."
                )
            }

            val title = item.requireStrictString("title", allowEmpty = true)
            val content = item.requireStrictString("content", allowEmpty = true)

            val paperToneId = item.requireStrictString("paperTone", allowEmpty = false)
            if (!VALID_PAPER_TONES.contains(paperToneId)) {
                throw BackupValidationException.InvalidStructure("Tom de papel inválido na nota '$id': '$paperToneId'.")
            }
            val paperPatternId = item.requireStrictString("paperPattern", allowEmpty = false)
            if (!VALID_PAPER_PATTERNS.contains(paperPatternId)) {
                throw BackupValidationException.InvalidStructure("Pauta inválida na nota '$id': '$paperPatternId'.")
            }
            val fontSizeId = item.requireStrictString("fontSize", allowEmpty = false)
            if (!VALID_FONT_SIZES.contains(fontSizeId)) {
                throw BackupValidationException.InvalidStructure("Tamanho de fonte inválido na nota '$id': '$fontSizeId'.")
            }

            val isPinned = item.requireStrictBoolean("isPinned")
            val createdAt = item.requireStrictLong("createdAt", minValue = 1L)
            val updatedAt = item.requireStrictLong("updatedAt", minValue = 1L)
            val deletedAt = item.requireNullableLong("deletedAt", minValue = 1L)
            val deletedWithFolder = item.requireStrictBoolean("deletedWithFolder")

            if (deletedWithFolder && deletedAt == null) {
                throw BackupValidationException.InvalidStructure(
                    "Anotação '$id' marcada com deletedWithFolder=true sem deletedAt."
                )
            }
            if (folderId != null && deletedAt == null && folderDeletedById[folderId] == true) {
                throw BackupValidationException.InvalidStructure(
                    "Anotação ativa '$id' aponta para pasta apagada '$folderId'."
                )
            }

            notes.add(
                Note(
                    id = id,
                    folderId = folderId,
                    title = title,
                    content = content,
                    paperTone = PaperTone.fromId(paperToneId),
                    paperPattern = PaperPattern.fromId(paperPatternId),
                    fontSize = FontSize.fromId(fontSizeId),
                    isPinned = isPinned,
                    createdAt = createdAt,
                    updatedAt = updatedAt,
                    deletedAt = deletedAt,
                    deletedWithFolder = deletedWithFolder
                )
            )
        }

        val prefsObj = root.requireJsonObject("prefs")
        val theme = prefsObj.requireStrictString("theme", allowEmpty = false)
        if (!VALID_THEMES.contains(theme)) {
            throw BackupValidationException.InvalidStructure("Configuração de tema inválida: '$theme'.")
        }
        val viewMode = prefsObj.requireStrictString("viewMode", allowEmpty = false)
        if (!VALID_VIEW_MODES.contains(viewMode)) {
            throw BackupValidationException.InvalidStructure("Modo de visualização inválido: '$viewMode'.")
        }
        val defaultPaper = prefsObj.requireStrictString("defaultPaper", allowEmpty = false)
        if (!VALID_PAPER_TONES.contains(defaultPaper)) {
            throw BackupValidationException.InvalidStructure("Papel padrão inválido nas configurações: '$defaultPaper'.")
        }
        val fontSize = prefsObj.requireStrictString("fontSize", allowEmpty = false)
        if (!VALID_FONT_SIZES.contains(fontSize)) {
            throw BackupValidationException.InvalidStructure("Tamanho de fonte padrão inválido: '$fontSize'.")
        }

        return BackupSnapshot(
            notes = notes,
            folders = folders,
            theme = theme,
            viewMode = viewMode,
            defaultPaper = defaultPaper,
            fontSize = fontSize,
            createdAt = innerCreatedAt
        )
    }

    private fun validateSnapshotModel(snapshot: BackupSnapshot): BackupSnapshot {
        val folderIds = HashSet<String>(snapshot.folders.size)
        val folderDeletedById = HashMap<String, Boolean>(snapshot.folders.size)
        snapshot.folders.forEach { f ->
            if (f.id.isBlank() || f.name.isBlank() || f.normalizedName.isBlank()) {
                throw BackupValidationException.InvalidStructure("Pasta com identificação ou nome inválidos.")
            }
            if (!folderIds.add(f.id)) {
                throw BackupValidationException.InvalidStructure("ID de pasta duplicado: '${f.id}'.")
            }
            if (f.createdAt <= 0L || f.updatedAt <= 0L || (f.deletedAt != null && f.deletedAt <= 0L)) {
                throw BackupValidationException.InvalidStructure("Datas inválidas na pasta '${f.id}'.")
            }
            folderDeletedById[f.id] = f.deletedAt != null
        }

        val noteIds = HashSet<String>(snapshot.notes.size)
        snapshot.notes.forEach { n ->
            if (n.id.isBlank() || !noteIds.add(n.id)) {
                throw BackupValidationException.InvalidStructure("ID de anotação inválido ou duplicado: '${n.id}'.")
            }
            if (n.folderId != null && !folderIds.contains(n.folderId)) {
                throw BackupValidationException.InvalidStructure("Anotação '${n.id}' referencia pasta inexistente '${n.folderId}'.")
            }
            if (n.createdAt <= 0L || n.updatedAt <= 0L || (n.deletedAt != null && n.deletedAt <= 0L)) {
                throw BackupValidationException.InvalidStructure("Datas inválidas na nota '${n.id}'.")
            }
            if (n.deletedWithFolder && n.deletedAt == null) {
                throw BackupValidationException.InvalidStructure("Anotação '${n.id}' inconsistente: deletedWithFolder=true sem deletedAt.")
            }
            if (n.folderId != null && n.deletedAt == null && folderDeletedById[n.folderId] == true) {
                throw BackupValidationException.InvalidStructure("Anotação ativa '${n.id}' em pasta apagada '${n.folderId}'.")
            }
        }

        if (!VALID_THEMES.contains(snapshot.theme) ||
            !VALID_VIEW_MODES.contains(snapshot.viewMode) ||
            !VALID_PAPER_TONES.contains(snapshot.defaultPaper) ||
            !VALID_FONT_SIZES.contains(snapshot.fontSize)
        ) {
            throw BackupValidationException.InvalidStructure("Configurações do aplicativo inválidas para exportação.")
        }
        return snapshot
    }

    private fun buildInnerPayloadJson(snapshot: BackupSnapshot): String {
        val root = JSONObject().apply {
            put("appFamilyId", APP_FAMILY_ID)
            put("formatVersion", FORMAT_VERSION)
            put("schemaVersion", DATA_SCHEMA_VERSION)
            put("createdAt", snapshot.createdAt)

            val foldersArray = JSONArray()
            snapshot.folders.forEach { f ->
                foldersArray.put(JSONObject().apply {
                    put("id", f.id)
                    put("name", f.name)
                    put("normalizedName", f.normalizedName)
                    put("createdAt", f.createdAt)
                    put("updatedAt", f.updatedAt)
                    put("deletedAt", f.deletedAt ?: JSONObject.NULL)
                })
            }
            put("folders", foldersArray)

            val notesArray = JSONArray()
            snapshot.notes.forEach { n ->
                notesArray.put(JSONObject().apply {
                    put("id", n.id)
                    put("folderId", n.folderId ?: JSONObject.NULL)
                    put("title", n.title)
                    put("content", n.content)
                    put("paperTone", n.paperTone.id)
                    put("paperPattern", n.paperPattern.id)
                    put("fontSize", n.fontSize.id)
                    put("isPinned", n.isPinned)
                    put("createdAt", n.createdAt)
                    put("updatedAt", n.updatedAt)
                    put("deletedAt", n.deletedAt ?: JSONObject.NULL)
                    put("deletedWithFolder", n.deletedWithFolder)
                })
            }
            put("notes", notesArray)

            put("prefs", JSONObject().apply {
                put("theme", snapshot.theme)
                put("viewMode", snapshot.viewMode)
                put("defaultPaper", snapshot.defaultPaper)
                put("fontSize", snapshot.fontSize)
            })
        }
        return root.toString()
    }

    private fun deriveKey(
        passwordChars: CharArray,
        salt: ByteArray,
        iterations: Int,
        keyLengthBits: Int
    ): ByteArray {
        val spec = PBEKeySpec(passwordChars, salt, iterations, keyLengthBits)
        return try {
            val factory = SecretKeyFactory.getInstance(KDF_JCA_ALGORITHM)
            factory.generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun computeIntegrityDigest(
        header: BackupEnvelopeInspection,
        payloadJson: String
    ): ByteArray {
        val digest = MessageDigest.getInstance(INTEGRITY_ALGORITHM)
        digest.update(buildHeaderAad(header))
        digest.update('|'.code.toByte())
        digest.update(payloadJson.toByteArray(StandardCharsets.UTF_8))
        return digest.digest()
    }

    private fun buildHeaderAad(header: BackupEnvelopeInspection): ByteArray {
        return "${header.appFamilyId}|${header.product}|${header.format}|${header.formatVersion}|${header.schemaVersion}|${header.minAppVersion}|${header.createdAt}|${header.encrypted}"
            .toByteArray(StandardCharsets.UTF_8)
    }

    private fun buildCryptoAad(
        header: BackupEnvelopeInspection,
        kdf: String,
        iterations: Int,
        keyLengthBits: Int,
        cipherName: String,
        tagLengthBits: Int
    ): ByteArray {
        val prefix = String(buildHeaderAad(header), StandardCharsets.UTF_8)
        return "$prefix|$kdf|$iterations|$keyLengthBits|$cipherName|$tagLengthBits"
            .toByteArray(StandardCharsets.UTF_8)
    }

    private fun decodeBase64Strict(encoded: String, fieldName: String): ByteArray {
        return try {
            Base64.getDecoder().decode(encoded)
        } catch (e: Exception) {
            throw BackupValidationException.CorruptedIntegrity("Codificação Base64 inválida em '$fieldName'.", e)
        }
    }

    private fun JSONObject.requireJsonArray(key: String): JSONArray {
        if (!has(key) || isNull(key)) {
            throw BackupValidationException.InvalidStructure("Coleção obrigatória ausente: '$key'.")
        }
        return get(key) as? JSONArray
            ?: throw BackupValidationException.InvalidStructure("Tipo inválido para '$key': esperado lista JSON.")
    }

    private fun JSONObject.requireJsonObject(key: String): JSONObject {
        if (!has(key) || isNull(key)) {
            throw BackupValidationException.InvalidStructure("Objeto obrigatório ausente: '$key'.")
        }
        return get(key) as? JSONObject
            ?: throw BackupValidationException.InvalidStructure("Tipo inválido para '$key': esperado objeto JSON.")
    }

    private fun JSONObject.requireStrictString(key: String, allowEmpty: Boolean): String {
        if (!has(key) || isNull(key)) {
            throw BackupValidationException.InvalidStructure("Campo obrigatório ausente ou nulo: '$key'.")
        }
        val value = get(key) as? String
            ?: throw BackupValidationException.InvalidStructure("Tipo inválido para '$key': esperado texto.")
        if (!allowEmpty && value.isBlank()) {
            throw BackupValidationException.InvalidStructure("Campo obrigatório '$key' não pode estar em branco.")
        }
        return value
    }

    private fun JSONObject.requireNullableString(key: String): String? {
        if (!has(key)) {
            throw BackupValidationException.InvalidStructure("Campo obrigatório ausente: '$key'.")
        }
        if (isNull(key)) return null
        val value = get(key) as? String
            ?: throw BackupValidationException.InvalidStructure("Tipo inválido para '$key': esperado texto ou null.")
        if (value.isBlank()) {
            throw BackupValidationException.InvalidStructure("Campo '$key' não pode ser texto em branco.")
        }
        return value
    }

    private fun JSONObject.requireStrictBoolean(key: String): Boolean {
        if (!has(key) || isNull(key)) {
            throw BackupValidationException.InvalidStructure("Campo obrigatório ausente: '$key'.")
        }
        return get(key) as? Boolean
            ?: throw BackupValidationException.InvalidStructure("Tipo inválido para '$key': esperado booleano.")
    }

    private fun JSONObject.requireStrictLong(key: String, minValue: Long): Long {
        if (!has(key) || isNull(key)) {
            throw BackupValidationException.InvalidStructure("Campo obrigatório ausente: '$key'.")
        }
        val num = get(key) as? Number
            ?: throw BackupValidationException.InvalidStructure("Tipo inválido para '$key': esperado número inteiro.")
        if (num is Double || num is Float) {
            val d = num.toDouble()
            if (d.isNaN() || d.isInfinite() || d % 1.0 != 0.0) {
                throw BackupValidationException.InvalidStructure("Valor decimal inválido para '$key'.")
            }
        }
        val value = num.toLong()
        if (value < minValue) {
            throw BackupValidationException.InvalidStructure("Valor fora do intervalo esperado para '$key'.")
        }
        return value
    }

    private fun JSONObject.requireNullableLong(key: String, minValue: Long): Long? {
        if (!has(key)) {
            throw BackupValidationException.InvalidStructure("Campo obrigatório ausente: '$key'.")
        }
        if (isNull(key)) return null
        return requireStrictLong(key, minValue)
    }
}
