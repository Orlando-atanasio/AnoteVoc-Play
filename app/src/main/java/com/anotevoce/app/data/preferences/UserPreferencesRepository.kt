package com.anotevoce.app.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "user_preferences")

data class AppPreferencesSnapshot(
    val theme: String,
    val viewMode: String,
    val defaultPaper: String,
    val fontSize: String
)

class UserPreferencesRepository(private val context: Context) {
    companion object {
        val KEY_THEME = stringPreferencesKey("theme")
        val KEY_VIEW_MODE = stringPreferencesKey("view_mode")
        val KEY_DEFAULT_PAPER = stringPreferencesKey("default_paper")
        val KEY_FONT_SIZE = stringPreferencesKey("font_size")
        val KEY_HAS_LAUNCHED = booleanPreferencesKey("has_launched")
    }

    val theme: Flow<String> = context.dataStore.data.map { it[KEY_THEME] ?: "day" }
    val viewMode: Flow<String> = context.dataStore.data.map { it[KEY_VIEW_MODE] ?: "list" }
    val defaultPaper: Flow<String> = context.dataStore.data.map { it[KEY_DEFAULT_PAPER] ?: "MINIMALIST_PRO" }
    val fontSize: Flow<String> = context.dataStore.data.map { it[KEY_FONT_SIZE] ?: "normal" }
    val hasLaunched: Flow<Boolean> = context.dataStore.data.map { it[KEY_HAS_LAUNCHED] ?: false }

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
}
