package com.anotevoce.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.anotevoce.app.presentation.MainScreen
import com.anotevoce.app.presentation.theme.AnoteVoceTheme
import com.anotevoce.app.presentation.theme.applyEdgeToEdgeSystemBars
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private sealed interface StartupRecoveryGate {
    data object Recovering : StartupRecoveryGate
    data object Ready : StartupRecoveryGate
    data class Failed(val message: String) : StartupRecoveryGate
}

class MainActivity : ComponentActivity() {
    private var sharedNoteData by mutableStateOf<Pair<String, String>?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        applyEdgeToEdgeSystemBars(isDarkBackground = false)
        super.onCreate(savedInstanceState)
        val app = application as AnoteVoceApp
        handleIntent(intent)

        setContent {
            val initialPendingRestore = remember {
                app.backupRestoreCoordinator.hasPendingInterruptedRestoreSync()
            }
            var gate by remember {
                mutableStateOf<StartupRecoveryGate>(
                    if (initialPendingRestore) StartupRecoveryGate.Recovering else StartupRecoveryGate.Ready
                )
            }
            var startupRecoveryNotice by remember { mutableStateOf<String?>(null) }
            val scope = rememberCoroutineScope()

            suspend fun runStartupRecovery() {
                gate = StartupRecoveryGate.Recovering
                val recovered = withContext(Dispatchers.IO) {
                    app.backupRestoreCoordinator.recoverInterruptedRestoreIfNeeded()
                }
                if (recovered) {
                    startupRecoveryNotice = "Uma restauração interrompida anteriormente foi revertida com segurança."
                    gate = StartupRecoveryGate.Ready
                } else if (!app.backupRestoreCoordinator.hasPendingInterruptedRestoreSync()) {
                    gate = StartupRecoveryGate.Ready
                } else {
                    gate = StartupRecoveryGate.Failed(
                        "Uma restauração anterior foi interrompida e não pôde ser revertida automaticamente. Tente recuperar novamente antes de continuar."
                    )
                }
            }

            LaunchedEffect(initialPendingRestore) {
                if (initialPendingRestore) {
                    runStartupRecovery()
                }
            }

            val theme by app.userPreferencesRepository.theme.collectAsState(initial = "day")

            AnoteVoceTheme(themePreference = theme) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    when (val currentGate = gate) {
                        StartupRecoveryGate.Recovering -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .systemBarsPadding()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(16.dp)
                                ) {
                                    CircularProgressIndicator()
                                    Text(
                                        text = "Restaurando integridade dos seus dados...",
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                }
                            }
                        }
                        is StartupRecoveryGate.Failed -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .systemBarsPadding()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    Text(
                                        text = "Recuperação de Restauração Interrompida",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        text = currentGate.message,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Button(onClick = { scope.launch { runStartupRecovery() } }) {
                                        Text("Tentar recuperar novamente")
                                    }
                                    TextButton(onClick = {
                                        startupRecoveryNotice = "Atenção: a reversão automática da restauração interrompida falhou; o backup preventivo foi mantido."
                                        gate = StartupRecoveryGate.Ready
                                    }) {
                                        Text("Continuar mesmo assim")
                                    }
                                }
                            }
                        }
                        StartupRecoveryGate.Ready -> {
                            MainScreen(
                                app = app,
                                currentTheme = theme,
                                sharedNote = sharedNoteData,
                                onClearSharedNote = { sharedNoteData = null },
                                startupRecoveryNotice = startupRecoveryNotice,
                                onClearStartupRecoveryNotice = { startupRecoveryNotice = null }
                            )
                        }
                    }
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
