package com.anotevoce.app

import android.app.Application
import com.anotevoce.app.backup.BackupRestoreCoordinator
import com.anotevoce.app.data.local.AppDatabase
import com.anotevoce.app.data.preferences.UserPreferencesRepository
import com.anotevoce.app.domain.repository.NotesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class AnoteVoceApp : Application() {
    val persistenceScope: CoroutineScope by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
    val database by lazy { AppDatabase.getInstance(this) }
    val notesRepository by lazy { NotesRepository(database) }
    val userPreferencesRepository by lazy { UserPreferencesRepository(this) }
    val backupRestoreCoordinator by lazy {
        BackupRestoreCoordinator(
            context = this,
            notesRepository = notesRepository,
            preferencesRepository = userPreferencesRepository
        )
    }
}
