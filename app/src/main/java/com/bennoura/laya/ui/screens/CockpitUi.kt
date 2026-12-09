package com.bennoura.laya.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bennoura.laya.R
import com.bennoura.laya.core.agent.CapitalizationCandidate
import com.bennoura.laya.core.agent.CognitiveEvent
import com.bennoura.laya.core.agent.CognitivePhase
import com.bennoura.laya.core.agent.CognitiveStep
import com.bennoura.laya.core.agent.StepState
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.skills.core.StagedSkill
import com.bennoura.laya.ui.LayaViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ---------------------------------------------------------------------------
// Markdown léger (titres / gras) et découpage des blocs de code.
// Déplacés ici depuis AssistantScreen pour être partagés, sans doublon.
// ---------------------------------------------------------------------------

fun chatMdStyled(raw: String): AnnotatedString = buildAnnotatedString {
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

sealed interface MsgPart {
    data class Plain(val text: String) : MsgPart
    data class Code(val lang: String, val code: String) : MsgPart
}

fun splitMessageParts(raw: String): List<MsgPart> {
    val parts = mutableListOf<MsgPart>()
    val fence = "```"
    var idx = 0
    while (idx < raw.length) {
        val start = raw.indexOf(fence, idx)
        if (start < 0) {
            val rest = raw.substring(idx).trim()
            if (rest.isNotEmpty()) parts += MsgPart.Plain(rest)
            break
        }
        if (start > idx) {
            val before = raw.substring(idx, start).trim()
            if (before.isNotEmpty()) parts += MsgPart.Plain(before)
        }
        val end = raw.indexOf(fence, start + 3)
        if (end < 0) {
            val rest = raw.substring(start + 3).trim()
            if (rest.isNotEmpty()) parts += MsgPart.Plain(rest)
            break
        }
        val block = raw.substring(start + 3, end)
        val nl = block.indexOf('\n')
        val lang = if (nl >= 0) block.substring(0, nl).trim().ifBlank { "Code" } else "Code"
        val code = if (nl >= 0) block.substring(nl + 1).trimEnd() else block
        parts += MsgPart.Code(lang, code)
        idx = end + 3
    }
    return parts
}

// ---------------------------------------------------------------------------
// Carte et badge partagés — tout passe par MaterialTheme.colorScheme.
// ---------------------------------------------------------------------------

enum class CockpitTone { OK, WARN, ERROR, INFO, IDLE }

@Composable
fun CockpitCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        content = { Column(Modifier.padding(12.dp), content = content) }
    )
}

@Composable
fun StatusBadge(text: String, tone: CockpitTone, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val (bg, fg) = when (tone) {
        CockpitTone.OK -> scheme.tertiaryContainer to scheme.onTertiaryContainer
        CockpitTone.WARN -> scheme.secondaryContainer to scheme.onSecondaryContainer
        CockpitTone.ERROR -> scheme.errorContainer to scheme.onErrorContainer
        CockpitTone.INFO -> scheme.primaryContainer to scheme.onPrimaryContainer
        CockpitTone.IDLE -> scheme.surfaceVariant to scheme.onSurfaceVariant
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = bg,
        contentColor = fg
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    }
}

// ---------------------------------------------------------------------------
// Barre de télémétrie : RAM, thermique, mode Cloud/Local, capteurs RobotBody.
// ---------------------------------------------------------------------------

@Composable
private fun SensorChip(icon: ImageVector, label: String, available: Boolean) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (available) scheme.tertiaryContainer else scheme.surfaceVariant,
        contentColor = if (available) scheme.onTertiaryContainer else scheme.onSurfaceVariant
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text(label, style = MaterialTheme.typography.labelSmall)
            Spacer(Modifier.width(4.dp))
            Text(
                stringResource(if (available) R.string.cockpit_available else R.string.cockpit_unavailable),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun TelemetryBar(vm: LayaViewModel, modifier: Modifier = Modifier) {
    val hw by vm.hwReport.collectAsState()
    val execMode by vm.execMode.collectAsState()
    val robot by vm.robotStatus.collectAsState()
    CockpitCard(
        modifier = modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.primaryContainer
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusBadge(
                "${stringResource(R.string.cockpit_telemetry_ram)} ${hw.availRamMb} Mo",
                CockpitTone.INFO
            )
            StatusBadge(hw.thermalStatusLabel, CockpitTone.IDLE)
            StatusBadge(
                "${stringResource(R.string.cockpit_telemetry_mode)} : " +
                    stringResource(if (execMode == ExecutionMode.LOCAL_ONLY) R.string.cockpit_mode_local else R.string.cockpit_mode_cloud),
                if (execMode == ExecutionMode.LOCAL_ONLY) CockpitTone.OK else CockpitTone.INFO
            )
            SensorChip(Icons.Default.Visibility, stringResource(R.string.cockpit_sensor_vision), robot.visionAvailable)
            SensorChip(Icons.Default.Mic, stringResource(R.string.cockpit_sensor_audio), robot.audioAvailable)
            SensorChip(Icons.Default.VolumeUp, stringResource(R.string.cockpit_sensor_speech), robot.speechAvailable)
            SensorChip(Icons.Default.DirectionsWalk, stringResource(R.string.cockpit_sensor_mobility), robot.mobilityAvailable)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "${hw.modelName} • ${hw.capacity.maxTokens} tok • ${hw.capacity.maxImages} img",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer
        )
    }
}

// ---------------------------------------------------------------------------
// Carte de réflexion : étapes cognitives dépliables + événements récents.
// ---------------------------------------------------------------------------

@Composable
fun phaseLabel(phase: CognitivePhase): String = stringResource(
    when (phase) {
        CognitivePhase.PERCEPTION -> R.string.cockpit_phase_perception
        CognitivePhase.DECISION -> R.string.cockpit_phase_decision
        CognitivePhase.ACTION -> R.string.cockpit_phase_action
        CognitivePhase.OBSERVATION -> R.string.cockpit_phase_observation
        CognitivePhase.CORRECTION -> R.string.cockpit_phase_correction
        CognitivePhase.MEMORY -> R.string.cockpit_phase_memory
        CognitivePhase.CAPITALIZATION -> R.string.cockpit_phase_capitalization
    }
)

@Composable
private fun stepStateBadge(state: StepState) {
    when (state) {
        StepState.RUNNING -> StatusBadge(stringResource(R.string.cockpit_state_running), CockpitTone.INFO)
        StepState.DONE -> StatusBadge(stringResource(R.string.cockpit_state_done), CockpitTone.OK)
        StepState.FAILED -> StatusBadge(stringResource(R.string.cockpit_state_failed), CockpitTone.ERROR)
        StepState.SKIPPED -> StatusBadge(stringResource(R.string.cockpit_state_skipped), CockpitTone.IDLE)
    }
}

@Composable
private fun CognitiveStepRow(step: CognitiveStep) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        when (step.state) {
            StepState.RUNNING -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            StepState.DONE -> Icon(Icons.Default.CheckCircle, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.tertiary)
            StepState.FAILED -> Icon(Icons.Default.Error, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
            StepState.SKIPPED -> Icon(Icons.Default.SkipNext, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                "${phaseLabel(step.phase)} — ${step.label}",
                style = MaterialTheme.typography.labelLarge
            )
            if (step.detail.isNotBlank()) {
                Text(
                    step.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        stepStateBadge(step.state)
    }
}

@Composable
private fun CognitiveEventRow(event: CognitiveEvent) {
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Info, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(6.dp))
        Text(
            timeFmt.format(Date(event.timestampMs)),
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.width(6.dp))
        Text(
            "${phaseLabel(event.phase)} • ${event.summary}",
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
fun ThinkingCard(vm: LayaViewModel, modifier: Modifier = Modifier) {
    val steps by vm.cognitiveSteps.collectAsState()
    val events by vm.cognitiveEvents.collectAsState()
    var expanded by remember { mutableStateOf(false) }
    val running = steps.any { it.state == StepState.RUNNING }
    CockpitCard(modifier = modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                Icon(
                    Icons.Default.Psychology,
                    null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.cockpit_thinking_title), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.width(8.dp))
                if (running) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            }
            IconButton(onClick = { expanded = !expanded }, modifier = Modifier.size(32.dp)) {
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    null,
                    Modifier.size(20.dp)
                )
            }
        }
        if (steps.isEmpty() && events.isEmpty()) {
            Text(
                stringResource(R.string.cockpit_thinking_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (expanded) {
            steps.forEach { CognitiveStepRow(it) }
        } else {
            steps.takeLast(3).forEach { CognitiveStepRow(it) }
        }
        if (expanded) {
            if (events.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    stringResource(R.string.cockpit_thinking_events),
                    style = MaterialTheme.typography.labelLarge
                )
                events.takeLast(5).reversed().forEach { CognitiveEventRow(it) }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Carte d'approbation staging : manifeste + aperçu SKILL.md + actions.
// ---------------------------------------------------------------------------

@Composable
fun StagingApprovalCard(staged: StagedSkill, vm: LayaViewModel, modifier: Modifier = Modifier) {
    val m = staged.manifest
    var showPreview by remember { mutableStateOf(false) }
    CockpitCard(modifier = modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(m.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            StatusBadge(
                m.status.name,
                when (m.status.name) {
                    "APPROVED" -> CockpitTone.OK
                    "VALIDATION_FAILED", "REJECTED", "QUARANTINED" -> CockpitTone.ERROR
                    else -> CockpitTone.WARN
                }
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            "[${m.kind.name}] • v${m.version} • ${m.domain}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (m.description.isNotBlank()) {
            Text(m.description, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (m.validationErrors.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Warning, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(4.dp))
                Text(
                    "${stringResource(R.string.cockpit_staging_errors)} : ${m.validationErrors.joinToString("; ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
        if (staged.skillMarkdown.isNotBlank()) {
            TextButton(
                onClick = { showPreview = !showPreview },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 0.dp, vertical = 0.dp)
            ) {
                Text(
                    stringResource(R.string.cockpit_staging_preview),
                    style = MaterialTheme.typography.labelMedium
                )
            }
            if (showPreview) {
                Text(
                    staged.skillMarkdown.take(600),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            val rejectReason = stringResource(R.string.cockpit_staging_reject_reason)
            Button(
                onClick = { vm.approveStagedSkill(m.id) },
                enabled = m.status.name != "APPROVED"
            ) { Text(stringResource(R.string.cockpit_staging_approve)) }
            OutlinedButton(onClick = { vm.rejectStagedSkill(m.id, rejectReason) }) {
                Text(stringResource(R.string.cockpit_staging_reject))
            }
            IconButton(onClick = { vm.deleteStagedSkill(m.id) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Default.Delete, stringResource(R.string.cockpit_staging_delete), Modifier.size(18.dp))
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Carte de capitalisation : réussite multi-étapes candidate au staging.
// ---------------------------------------------------------------------------

@Composable
fun CapitalizationCard(candidate: CapitalizationCandidate, vm: LayaViewModel, modifier: Modifier = Modifier) {
    CockpitCard(
        modifier = modifier.fillMaxWidth(),
        containerColor = MaterialTheme.colorScheme.tertiaryContainer
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.cockpit_capitalization_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = { vm.dismissCapitalization(candidate.id) }, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Default.Close, stringResource(R.string.cockpit_capitalization_dismiss), Modifier.size(16.dp))
            }
        }
        Text(candidate.title, style = MaterialTheme.typography.titleSmall)
        if (candidate.description.isNotBlank()) {
            Text(candidate.description, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (candidate.steps.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(stringResource(R.string.cockpit_capitalization_steps), style = MaterialTheme.typography.labelMedium)
            candidate.steps.forEachIndexed { idx, step ->
                Text("${idx + 1}. $step", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (candidate.sourceQuery.isNotBlank()) {
            Text(
                "${stringResource(R.string.cockpit_capitalization_source)} : ${candidate.sourceQuery}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
            Button(onClick = { vm.approveCapitalization(candidate.id) }) {
                Text(stringResource(R.string.cockpit_capitalization_approve))
            }
            OutlinedButton(onClick = { vm.dismissCapitalization(candidate.id) }) {
                Text(stringResource(R.string.cockpit_capitalization_dismiss))
            }
        }
    }
}

@Composable
fun CompactThinkingChip(steps: List<CognitiveStep>) {
    if (steps.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }, contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)) {
        Text(if (open) "▾ Masquer réflexion (${steps.size})" else "▸ Réflexion du cerveau (${steps.size})", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
    }
    if (open) { Column(Modifier.padding(start = 6.dp, bottom = 4.dp)) { steps.forEach { CognitiveStepRow(it) } } }
}

fun extractArtifactBlock(text: String): Pair<String, String>? {
    val anyChar = "[" + "\\s" + "\\S" + "]"
    val rx = Regex("```(html|svg)\\s*\\n(" + anyChar + "*?)\\n```", RegexOption.IGNORE_CASE)
    val m = rx.find(text) ?: return null
    val lang = m.groupValues[1].lowercase()
    val body = m.groupValues[2].trim()
    return if (body.isNotBlank()) lang to body else null
}

@Composable
fun ArtifactCanvasCard(lang: String, code: String) {
    var open by remember { mutableStateOf(true) }
    TextButton(
        onClick = { open = !open },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 0.dp)
    ) {
        Text(
            if (open) "▾ Masquer Canvas (${lang.uppercase()})" else "▸ Ouvrir Canvas (${lang.uppercase()})",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.secondary
        )
    }
    if (open) {
        val htmlDoc = if (lang == "svg") "<!doctype html><html><body style='margin:0;background:#000;display:flex;justify-content:center;align-items:center;'>$code</body></html>" else code
        androidx.compose.ui.viewinterop.AndroidView(
            factory = { ctx ->
                android.webkit.WebView(ctx).apply {
                    settings.javaScriptEnabled = (lang == "html")
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    settings.blockNetworkLoads = true
                    setBackgroundColor(android.graphics.Color.BLACK)
                    loadDataWithBaseURL(null, htmlDoc, "text/html", "UTF-8", null)
                }
            },
            update = { it.loadDataWithBaseURL(null, htmlDoc, "text/html", "UTF-8", null) },
            modifier = Modifier.fillMaxWidth().height(260.dp).padding(vertical = 4.dp)
        )
    }
}
