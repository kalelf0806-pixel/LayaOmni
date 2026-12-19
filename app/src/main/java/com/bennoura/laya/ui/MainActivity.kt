package com.bennoura.laya.ui

import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bennoura.laya.LayaApplication
import com.bennoura.laya.R
import com.bennoura.laya.core.security.AppThemeMode
import com.bennoura.laya.ui.screens.*
import com.bennoura.laya.ui.theme.LayaDarkColors
import com.bennoura.laya.ui.theme.LayaLightColors
import com.bennoura.laya.ui.theme.LayaShapes

class MainActivity : ComponentActivity() {
    private val pendingIncomingIntent = mutableStateOf<Intent?>(null)

    private fun extractSharedUri(intent: Intent?): Uri? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_SEND -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingIncomingIntent.value = intent
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingIncomingIntent.value = intent
        val container = (application as LayaApplication).container
        setContent {
            val vm: LayaViewModel = viewModel(factory = LayaViewModel.factory(container, applicationContext))
            val themeMode by vm.themeMode.collectAsState()
            val hasFiles by vm.hasAllFilesAccess.collectAsState()
            val ctx = LocalContext.current
            val lifecycleOwner = LocalLifecycleOwner.current
            val incoming by pendingIncomingIntent

            DisposableEffect(lifecycleOwner) {
                val obs = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_RESUME -> vm.refreshOnResume()
                        Lifecycle.Event.ON_STOP -> vm.onAppBackgrounded()
                        else -> {}
                    }
                }
                lifecycleOwner.lifecycle.addObserver(obs)
                onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
            }

            val colors = when (themeMode) {
                AppThemeMode.DARK -> LayaDarkColors
                AppThemeMode.LIGHT -> LayaLightColors
                AppThemeMode.SYSTEM -> if (isSystemInDarkTheme()) LayaDarkColors else LayaLightColors
            }

            MaterialTheme(colorScheme = colors, shapes = LayaShapes) {
                var showSettings by remember { mutableStateOf(false) }
                val msg by vm.statusMessage.collectAsState()
                val busy by vm.busy.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                BackHandler(enabled = showSettings) { showSettings = false }

                LaunchedEffect(incoming) {
                    val uri = extractSharedUri(incoming)
                    if (uri != null) {
                        showSettings = false
                        vm.handleIncomingZipUri(uri)
                        pendingIncomingIntent.value = null
                    }
                }

                LaunchedEffect(msg) { msg?.let { snackbarHostState.showSnackbar(it); vm.clearStatus() } }

                Scaffold(
                    topBar = {
                        if (showSettings) {
                            TopAppBar(
                                title = { Text("Configuration & Système") },
                                navigationIcon = {
                                    IconButton(onClick = { showSettings = false }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour à Laya")
                                    }
                                },
                                actions = {
                                    if (busy) {
                                        Button(
                                            onClick = { vm.emergencyStopAll() },
                                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                            modifier = Modifier.padding(end = 8.dp)
                                        ) {
                                            Icon(Icons.Default.Stop, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(stringResource(R.string.main_stop_active))
                                        }
                                    }
                                }
                            )
                        }
                    },
                    snackbarHost = { SnackbarHost(snackbarHostState) }
                ) { padding ->
                    Column(
                        Modifier
                            .fillMaxSize()
                            .then(if (!showSettings) Modifier.statusBarsPadding() else Modifier)
                            .padding(padding)
                            .consumeWindowInsets(padding)
                            .imePadding()
                    ) {
                        if (!hasFiles && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer)
                            ) {
                                Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(stringResource(R.string.main_files_banner), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    Button(onClick = {
                                        runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${ctx.packageName}".toUri())) }
                                            .onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
                                    }) { Text(stringResource(R.string.main_files_enable)) }
                                }
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            if (showSettings) SettingsScreen(vm)
                            else AssistantScreen(vm, onOpenSettings = { showSettings = true })
                        }
cat << 'EOF' >> ~/LayaOmni/app/src/main/java/com/bennoura/laya/ui/MainActivity.kt
                    }
                }
            }
        }
    }
}
