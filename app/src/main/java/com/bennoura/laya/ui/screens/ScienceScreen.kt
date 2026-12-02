package com.bennoura.laya.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bennoura.laya.skills.science.AkinatorAnswer
import com.bennoura.laya.skills.science.SciencePipelineEngine
import com.bennoura.laya.ui.LayaViewModel

private fun scienceMdStyled(raw: String): AnnotatedString = buildAnnotatedString {
    val clean = raw.replace(Regex("^#{1,3}\\s*", RegexOption.MULTILINE), "")
    var idx = 0
    for (m in Regex("""\*\*(.+?)\*\*""").findAll(clean)) {
        append(clean.substring(idx, m.range.first))
        val start = length
        append(m.groupValues[1])
        addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
        idx = m.range.last + 1
    }
    if (idx < clean.length) append(clean.substring(idx))
}

@Composable
fun ScienceScreen(vm: LayaViewModel) {
    val reports by vm.scienceReports.collectAsState()
    val localFiles by vm.scienceLocalFiles.collectAsState()
    val medResults by vm.medicalSearchResults.collectAsState()
    val selectedMed by vm.selectedMedicalRecord.collectAsState()
    val akinator by vm.akinatorSession.collectAsState()
    val medAiText by vm.medicalAiExplanation.collectAsState()
    val busy by vm.busy.collectAsState()
    val prog by vm.progressText.collectAsState()
    val ctx = LocalContext.current

    // === Labo Science Multi-Fichiers & Multi-Bases ===
    var query by remember { mutableStateOf("") }
    var selectedDeliverables by remember { mutableStateOf(setOf("Synthese_Scientifique")) }
    var selectedSources by remember { mutableStateOf(SciencePipelineEngine.ALL_SOURCES.toSet()) }

    val multiFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.addScienceFiles(uris)
    }

    // === Coffre-fort Médical Bidirectionnel ===
    var medMode by remember { mutableIntStateOf(0) } // 0 = Par Maladie, 1 = Akinator Symptômes
    var medicalQuery by remember { mutableStateOf("") }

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
                if (localFiles.isNotEmpty()) {
                    TextButton(onClick = { vm.clearScienceFiles() }) { Text("Vider") }
                }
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
                FilterChip(
                    selected = sel,
                    onClick = { selectedSources = if (sel) selectedSources - src else selectedSources + src },
                    label = { Text(src) }
                )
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
                FilterChip(
                    selected = sel,
                    onClick = {
                        selectedDeliverables = if (sel && selectedDeliverables.size > 1) selectedDeliverables - t else selectedDeliverables + t
                    },
                    label = { Text(t.replace("_", " ")) }
                )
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

        // === COFFRE-FORT MÉDICAL & AKINATOR BIDIRECTIONNEL ===
        HorizontalDivider(Modifier.padding(vertical = 12.dp))
        Text("Akinator & Encyclopédie Médicale (medical_fts.db)", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(4.dp))

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(medMode == 0, { medMode = 0 }, label = { Text("🔍 Par Maladie") })
            FilterChip(medMode == 1, { medMode = 1 }, label = { Text("🧠 Akinator Symptômes") })
        }

        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = medicalQuery,
            onValueChange = { medicalQuery = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text(if (medMode == 0) "Nom de la maladie (ex: migraine, algodystrophie)" else "Symptômes initiaux (ex: fièvre toux douleur)") },
            singleLine = true
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            if (medMode == 0) {
                Button(onClick = { vm.searchMedicalByDisease(medicalQuery) }, enabled = !busy && medicalQuery.isNotBlank()) {
                    Text("Chercher Maladie")
                }
            } else {
                Button(onClick = { vm.startMedicalAkinator(medicalQuery) }, enabled = !busy && medicalQuery.isNotBlank()) {
                    Text("Démarrer Akinator")
                }
                if (akinator != null) {
                    OutlinedButton(onClick = { vm.resetMedicalAkinator() }) { Text("Réinitialiser") }
                }
            }
        }

        if (medMode == 0 && medResults.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                items(medResults, key = { it.rowId }) { rec ->
                    FilterChip(
                        selected = selectedMed?.rowId == rec.rowId,
                        onClick = { vm.selectMedicalRecord(rec) },
                        label = { Text(rec.nom.take(28)) }
                    )
                }
            }
        }

        if (medMode == 1) {
            akinator?.let { sess ->
                Card(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val q = sess.currentQuestion
                        if (q != null && !sess.finished) {
                            Text("Question ${sess.history.size + 1} :", style = MaterialTheme.typography.labelLarge)
                            Text(q.prompt, style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Button(onClick = { vm.answerMedicalAkinator(AkinatorAnswer.YES) }, modifier = Modifier.weight(1f)) { Text("Oui") }
                                OutlinedButton(onClick = { vm.answerMedicalAkinator(AkinatorAnswer.NO) }, modifier = Modifier.weight(1f)) { Text("Non") }
                                TextButton(onClick = { vm.answerMedicalAkinator(AkinatorAnswer.UNKNOWN) }) { Text("Ne sais pas") }
                            }
                        } else {
                            Text("Orientation terminée (${sess.history.size} question(s))", style = MaterialTheme.typography.labelLarge)
                        }

                        if (sess.history.isNotEmpty()) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                items(sess.history) { turn ->
                                    AssistChip(onClick = {}, label = { Text("${turn.answer.label}: ${turn.question.take(18)}") })
                                }
                            }
                        }

                        HorizontalDivider()
                        Text("Hypothèses classées :", style = MaterialTheme.typography.labelLarge)
                        sess.topResults.forEachIndexed { idx, cand ->
                            Card(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
                                Column(Modifier.padding(8.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text("${idx + 1}. ${cand.record.nom}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                        Text("${cand.confidencePct}%", style = MaterialTheme.typography.labelLarge)
                                    }
                                    LinearProgressIndicator(progress = { cand.confidencePct / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
                                    if (cand.record.nature.isNotBlank()) Text("${cand.record.nature} ${if (cand.record.cim10.isNotBlank()) "• ${cand.record.cim10}" else ""}", style = MaterialTheme.typography.labelSmall)
                                    cand.matchedClues.take(2).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        TextButton(onClick = { vm.selectMedicalRecord(cand.record) }) { Text("Fiche") }
                                        TextButton(onClick = { vm.selectMedicalRecord(cand.record); vm.explainMedicalRecord(cand.record, sess.initialQuery) }, enabled = !busy) { Text("Expliquer IA") }
                                        TextButton(onClick = { vm.exportMedicalPdf(ctx, cand.record.nom, cand.record, sess) }, enabled = !busy) { Text("PDF") }
                                    }
                                }
                            }
                        }

                        OutlinedButton(
                            onClick = { vm.exportMedicalPdf(ctx, "Akinator_${sess.initialQuery}", sess.topResults.firstOrNull()?.record, sess) },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.PictureAsPdf, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Exporter Session Akinator en PDF")
                        }
                    }
                }
            }
        }

        selectedMed?.let { rec ->
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(rec.nom, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        IconButton(onClick = { vm.selectMedicalRecord(null) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, "Fermer", Modifier.size(16.dp)) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { vm.explainMedicalRecord(rec, medicalQuery) }, enabled = !busy) { Text("Expliquer (IA)") }
                        OutlinedButton(onClick = { vm.exportMedicalPdf(ctx, rec.nom, rec, if (medMode == 1) akinator else null) }, enabled = !busy) {
                            Icon(Icons.Default.PictureAsPdf, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Export PDF")
                        }
                    }
                    medAiText?.let { aiTxt ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)) {
                            SelectionContainer {
                                Text(scienceMdStyled(aiTxt), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                            }
                        }
                    }
                    Box(Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                        SelectionContainer {
                            Text(scienceMdStyled(rec.toDetailedMarkdown()), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }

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
