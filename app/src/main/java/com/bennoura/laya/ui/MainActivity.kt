package com.bennoura.laya.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bennoura.laya.LayaApplication
import com.bennoura.laya.core.security.AppThemeMode
import com.bennoura.laya.ui.screens.*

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

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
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
                AppThemeMode.DARK -> darkColorScheme()
                AppThemeMode.LIGHT -> lightColorScheme()
                AppThemeMode.SYSTEM -> if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            }

            MaterialTheme(colorScheme = colors) {
                var tab by remember { mutableIntStateOf(0) }
                val msg by vm.statusMessage.collectAsState()
                val busy by vm.busy.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(incoming) {
                    val uri = extractSharedUri(incoming)
                    if (uri != null) {
                        tab = 0
                        vm.handleIncomingZipUri(uri)
                        pendingIncomingIntent.value = null
                    }
                }

                LaunchedEffect(msg) { msg?.let { snackbarHostState.showSnackbar(it); vm.clearStatus() } }

                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = { Text("LayaOmni") },
                            actions = {
                                Button(
                                    onClick = { vm.emergencyStopAll() },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFB91C1C), contentColor = Color.White),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                                    modifier = Modifier.padding(end = 8.dp)
                                ) {
                                    Icon(Icons.Default.Stop, "Stop", Modifier.size(18.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (busy) "STOP !" else "STOP")
                                }
                            }
                        )
                    },
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.AutoMirrored.Filled.Chat, null) }, label = { Text("Laya") })
                            NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Default.Work, null) }, label = { Text("Emploi") })
                            NavigationBarItem(tab == 2, { tab = 2 }, { Icon(Icons.Default.Science, null) }, label = { Text("Science") })
                            NavigationBarItem(tab == 3, { tab = 3 }, { Icon(Icons.Default.MedicalServices, null) }, label = { Text("Médical") })
                            NavigationBarItem(tab == 4, { tab = 4 }, { Icon(Icons.Default.Settings, null) }, label = { Text("Système") })
                        }
                    }
                ) { padding ->
                    Column(
                        Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .consumeWindowInsets(padding)
                            .imePadding()
                    ) {
                        if (!hasFiles && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            Card(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                                colors = CardDefaults.cardColors(containerColor = Color(0xFF9A3412), contentColor = Color.White)
                            ) {
                                Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Accès fichiers requis (Gemma 4 + Download/LayaOmni/)", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                                    Button(onClick = {
                                        runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
                                            .onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
                                    }) { Text("Activer") }
                                }
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            when (tab) {
                                0 -> AssistantScreen(vm)
                                1 -> CareerScreen(vm)
                                2 -> ScienceScreen(vm)
                                3 -> MedicalScreen(vm)
                                4 -> SettingsScreen(vm)
                            }
                        }
                    }
                }
            }
        }
    }
}
