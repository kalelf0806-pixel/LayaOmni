package com.bennoura.laya.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.bennoura.laya.R
import com.bennoura.laya.core.agent.CognitivePhase
import com.bennoura.laya.core.agent.CognitiveStep
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.ui.LayaViewModel
import kotlinx.coroutines.launch

/** Pipeline compact d'une bulle (2026-12-10) : infos importantes
 *  uniquement — phase • détail — avec le modèle qui a répondu.
 *  Une seule ligne par étape, séparées par « → ». */
@Composable
private fun formatPipeline(steps: List<CognitiveStep>): String {
    // Boucle for (pas de lambda) : phaseLabel() est @Composable et ne peut
    // pas être appelé dans le lambda de joinToString/map.
    val sb = StringBuilder()
    for (step in steps) {
        if (sb.isNotEmpty()) sb.append(" → ")
        val info = if (step.phase == CognitivePhase.PERCEPTION) step.label
            else step.detail.ifBlank { step.label }
        sb.append(phaseLabel(step.phase)).append(" • ").append(info.take(60))
    }
    return sb.toString().take(240)
}

@Suppress("DEPRECATION")
@Composable
fun AssistantScreen(vm: LayaViewModel) {
    val clipboardManager = LocalClipboardManager.current
    val chat by vm.chat.collectAsState()
    val savedChats by vm.savedChats.collectAsState()
    val memEnabled by vm.memoryEnabled.collectAsState()
    val memTraces by vm.memoryTraces.collectAsState()
    val allSkills by vm.allSkills.collectAsState()
    val stagedSkills by vm.stagedSkills.collectAsState()
    val folderStats by vm.folderStats.collectAsState()
    val busy by vm.busy.collectAsState()
    val prog by vm.progressText.collectAsState()
    val execMode by vm.execMode.collectAsState()
    val webSearch by vm.webSearchEnabled.collectAsState()
    val atts by vm.pendingAttachments.collectAsState()
    val activeSkill by vm.activeSkill.collectAsState()
    val skillFunnel by vm.skillFunnel.collectAsState()
    val recVoice by vm.isRecordingVoice.collectAsState()
    val isDictating by vm.isDictating.collectAsState()
    val localHandsFree by vm.isLocalHandsFreeVoice.collectAsState()
    val isLive by vm.isLive.collectAsState()
    val liveStatus by vm.liveStatus.collectAsState()
    val capitalizationCandidates by vm.capitalizationCandidates.collectAsState()
    val ctx = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val funnelListState = rememberLazyListState()

    var input by remember { mutableStateOf("") }
    var showSaved by remember { mutableStateOf(false) }
    var showMemory by remember { mutableStateOf(false) }
    var showToolsModal by remember { mutableStateOf(false) }
    var editingIdx by remember { mutableStateOf<Int?>(null) }
    var editingText by remember { mutableStateOf("") }
    var editingTraceId by remember { mutableStateOf<Long?>(null) }
    var editingTraceText by remember { mutableStateOf("") }

    val attachPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.attachUris(uris)
    }
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        vm.onCameraPhotoCaptured(ok)
    }
    val cameraPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.createCameraTempUri(ctx)?.let { cameraLauncher.launch(it) }
    }
    val micPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.toggleVoicePushToTalk()
    }
    // Dictée : son propre lanceur — à l'octroi, il reprend la DICTÉE
    // (l'ancien lanceur partagé `micPerm` relançait « Parler »).
    val dictationPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.toggleVoiceDictation { recognized -> input = if (input.isBlank()) recognized else "$input $recognized" }
    }
    val livePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startLive()
    }
    val localVoicePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startLocalHandsFreeVoice()
    }

    LaunchedEffect(chat.size) {
        if (chat.isNotEmpty()) listState.scrollToItem(chat.lastIndex)
    }
    LaunchedEffect(skillFunnel) {
        if (skillFunnel != null) funnelListState.scrollToItem(0)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier.fillMaxWidth().height(34.dp)
        ) {
            SegmentedButton(
                selected = execMode == ExecutionMode.CLOUD_AUTO,
                onClick = { vm.toggleExecutionMode(ExecutionMode.CLOUD_AUTO) },
                shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
            ) {
                Text(stringResource(R.string.cockpit_mode_cloud), fontSize = 11.sp)
            }
            SegmentedButton(
                selected = execMode == ExecutionMode.LOCAL_ONLY,
                onClick = { vm.toggleExecutionMode(ExecutionMode.LOCAL_ONLY) },
                shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
            ) {
                Text(stringResource(R.string.cockpit_mode_local), fontSize = 11.sp)
            }
        }
        Spacer(Modifier.height(4.dp))
        TelemetryBar(vm)

        capitalizationCandidates.forEach { candidate ->
            Spacer(Modifier.height(6.dp))
            CapitalizationCard(candidate, vm)
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(end = 16.dp),
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
        ) {
            item { FilterChip(selected = webSearch, onClick = { vm.toggleWebSearch() }, label = { Text(stringResource(R.string.assistant_web)) }) }
            item { AssistChip(onClick = { editingIdx = null; vm.newConversation() }, label = { Text("+ ${stringResource(R.string.assistant_new)}") }) }
            item { AssistChip(onClick = { showToolsModal = true }, label = { Text(stringResource(R.string.assistant_tools, allSkills.size)) }) }
            item { FilterChip(selected = memEnabled, onClick = { vm.toggleMemoryEnabled() }, label = { Text(stringResource(R.string.assistant_memory)) }) }
            item { AssistChip(onClick = { vm.memorizeCurrentChat() }, enabled = !busy && chat.isNotEmpty(), label = { Text(stringResource(R.string.assistant_memorize)) }) }
            item { AssistChip(onClick = { vm.refreshMemoryTraces(); showMemory = true }, label = { Text(stringResource(R.string.assistant_traces, memTraces.size)) }) }
            item { AssistChip(onClick = { vm.saveConversationToDb() }, label = { Text(stringResource(R.string.assistant_save_db)) }) }
            item { AssistChip(onClick = { showSaved = true }, label = { Text(stringResource(R.string.assistant_archives, savedChats.size)) }) }
            item {
                FilterChip(
                    selected = recVoice,
                    onClick = {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.toggleVoicePushToTalk()
                        else micPerm.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    leadingIcon = { Icon(Icons.Default.Mic, null, Modifier.size(16.dp)) },
                    label = { Text(if (recVoice) stringResource(R.string.assistant_speak_send) else stringResource(R.string.assistant_speak)) }
                )
            }
        }

        // Statut Live visible : la raison d'un échec ne doit plus être invisible.
        if (liveStatus.isNotBlank()) {
            Text(liveStatus, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(top = 2.dp))
        }

        activeSkill?.let { sk ->
            CockpitCard(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                containerColor = MaterialTheme.colorScheme.tertiaryContainer
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(R.string.assistant_active_skill, sk.name), style = MaterialTheme.typography.labelLarge)
                        Text(stringResource(R.string.assistant_active_skill_hint), style = MaterialTheme.typography.labelSmall)
                    }
                    FilledTonalButton(
                        onClick = { vm.exitActiveSkill() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Default.Close, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.assistant_quit))
                    }
                }
            }
        }

        prog?.let { Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp)) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 3.dp))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(chat) { index, item ->
                    CockpitCard(
                        containerColor = if (item.isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        // Pipeline du tour, en très petits caractères :
                        // infos importantes + modèle, en haut de la bulle.
                        if (!item.isUser) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (item.pipelineSteps.isNotEmpty()) {
                                    Text(
                                        text = formatPipeline(item.pipelineSteps),
                                        fontSize = 9.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                } else {
                                    Spacer(Modifier.weight(1f))
                                }
                                IconButton(
                                    onClick = { clipboardManager.setText(AnnotatedString(item.body)) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        Icons.Default.ContentCopy,
                                        "Copier toute la réponse",
                                        Modifier.size(15.dp),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(item.title, style = MaterialTheme.typography.labelLarge)
                            if (item.isUser && !busy) {
                                if (editingIdx == index) {
                                    Row {
                                        IconButton(onClick = {
                                            val txt = editingText
                                            editingIdx = null
                                            vm.editMessageAndRegenerate(index, txt)
                                        }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Check, stringResource(R.string.assistant_edit_validate), Modifier.size(18.dp)) }
                                        IconButton(onClick = { editingIdx = null }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, stringResource(R.string.assistant_edit_cancel), Modifier.size(18.dp)) }
                                    }
                                } else {
                                    IconButton(onClick = { editingIdx = index; editingText = item.body }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Edit, stringResource(R.string.assistant_memory_edit), Modifier.size(16.dp))
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))

                        if (editingIdx == index) {
                            OutlinedTextField(editingText, { editingText = it }, Modifier.fillMaxWidth(), maxLines = 4)
                        } else {
                            item.webContext?.let { webCtx ->
                                var showWeb by remember { mutableStateOf(false) }
                                TextButton(
                                    onClick = { showWeb = !showWeb },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                ) {
                                    Text(
                                        if (showWeb) stringResource(R.string.assistant_web_sources_hide) else stringResource(R.string.assistant_web_sources_show),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                if (showWeb) {
                                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                        SelectionContainer {
                                            Text(webCtx, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(8.dp))
                                        }
                                    }
                                }
                            }
                            item.filePathToOpen?.let { fp ->
                                OutlinedButton(
                                    onClick = { vm.openFile(ctx, fp, if (fp.endsWith(".pdf", true)) "application/pdf" else "*/*") },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                ) { Text(stringResource(R.string.assistant_open_file)) }
                            }
                            item.audioPath?.let { audPath ->
                                OutlinedButton(
                                    onClick = { vm.openFile(ctx, audPath, "audio/*") },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                ) { Text(stringResource(R.string.assistant_open_audio)) }
                            }
                            val parts = remember(item.body) { splitMessageParts(item.body) }
                            parts.forEach { part ->
                                when (part) {
                                    is MsgPart.Plain -> MarkdownMessageContent(
                                        markdown = part.text,
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                        textStyle = MaterialTheme.typography.bodyMedium
                                    )
                                    is MsgPart.Code -> {
                                        if (part.lang.equals("mermaid", ignoreCase = true)) {
                                            MarkdownMermaidDiagram(part.code)
                                        } else {
                                            var collapsed by remember { mutableStateOf(false) }
                                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                                Row(
                                                    Modifier.fillMaxWidth(),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(part.lang.ifBlank { "Code" }.uppercase(), style = MaterialTheme.typography.labelMedium)
                                                    Row {
                                                        IconButton(onClick = { vm.saveCodeBlock(part.lang, part.code) }, modifier = Modifier.size(32.dp)) {
                                                            Icon(Icons.Default.Download, stringResource(R.string.assistant_code_save), Modifier.size(18.dp))
                                                        }
                                                        IconButton(onClick = { collapsed = !collapsed }, modifier = Modifier.size(32.dp)) {
                                                            Icon(if (collapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp, null, Modifier.size(18.dp))
                                                        }
                                                    }
                                                }
                                                if (!collapsed) MarkdownCodeCard(part.lang, part.code)
                                            }
                                        }
                                    }
                                }
                            }
                            // Lecture à voix haute (façon Gemini) : petit logo
                            // en fin de réponse, lit le texte de CETTE bulle.
                            if (!item.isUser) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                    IconButton(onClick = { vm.speakText(item.body) }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.assistant_read), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (listState.canScrollForward && chat.isNotEmpty()) {
                SmallFloatingActionButton(
                    onClick = { scope.launch { listState.animateScrollToItem(chat.lastIndex) } },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                ) { Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.assistant_scroll_bottom)) }
            }
        }

        if (stagedSkills.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                stagedSkills.take(2).forEach { staged -> StagingApprovalCard(staged, vm) }
            }
        }

        skillFunnel?.let { funnel ->
            val selectedMap = remember(funnel) { mutableStateMapOf<String, List<String>>() }
            val customNotes = remember(funnel) { mutableStateMapOf<String, String>() }
            val unansweredCount = funnel.questions.count { q ->
                selectedMap[q.id].isNullOrEmpty() && customNotes[q.id]?.trim().isNullOrEmpty()
            }
            CockpitCard(
                modifier = Modifier.fillMaxWidth().heightIn(max = 330.dp).padding(vertical = 4.dp),
                containerColor = MaterialTheme.colorScheme.secondaryContainer
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.assistant_funnel_title, funnel.questions.size), style = MaterialTheme.typography.labelLarge)
                    Row {
                        TextButton(onClick = { vm.forceResolveFunnelNow() }, enabled = !busy, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                            Text(stringResource(R.string.assistant_funnel_launch), style = MaterialTheme.typography.labelSmall)
                        }
                        IconButton(onClick = { vm.cancelSkillFunnel() }, modifier = Modifier.size(24.dp)) { Icon(Icons.Default.Close, stringResource(R.string.assistant_edit_cancel), Modifier.size(16.dp)) }
                    }
                }
                LazyColumn(state = funnelListState, modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    itemsIndexed(funnel.questions, key = { _, q -> q.id }) { idx, q ->
                        val isMissing = selectedMap[q.id].isNullOrEmpty() && customNotes[q.id]?.trim().isNullOrEmpty()
                        Column {
                            Text(
                                "${idx + 1}. [${q.level}${if (q.allowMultiple) " • QCM" else ""}] ${q.question}${if (isMissing) " *" else ""}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = if (isMissing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            q.options.forEach { opt ->
                                val curList = selectedMap[q.id].orEmpty()
                                val chosen = opt.id in curList
                                val toggleOpt = {
                                    selectedMap[q.id] = if (q.allowMultiple) {
                                        if (chosen) curList - opt.id else curList + opt.id
                                    } else {
                                        if (chosen) emptyList() else listOf(opt.id)
                                    }
                                }
                                Row(
                                    Modifier.fillMaxWidth().clickable { toggleOpt() }.padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (q.allowMultiple) Checkbox(checked = chosen, onCheckedChange = { toggleOpt() }, modifier = Modifier.size(28.dp))
                                    else RadioButton(selected = chosen, onClick = { toggleOpt() }, modifier = Modifier.size(28.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(opt.label.ifBlank { opt.id }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                }
                            }
                            OutlinedTextField(
                                value = customNotes[q.id].orEmpty(),
                                onValueChange = { customNotes[q.id] = it },
                                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                placeholder = { Text(stringResource(R.string.assistant_funnel_free_note), style = MaterialTheme.typography.labelSmall) },
                                singleLine = true
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = {
                        val summary = funnel.questions.joinToString("\n") { q ->
                            val picks = selectedMap[q.id].orEmpty().mapNotNull { selId ->
                                q.options.firstOrNull { o -> o.id == selId }?.let { o -> o.label.ifBlank { o.id } }
                            }.joinToString(", ")
                            val note = customNotes[q.id]?.trim().orEmpty()
                            val ans = listOf(picks, note).filter { it.isNotBlank() }.joinToString(" — ")
                            "- ${q.question} => $ans"
                        }
                        val selectedIds = funnel.questions.flatMap { q -> selectedMap[q.id].orEmpty() }.toSet()
                        vm.submitSkillFunnelAnswers(summary, selectedIds)
                    },
                    enabled = !busy && unansweredCount == 0,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (unansweredCount == 0) stringResource(R.string.assistant_funnel_validate, funnel.questions.size)
                        else stringResource(R.string.assistant_funnel_remaining, unansweredCount)
                    )
                }
            }
        }

        if (atts.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    val totalMb = atts.sumOf { it.file?.length() ?: (it.extractedText?.length?.toLong() ?: 0L) } / 1048576.0
                    Text(stringResource(R.string.assistant_attachments_title, atts.size, totalMb), style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = { vm.clearAllPendingAttachments() }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                        Text(stringResource(R.string.assistant_attachments_remove_all), style = MaterialTheme.typography.labelSmall)
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                    itemsIndexed(atts, key = { _, a -> a.id }) { idx, p ->
                        Card(modifier = Modifier.width(156.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                            Row(Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp, end = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                val icon = when {
                                    p.mimeType.startsWith("image/") -> Icons.Default.Image
                                    p.mimeType.startsWith("audio/") -> Icons.Default.Audiotrack
                                    p.mimeType.startsWith("video/") -> Icons.Default.VideoFile
                                    p.displayName.endsWith(".pdf", true) -> Icons.Default.PictureAsPdf
                                    else -> Icons.Default.Description
                                }
                                Icon(icon, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(p.displayName, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                                IconButton(onClick = { vm.removePendingAttachment(idx) }, modifier = Modifier.size(24.dp)) { Icon(Icons.Default.Close, stringResource(R.string.assistant_attachments_remove_all), Modifier.size(14.dp)) }
                            }
                        }
                    }
                }
            }
        }

        // Barre de saisie façon Gemini : capsule flottante arrondie —
        // « + » (menu Joindre / Photo), champ sans bordure, micro,
        // bouton rond bleu pastel Envoyer (Stop pendant la génération).
        var showAttachMenu by remember { mutableStateOf(false) }
        Surface(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            shape = RoundedCornerShape(28.dp),
            color = Color(0xFF171717),
            shadowElevation = 4.dp
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box {
                    IconButton(onClick = { showAttachMenu = true }, modifier = Modifier.size(40.dp)) {
                        BadgedBox(badge = { if (atts.isNotEmpty()) Badge { Text("${atts.size}") } }) {
                            Icon(Icons.Default.Add, stringResource(R.string.assistant_attach))
                        }
                    }
                    DropdownMenu(expanded = showAttachMenu, onDismissRequest = { showAttachMenu = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.assistant_attach)) },
                            onClick = { showAttachMenu = false; attachPicker.launch(arrayOf("*/*")) }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.assistant_camera)) },
                            onClick = {
                                showAttachMenu = false
                                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                                    vm.createCameraTempUri(ctx)?.let { cameraLauncher.launch(it) }
                                } else {
                                    cameraPerm.launch(Manifest.permission.CAMERA)
                                }
                            }
                        )
                    }
                }
                BasicTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(
                        onSend = {
                            if (!busy && !isLive && (input.isNotBlank() || atts.isNotEmpty())) {
                                keyboardController?.hide()
                                focusManager.clearFocus()
                                val q = input
                                input = ""
                                vm.sendChatMessage(q)
                            }
                        }
                    ),
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color(0xFFF1F3F4)),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    decorationBox = { innerTextField ->
                        Box(Modifier.padding(vertical = 10.dp)) {
                            if (input.isEmpty()) {
                                Text(
                                    if (activeSkill != null) stringResource(R.string.assistant_input_skill_hint, activeSkill!!.name)
                                    else stringResource(R.string.assistant_input_hint),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            innerTextField()
                        }
                    }
                )
                IconButton(
                    onClick = {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            vm.toggleVoiceDictation { recognized -> input = if (input.isBlank()) recognized else "$input $recognized" }
                        } else dictationPerm.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        Icons.Default.Mic,
                        stringResource(R.string.assistant_dictation),
                        tint = if (isDictating) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                FilledIconButton(
                    onClick = {
                        // Bouton dynamique façon Gemini : champ vide = Live,
                        // texte saisi = envoi simple (arrêt si occupé ou en Live).
                        if (localHandsFree) {
                            vm.stopLocalHandsFreeVoice()
                            if (busy) vm.emergencyStopAll()
                        } else if (busy) vm.emergencyStopAll()
                        else if (isLive) vm.stopLive()
                        else if (input.isBlank() && atts.isEmpty()) {
                            if (vm.isLocalMode) {
                                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.startLocalHandsFreeVoice()
                                else localVoicePerm.launch(Manifest.permission.RECORD_AUDIO)
                            } else {
                                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.startLive()
                                else livePerm.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        } else {
                            keyboardController?.hide()
                            focusManager.clearFocus()
                            val q = input
                            input = ""
                            vm.sendChatMessage(q)
                        }
                    },
                    modifier = Modifier.size(44.dp),
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = Color(0xFFA8C7FA),
                        contentColor = Color(0xFF041E49),
                        disabledContainerColor = Color(0xFFA8C7FA).copy(alpha = 0.4f),
                        disabledContentColor = Color(0xFF041E49).copy(alpha = 0.5f)
                    )
                ) {
                    Icon(
                        if (busy || isLive || localHandsFree) Icons.Default.Stop
                        else if (input.isBlank() && atts.isEmpty()) Icons.Default.GraphicEq
                        else Icons.AutoMirrored.Filled.Send,
                        stringResource(if (busy) R.string.assistant_stop else if (isLive || localHandsFree) R.string.assistant_live_stop else if (input.isBlank() && atts.isEmpty()) R.string.assistant_live_start else R.string.assistant_send)
                    )
                }
            }
        }
    }

    if (showToolsModal) {
        var toolQuery by remember { mutableStateOf("") }
        var toolTab by remember { mutableIntStateOf(0) }
        val coreCount = allSkills.count { it.isNative || it.isDynamic }
        val catalogCount = allSkills.size - coreCount
        val qClean = toolQuery.trim().lowercase()
        val displayedSkills = allSkills
            .filter { sk ->
                when (toolTab) {
                    1 -> sk.isNative || sk.isDynamic
                    2 -> !sk.isNative && !sk.isDynamic
                    else -> true
                }
            }
            .filter { sk ->
                qClean.isBlank() ||
                    qClean in sk.name.lowercase() ||
                    qClean in sk.id.lowercase() ||
                    qClean in sk.domain.lowercase() ||
                    qClean in sk.description.lowercase()
            }
            .sortedWith(
                compareByDescending<com.bennoura.laya.core.db.SkillEntity> { it.isNative || it.isDynamic }
                    .thenBy { it.domain }
                    .thenBy { it.name }
            )
        AlertDialog(
            onDismissRequest = { showToolsModal = false },
            title = { Text("${stringResource(R.string.assistant_tools_title)} (${allSkills.size})") },
            text = {
                Column(Modifier.heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "${stringResource(R.string.assistant_storage)} : ${folderStats.joinToString(" • ") { "${it.name}:${it.fileCount}" }}",
                        style = MaterialTheme.typography.labelSmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.purgeRamAndTemp() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text(stringResource(R.string.assistant_purge)) }
                        OutlinedButton(onClick = { vm.syncSkillsFromDisk() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text(stringResource(R.string.assistant_sync_skills)) }
                    }
                    HorizontalDivider()
                    Text(stringResource(R.string.cockpit_staging_title, stagedSkills.size), style = MaterialTheme.typography.labelLarge)
                    if (stagedSkills.isEmpty()) {
                        Text(stringResource(R.string.cockpit_staging_empty), style = MaterialTheme.typography.bodySmall)
                    } else {
                        stagedSkills.forEach { staged ->
                            StagingApprovalCard(staged, vm)
                        }
                    }
                    HorizontalDivider()
                    OutlinedTextField(
                        value = toolQuery,
                        onValueChange = { toolQuery = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Filtrer ${allSkills.size} outils...", style = MaterialTheme.typography.labelSmall) },
                        singleLine = true
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        item { FilterChip(selected = toolTab == 0, onClick = { toolTab = 0 }, label = { Text("Tous (${allSkills.size})") }) }
                        item { FilterChip(selected = toolTab == 1, onClick = { toolTab = 1 }, label = { Text("Natifs & MCP ($coreCount)") }) }
                        item { FilterChip(selected = toolTab == 2, onClick = { toolTab = 2 }, label = { Text("Catalogue ($catalogCount)") }) }
                    }
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(displayedSkills, key = { it.id }) { sk ->
                            val badge = when {
                                sk.isNative -> "NATIF"
                                sk.isDynamic -> "DYNAMIQUE"
                                else -> sk.domain.ifBlank { "OUTIL" }
                            }
                            Card(onClick = { showToolsModal = false; vm.activateSkillInChat(sk) }, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${sk.name} [$badge]", style = MaterialTheme.typography.labelLarge)
                                        Text(sk.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (sk.isDynamic) {
                                        IconButton(onClick = { vm.deleteDynamicSkill(sk.id) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Delete, stringResource(R.string.cockpit_staging_delete), Modifier.size(16.dp)) }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showToolsModal = false }) { Text(stringResource(R.string.assistant_close)) } }
        )
    }

    if (showMemory) {
        var newCont by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showMemory = false },
            title = { Text(stringResource(R.string.assistant_memory_title)) },
            text = {
                Column(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(newCont, { newCont = it }, Modifier.weight(1f), label = { Text(stringResource(R.string.assistant_memory_add_hint)) }, maxLines = 2)
                        Button(onClick = { vm.addManualMemoryTrace("Note", "", "ACTIF", newCont); newCont = "" }, enabled = newCont.isNotBlank()) { Text(stringResource(R.string.assistant_memory_add)) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { vm.consolidateMemory() }) { Text(stringResource(R.string.assistant_memory_consolidate)) }
                    }
                    Text(stringResource(R.string.assistant_memory_toggle_hint), style = MaterialTheme.typography.labelSmall)
                    HorizontalDivider()
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(memTraces, key = { _, tr -> tr.rowId }) { _, tr ->
                            val isActive = tr.statut.uppercase() == "ACTIF"
                            Card(
                                onClick = { vm.toggleMemoryTraceStatus(tr.rowId) },
                                colors = CardDefaults.cardColors(containerColor = if (isActive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            Text("[${tr.statut}] ${tr.domaine} • ${tr.createdAt}", style = MaterialTheme.typography.labelSmall)
                                            if (tr.entites.isNotBlank()) Text("Entités : ${tr.entites}", style = MaterialTheme.typography.labelSmall)
                                            Text(tr.contenu, style = MaterialTheme.typography.bodySmall)
                                        }
                                        IconButton(onClick = { vm.deleteMemoryTrace(tr.rowId) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Delete, stringResource(R.string.cockpit_staging_delete), Modifier.size(16.dp)) }
                                    }
                                    if (editingTraceId == tr.rowId) {
                                        OutlinedTextField(
                                            editingTraceText,
                                            { editingTraceText = it },
                                            Modifier.fillMaxWidth(),
                                            maxLines = 4
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Button(
                                                onClick = { vm.updateMemoryTrace(tr.rowId, editingTraceText); editingTraceId = null },
                                                enabled = editingTraceText.isNotBlank(),
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                            ) { Text(stringResource(R.string.assistant_memory_save)) }
                                            TextButton(onClick = { editingTraceId = null }) { Text(stringResource(R.string.assistant_memory_cancel)) }
                                        }
                                    } else {
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            TextButton(
                                                onClick = { editingTraceId = tr.rowId; editingTraceText = tr.contenu },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                            ) { Text(stringResource(R.string.assistant_memory_edit), style = MaterialTheme.typography.labelSmall) }
                                            TextButton(
                                                onClick = { vm.archiveMemoryTrace(tr.rowId) },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                                            ) { Text(stringResource(R.string.assistant_memory_archive), style = MaterialTheme.typography.labelSmall) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showMemory = false }) { Text(stringResource(R.string.assistant_close)) } }
        )
    }

    var previewArchive by remember { mutableStateOf<com.bennoura.laya.core.db.SavedChatEntity?>(null) }

    if (showSaved) {
        AlertDialog(
            onDismissRequest = { showSaved = false },
            title = { Text(stringResource(R.string.assistant_archives_title)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(savedChats, key = { _, sc -> sc.id }) { _, sc ->
                        Card(onClick = { previewArchive = sc }, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(sc.title, style = MaterialTheme.typography.titleSmall)
                                    Text(sc.markdownBody.take(110), style = MaterialTheme.typography.bodySmall)
                                }
                                IconButton(onClick = { vm.deleteSavedChat(sc) }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Delete, stringResource(R.string.cockpit_staging_delete), Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSaved = false }) { Text(stringResource(R.string.assistant_close)) } }
        )
    }

    previewArchive?.let { sc ->
        AlertDialog(
            onDismissRequest = { previewArchive = null },
            title = { Text(sc.title) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item {
                        MarkdownMessageContent(
                            markdown = sc.markdownBody,
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { vm.copyText(ctx, sc.title, sc.markdownBody) }) { Text(stringResource(R.string.assistant_archive_copy)) }
                    Button(onClick = { val target = sc; previewArchive = null; showSaved = false; vm.loadSavedChatIntoChat(target) }) { Text(stringResource(R.string.assistant_archive_load)) }
                }
            },
            dismissButton = { TextButton(onClick = { previewArchive = null }) { Text(stringResource(R.string.assistant_close)) } }
        )
    }
}
