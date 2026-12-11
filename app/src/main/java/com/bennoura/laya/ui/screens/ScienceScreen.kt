package com.bennoura.laya.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bennoura.laya.R
import com.bennoura.laya.skills.science.SciencePipelineEngine
import com.bennoura.laya.skills.science.ScienceDeliverableType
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
    var expertDebateEnabled by remember { mutableStateOf(false) }

    val multiFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.addScienceFiles(uris)
    }

    Column(Modifier.fillMaxSize().padding(10.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TelemetryBar(vm)

        CockpitCard {
            Text(stringResource(R.string.science_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.science_subtitle), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(stringResource(R.string.science_exports), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.science_query_label)) },
                singleLine = true
            )
        }

        CockpitCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.science_files, localFiles.size), style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (localFiles.isNotEmpty()) TextButton(onClick = { vm.clearScienceFiles() }) { Text(stringResource(R.string.science_clear)) }
                    OutlinedButton(onClick = { multiFilePicker.launch(arrayOf("*/*")) }) {
                        Icon(Icons.Default.AttachFile, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.science_select))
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
                            trailingIcon = { Icon(Icons.Default.Close, stringResource(R.string.science_clear), Modifier.size(14.dp)) }
                        )
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.science_sources, selectedSources.size), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = {
                    selectedSources = if (selectedSources.size == SciencePipelineEngine.ALL_SOURCES.size) emptySet()
                    else SciencePipelineEngine.ALL_SOURCES.toSet()
                }) {
                    Text(if (selectedSources.size == SciencePipelineEngine.ALL_SOURCES.size) stringResource(R.string.science_sources_none) else stringResource(R.string.science_sources_all))
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(SciencePipelineEngine.ALL_SOURCES) { src ->
                    val sel = src in selectedSources
                    FilterChip(selected = sel, onClick = { selectedSources = if (sel) selectedSources - src else selectedSources + src }, label = { Text(src) })
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.science_deliverables, selectedDeliverables.size), style = MaterialTheme.typography.labelMedium)
                TextButton(onClick = {
                    selectedDeliverables = if (selectedDeliverables.size == SciencePipelineEngine.ALL_DELIVERABLES.size) setOf("Synthese_Scientifique")
                    else SciencePipelineEngine.ALL_DELIVERABLES.toSet()
                }) {
                    Text(if (selectedDeliverables.size == SciencePipelineEngine.ALL_DELIVERABLES.size) stringResource(R.string.science_deliverables_one) else stringResource(R.string.science_deliverables_all))
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                items(SciencePipelineEngine.ALL_DELIVERABLES) { t ->
                    val sel = t in selectedDeliverables
                    FilterChip(selected = sel, onClick = { selectedDeliverables = if (sel && selectedDeliverables.size > 1) selectedDeliverables - t else selectedDeliverables + t }, label = { Text(ScienceDeliverableType.fromId(t).label) })
                }
            }

            FilterChip(
                selected = expertDebateEnabled,
                onClick = { expertDebateEnabled = !expertDebateEnabled },
                label = { Text("Débat Collège d'Experts (Multi-clés)") },
                modifier = Modifier.padding(vertical = 2.dp)
            )

            Button(
                onClick = { vm.runMultiScienceResearch(query, selectedDeliverables.toList(), selectedSources.toList(), expertDebateEnabled) },
                enabled = !busy && (query.isNotBlank() || localFiles.isNotEmpty()),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(R.string.science_generate, selectedDeliverables.size, selectedSources.size, localFiles.size))
            }

            prog?.let { Text(it, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp)) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
        }

        HorizontalDivider()
        Text(stringResource(R.string.science_reports, reports.size), style = MaterialTheme.typography.titleMedium)
        reports.forEach { rep ->
            CockpitCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("${rep.query} (${rep.docCount} docs)", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.deleteScienceReport(rep) }) { Icon(Icons.Default.Delete, stringResource(R.string.science_delete)) }
                }
                Text(rep.preview, style = MaterialTheme.typography.bodySmall, maxLines = 3)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    rep.pdfPath?.let { p -> Button(onClick = { vm.openFile(ctx, p, "application/pdf") }) { Text(stringResource(R.string.science_open_pdf)) } }
                    OutlinedButton(onClick = { vm.openFile(ctx, rep.markdownPath, "text/markdown") }) { Text(stringResource(R.string.science_markdown)) }
                }
            }
        }
    }
}
