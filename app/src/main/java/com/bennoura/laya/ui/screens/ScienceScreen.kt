package com.bennoura.laya.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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

    var query by remember { mutableStateOf("") }
    var docType by remember { mutableStateOf("Synthese_Scientifique") }
    val types = listOf("Synthese_Scientifique", "Brevet_PCT", "Norme_ISO", "ASD_STE100")

    // États pour le coffre-fort médical FTS
    var medicalQuery by remember { mutableStateOf("") }
    var medicalResults by remember { mutableStateOf("Aucune recherche médicale effectuée.") }
    val scope = rememberCoroutineScope()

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

        Spacer(Modifier.height(8.dp))
        
        // --- SECTION : Consultation Base Médicale FTS ---
        Divider()
        Spacer(Modifier.height(8.dp))
        Text("Coffre-fort Médical (medical_fts.db)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = medicalQuery,
            onValueChange = { medicalQuery = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Rechercher dans la base médicale (ex: diabete)") },
            singleLine = true
        )
        Spacer(Modifier.height(4.dp))
        Button(
            onClick = {
                scope.launch {
                    val reader = com.bennoura.laya.core.db.OfflineVaultReader()
                    val dbPath = "/storage/emulated/0/Download/BDDs/medical_fts.db"
                    val result = reader.searchDatabase(dbPath, medicalQuery, limit = 5)
                    medicalResults = result.getOrElse { "Erreur : ${it.localizedMessage}" }
                }
            },
            enabled = medicalQuery.isNotBlank(),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Interroger la base médicale")
        }
        Spacer(Modifier.height(4.dp))
        Card(Modifier.fillMaxWidth().heightIn(min = 100.dp, max = 250.dp)) {
            Box(Modifier.padding(8.dp).verticalScroll(rememberScrollState())) {
                Text(medicalResults, style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(8.dp))
        Divider()
        Spacer(Modifier.height(8.dp))

        // Rapports scientifiques existants
        Text("Rapports enregistrés", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))
        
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
