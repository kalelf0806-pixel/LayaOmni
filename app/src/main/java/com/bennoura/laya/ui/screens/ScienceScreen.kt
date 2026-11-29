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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bennoura.laya.ui.LayaViewModel

@Composable
fun ScienceScreen(vm: LayaViewModel, onGoChat: () -> Unit) {
    val reports by vm.scienceReports.collectAsState()
    val busy by vm.busy.collectAsState()
    val prog by vm.progressText.collectAsState()
    val ctx = LocalContext.current

    var query by remember { mutableStateOf("") }
    var docType by remember { mutableStateOf("Synthese_Scientifique") }
    var localDbQuery by remember { mutableStateOf("") }
    val types = listOf("Synthese_Scientifique", "Brevet_PCT", "Norme_ISO", "ASD_STE100")

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("Labo Science & Bases Hors-Ligne (Isolé du CV)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Sujet scientifique (ex: lattice + automate)") }, singleLine = true)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            items(types) { t -> FilterChip(selected = docType == t, onClick = { docType = t }, label = { Text(t.replace("_", " ")) }) }
        }
        Button(onClick = { vm.runScienceResearch(query, docType) }, enabled = !busy && query.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text("Moissonner 6 bases & Générer PDF")
        }
        prog?.let { Text(it, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp)) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        OutlinedTextField(localDbQuery, { localDbQuery = it }, Modifier.fillMaxWidth(), label = { Text("Recherche FTS Hors-Ligne (Médical / Obsidian)") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            OutlinedButton(onClick = { vm.runSkill("medical_fts_lookup", localDbQuery); onGoChat() }, enabled = !busy && localDbQuery.isNotBlank()) { Text("Médical DB") }
            OutlinedButton(onClick = { vm.runSkill("obsidian_vault_search", localDbQuery); onGoChat() }, enabled = !busy && localDbQuery.isNotBlank()) { Text("Obsidian DB") }
        }

        Spacer(Modifier.height(6.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(reports, key = { it.id }) { rep ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${rep.query} (${rep.docCount} docs)", style = MaterialTheme.typography.titleSmall)
                            IconButton(onClick = { vm.deleteScienceReport(rep) }) { Icon(Icons.Default.Delete, "Supprimer") }
                        }
                        Text(rep.preview, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            rep.pdfPath?.let { p -> Button(onClick = { vm.openFile(ctx, p, "application/pdf") }) { Text("Ouvrir PDF") } }
                            OutlinedButton(onClick = { vm.openFile(ctx, rep.markdownPath, "text/markdown") }) { Text("Markdown") }
                        }
                    }
                }
            }
        }
    }
}
