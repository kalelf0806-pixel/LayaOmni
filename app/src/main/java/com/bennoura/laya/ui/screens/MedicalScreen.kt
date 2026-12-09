package com.bennoura.laya.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.bennoura.laya.R
import com.bennoura.laya.skills.science.AkinatorAnswer
import com.bennoura.laya.ui.LayaViewModel

private fun medMdStyled(raw: String): AnnotatedString = buildAnnotatedString {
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
fun MedicalScreen(vm: LayaViewModel) {
    val medResults by vm.medicalSearchResults.collectAsState()
    val selectedMed by vm.selectedMedicalRecord.collectAsState()
    val akinator by vm.akinatorSession.collectAsState()
    val medAiText by vm.medicalAiExplanation.collectAsState()
    val busy by vm.busy.collectAsState()
    val prog by vm.progressText.collectAsState()
    val ctx = LocalContext.current

    var medMode by remember { mutableIntStateOf(0) }
    var medicalQuery by remember { mutableStateOf("") }

    Column(Modifier.fillMaxSize().padding(10.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TelemetryBar(vm)

        CockpitCard {
            Text(stringResource(R.string.medical_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.medical_subtitle), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                FilterChip(medMode == 0, { medMode = 0 }, label = { Text(stringResource(R.string.medical_mode_disease)) })
                FilterChip(medMode == 1, { medMode = 1 }, label = { Text(stringResource(R.string.medical_mode_akinator)) })
            }
            OutlinedTextField(
                value = medicalQuery,
                onValueChange = { medicalQuery = it },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                label = {
                    Text(
                        if (medMode == 0) stringResource(R.string.medical_query_disease_label)
                        else stringResource(R.string.medical_query_symptoms_label)
                    )
                },
                singleLine = true
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                if (medMode == 0) {
                    Button(onClick = { vm.searchMedicalByDisease(medicalQuery) }, enabled = !busy && medicalQuery.isNotBlank()) {
                        Text(stringResource(R.string.medical_search))
                    }
                } else {
                    Button(onClick = { vm.startMedicalAkinator(medicalQuery) }, enabled = !busy && medicalQuery.isNotBlank()) {
                        Text(stringResource(R.string.medical_start))
                    }
                    if (akinator != null) {
                        OutlinedButton(onClick = { vm.resetMedicalAkinator() }) { Text(stringResource(R.string.medical_reset)) }
                    }
                }
            }
            prog?.let { Text(it, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 2.dp)) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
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
                CockpitCard(containerColor = MaterialTheme.colorScheme.secondaryContainer) {
                    val q = sess.currentQuestion
                    if (q != null && !sess.finished) {
                        Text(stringResource(R.string.medical_question, sess.history.size + 1), style = MaterialTheme.typography.labelLarge)
                        Text(q.prompt, style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = { vm.answerMedicalAkinator(AkinatorAnswer.YES) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.medical_yes)) }
                            OutlinedButton(onClick = { vm.answerMedicalAkinator(AkinatorAnswer.NO) }, modifier = Modifier.weight(1f)) { Text(stringResource(R.string.medical_no)) }
                            TextButton(onClick = { vm.answerMedicalAkinator(AkinatorAnswer.UNKNOWN) }) { Text(stringResource(R.string.medical_unknown)) }
                        }
                    } else {
                        Text(stringResource(R.string.medical_finished, sess.history.size), style = MaterialTheme.typography.labelLarge)
                    }

                    if (sess.history.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(sess.history) { turn ->
                                AssistChip(onClick = {}, label = { Text("${turn.answer.label}: ${turn.question.take(18)}") })
                            }
                        }
                    }

                    HorizontalDivider()
                    Text(stringResource(R.string.medical_hypotheses), style = MaterialTheme.typography.labelLarge)
                    sess.topResults.forEachIndexed { idx, cand ->
                        CockpitCard(modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("${idx + 1}. ${cand.record.nom}", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                Text("${cand.confidencePct}%", style = MaterialTheme.typography.labelLarge)
                            }
                            LinearProgressIndicator(progress = { cand.confidencePct / 100f }, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
                            if (cand.record.nature.isNotBlank()) Text("${cand.record.nature} ${if (cand.record.cim10.isNotBlank()) "• ${cand.record.cim10}" else ""}", style = MaterialTheme.typography.labelSmall)
                            cand.matchedClues.take(2).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = { vm.selectMedicalRecord(cand.record) }) { Text(stringResource(R.string.medical_record)) }
                                TextButton(onClick = { vm.selectMedicalRecord(cand.record); vm.explainMedicalRecord(cand.record, sess.initialQuery) }, enabled = !busy) { Text(stringResource(R.string.medical_explain)) }
                                TextButton(onClick = { vm.exportMedicalPdf(ctx, cand.record.nom, cand.record, sess) }, enabled = !busy) { Text(stringResource(R.string.medical_pdf)) }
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
                        Text(stringResource(R.string.medical_export_session))
                    }
                }
            }
        }

        selectedMed?.let { rec ->
            CockpitCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(rec.nom, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.selectMedicalRecord(null) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, stringResource(R.string.assistant_edit_cancel), Modifier.size(16.dp)) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { vm.explainMedicalRecord(rec, medicalQuery) }, enabled = !busy) { Text(stringResource(R.string.medical_explain_btn)) }
                    OutlinedButton(onClick = { vm.exportMedicalPdf(ctx, rec.nom, rec, if (medMode == 1) akinator else null) }, enabled = !busy) {
                        Icon(Icons.Default.PictureAsPdf, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.medical_export_pdf))
                    }
                }
                medAiText?.let { aiTxt ->
                    CockpitCard(containerColor = MaterialTheme.colorScheme.tertiaryContainer) {
                        SelectionContainer {
                            Text(medMdStyled(aiTxt), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer {
                        Text(medMdStyled(rec.toDetailedMarkdown()), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
