package com.bennoura.laya.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bennoura.laya.ui.LayaViewModel
import kotlinx.coroutines.launch

@Composable
fun ScienceScreen(vm: LayaViewModel) {
    val reports by vm.scienceReports.collectAsState()
    val busy by vm.busy.collectAsState()
    val prog by vm.progressText.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var docType by remember { mutableStateOf("Synthese_Scientifique") }
    val types = listOf("Synthese_Scientifique", "Brevet_PCT", "Norme_ISO", "ASD_STE100")

    var medicalQuery by remember { mutableStateOf("") }
    var medicalResults by remember { mutableStateOf("Aucune recherche médicale effectuée.") }

    Column(Modifier.fillMaxSize().padding(10.dp).verticalScroll(rememberScrollState())) {
        Text("Labo Science (5 bases sans OpenAlex • Isolé du CV)", style = MaterialTheme.typography.titleMedium)
        Text("Exports : Download/LayaOmni/Science/ (temp auto-supprimés)", style = MaterialTheme.typography.labelSmall)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Sujet scientifique (ex: lattice + automate)") }, singleLine = true)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            items(types) { t -> FilterChip(selected = docType == t, onClick = { docType = t }, label = { Text(t.replace("_", " ")) }) }
        }
        Button(onClick = { vm.runScienceResearch(query, docType) }, enabled = !busy && query.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
            Text("Moissonner 5 bases & Générer PDF")
        }
        prog?.let { Text(it, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp)) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))

        HorizontalDivider(Modifier.padding(vertical = 10.dp))
        Text("Coffre-fort Médical Hors-Ligne (medical_fts.db)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(medicalQuery, { medicalQuery = it }, Modifier.fillMaxWidth(), label = { Text("Pathologie ou symptômes (ex: diabete)") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            Button(onClick = { scope.launch { medicalResults = vm.searchMedicalRaw(medicalQuery) } }, enabled = medicalQuery.isNotBlank()) {
                Text("Fiches Brutes")
            }
            OutlinedButton(onClick = { vm.runToolInDirectory("medical_fts_lookup", medicalQuery) }, enabled = !busy && medicalQuery.isNotBlank()) {
                Text("Synthèse Gemma")
            }
        }
        Card(Modifier.fillMaxWidth().heightIn(min = 90.dp, max = 240.dp)) {
            Box(Modifier.padding(8.dp).verticalScroll(rememberScrollState())) {
                Text(medicalResults, style = MaterialTheme.typography.bodySmall)
            }
        }

        HorizontalDivider(Modifier.padding(vertical = 10.dp))
        Text("Rapports enregistrés (${reports.size})", style = MaterialTheme.typography.titleMedium)
        reports.forEach { rep ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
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
