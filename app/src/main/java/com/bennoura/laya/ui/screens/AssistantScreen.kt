package com.bennoura.laya.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.ui.LayaViewModel
import kotlinx.coroutines.launch

private fun chatMdStyled(raw: String): AnnotatedString = buildAnnotatedString {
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

private sealed interface MsgPart {
    data class Plain(val text: String) : MsgPart
    data class Code(val lang: String, val code: String) : MsgPart
}

private fun splitMessageParts(raw: String): List<MsgPart> {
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

@Composable
fun AssistantScreen(vm: LayaViewModel) {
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
    val hw by vm.hwReport.collectAsState()
    val atts by vm.pendingAttachments.collectAsState()
    val activeSkill by vm.activeSkill.collectAsState()
    val skillFunnel by vm.skillFunnel.collectAsState()
    val recVoice by vm.isRecordingVoice.collectAsState()
    val isDictating by vm.isDictating.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val funnelListState = rememberLazyListState()

    var input by remember { mutableStateOf("") }
    var showSaved by remember { mutableStateOf(false) }
    var showMemory by remember { mutableStateOf(false) }
    var showToolsModal by remember { mutableStateOf(false) }
    var editingIdx by remember { mutableStateOf<Int?>(null) }
    var editingText by remember { mutableStateOf("") }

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

    LaunchedEffect(chat.size) {
        if (chat.isNotEmpty()) listState.animateScrollToItem(chat.lastIndex)
    }
    LaunchedEffect(skillFunnel) {
        if (skillFunnel != null) funnelListState.scrollToItem(0)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("RAM: ${hw.availRamMb}Mo • ${hw.thermalStatusLabel}", style = MaterialTheme.typography.labelSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilterChip(execMode == ExecutionMode.CLOUD_AUTO, { vm.toggleExecutionMode(ExecutionMode.CLOUD_AUTO) }, label = { Text("Cloud") })
                FilterChip(execMode == ExecutionMode.LOCAL_ONLY, { vm.toggleExecutionMode(ExecutionMode.LOCAL_ONLY) }, label = { Text("Local") })
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { FilterChip(selected = webSearch, onClick = { vm.toggleWebSearch() }, label = { Text("🌐 Web") }) }
            item { AssistChip(onClick = { editingIdx = null; vm.newConversation() }, label = { Text("+ Nouvelle") }) }
            item { AssistChip(onClick = { showToolsModal = true }, label = { Text("🧰 Outils (${allSkills.count { it.isNative || it.isDynamic }})") }) }
            item { FilterChip(selected = memEnabled, onClick = { vm.toggleMemoryEnabled() }, label = { Text("🧠 Mémoire") }) }
            item { AssistChip(onClick = { vm.memorizeCurrentChat() }, enabled = !busy && chat.isNotEmpty(), label = { Text("🧠 Mémoriser") }) }
            item { AssistChip(onClick = { vm.refreshMemoryTraces(); showMemory = true }, label = { Text("Traces (${memTraces.size})") }) }
            item { AssistChip(onClick = { vm.saveConversationToDb() }, label = { Text("Sauver BDD") }) }
            item { AssistChip(onClick = { showSaved = true }, label = { Text("Archives (${savedChats.size})") }) }
            item { AssistChip(onClick = { vm.speakLastAnswer() }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, null, Modifier.size(16.dp)) }, label = { Text("Lire") }) }
            item {
                FilterChip(
                    selected = recVoice,
                    onClick = {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) vm.toggleVoicePushToTalk()
                        else micPerm.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    leadingIcon = { Icon(Icons.Default.Mic, null, Modifier.size(16.dp)) },
                    label = { Text(if (recVoice) "Envoyer Vocal" else "Parler (Audio)") }
                )
            }
            item {
                FilterChip(
                    selected = isDictating,
                    onClick = {
                        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                            vm.toggleVoiceDictation { recognized -> input = if (input.isBlank()) recognized else "$input $recognized" }
                        } else micPerm.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    leadingIcon = { Icon(Icons.Default.RecordVoiceOver, null, Modifier.size(16.dp)) },
                    label = { Text(if (isDictating) "Écoute..." else "Dictée 0-Tok") }
                )
            }
        }

        activeSkill?.let { sk ->
            Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer)
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Skill actif : ${sk.name}", style = MaterialTheme.typography.labelLarge)
                        Text("Envoie ta réponse/demande ci-dessous ou quitte le skill.", style = MaterialTheme.typography.labelSmall)
                    }
                    FilledTonalButton(
                        onClick = { vm.exitActiveSkill() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                    ) {
                        Icon(Icons.Default.Close, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Quitter")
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
                    Card(colors = CardDefaults.cardColors(containerColor = if (item.isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.padding(10.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text(item.title, style = MaterialTheme.typography.labelLarge)
                                if (item.isUser && !busy) {
                                    if (editingIdx == index) {
                                        Row {
                                            IconButton(onClick = {
                                                val txt = editingText
                                                editingIdx = null
                                                vm.editMessageAndRegenerate(index, txt)
                                            }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Check, "Valider", Modifier.size(18.dp)) }
                                            IconButton(onClick = { editingIdx = null }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Close, "Annuler", Modifier.size(18.dp)) }
                                        }
                                    } else {
                                        IconButton(onClick = { editingIdx = index; editingText = item.body }, modifier = Modifier.size(28.dp)) {
                                            Icon(Icons.Default.Edit, "Modifier requête", Modifier.size(16.dp))
                                        }
                                    }
                                }
                            }
                            if (item.meta.isNotBlank()) Text("Moteur : ${item.meta}", style = MaterialTheme.typography.labelSmall)
                            Spacer(Modifier.height(4.dp))

                            if (editingIdx == index) {
                                OutlinedTextField(editingText, { editingText = it }, Modifier.fillMaxWidth(), maxLines = 4)
                            } else {
                                item.videoPath?.let { vidPath ->
                                    OutlinedButton(
                                        onClick = { vm.openFile(ctx, vidPath, "video/mp4") },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                    ) { Text("🎬 Ouvrir Vidéo (.mp4)") }
                                }
                                item.imagePath?.let { imgPath ->
                                    val bmp = remember(imgPath) {
                                        runCatching {
                                            val b = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                            BitmapFactory.decodeFile(imgPath, b)
                                            var s = 1; while (maxOf(b.outWidth, b.outHeight) / s > 1024) s *= 2
                                            BitmapFactory.decodeFile(imgPath, BitmapFactory.Options().apply { inSampleSize = s })?.asImageBitmap()
                                        }.getOrNull()
                                    }
                                    if (bmp != null) {
                                        Image(
                                            bitmap = bmp,
                                            contentDescription = item.title,
                                            modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).padding(vertical = 4.dp),
                                            contentScale = ContentScale.Fit
                                        )
                                        OutlinedButton(
                                            onClick = { vm.openFile(ctx, imgPath, "image/*") },
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                        ) { Text("Ouvrir image") }
                                    }
                                }
                                item.webContext?.let { webCtx ->
                                    var showWeb by remember { mutableStateOf(false) }
                                    TextButton(onClick = { showWeb = !showWeb }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                                        Text(if (showWeb) "🌐 Masquer sources Web ▲" else "🌐 Voir sources Web envoyées ▼", style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (showWeb) {
                                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                            SelectionContainer { Text(webCtx, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(8.dp)) }
                                        }
                                    }
                                }
                                item.filePathToOpen?.let { fp ->
                                    OutlinedButton(
                                        onClick = { vm.openFile(ctx, fp, if (fp.endsWith(".pdf", true)) "application/pdf" else "*/*") },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                    ) { Text("📄 Ouvrir fichier") }
                                }
                                item.audioPath?.let { audPath ->
                                    OutlinedButton(
                                        onClick = { vm.openFile(ctx, audPath, "audio/*") },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                    ) { Text("🔊 Ouvrir Audio (.wav)") }
                                }
                                val parts = remember(item.body) { splitMessageParts(item.body) }
                                parts.forEach { part ->
                                    when (part) {
                                        is MsgPart.Plain -> SelectionContainer {
                                            Text(chatMdStyled(part.text), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 2.dp))
                                        }
                                        is MsgPart.Code -> {
                                            var collapsed by remember { mutableStateOf(false) }
                                            Card(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                                                Column {
                                                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                                        Text("<> ${part.lang}", style = MaterialTheme.typography.labelMedium)
                                                        Row {
                                                            IconButton(onClick = { vm.saveCodeBlock(part.lang, part.code) }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.Download, "Télécharger", Modifier.size(18.dp)) }
                                                            IconButton(onClick = { vm.copyText(ctx, part.lang, part.code) }, modifier = Modifier.size(32.dp)) { Icon(Icons.Default.ContentCopy, "Copier", Modifier.size(18.dp)) }
                                                            IconButton(onClick = { collapsed = !collapsed }, modifier = Modifier.size(32.dp)) { Icon(if (collapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp, "Réduire", Modifier.size(18.dp)) }
                                                        }
                                                    }
                                                    if (!collapsed) {
                                                        HorizontalDivider()
                                                        SelectionContainer { Text(part.code, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp)) }
                                                    }
                                                }
                                            }
                                        }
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
                ) { Icon(Icons.Default.KeyboardArrowDown, "Aller en bas") }
            }
        }

        skillFunnel?.let { funnel ->
            val selectedMap = remember(funnel) { mutableStateMapOf<String, List<String>>() }
            val customNotes = remember(funnel) { mutableStateMapOf<String, String>() }
            val unansweredCount = funnel.questions.count { q ->
                selectedMap[q.id].isNullOrEmpty() && customNotes[q.id]?.trim().isNullOrEmpty()
            }
            Card(
                modifier = Modifier.fillMaxWidth().heightIn(max = 330.dp).padding(vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(Modifier.padding(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("🎯 Précision (${funnel.questions.size} questions)", style = MaterialTheme.typography.labelLarge)
                        Row {
                            TextButton(onClick = { vm.forceResolveFunnelNow() }, enabled = !busy, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                                Text("⚡ Lancer", style = MaterialTheme.typography.labelSmall)
                            }
                            IconButton(onClick = { vm.cancelSkillFunnel() }, modifier = Modifier.size(24.dp)) { Icon(Icons.Default.Close, "Annuler", Modifier.size(16.dp)) }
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
                                    val chosen = opt in curList
                                    val toggleOpt = {
                                        selectedMap[q.id] = if (q.allowMultiple) {
                                            if (chosen) curList - opt else curList + opt
                                        } else {
                                            if (chosen) emptyList() else listOf(opt)
                                        }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth().clickable { toggleOpt() }.padding(vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (q.allowMultiple) Checkbox(checked = chosen, onCheckedChange = { toggleOpt() }, modifier = Modifier.size(28.dp))
                                        else RadioButton(selected = chosen, onClick = { toggleOpt() }, modifier = Modifier.size(28.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(opt, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                    }
                                }
                                OutlinedTextField(
                                    value = customNotes[q.id].orEmpty(),
                                    onValueChange = { customNotes[q.id] = it },
                                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                                    placeholder = { Text("Précision libre (ex: nombre, style)...", style = MaterialTheme.typography.labelSmall) },
                                    singleLine = true
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Button(
                        onClick = {
                            val summary = funnel.questions.joinToString("\n") { q ->
                                val picks = selectedMap[q.id].orEmpty().joinToString(", ")
                                val note = customNotes[q.id]?.trim().orEmpty()
                                val ans = listOf(picks, note).filter { it.isNotBlank() }.joinToString(" — ")
                                "- ${q.question} => $ans"
                            }
                            vm.submitSkillFunnelAnswers(summary)
                        },
                        enabled = !busy && unansweredCount == 0,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(if (unansweredCount == 0) "Valider mes ${funnel.questions.size} réponses ➔" else "Réponds encore à $unansweredCount question(s) *")
                    }
                }
            }
        }

        if (atts.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    val totalMb = atts.sumOf { it.file?.length() ?: (it.extractedText?.length?.toLong() ?: 0L) } / 1048576.0
                    Text("Pièces jointes (${atts.size} • ${"%.1f".format(totalMb)} Mo) • Glisser ↔", style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = { vm.clearAllPendingAttachments() }, contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)) {
                        Text("Tout retirer", style = MaterialTheme.typography.labelSmall)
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
                                IconButton(onClick = { vm.removePendingAttachment(idx) }, modifier = Modifier.size(24.dp)) { Icon(Icons.Default.Close, "Retirer", Modifier.size(14.dp)) }
                            }
                        }
                    }
                }
            }
        }

        Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            IconButton(onClick = { attachPicker.launch(arrayOf("*/*")) }, modifier = Modifier.size(36.dp)) {
                BadgedBox(badge = { if (atts.isNotEmpty()) Badge { Text("${atts.size}") } }) { Icon(Icons.Default.AttachFile, "Joindre fichiers") }
            }
            IconButton(
                onClick = {
                    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        vm.createCameraTempUri(ctx)?.let { cameraLauncher.launch(it) }
                    } else {
                        cameraPerm.launch(Manifest.permission.CAMERA)
                    }
                },
                modifier = Modifier.size(36.dp)
            ) { Icon(Icons.Default.CameraAlt, "Caméra directe") }
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text(if (activeSkill != null) "Répondre à ${activeSkill!!.name}..." else "Demande en langage naturel...") },
                maxLines = 3
            )
            if (busy) {
                IconButton(onClick = { vm.emergencyStopAll() }) { Icon(Icons.Default.Stop, "Stopper") }
            } else {
                Button(onClick = { val q = input; input = ""; vm.sendChatMessage(q) }, enabled = input.isNotBlank() || atts.isNotEmpty()) { Text("Go") }
            }
        }
    }

    if (showToolsModal) {
        val activeList = allSkills.filter { it.isNative || it.isDynamic }
        AlertDialog(
            onDismissRequest = { showToolsModal = false },
            title = { Text("Outils & Stockage LayaOmni") },
            text = {
                Column(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Stockage : ${folderStats.joinToString(" • ") { "${it.name}:${it.fileCount}" }}", style = MaterialTheme.typography.labelSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { vm.purgeRamAndTemp() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text("Purger RAM/Temp") }
                        OutlinedButton(onClick = { vm.syncSkillsFromDisk() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) { Text("Sync Skills/") }
                    }
                    HorizontalDivider()
                    // Étape 3 — approbation explicite : rien en staging n'est exécutable.
                    Text("En staging — approbation requise (${stagedSkills.size})", style = MaterialTheme.typography.labelLarge)
                    if (stagedSkills.isEmpty()) {
                        Text("Aucune compétence en attente. Les outils générés ou déposés arrivent ici avant toute activation.", style = MaterialTheme.typography.bodySmall)
                    } else {
                        stagedSkills.forEach { staged ->
                            val m = staged.manifest
                            Card(modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("${m.name} [${m.kind}] — ${m.status} (v${m.version})", style = MaterialTheme.typography.labelLarge)
                                    Text(m.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    if (m.validationErrors.isNotEmpty()) {
                                        Text("⚠ ${m.validationErrors.joinToString("; ")}", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { vm.approveStagedSkill(m.id) }, enabled = m.status != com.bennoura.laya.skills.core.SkillStatus.APPROVED) { Text("Approuver") }
                                        OutlinedButton(onClick = { vm.rejectStagedSkill(m.id, "Rejeté depuis l'écran Assistant.") }) { Text("Rejeter") }
                                        IconButton(onClick = { vm.deleteStagedSkill(m.id) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Delete, "Supprimer", Modifier.size(16.dp)) }
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider()
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(activeList, key = { it.id }) { sk ->
                            Card(onClick = { showToolsModal = false; vm.activateSkillInChat(sk) }, modifier = Modifier.fillMaxWidth()) {
                                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("${sk.name} [${if (sk.isNative) "NATIF" else "DYNAMIQUE"}]", style = MaterialTheme.typography.labelLarge)
                                        Text(sk.description, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (sk.isDynamic) {
                                        IconButton(onClick = { vm.deleteDynamicSkill(sk.id) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Delete, "Supprimer", Modifier.size(16.dp)) }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showToolsModal = false }) { Text("Fermer") } }
        )
    }

    if (showMemory) {
        var newCont by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showMemory = false },
            title = { Text("Mémoire Cognitive (Memoire/)") },
            text = {
                Column(Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(newCont, { newCont = it }, Modifier.weight(1f), label = { Text("Ajouter un souvenir / fait") }, maxLines = 2)
                        Button(onClick = { vm.addManualMemoryTrace("Note", "", "ACTIF", newCont); newCont = "" }, enabled = newCont.isNotBlank()) { Text("+") }
                    }
                    Text("Appuie sur un souvenir pour basculer ACTIF ↔ ABANDONNÉ :", style = MaterialTheme.typography.labelSmall)
                    HorizontalDivider()
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(memTraces, key = { _, tr -> tr.rowId }) { _, tr ->
                            val isActive = tr.statut.uppercase() == "ACTIF"
                            Card(
                                onClick = { vm.toggleMemoryTraceStatus(tr.rowId) },
                                colors = CardDefaults.cardColors(containerColor = if (isActive) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f)) {
                                        Text("[${tr.statut}] ${tr.domaine} • ${tr.createdAt}", style = MaterialTheme.typography.labelSmall)
                                        if (tr.entites.isNotBlank()) Text("Entités : ${tr.entites}", style = MaterialTheme.typography.labelSmall)
                                        Text(tr.contenu, style = MaterialTheme.typography.bodySmall)
                                    }
                                    IconButton(onClick = { vm.deleteMemoryTrace(tr.rowId) }, modifier = Modifier.size(28.dp)) { Icon(Icons.Default.Delete, "Supprimer", Modifier.size(16.dp)) }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showMemory = false }) { Text("Fermer") } }
        )
    }

    var previewArchive by remember { mutableStateOf<com.bennoura.laya.core.db.SavedChatEntity?>(null) }

    if (showSaved) {
        AlertDialog(
            onDismissRequest = { showSaved = false },
            title = { Text("Discussions sauvegardées") },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    itemsIndexed(savedChats, key = { _, sc -> sc.id }) { _, sc ->
                        Card(onClick = { previewArchive = sc }, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(sc.title, style = MaterialTheme.typography.titleSmall)
                                    Text(sc.markdownBody.take(110), style = MaterialTheme.typography.bodySmall)
                                }
                                IconButton(onClick = { vm.deleteSavedChat(sc) }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Delete, "Supprimer archive", Modifier.size(18.dp)) }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showSaved = false }) { Text("Fermer") } }
        )
    }

    previewArchive?.let { sc ->
        AlertDialog(
            onDismissRequest = { previewArchive = null },
            title = { Text(sc.title) },
            text = {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    item { SelectionContainer { Text(chatMdStyled(sc.markdownBody), style = MaterialTheme.typography.bodySmall) } }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { vm.copyText(ctx, sc.title, sc.markdownBody) }) { Text("Copier") }
                    Button(onClick = { val target = sc; previewArchive = null; showSaved = false; vm.loadSavedChatIntoChat(target) }) { Text("Charger") }
                }
            },
            dismissButton = { TextButton(onClick = { previewArchive = null }) { Text("Fermer") } }
        )
    }
}
