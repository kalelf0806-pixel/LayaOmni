package com.bennoura.laya.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.ui.LayaViewModel

@Composable
fun AssistantScreen(vm: LayaViewModel) {
    val chat by vm.chat.collectAsState()
    val savedChats by vm.savedChats.collectAsState()
    val busy by vm.busy.collectAsState()
    val execMode by vm.execMode.collectAsState()
    val hw by vm.hwReport.collectAsState()
    val att by vm.pendingAttachment.collectAsState()
    val recVoice by vm.isRecordingVoice.collectAsState()
    val ctx = LocalContext.current
    var input by remember { mutableStateOf("") }
    var showSaved by remember { mutableStateOf(false) }

    val attachPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::attachUri) }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> if (granted) vm.toggleVoicePushToTalk() }

    Column(Modifier.fillMaxSize().padding(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("RAM: ${hw.availRamMb}Mo • ${hw.thermalStatusLabel}", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(execMode == ExecutionMode.CLOUD_AUTO, { vm.toggleExecutionMode(ExecutionMode.CLOUD_AUTO) }, label = { Text("Cloud") })
                FilterChip(execMode == ExecutionMode.LOCAL_ONLY, { vm.toggleExecutionMode(ExecutionMode.LOCAL_ONLY) }, label = { Text("Local") })
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { AssistChip(onClick = { vm.newConversation() }, label = { Text("+ Nouvelle") }) }
            item { AssistChip(onClick = { vm.saveConversationToDb() }, label = { Text("Sauver BDD") }) }
            item { AssistChip(onClick = { showSaved = true }, label = { Text("Archives (${savedChats.size})") }) }
            item {
                FilterChip(
                    selected = recVoice,
                    onClick = {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.toggleVoicePushToTalk()
                        else micPerm.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    leadingIcon = { Icon(Icons.Default.Mic, null, Modifier.size(16.dp)) },
                    label = { Text(if (recVoice) "Envoyer Vocal" else "Parler (Audio)") }
                )
            }
        }

        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))

        LazyColumn(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(chat) { item ->
                Card(colors = CardDefaults.cardColors(containerColor = if (item.isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(10.dp)) {
                        Text(item.title, style = MaterialTheme.typography.labelLarge)
                        if (item.meta.isNotBlank()) Text("Moteur : ${item.meta}", style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.height(3.dp))
                        Text(item.body, style = MaterialTheme.typography.bodyMedium)
                        if (!item.isUser) {
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                                TextButton(onClick = { vm.copyText(ctx, "Réponse Laya", item.body) }) {
                                    Icon(Icons.Default.ContentCopy, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp)); Text("Copier")
                                }
                                TextButton(onClick = { vm.saveEntryAsFile(item) }) {
                                    Icon(Icons.Default.Download, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp)); Text("Fichier")
                                }
                                TextButton(onClick = { vm.speakLastAnswer() }) {
                                    Icon(Icons.AutoMirrored.Filled.VolumeUp, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp)); Text("Lire")
                                }
                            }
                        }
                    }
                }
            }
        }

        att?.let { p -> AssistChip(onClick = { vm.clearPendingAttachment() }, label = { Text("📎 ${p.displayName} (×)") }) }

        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            IconButton(onClick = { attachPicker.launch(arrayOf("*/*")) }) { Icon(Icons.Default.AttachFile, "Pièce jointe") }
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text("Message multimodal...") }, maxLines = 3)
            Button(onClick = { val q = input; input = ""; vm.sendChatMessage(q) }, enabled = !busy && (input.isNotBlank() || att != null)) { Text("Go") }
        }
    }

    if (showSaved) {
        AlertDialog(
            onDismissRequest = { showSaved = false },
            title = { Text("Discussions sauvegardées") },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(savedChats, key = { it.id }) { sc ->
                        Card(onClick = { showSaved = false; vm.openFile(ctx, sc.filePath, "text/markdown") }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(8.dp)) {
                                Text(sc.title, style = MaterialTheme.typography.titleSmall)
                                Text(sc.markdownBody.take(120), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSaved = false }) { Text("Fermer") } }
        )
    }
}
