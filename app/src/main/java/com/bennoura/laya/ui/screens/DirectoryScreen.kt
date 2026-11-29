package com.bennoura.laya.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.bennoura.laya.core.db.SkillEntity
import com.bennoura.laya.ui.LayaViewModel

@Composable
fun DirectoryScreen(vm: LayaViewModel, onExecuted: () -> Unit) {
    val skills by vm.allSkills.collectAsState()
    val busy by vm.busy.collectAsState()
    var search by remember { mutableStateOf("") }
    var selectedDomain by remember { mutableStateOf("Tous") }
    var selectedSkill by remember { mutableStateOf<SkillEntity?>(null) }
    var showFactory by remember { mutableStateOf(false) }

    val domains = remember(skills) { listOf("Tous") + skills.map { it.domain }.distinct().sorted() }
    val filtered = remember(skills, search, selectedDomain) {
        val q = search.trim().lowercase()
        skills.filter { s ->
            (selectedDomain == "Tous" || s.domain == selectedDomain) &&
                (q.isEmpty() || q in s.name.lowercase() || q in s.domain.lowercase() || q in s.description.lowercase() || q in s.keywords.lowercase())
        }
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Répertoire Couteau Suisse (${filtered.size})", style = MaterialTheme.typography.titleMedium)
            Button(onClick = { showFactory = true }, enabled = !busy) { Text("+ Skill Factory") }
        }
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text("Rechercher un outil ou fonction...") }, singleLine = true)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            items(domains) { dom -> FilterChip(selected = selectedDomain == dom, onClick = { selectedDomain = dom }, label = { Text(dom) }) }
        }

        LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(filtered, key = { it.id }) { s ->
                Card(onClick = { selectedSkill = s }, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            val badge = when { s.isNative -> "NATIF"; s.isDynamic -> "FACTORY"; else -> "IA" }
                            Text("${s.name}  [$badge • ${s.domain}]", style = MaterialTheme.typography.titleSmall)
                            Text(s.description, style = MaterialTheme.typography.bodySmall)
                        }
                        if (s.isDynamic) {
                            IconButton(onClick = { vm.deleteDynamicSkill(s.id) }) { Icon(Icons.Default.Delete, "Supprimer") }
                        }
                    }
                }
            }
        }
    }

    selectedSkill?.let { skill ->
        var arg by remember { mutableStateOf(skill.defaultArg) }
        AlertDialog(
            onDismissRequest = { selectedSkill = null },
            title = { Text(skill.name) },
            text = {
                Column {
                    Text(skill.description, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(arg, { arg = it }, label = { Text("Paramètre / texte (optionnel)") })
                }
            },
            confirmButton = {
                Button(onClick = { val sid = skill.id; selectedSkill = null; vm.runSkill(sid, arg); onExecuted() }) { Text("Exécuter") }
            },
            dismissButton = { TextButton(onClick = { selectedSkill = null }) { Text("Fermer") } }
        )
    }

    if (showFactory) {
        var desc by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showFactory = false },
            title = { Text("Skill Factory (Créer un outil)") },
            text = { OutlinedTextField(desc, { desc = it }, label = { Text("Décris l'outil à fabriquer...") }, minLines = 3) },
            confirmButton = { Button(onClick = { val d = desc; showFactory = false; vm.createDynamicSkill(d) }) { Text("Créer") } },
            dismissButton = { TextButton(onClick = { showFactory = false }) { Text("Annuler") } }
        )
    }
}
