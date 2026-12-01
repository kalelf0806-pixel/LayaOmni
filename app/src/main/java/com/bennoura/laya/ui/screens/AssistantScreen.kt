package com.bennoura.laya.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.ui.LayaViewModel

private sealed interface MsgPart {
    data class Plain(val text: String) : MsgPart
    data class Code(val lang: String, val code: String) : MsgPart
}

private fun splitMessageParts(raw: String): List<MsgPart> {
    val parts = mutableListOf<MsgPart>()
    val fence = "```"
    var idx = 0
    while (idx < raw.length) {
        val start = raw.indexOf(fence, idx)
        if (start < 0) {
            val rest = raw.substring(idx).trim()
            if (rest.isNotEmpty()) parts += MsgPart.Plain(rest)
            break
        }
        if (start > idx) {
            val before = raw.substring(idx, start).trim()
            if (before.isNotEmpty()) parts += MsgPart.Plain(before)
        }
        val end = raw.indexOf(fence, start + 3)
        if (end < 0) {
            val rest = raw.substring(start + 3).trim()
            if (rest.isNotEmpty()) parts += MsgPart.Plain(rest)
            break
        }
        val block = raw.substring(start + 3, end)
        val nl = block.indexOf('\n')
        val lang = if (nl >= 0) block.substring(0, nl).trim().ifBlank { "Code" } else "Code"
        val code = if (nl >= 0) block.substring(nl + 1).trimEnd() else block
        parts += MsgPart.Code(lang, code)
        idx = end + 3
    }
    return parts
}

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
    var editingIdx by remember { mutableStateOf<Int?>(null) }
    var editingText by remember { mutableStateOf("") }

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
            item { AssistChip(onClick = { editingIdx = null; vm.newConversation() }, label = { Text("+ Nouvelle") }) }
            item { AssistChip(onClick = { vm.saveConversationToDb() }, label = { Text("Sauver BDD") }) }
            item { AssistChip(onClick = { showSaved = true }, label = { Text("Archives (${savedChats.size})") }) }
            item { AssistChip(onClick = { vm.speakLastAnswer() }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, null, Modifier.size(16.dp)) }, label = { Text("Lire") }) }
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
            itemsIndexed(chat) { index, item ->
                Card(colors = CardDefaults.cardColors(containerColor = if (item.isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(item.title, style = MaterialTheme.typography.labelLarge)
                            if (item.isUser && !busy) {
                                if (editingIdx == index) {
                                    Row {
                                        IconButton(onClick = {
                                            val txt = editingText
                                            editingIdx = null
                                            vm.editMessageAndRegenerate(index, txt)
                                        }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Check, "Valider", Modifier.size(18.dp)) }
                                        IconButton(onClick = { editingIdx = null }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, "Annuler", Modifier.size(18.dp)) }
                                    }
                                } else {
                                    IconButton(onClick = { editingIdx = index; editingText = item.body }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Edit, "Modifier requête", Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                        if (item.meta.isNotBlank()) Text("Moteur : ${item.meta}", style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.height(4.dp))

                        if (editingIdx == index) {
                            OutlinedTextField(editingText, { editingText = it }, Modifier.fillMaxWidth(), maxLines = 4)
                        } else {
                            val parts = remember(item.body) { splitMessageParts(item.body) }
                            parts.forEach { part ->
                                when (part) {
                                    is MsgPart.Plain -> SelectionContainer {
                                        Text(part.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp))
                                    }
                                    is MsgPart.Code -> {
                                        var collapsed by remember { mutableStateOf(false) }
                                        Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                            Column {
                                                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                    Text("<> ${part.lang}", style = MaterialTheme.typography.labelMedium)
                                                    Row {
                                                        IconButton(onClick = { vm.saveCodeBlock(part.lang, part.code) }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Download, "Télécharger", Modifier.size(18.dp)) }
                                                        IconButton(onClick = { vm.copyText(ctx, part.lang, part.code) }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.ContentCopy, "Copier", Modifier.size(18.dp)) }
                                                        IconButton(onClick = { collapsed = !collapsed }, modifier = Modifier.size(32.dp)) { Icon(if (collapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp, "Réduire", Modifier.size(18.dp)) }
                                                    }
                                                }
                                                if (!collapsed) {
                                                    HorizontalDivider()
                                                    SelectionContainer {
                                                        Text(part.code, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                                                    }
                                                }
                                            }
                                        }
                                    }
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
