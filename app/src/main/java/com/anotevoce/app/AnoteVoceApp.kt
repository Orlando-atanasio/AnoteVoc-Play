package com.anotevoce.app

import android.app.Application
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.repository.NotesRepository

class AnoteVoceApp : Application() {
    val database by lazy { AppDatabase.getInstance(this) }
    val notesRepository by lazy { NotesRepository(database) }
    val userPreferencesRepository by lazy { UserPreferencesRepository(this) }
}
