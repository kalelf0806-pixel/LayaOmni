package com.bennoura.laya.ui

import android.os.Bundle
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bennoura.laya.LayaApplication
import com.bennoura.laya.core.security.AppThemeMode
import com.bennoura.laya.ui.screens.*

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as LayaApplication).container
        setContent {
            val vm: LayaViewModel = viewModel(factory = LayaViewModel.factory(container, applicationContext))
            val themeMode by vm.themeMode.collectAsState()
            val darkTheme = when (themeMode) {
                AppThemeMode.DARK -> true
                AppThemeMode.LIGHT -> false
                AppThemeMode.SYSTEM -> isSystemInDarkTheme()
            }
            val colors = if (darkTheme) darkColorScheme() else lightColorScheme()

            MaterialTheme(colorScheme = colors) {
                var tab by remember { mutableIntStateOf(0) }
                val msg by vm.statusMessage.collectAsState()
                val busy by vm.busy.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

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
                                    Icon(Icons.Default.Stop, contentDescription = "Stop", modifier = Modifier.size(18.dp))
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
                            NavigationBarItem(tab == 3, { tab = 3 }, { Icon(Icons.Default.Build, null) }, label = { Text("Outils") })
                            NavigationBarItem(tab == 4, { tab = 4 }, { Icon(Icons.Default.Settings, null) }, label = { Text("Système") })
                        }
                    }
                ) { padding ->
                    Box(Modifier.padding(padding)) {
                        when (tab) {
                            0 -> AssistantScreen(vm)
                            1 -> CareerScreen(vm)
                            2 -> ScienceScreen(vm)
                            3 -> DirectoryScreen(vm)
                            4 -> SettingsScreen(vm)
                        }
                    }
                }
            }
        }
    }
}
