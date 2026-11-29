package com.bennoura.laya.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bennoura.laya.core.db.JobStatus
import com.bennoura.laya.ui.LayaViewModel

@Composable
fun CareerScreen(vm: LayaViewModel) {
    val jobs by vm.jobs.collectAsState()
    val drafts by vm.mailDrafts.collectAsState()
    val challenge by vm.deviceChallenge.collectAsState()
    val busy by vm.busy.collectAsState()
    val ctx = LocalContext.current
    var subTab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        TabRow(selectedTabIndex = subTab) {
            Tab(subTab == 0, { subTab = 0 }, text = { Text("Offres (${jobs.size})") })
            Tab(subTab == 1, { subTab = 1 }, text = { Text("Outlook (${drafts.size})") })
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
        Spacer(Modifier.height(8.dp))

        if (subTab == 0) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(query, { query = it }, Modifier.weight(1f), label = { Text("Mot-clé radar") }, singleLine = true)
                Button(onClick = { vm.scanJobs(query) }, enabled = !busy) { Text("Radar") }
                OutlinedButton(onClick = { vm.speakBriefing() }) { Text("Voix") }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(jobs, key = { it.uid }) { job ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("[Score ${job.score}] ${job.title}", style = MaterialTheme.typography.titleMedium)
                            Text("${job.source} | ${job.company.ifBlank { "Entreprise non précisée" }} | ${job.location}", style = MaterialTheme.typography.bodySmall)
                            Text("Statut : ${job.status}", style = MaterialTheme.typography.labelMedium)
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (job.status == JobStatus.NEW) {
                                    Button(onClick = { vm.generateApplicationPdfs(job.uid) }, enabled = !busy) { Text("CV + LM PDF") }
                                }
                                job.cvPdfPath?.let { p -> OutlinedButton(onClick = { vm.openFile(ctx, p, "application/pdf") }) { Text("CV") } }
                                job.coverLetterPdfPath?.let { p -> OutlinedButton(onClick = { vm.openFile(ctx, p, "application/pdf") }) { Text("LM") } }
                                OutlinedButton(onClick = { vm.openUrl(ctx, job.url) }) { Text("Offre") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { vm.finalizeJobAndCleanFiles(job.uid, true) }) { Text("Postulé (Purger PDF)") }
                                TextButton(onClick = { vm.finalizeJobAndCleanFiles(job.uid, false) }) { Text("Ignorer") }
                            }
                        }
                    }
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.syncOutlookImap() }, enabled = !busy) { Text("Synchro Outlook") }
                OutlinedButton(onClick = { vm.startOutlookAuth() }, enabled = !busy) { Text("Connecter OAuth") }
            }
            challenge?.let { ch ->
                Card(Modifier.fillMaxWidth().padding(vertical = 8.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Validation Outlook requise :", style = MaterialTheme.typography.titleSmall)
                        Text("1. Ouvre ${ch.verificationUri}\n2. Entre le code : ${ch.userCode}")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { vm.copyText(ctx, "Code Outlook", ch.userCode); vm.openUrl(ctx, ch.verificationUri) }) { Text("Copier & Ouvrir") }
                            Button(onClick = { vm.completeOutlookAuth() }) { Text("J'ai validé") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(drafts, key = { it.messageId }) { m ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("[${m.category}] ${m.entreprise.ifBlank { m.sender }}", style = MaterialTheme.typography.titleSmall)
                            Text(m.subject, style = MaterialTheme.typography.bodySmall)
                            Text("Résumé : ${m.summary}", style = MaterialTheme.typography.bodyMedium)
                            Text("Conseil : ${m.tacticalAdvice}", style = MaterialTheme.typography.labelMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedButton(onClick = { vm.copyText(ctx, "Réponse directe", m.draftDirect) }) { Text("Opt 1") }
                                OutlinedButton(onClick = { vm.copyText(ctx, "Négo", m.draftNegotiation) }) { Text("Négo") }
                                OutlinedButton(onClick = { vm.copyText(ctx, "Technique", m.draftTechnical) }) { Text("Tech") }
                                TextButton(onClick = { vm.archiveMailDraft(m.messageId) }) { Text("Archiver") }
                            }
                        }
                    }
                }
            }
        }
    }
}
