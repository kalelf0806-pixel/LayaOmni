package com.bennoura.laya.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bennoura.laya.skills.science.SciencePipelineEngine
import com.bennoura.laya.ui.LayaViewModel

@Composable
fun ScienceScreen(vm: LayaViewModel) {
    val reports by vm.scienceReports.collectAsState()
    val localFiles by vm.scienceLocalFiles.collectAsState()
    val busy by vm.busy.collectAsState()
    val prog by vm.progressText.collectAsState()
    val ctx = LocalContext.current

    var query by remember { mutableStateOf("") }
    var selectedDeliverables by remember { mutableStateOf(setOf("Synthese_Scientifique")) }
    var selectedSources by remember { mutableStateOf(SciencePipelineEngine.ALL_SOURCES.toSet()) }

    val multiFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.addScienceFiles(uris)
    }

    Column(Modifier.fillMaxSize().padding(10.dp).verticalScroll(rememberScrollState())) {
        Text("Labo Science (Multi-Fichiers • 6 Bases • Isolé du CV)", style = MaterialTheme.typography.titleMedium)
        Text("Exports : Download/LayaOmni/Science/", style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(6.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Sujet scientifique (ou consigne sur fichiers)") },
            singleLine = true
        )

        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Fichiers locaux (${localFiles.size}) :", style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (localFiles.isNotEmpty()) TextButton(onClick = { vm.clearScienceFiles() }) { Text("Vider") }
                OutlinedButton(onClick = { multiFilePicker.launch(arrayOf("*/*")) }) {
                    Icon(Icons.Default.AttachFile, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Sélectionner (1..N)")
                }
            }
        }

        if (localFiles.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
                itemsIndexed(localFiles) { idx, doc ->
                    InputChip(
                        selected = true,
                        onClick = { vm.removeScienceFile(idx) },
                        label = { Text(doc.name.take(24)) },
                        trailingIcon = { Icon(Icons.Default.Close, "Retirer", Modifier.size(14.dp)) }
                    )
                }
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Bases web (${selectedSources.size}/6) :", style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = {
                selectedSources = if (selectedSources.size == SciencePipelineEngine.ALL_SOURCES.size) emptySet()
                else SciencePipelineEngine.ALL_SOURCES.toSet()
            }) {
                Text(if (selectedSources.size == SciencePipelineEngine.ALL_SOURCES.size) "Aucune (fichiers seuls)" else "Toutes (6)")
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(SciencePipelineEngine.ALL_SOURCES) { src ->
                val sel = src in selectedSources
                FilterChip(selected = sel, onClick = { selectedSources = if (sel) selectedSources - src else selectedSources + src }, label = { Text(src) })
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Livrables (${selectedDeliverables.size}/4) :", style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = {
                selectedDeliverables = if (selectedDeliverables.size == SciencePipelineEngine.ALL_DELIVERABLES.size) setOf("Synthese_Scientifique")
                else SciencePipelineEngine.ALL_DELIVERABLES.toSet()
            }) {
                Text(if (selectedDeliverables.size == SciencePipelineEngine.ALL_DELIVERABLES.size) "1 seul" else "Tous (4)")
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
            items(SciencePipelineEngine.ALL_DELIVERABLES) { t ->
                val sel = t in selectedDeliverables
                FilterChip(selected = sel, onClick = { selectedDeliverables = if (sel && selectedDeliverables.size > 1) selectedDeliverables - t else selectedDeliverables + t }, label = { Text(t.replace("_", " ")) })
            }
        }

        Button(
            onClick = { vm.runMultiScienceResearch(query, selectedDeliverables.toList(), selectedSources.toList()) },
            enabled = !busy && (query.isNotBlank() || localFiles.isNotEmpty()),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Générer ${selectedDeliverables.size} PDF (${selectedSources.size} base(s) + ${localFiles.size} fichier(s))")
        }

        prog?.let { Text(it, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp)) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))

        HorizontalDivider(Modifier.padding(vertical = 10.dp))
        Text("Rapports enregistrés (${reports.size})", style = MaterialTheme.typography.titleMedium)
        reports.forEach { rep ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${rep.query} (${rep.docCount} docs)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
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
