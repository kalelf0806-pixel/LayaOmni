package com.bennoura.laya.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bennoura.laya.LayaApplication
import com.bennoura.laya.ui.screens.*

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = (application as LayaApplication).container
        setContent {
            MaterialTheme {
                val vm: LayaViewModel = viewModel(factory = LayaViewModel.factory(container))
                var tab by remember { mutableIntStateOf(0) }
                val msg by vm.statusMessage.collectAsState()
                val snackbarHostState = remember { SnackbarHostState() }

                LaunchedEffect(msg) {
                    msg?.let {
                        snackbarHostState.showSnackbar(it)
                        vm.clearStatus()
                    }
                }

                Scaffold(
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
                            2 -> ScienceScreen(vm, onGoChat = { tab = 0 })
                            3 -> DirectoryScreen(vm, onExecuted = { tab = 0 })
                            4 -> SettingsScreen(vm)
                        }
                    }
                }
            }
        }
    }
}
