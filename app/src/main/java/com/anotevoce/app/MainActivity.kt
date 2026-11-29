package com.anotevoce.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.anotevoce.app.presentation.MainScreen
import com.anotevoce.app.presentation.theme.AnoteVoceTheme

class MainActivity : ComponentActivity() {
    private var sharedNoteData by mutableStateOf<Pair<String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as AnoteVoceApp
        handleIntent(intent)

        setContent {
            val theme by app.userPreferencesRepository.theme.collectAsState(initial = "day")

            AnoteVoceTheme(themePreference = theme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MainScreen(
                        app = app,
                        sharedNote = sharedNoteData,
                        onClearSharedNote = { sharedNoteData = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
            val subject = intent.getStringExtra(Intent.EXTRA_SUBJECT) ?: ""
            if (text.isNotBlank() || subject.isNotBlank()) {
                sharedNoteData = Pair(subject, text)
            }
        }
    }
}
