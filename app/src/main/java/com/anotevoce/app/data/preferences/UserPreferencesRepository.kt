package com.anotevoce.app.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "user_preferences")

data class AppPreferencesSnapshot(
    val theme: String,
    val viewMode: String,
    val defaultPaper: String,
    val fontSize: String
)

data class PreRestoreFolderFingerprint(
    val folderId: String,
    val normalizedName: String,
    val createdAt: Long
)

data class PreRestoreDraftRecord(
    val draftId: String,
    val sessionId: String,
    val targetNoteId: String?,
    val isNewNote: Boolean,
    val folderFingerprint: PreRestoreFolderFingerprint?
)

class UserPreferencesRepository(private val context: Context) {
    companion object {
        val KEY_THEME = stringPreferencesKey("theme")
        val KEY_VIEW_MODE = stringPreferencesKey("view_mode")
        val KEY_DEFAULT_PAPER = stringPreferencesKey("default_paper")
        val KEY_FONT_SIZE = stringPreferencesKey("font_size")
        val KEY_HAS_LAUNCHED = booleanPreferencesKey("has_launched")
        val KEY_PRE_RESTORE_RECORDS_JSON = stringPreferencesKey("pre_restore_draft_records_json")

        internal fun encodePreRestoreRecords(records: List<PreRestoreDraftRecord>): String {
            val array = JSONArray()
            records.forEach { rec ->
                array.put(JSONObject().apply {
                    put("draftId", rec.draftId)
                    put("sessionId", rec.sessionId)
                    put("targetNoteId", rec.targetNoteId ?: JSONObject.NULL)
                    put("isNewNote", rec.isNewNote)
                    if (rec.folderFingerprint != null) {
                        put("folderFingerprint", JSONObject().apply {
                            put("folderId", rec.folderFingerprint.folderId)
                            put("normalizedName", rec.folderFingerprint.normalizedName)
                            put("createdAt", rec.folderFingerprint.createdAt)
                        })
                    } else {
                        put("folderFingerprint", JSONObject.NULL)
                    }
                })
            }
            return array.toString()
        }

        internal fun decodePreRestoreRecords(raw: String?): List<PreRestoreDraftRecord> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                buildList(array.length()) {
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val draftId = obj.optString("draftId", "").takeIf { it.isNotBlank() } ?: continue
                        val sessionId = obj.optString("sessionId", "")
                        val targetNoteId = if (obj.isNull("targetNoteId")) null else obj.optString("targetNoteId", "").takeIf { it.isNotBlank() }
                        val isNewNote = obj.optBoolean("isNewNote", false)
                        val fpObj = if (obj.isNull("folderFingerprint")) null else obj.optJSONObject("folderFingerprint")
                        val fp = fpObj?.let {
                            val fid = it.optString("folderId", "").takeIf { s -> s.isNotBlank() } ?: return@let null
                            val norm = it.optString("normalizedName", "")
                            val createdAt = it.optLong("createdAt", 0L)
                            PreRestoreFolderFingerprint(fid, norm, createdAt)
                        }
                        add(
                            PreRestoreDraftRecord(
                                draftId = draftId,
                                sessionId = sessionId,
                                targetNoteId = targetNoteId,
                                isNewNote = isNewNote,
                                folderFingerprint = fp
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }

    val theme: Flow<String> = context.dataStore.data.map { it[KEY_THEME] ?: "day" }.distinctUntilChanged()
    val viewMode: Flow<String> = context.dataStore.data.map { it[KEY_VIEW_MODE] ?: "list" }.distinctUntilChanged()
    val defaultPaper: Flow<String> = context.dataStore.data.map { it[KEY_DEFAULT_PAPER] ?: "MINIMALIST_PRO" }.distinctUntilChanged()
    val fontSize: Flow<String> = context.dataStore.data.map { it[KEY_FONT_SIZE] ?: "normal" }.distinctUntilChanged()
    val hasLaunched: Flow<Boolean> = context.dataStore.data.map { it[KEY_HAS_LAUNCHED] ?: false }.distinctUntilChanged()
    val preRestoreDraftRecords: Flow<List<PreRestoreDraftRecord>> = context.dataStore.data
        .map { it[KEY_PRE_RESTORE_RECORDS_JSON] }
        .distinctUntilChanged()
        .map { decodePreRestoreRecords(it) }

    suspend fun setTheme(theme: String) {
        context.dataStore.edit { it[KEY_THEME] = theme }
    }

    suspend fun setViewMode(viewMode: String) {
        context.dataStore.edit { it[KEY_VIEW_MODE] = viewMode }
    }

    suspend fun setDefaultPaper(paper: String) {
        context.dataStore.edit { it[KEY_DEFAULT_PAPER] = paper }
    }

    suspend fun setFontSize(fontSize: String) {
        context.dataStore.edit { it[KEY_FONT_SIZE] = fontSize }
    }

    suspend fun setHasLaunched(hasLaunched: Boolean) {
        context.dataStore.edit { it[KEY_HAS_LAUNCHED] = hasLaunched }
    }

    suspend fun readPreferencesSnapshot(): AppPreferencesSnapshot {
        val prefs = context.dataStore.data.first()
        return AppPreferencesSnapshot(
            theme = prefs[KEY_THEME] ?: "day",
            viewMode = prefs[KEY_VIEW_MODE] ?: "list",
            defaultPaper = prefs[KEY_DEFAULT_PAPER] ?: "MINIMALIST_PRO",
            fontSize = prefs[KEY_FONT_SIZE] ?: "normal"
        )
    }

    suspend fun readPreRestoreDraftRecords(): List<PreRestoreDraftRecord> {
        val prefs = context.dataStore.data.first()
        return decodePreRestoreRecords(prefs[KEY_PRE_RESTORE_RECORDS_JSON])
    }

    suspend fun applyPreferencesSnapshot(snapshot: AppPreferencesSnapshot) {
        context.dataStore.edit { prefs ->
            prefs[KEY_THEME] = snapshot.theme
            prefs[KEY_VIEW_MODE] = snapshot.viewMode
            prefs[KEY_DEFAULT_PAPER] = snapshot.defaultPaper
            prefs[KEY_FONT_SIZE] = snapshot.fontSize
        }
        val persisted = readPreferencesSnapshot()
        if (persisted != snapshot) {
            throw IllegalStateException("Falha ao confirmar a gravação atômica das preferências restauradas.")
        }
    }

    suspend fun applyPreferencesAndPreRestoreContext(
        snapshot: AppPreferencesSnapshot,
        preRestoreRecords: List<PreRestoreDraftRecord>
    ) {
        val encoded = if (preRestoreRecords.isEmpty()) null else encodePreRestoreRecords(preRestoreRecords)
        context.dataStore.edit { prefs ->
            prefs[KEY_THEME] = snapshot.theme
            prefs[KEY_VIEW_MODE] = snapshot.viewMode
            prefs[KEY_DEFAULT_PAPER] = snapshot.defaultPaper
            prefs[KEY_FONT_SIZE] = snapshot.fontSize
            if (encoded == null) {
                prefs.remove(KEY_PRE_RESTORE_RECORDS_JSON)
            } else {
                prefs[KEY_PRE_RESTORE_RECORDS_JSON] = encoded
            }
        }
        val persistedPrefs = readPreferencesSnapshot()
        val persistedRecords = readPreRestoreDraftRecords()
        if (persistedPrefs != snapshot || persistedRecords != preRestoreRecords) {
            throw IllegalStateException("Falha ao confirmar a gravação atômica das preferências e contexto de rascunhos.")
        }
    }
}
