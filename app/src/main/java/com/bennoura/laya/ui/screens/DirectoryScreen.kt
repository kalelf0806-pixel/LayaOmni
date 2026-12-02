package com.bennoura.laya.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bennoura.laya.core.db.SkillEntity
import com.bennoura.laya.ui.LayaViewModel
import kotlinx.coroutines.delay

private enum class SkillFilterMode(val label: String) {
    ESSENTIALS("Essentiels"),
    NATIVE("Natifs"),
    FACTORY("Factory"),
    FAVORITES("Favoris"),
    ALL("Tous")
}

private data class QuickTile(
    val title: String,
    val subtitle: String,
    val skill: SkillEntity? = null,
    val specialAction: String? = null
)

private fun markdownToStyledText(raw: String): AnnotatedString = buildAnnotatedString {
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
fun DirectoryScreen(vm: LayaViewModel, onOpenAssistant: () -> Unit = {}) {
    val skills by vm.allSkills.collectAsState()
    val pinnedIds by vm.pinnedSkillIds.collectAsState()
    val quota by vm.quotaDashboard.collectAsState()
    val probeSum by vm.probeSummary.collectAsState()
    val activeDirSkill by vm.activeDirectorySkill.collectAsState()
    val toolConv by vm.toolConversation.collectAsState()
    val toolRes by vm.toolResult.collectAsState()
    val folderStats by vm.folderStats.collectAsState()
    val busy by vm.busy.collectAsState()
    val ctx = LocalContext.current

    var search by remember { mutableStateOf("") }
    var filterMode by remember { mutableStateOf(SkillFilterMode.ESSENTIALS) }
    var expandedDomains by remember { mutableStateOf<Set<String>>(emptySet()) }
    var selectedSkill by remember { mutableStateOf<SkillEntity?>(null) }
    var showFactory by remember { mutableStateOf(false) }
    var showFiles by remember { mutableStateOf(false) }
    var showQuotaDetails by remember { mutableStateOf(false) }
    var skillReplyInput by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        if (quota == null) vm.refreshQuotaDashboard(forceDiscover = false)
    }

    var nowTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(quota?.nextResetEpochMs) {
        while (true) {
            nowTick = System.currentTimeMillis()
            delay(30_000L)
        }
    }

    val immediateNoArgIds = remember {
        setOf("gemini_quota_diag", "device_health", "storage_cleaner", "voice_briefing", "imap_sync", "job_radar")
    }

    val quickTiles = remember(skills, pinnedIds) {
        val byId = skills.associateBy { it.id }
        val pinnedTiles = pinnedIds.mapNotNull { id ->
            byId[id]?.let { sk ->
                val shortTitle = when (sk.id) {
                    "gemini_quota_diag" -> "Quotas 0-Token"
                    "device_health" -> "Santé RAM"
                    "storage_cleaner" -> "Nettoyer"
                    "polyglot_coder" -> "Codeur GitHub"
                    "elephant_goldfish" -> "Elephant-Goldfish"
                    "medical_fts_lookup" -> "Médical FTS"
                    else -> sk.name
                }
                QuickTile(shortTitle, if (sk.id in immediateNoArgIds) "1 tap" else "Ouvrir", skill = sk)
            }
        }
        pinnedTiles + listOf(
            QuickTile("Dossiers", "Stockage Laya", specialAction = "FOLDERS"),
            QuickTile("+ Skill Factory", "Créer outil IA", specialAction = "FACTORY")
        )
    }

    val filtered = remember(skills, search, filterMode, pinnedIds) {
        val q = search.trim().lowercase()
        skills.filter { s ->
            val matchText = q.isEmpty() || q in s.name.lowercase() || q in s.domain.lowercase() ||
                q in s.description.lowercase() || q in s.keywords.lowercase()
            val matchFilter = if (q.isNotEmpty()) {
                true
            } else when (filterMode) {
                SkillFilterMode.ESSENTIALS -> s.isNative || s.isDynamic || s.id in pinnedIds
                SkillFilterMode.NATIVE -> s.isNative
                SkillFilterMode.FACTORY -> s.isDynamic
                SkillFilterMode.FAVORITES -> s.id in pinnedIds
                SkillFilterMode.ALL -> true
            }
            matchText && matchFilter
        }
    }

    val groupedByDomain = remember(filtered) {
        filtered.groupBy { it.domain }.entries.sortedBy { it.key }
    }

    fun launchSkillOrDialog(sk: SkillEntity) {
        if (sk.id in immediateNoArgIds && sk.defaultArg.isBlank()) {
            vm.runToolInDirectory(sk.id, "")
        } else {
            selectedSkill = sk
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // 1. En-tête
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Outils (${filtered.size}/${skills.size})", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { showFiles = !showFiles }, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("Dossiers") }
                    Button(onClick = { showFactory = true }, enabled = !busy, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)) { Text("+ Factory") }
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }

        // 2. Carte Dossiers (optionnelle)
        if (showFiles) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Text("Stockage Download/LayaOmni/", style = MaterialTheme.typography.labelLarge)
                        folderStats.forEach { st ->
                            Text("• ${st.name}/ : ${st.fileCount} fichier(s) (${"%.2f".format(st.sizeBytes / 1048576.0)} Mo)", style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = { vm.purgeRamAndTemp() }) { Text("Vider Temp/ & Libérer RAM") }
                    }
                }
            }
        }

        // 3. Espace Interactif du Skill Actif (multi-tours + presets + Copier / Sauver / Quitter)
        if (toolRes != null || toolConv.isNotEmpty()) {
            item {
                val lastRes = toolRes ?: toolConv.last()
                val convScroll = rememberScrollState()
                LaunchedEffect(toolConv.size, busy) {
                    convScroll.animateScrollTo(convScroll.maxValue)
                }

                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                ) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${activeDirSkill?.name ?: lastRes.title}${if (lastRes.meta.isNotBlank()) " (${lastRes.meta})" else ""}",
                                style = MaterialTheme.typography.labelLarge,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row {
                                IconButton(onClick = { vm.copyText(ctx, lastRes.title, lastRes.body) }, modifier = Modifier.size(30.dp)) {
                                    Icon(Icons.Default.ContentCopy, "Copier", Modifier.size(16.dp))
                                }
                                IconButton(onClick = { vm.saveEntryAsFile(lastRes) }, modifier = Modifier.size(30.dp)) {
                                    Icon(Icons.Default.Download, "Sauver", Modifier.size(16.dp))
                                }
                                IconButton(onClick = { skillReplyInput = ""; vm.exitActiveSkill() }, modifier = Modifier.size(30.dp)) {
                                    Icon(Icons.Default.Close, "Quitter", Modifier.size(18.dp))
                                }
                            }
                        }

                        HorizontalDivider()

                        Box(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(convScroll)) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                toolConv.forEach { turn ->
                                    Card(
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (turn.isUser) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.surface
                                        )
                                    ) {
                                        Column(Modifier.padding(8.dp)) {
                                            Text(turn.title, style = MaterialTheme.typography.labelSmall)
                                            SelectionContainer {
                                                Text(
                                                    text = markdownToStyledText(turn.body.take(8000)),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontFamily = if ("```" in turn.body) FontFamily.Monospace else FontFamily.Default
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Raccourcis de réponse rapide selon le skill actif
                        val presets = when (activeDirSkill?.id) {
                            "polyglot_coder" -> listOf(
                                "C POSIX Linux" to "C POSIX | Cible: Linux ARM64 | Objectif: ",
                                "C Embarqué STM32" to "C POSIX | Cible: STM32 | Serial: STM32F407VG | Objectif: ",
                                "Python Script" to "Python | Cible: Linux/Termux | Objectif: ",
                                "Ajouter tests" to "Ajoute des tests unitaires complets et vérifie les cas limites."
                            )
                            "elephant_goldfish" -> listOf(
                                "Durcir la spec" to "Approfondis les cas d'erreur, contraintes mémoire et sécurité.",
                                "Plan de code" to "Transforme maintenant cette Spec Finale Durcie en plan d'implémentation étape par étape."
                            )
                            "medical_fts_lookup" -> listOf(
                                "Traitements" to "Détaille les traitements et contre-indications documentés.",
                                "Diagnostic diff." to "Compare avec les diagnostics différentiels principaux."
                            )
                            else -> listOf(
                                "Approfondir" to "Approfondis avec un exemple concret et vérifiable.",
                                "Résumer" to "Résume l'essentiel en 5 points d'action."
                            )
                        }

                        if (activeDirSkill != null) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(presets) { (label, template) ->
                                    AssistChip(
                                        onClick = {
                                            if (template.endsWith(": ")) skillReplyInput = template
                                            else vm.replyInDirectorySkill(template)
                                        },
                                        enabled = !busy,
                                        label = { Text(label) }
                                    )
                                }
                            }

                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = skillReplyInput,
                                    onValueChange = { skillReplyInput = it },
                                    modifier = Modifier.weight(1f),
                                    placeholder = { Text("Répondre à ${activeDirSkill!!.name}...") },
                                    maxLines = 3
                                )
                                Button(
                                    onClick = {
                                        val txt = skillReplyInput
                                        skillReplyInput = ""
                                        vm.replyInDirectorySkill(txt)
                                    },
                                    enabled = !busy && skillReplyInput.isNotBlank()
                                ) { Text("Envoyer") }
                            }
                        }

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            activeDirSkill?.let { sk ->
                                TextButton(onClick = { vm.activateSkillInChat(sk); onOpenAssistant() }) {
                                    Text("Basculer vers Laya")
                                }
                            } ?: Spacer(Modifier.width(1.dp))
                            TextButton(onClick = { skillReplyInput = ""; vm.exitActiveSkill() }) {
                                Text("Quitter le skill ✕")
                            }
                        }
                    }
                }
            }
        }

        // 4. Carte Visuelle Quotas 0-Token
        item {
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Quotas Gemini 0-Token", style = MaterialTheme.typography.titleSmall)
                            val qState = quota
                            if (qState != null) {
                                val remMs = (qState.nextResetEpochMs - nowTick).coerceAtLeast(0L)
                                val hrs = remMs / 3_600_000L
                                val mins = (remMs % 3_600_000L) / 60_000L
                                Text("Reset dans ${hrs}h ${"%02d".format(mins)}m (${qState.nextResetParisLabel}) • PT ${qState.pacificDay}", style = MaterialTheme.typography.labelSmall)
                            } else {
                                Text("Chargement des quotas...", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(
                                onClick = { vm.probeLiveModels() },
                                enabled = quota?.loading != true,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) { Text("Sonde Live", style = MaterialTheme.typography.labelSmall) }
                            IconButton(onClick = { showQuotaDetails = !showQuotaDetails }, modifier = Modifier.size(32.dp)) {
                                Icon(if (showQuotaDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, "Détails", Modifier.size(18.dp))
                            }
                            IconButton(onClick = { vm.refreshQuotaDashboard(forceDiscover = true) }, enabled = quota?.loading != true, modifier = Modifier.size(32.dp)) {
                                Icon(Icons.Default.Refresh, "Actualiser 0-Token", Modifier.size(18.dp))
                            }
                        }
                    }

                    val qState = quota
                    if (qState?.loading == true) LinearProgressIndicator(Modifier.fillMaxWidth())

                    if (qState != null && qState.keys.isEmpty() && !qState.loading) {
                        Text("Aucune clé API Gemini configurée dans Système.", style = MaterialTheme.typography.bodySmall)
                    } else if (qState != null) {
                        qState.keys.forEach { k ->
                            val ratio = if (k.geminiTotalRpd > 0) (k.geminiRemainingRpd.toFloat() / k.geminiTotalRpd.toFloat()).coerceIn(0f, 1f) else 0f
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Clé #${k.keyIndex} • ${k.activeModels}/${k.totalModels} modèles actifs", style = MaterialTheme.typography.labelMedium)
                                    Text("Flash/Pro: ${k.geminiRemainingRpd}/${k.geminiTotalRpd} RPD", style = MaterialTheme.typography.labelSmall)
                                }
                                LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                                val extras = buildList {
                                    if (k.gemmaTotalRpd > 0) add("Gemma API: ${k.gemmaRemainingRpd}/${k.gemmaTotalRpd}")
                                    if (k.blockedCount > 0) add("${k.blockedCount} bloqué(s)")
                                    if (k.cooldownCount > 0) add("${k.cooldownCount} cooldown")
                                }.joinToString(" • ")
                                if (extras.isNotBlank()) Text(extras, style = MaterialTheme.typography.labelSmall)

                                if (showQuotaDetails) {
                                    k.models.take(6).forEach { m ->
                                        val stTag = when {
                                            m.blocked -> "BLOQUÉ"
                                            m.cooldownSec > 0 -> "CD ${m.cooldownSec}s"
                                            else -> "${m.remaining}/${m.rpdLimit}"
                                        }
                                        Text("   • ${m.id} : $stTag", style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                            }
                        }
                        if (qState.mediaModelsSummary.isNotBlank()) {
                            Text(qState.mediaModelsSummary, style = MaterialTheme.typography.labelSmall)
                        }
                        if (qState.liveAudioModels.isNotEmpty()) {
                            Text("API Live (Illimités) : ${qState.liveAudioModels.joinToString(", ")}", style = MaterialTheme.typography.labelSmall)
                        }
                        probeSum?.let { rep ->
                            HorizontalDivider(Modifier.padding(vertical = 4.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                Text("Matrice Multi-Clés Live :", style = MaterialTheme.typography.labelMedium)
                                Row {
                                    TextButton(onClick = { vm.copyText(ctx, "Matrice Quotas", rep) }, contentPadding = PaddingValues(4.dp, 0.dp)) { Text("Copier", style = MaterialTheme.typography.labelSmall) }
                                    TextButton(onClick = { vm.clearProbeSummary() }, contentPadding = PaddingValues(4.dp, 0.dp)) { Text("Masquer", style = MaterialTheme.typography.labelSmall) }
                                }
                            }
                            Box(Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                                SelectionContainer {
                                    Text(rep, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Bloc Accès Rapide / Épinglés ⭐ (grille 2 colonnes)
        item {
            Text("Accès Rapide / Épinglés ⭐", style = MaterialTheme.typography.titleSmall)
        }
        items(quickTiles.chunked(2)) { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { tile ->
                    FilledTonalButton(
                        onClick = {
                            when {
                                tile.skill != null -> launchSkillOrDialog(tile.skill)
                                tile.specialAction == "FOLDERS" -> showFiles = !showFiles
                                tile.specialAction == "FACTORY" -> showFactory = true
                            }
                        },
                        enabled = !busy || tile.specialAction == "FOLDERS",
                        modifier = Modifier.weight(1f).heightIn(min = 52.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(tile.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                            Text(tile.subtitle, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }

        // 6. Recherche + Filtres
        item {
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Rechercher parmi ${skills.size} outils...") },
                singleLine = true,
                trailingIcon = {
                    if (search.isNotEmpty()) IconButton(onClick = { search = "" }) { Icon(Icons.Default.Close, "Effacer") }
                }
            )
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                items(SkillFilterMode.entries) { m ->
                    FilterChip(selected = filterMode == m, onClick = { filterMode = m }, label = { Text(m.label) })
                }
            }
        }

        // 7. Groupement par Domaines repliables
        groupedByDomain.forEach { (domain, list) ->
            val isExpanded = search.isNotBlank() || domain in expandedDomains
            item(key = "hdr_$domain") {
                ElevatedCard(
                    onClick = {
                        expandedDomains = if (domain in expandedDomains) expandedDomains - domain else expandedDomains + domain
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("$domain (${list.size})", style = MaterialTheme.typography.titleSmall)
                        Icon(if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, "Replier")
                    }
                }
            }
            if (isExpanded) {
                items(list, key = { it.id }) { s ->
                    val isPinned = s.id in pinnedIds
                    Card(onClick = { launchSkillOrDialog(s) }, modifier = Modifier.fillMaxWidth().padding(start = 6.dp)) {
                        Row(Modifier.padding(10.dp).fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                val badge = when { s.isNative -> "NATIF"; s.isDynamic -> "FACTORY"; else -> "IA" }
                                Text("${s.name}  [$badge]", style = MaterialTheme.typography.titleSmall)
                                Text(s.description, style = MaterialTheme.typography.bodySmall)
                            }
                            Row {
                                IconButton(onClick = { vm.togglePinSkill(s.id) }) {
                                    Icon(
                                        if (isPinned) Icons.Default.Star else Icons.Default.StarBorder,
                                        "Épingler",
                                        tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (s.isDynamic) {
                                    IconButton(onClick = { vm.deleteDynamicSkill(s.id) }) { Icon(Icons.Default.Delete, "Supprimer") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    selectedSkill?.let { skill ->
        var arg by remember(skill.id) { mutableStateOf(skill.defaultArg) }
        AlertDialog(
            onDismissRequest = { selectedSkill = null },
            title = { Text(skill.name) },
            text = {
                Column {
                    Text(skill.description, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(arg, { arg = it }, label = { Text("Paramètre / entrée (optionnel)") }, maxLines = 4)
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = {
                        val sk = skill
                        val a = arg
                        selectedSkill = null
                        vm.activateSkillInChat(sk)
                        onOpenAssistant()
                        if (a.isNotBlank()) vm.sendChatMessage(a)
                    }) { Text("Dans Laya") }
                    Button(onClick = {
                        val sid = skill.id
                        selectedSkill = null
                        vm.runToolInDirectory(sid, arg)
                    }) { Text("Exécuter ici") }
                }
            },
            dismissButton = { TextButton(onClick = { selectedSkill = null }) { Text("Fermer") } }
        )
    }

    if (showFactory) {
        var desc by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showFactory = false },
            title = { Text("Skill Factory") },
            text = { OutlinedTextField(desc, { desc = it }, label = { Text("Décris le nouvel outil...") }, minLines = 3) },
            confirmButton = { Button(onClick = { val d = desc; showFactory = false; vm.createDynamicSkill(d) }) { Text("Créer") } },
            dismissButton = { TextButton(onClick = { showFactory = false }) { Text("Annuler") } }
        )
    }
}
