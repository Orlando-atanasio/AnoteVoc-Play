package com.anotevoce.app.backup

import com.anotevoce.app.domain.model.FontSize
import com.anotevoce.app.domain.model.Folder
import com.anotevoce.app.domain.model.Note
import com.anotevoce.app.domain.model.PaperPattern
import com.anotevoce.app.domain.model.PaperTone
import org.json.JSONArray
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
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
    val fontSize: String
)

object BackupManager {
    private const val ITERATIONS = 10000
    private const val KEY_LENGTH = 256
    private const val SALT_LENGTH = 16
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH_BIT = 128

    fun createJsonSnapshot(snapshot: BackupSnapshot): String {
        val root = JSONObject().apply {
            put("product", "AnoteVocê")
            put("format", "AVB")
            put("version", 1)
            put("createdAt", System.currentTimeMillis())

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

    fun encryptPayload(jsonPayload: String, password: String): String {
        val random = SecureRandom()
        val salt = ByteArray(SALT_LENGTH).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LENGTH).also { random.nextBytes(it) }

        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_LENGTH)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val keyBytes = factory.generateSecret(spec).encoded
        val secretKey = SecretKeySpec(keyBytes, "AES")

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val gcmSpec = GCMParameterSpec(TAG_LENGTH_BIT, iv)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, gcmSpec)

        val encryptedBytes = cipher.doFinal(jsonPayload.toByteArray(StandardCharsets.UTF_8))

        val envelope = JSONObject().apply {
            put("format", "AVB")
            put("version", 1)
            put("encrypted", true)
            put("kdf", "PBKDF2-HMAC-SHA256")
            put("iterations", ITERATIONS)
            put("cipher", "AES-256-GCM")
            put("salt", Base64.getEncoder().encodeToString(salt))
            put("iv", Base64.getEncoder().encodeToString(iv))
            put("data", Base64.getEncoder().encodeToString(encryptedBytes))
        }
        return envelope.toString()
    }

    fun decryptPayload(envelopeJson: String, password: String): String {
        val root = JSONObject(envelopeJson)
        val salt = Base64.getDecoder().decode(root.getString("salt"))
        val iv = Base64.getDecoder().decode(root.getString("iv"))
        val encryptedData = Base64.getDecoder().decode(root.getString("data"))
        val iterations = root.optInt("iterations", ITERATIONS)

        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_LENGTH)
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val keyBytes = factory.generateSecret(spec).encoded
        val secretKey = SecretKeySpec(keyBytes, "AES")

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        val gcmSpec = GCMParameterSpec(TAG_LENGTH_BIT, iv)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, gcmSpec)

        val decryptedBytes = cipher.doFinal(encryptedData)
        return String(decryptedBytes, StandardCharsets.UTF_8)
    }

    fun parseJsonSnapshot(jsonPayload: String): BackupSnapshot {
        val root = JSONObject(jsonPayload)
        val foldersArray = root.optJSONArray("folders") ?: JSONArray()
        val folders = mutableListOf<Folder>()
        for (i in 0 until foldersArray.length()) {
            val f = foldersArray.getJSONObject(i)
            folders.add(
                Folder(
                    id = f.getString("id"),
                    name = f.getString("name"),
                    normalizedName = f.optString("normalizedName", f.getString("name")),
                    createdAt = f.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = f.optLong("updatedAt", System.currentTimeMillis()),
                    deletedAt = if (f.isNull("deletedAt")) null else f.optLong("deletedAt")
                )
            )
        }

        val notesArray = root.optJSONArray("notes") ?: JSONArray()
        val notes = mutableListOf<Note>()
        for (i in 0 until notesArray.length()) {
            val n = notesArray.getJSONObject(i)
            notes.add(
                Note(
                    id = n.getString("id"),
                    folderId = if (n.isNull("folderId")) null else n.optString("folderId"),
                    title = n.optString("title", ""),
                    content = n.optString("content", ""),
                    paperTone = PaperTone.fromId(n.optString("paperTone", "MINIMALIST_PRO")),
                    paperPattern = PaperPattern.fromId(n.optString("paperPattern", "LINHAS")),
                    fontSize = FontSize.fromId(n.optString("fontSize", "normal")),
                    isPinned = n.optBoolean("isPinned", false),
                    createdAt = n.optLong("createdAt", System.currentTimeMillis()),
                    updatedAt = n.optLong("updatedAt", System.currentTimeMillis()),
                    deletedAt = if (n.isNull("deletedAt")) null else n.optLong("deletedAt"),
                    deletedWithFolder = n.optBoolean("deletedWithFolder", false)
                )
            )
        }

        val prefs = root.optJSONObject("prefs") ?: JSONObject()
        return BackupSnapshot(
            notes = notes,
            folders = folders,
            theme = prefs.optString("theme", "day"),
            viewMode = prefs.optString("viewMode", "list"),
            defaultPaper = prefs.optString("defaultPaper", "MINIMALIST_PRO"),
            fontSize = prefs.optString("fontSize", "normal")
        )
    }
}
