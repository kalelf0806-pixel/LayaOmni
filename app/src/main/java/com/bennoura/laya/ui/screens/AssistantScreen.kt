package com.bennoura.laya.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bennoura.laya.ui.LayaViewModel

@Composable
fun AssistantScreen(vm: LayaViewModel) {
    val chat by vm.chat.collectAsState()
    val busy by vm.busy.collectAsState()
    var input by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("LayaOmni", style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = { vm.speakLastAnswer() }) { Icon(Icons.Default.VolumeUp, "Lire") }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { AssistChip(onClick = { vm.runSkill("device_health", "") }, label = { Text("Santé RAM") }) }
            item { AssistChip(onClick = { vm.runSkill("storage_cleaner", "") }, label = { Text("Nettoyer") }) }
            item { AssistChip(onClick = { vm.runSkill("gemini_quota_diag", "") }, label = { Text("Quotas 0-Token") }) }
            item { AssistChip(onClick = { vm.speakBriefing() }, label = { Text("Briefing Vocal") }) }
        }

        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 6.dp))

        LazyColumn(Modifier.weight(1f).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(chat) { item ->
                Card(colors = CardDefaults.cardColors(
                    containerColor = if (item.isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                )) {
                    Column(Modifier.padding(12.dp)) {
                        Text(item.title, style = MaterialTheme.typography.labelLarge)
                        if (item.meta.isNotBlank()) Text("Moteur : ${item.meta}", style = MaterialTheme.typography.labelSmall)
                        Spacer(Modifier.height(4.dp))
                        Text(item.body, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(input, { input = it }, Modifier.weight(1f), placeholder = { Text("Demande ou commande...") }, maxLines = 3)
            Button(onClick = { val q = input; input = ""; vm.sendQuery(q) }, enabled = !busy && input.isNotBlank()) { Text("Go") }
        }
    }
}
