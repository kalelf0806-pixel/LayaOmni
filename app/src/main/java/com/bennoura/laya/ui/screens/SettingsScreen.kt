package com.bennoura.laya.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bennoura.laya.core.security.AppThemeMode
import com.bennoura.laya.core.security.LocalBackendChoice
import com.bennoura.laya.ui.LayaViewModel
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(vm: LayaViewModel) {
    val v = remember { vm.getVaultSnapshot() }
    val profile by vm.careerProfile.collectAsState()
    val discoveredInfo by vm.discoveredInfo.collectAsState()
    val locals by vm.localModels.collectAsState()
    val hw by vm.hwReport.collectAsState()
    val savedCfg by vm.llmConfig.collectAsState()
    val themeMode by vm.themeMode.collectAsState()
    val logs by vm.debugLogs.collectAsState()
    val orchId by vm.orchestratorModelId.collectAsState()
    val orchOptions by vm.orchestratorOptions.collectAsState()
    val quotaDash by vm.quotaDashboard.collectAsState()
    val probeSum by vm.probeSummary.collectAsState()
    val ttsVoice by vm.ttsVoiceName.collectAsState()
    val busy by vm.busy.collectAsState()
    val ctx = LocalContext.current

    var geminiKeys by remember { mutableStateOf(v.getGeminiKeysRaw()) }
    var ftId by remember { mutableStateOf(v.getFtClientId()) }
    var ftSec by remember { mutableStateOf(v.getFtClientSecret()) }
    var outlookEmail by remember { mutableStateOf(v.getOutlookEmail()) }
    var githubPat by remember { mutableStateOf(v.getGithubPat()) }
    var gemmaPath by remember { mutableStateOf(v.getLocalModelPath()) }
    var medDb by remember { mutableStateOf(v.getMedicalDbPath()) }
    var corpus by remember(profile) { mutableStateOf(profile?.corpusText.orEmpty()) }
    var editCfg by remember(savedCfg) { mutableStateOf(savedCfg) }
    var showQuotaDetails by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (quotaDash == null) vm.refreshQuotaDashboard(forceDiscover = false)
    }

    var nowTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(quotaDash?.nextResetEpochMs) {
        while (true) {
            nowTick = System.currentTimeMillis()
            delay(30_000L)
        }
    }

    val tokenSteps = listOf(512, 1024, 2048, 4096)
    val promptSteps = listOf(2048, 4096, 8192, 16384)
    val tokIdx = tokenSteps.indexOfFirst { it >= editCfg.maxNumTokens }.let { if (it < 0) 1 else it }
    val prmIdx = promptSteps.indexOfFirst { it >= editCfg.maxPromptChars }.let { if (it < 0) 1 else it }

    val corpusPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importCareerCorpus) }
    val csvPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importCandidaturesCsv) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Apparence (Thème)", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            AppThemeMode.entries.forEach { m ->
                FilterChip(themeMode == m, { vm.setThemeMode(m) }, label = { Text(when (m) { AppThemeMode.SYSTEM -> "Système"; AppThemeMode.LIGHT -> "Clair"; AppThemeMode.DARK -> "Sombre" }) })
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            Button(onClick = { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } } }) {
                Text("Autoriser accès Download/LayaOmni/ & Gemma 4 Go")
            }
        }

        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Hyperparamètres & Matériel (Local)", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { vm.scanHardwareAndRecommend(applySuggested = true) }) { Text("Config Recommandée") }
        }

        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${hw.modelName} | SoC: ${hw.socModel} (${hw.boardPlatform}) | ${hw.cpuCores} cœurs", style = MaterialTheme.typography.labelLarge)
                Text("RAM libre: ${hw.availRamMb}/${hw.totalRamMb} Mo | ${hw.thermalStatusLabel}", style = MaterialTheme.typography.bodySmall)
                Text("OpenCL GPU: ${if (hw.hasOpenCl) "OK" else "Non"} | CDSP NPU: ${if (hw.hasCdspRpc) "OK" else "Non"} | Libs QNN: ${hw.installedNpuLibs.size}", style = MaterialTheme.typography.bodySmall)
                Text(hw.adviceSummary, style = MaterialTheme.typography.bodySmall)
                if (hw.suggestedNpuFolder != null) {
                    OutlinedTextField(githubPat, { githubPat = it }, Modifier.fillMaxWidth(), label = { Text("PAT GitHub (noria-npu-bins)") }, singleLine = true)
                    OutlinedButton(onClick = { vm.downloadNpuLibsForCurrentSoc(githubPat) }) { Text("Télécharger QNN (${hw.suggestedNpuFolder})") }
                }
            }
        }

        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(LocalBackendChoice.entries) { b -> FilterChip(editCfg.backend == b, { editCfg = editCfg.copy(backend = b) }, label = { Text(b.name) }) }
        }
        Text("Contexte max (Base 2) : ${editCfg.maxNumTokens} tokens", style = MaterialTheme.typography.labelMedium)
        Slider(value = tokIdx.toFloat(), onValueChange = { editCfg = editCfg.copy(maxNumTokens = tokenSteps[it.roundToInt().coerceIn(0, 3)]) }, valueRange = 0f..3f, steps = 2)
        Text("Entrée max (Base 2) : ${editCfg.maxPromptChars} car.", style = MaterialTheme.typography.labelMedium)
        Slider(value = prmIdx.toFloat(), onValueChange = { editCfg = editCfg.copy(maxPromptChars = promptSteps[it.roundToInt().coerceIn(0, 3)]) }, valueRange = 0f..3f, steps = 2)
        Text("Température : ${"%.2f".format(editCfg.temperature)} | Déchargement : ${editCfg.autoUnloadSec}s", style = MaterialTheme.typography.labelMedium)
        Slider(value = editCfg.temperature, onValueChange = { editCfg = editCfg.copy(temperature = it) }, valueRange = 0.0f..1.2f)
        Slider(value = editCfg.autoUnloadSec.toFloat(), onValueChange = { editCfg = editCfg.copy(autoUnloadSec = (it.roundToInt() / 15) * 15) }, valueRange = 15f..300f)
        Button(onClick = { vm.updateLocalLlmConfig(editCfg) }) { Text("Enregistrer Hyperparamètres") }

        HorizontalDivider()
        Text("Serveurs Google, Quotas & Orchestrateur (Dynamique)", style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Découverte Serveurs & Matrice Multi-Clés", style = MaterialTheme.typography.titleSmall)
                        val qState = quotaDash
                        if (qState != null) {
                            val remMs = (qState.nextResetEpochMs - nowTick).coerceAtLeast(0L)
                            val hrs = remMs / 3_600_000L
                            val mins = (remMs % 3_600_000L) / 60_000L
                            Text("Reset dans ${hrs}h ${"%02d".format(mins)}m (${qState.nextResetParisLabel}) • PT ${qState.pacificDay}", style = MaterialTheme.typography.labelSmall)
                        } else {
                            Text("Chargement des serveurs...", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { showQuotaDetails = !showQuotaDetails }, modifier = Modifier.size(32.dp)) {
                            Icon(if (showQuotaDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, "Détails", Modifier.size(18.dp))
                        }
                        IconButton(onClick = { vm.refreshQuotaDashboard(forceDiscover = true) }, enabled = quotaDash?.loading != true, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Refresh, "Actualiser 0-Token", Modifier.size(18.dp))
                        }
                    }
                }

                if (quotaDash?.loading == true) LinearProgressIndicator(Modifier.fillMaxWidth())

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { vm.refreshZeroTokenMultiKeyTest() }, enabled = quotaDash?.loading != true) {
                        Text("Découverte 0-Token")
                    }
                    OutlinedButton(onClick = { vm.probeLiveModels(silent = false) }, enabled = quotaDash?.loading != true) {
                        Text("Sonde Live")
                    }
                }
                if (orchId.isNotBlank()) {
                    TextButton(onClick = { vm.setOrchestratorModel("") }) { Text("Désactiver Orchestrateur") }
                }

                quotaDash?.let { qState ->
                    if (qState.mediaModelsSummary.isNotBlank()) {
                        Text(qState.mediaModelsSummary, style = MaterialTheme.typography.labelSmall)
                    }
                    qState.keys.forEach { k ->
                        val ratio = if (k.geminiTotalRpd > 0) (k.geminiRemainingRpd.toFloat() / k.geminiTotalRpd.toFloat()).coerceIn(0f, 1f) else 0f
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("Clé #${k.keyIndex} • ${k.activeModels}/${k.totalModels} modèles", style = MaterialTheme.typography.labelMedium)
                                Text("Flash/Pro: ${k.geminiRemainingRpd}/${k.geminiTotalRpd} RPD", style = MaterialTheme.typography.labelSmall)
                            }
                            LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                            if (showQuotaDetails) {
                                k.models.take(8).forEach { m ->
                                    Text("   • ${m.id} : RPD ${m.remaining}/${m.rpdLimit} | RPM ${m.rpmUsed}/${m.rpmLimit} | TPM ${m.tpmUsed / 1000}/${m.tpmLimit / 1000}k | Markov ${m.markovPct}%${if (m.latencyMs > 0) " (${m.latencyMs}ms)" else ""}${if (m.cooldownSec > 0) " | CD ${m.cooldownSec}s" else ""}", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    if (qState.liveAudioModels.isNotEmpty()) {
                        Text("API Live (Illimités) : ${qState.liveAudioModels.joinToString(", ")}", style = MaterialTheme.typography.labelSmall)
                    }

                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Voix Google TTS : $ttsVoice", style = MaterialTheme.typography.labelLarge)
                    OutlinedButton(onClick = { vm.testTtsVoice(ttsVoice) }, enabled = !busy, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                        Text("🔊 Écouter")
                    }
                }
                val voices = listOf("Kore", "Aoede", "Puck", "Charon", "Fenrir", "Leda", "Orus", "Zephyr")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(voices) { voice ->
                        FilterChip(selected = ttsVoice == voice, onClick = { vm.setTtsVoice(voice) }, label = { Text(voice) })
                    }
                }
                }

                probeSum?.let { rep ->
                    HorizontalDivider()
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Matrice Multi-Clés Live :", style = MaterialTheme.typography.labelMedium)
                        Row {
                            TextButton(onClick = { vm.copyText(ctx, "Matrice Quotas", rep) }, contentPadding = PaddingValues(4.dp, 0.dp)) { Text("Copier", style = MaterialTheme.typography.labelSmall) }
                            TextButton(onClick = { vm.clearProbeSummary() }, contentPadding = PaddingValues(4.dp, 0.dp)) { Text("Masquer", style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                    Box(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                        SelectionContainer { Text(rep, style = MaterialTheme.typography.labelSmall) }
                    }
                }

                HorizontalDivider()
                Text(
                    if (orchId.isBlank()) "Orchestrateur : Désactivé (Routage direct — 0 appel extra)"
                    else "Orchestrateur actif : $orchId",
                    style = MaterialTheme.typography.labelLarge
                )
                Text("Modèles filtrés (RPM > 0 et actifs) triés par RPM max → TPM max → RPD max :", style = MaterialTheme.typography.bodySmall)

                if (orchOptions.isEmpty()) {
                    Text("Lance 'Sonde Live (Toutes Clés)' pour filtrer les modèles 0/0 et choisir ton orchestrateur.", style = MaterialTheme.typography.labelSmall)
                } else {
                    Box(Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState())) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            orchOptions.forEach { opt ->
                                val isSel = orchId.equals(opt.id, ignoreCase = true)
                                OutlinedCard(
                                    onClick = { vm.setOrchestratorModel(opt.id) },
                                    colors = CardDefaults.outlinedCardColors(
                                        containerColor = if (isSel) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(Modifier.padding(8.dp)) {
                                        Text("${if (isSel) "✅ " else ""}${opt.id} [${opt.nature.name}]", style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            "Clés OK: ${opt.healthyKeys}/${opt.totalKeys} • Markov: ${opt.markovPct}%${if (opt.avgLatencyMs > 0) " (${opt.avgLatencyMs}ms)" else ""} • RPM: ${opt.rpmRemainingSum}/${opt.rpmPerKey * opt.totalKeys} • RPD: ${opt.remainingRpd}/${opt.totalRpd} • in:${opt.inputLimit / 1000}k${if (opt.maxCooldownSec > 0) " • CD ${opt.maxCooldownSec}s" else ""}",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider()
        Text("Clés API & Chemins (Chiffrés dans le coffre Keystore — jamais en clair)", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(geminiKeys, { geminiKeys = it }, Modifier.fillMaxWidth(), label = { Text("Clés API Gemini (1 par ligne ou séparées par virgule)") }, minLines = 2, maxLines = 4)
        OutlinedTextField(ftId, { ftId = it }, Modifier.fillMaxWidth(), label = { Text("France Travail Client ID") }, singleLine = true)
        OutlinedTextField(ftSec, { ftSec = it }, Modifier.fillMaxWidth(), label = { Text("France Travail Secret") }, singleLine = true)
        OutlinedTextField(outlookEmail, { outlookEmail = it }, Modifier.fillMaxWidth(), label = { Text("Email Outlook") }, singleLine = true)
        OutlinedTextField(gemmaPath, { gemmaPath = it }, Modifier.fillMaxWidth(), label = { Text("Chemin Gemma 4 (.litertlm)") })
        OutlinedTextField(medDb, { medDb = it }, Modifier.fillMaxWidth(), label = { Text("Chemin medical_fts.db") })

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.saveConfig(geminiKeys, ftId, ftSec, outlookEmail, gemmaPath, medDb) }) { Text("Tout Sauver (coffre chiffré)") }
            OutlinedButton(onClick = { vm.refreshZeroTokenMultiKeyTest() }) { Text("Test Clés (0-Token)") }
            OutlinedButton(onClick = { vm.purgeRamAndTemp() }) { Text("Purger RAM") }
        }

        if (discoveredInfo.isNotBlank() || locals.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    if (discoveredInfo.isNotBlank()) Text(discoveredInfo, style = MaterialTheme.typography.bodySmall)
                    locals.forEach { f ->
                        TextButton(onClick = { gemmaPath = f.absolutePath; vm.selectLocalModel(f.absolutePath) }) {
                            Text("Utiliser ${f.name} (${f.length() / 1048576} Mo)")
                        }
                    }
                }
            }
        }

        HorizontalDivider()
        Text("Logs de Débogage (laya_debug.log)", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { vm.refreshLogs() }) { Text("Actualiser") }
            OutlinedButton(onClick = { vm.copyText(ctx, "Logs Laya", logs) }) { Text("Copier") }
            TextButton(onClick = { vm.clearLogs() }) { Text("Vider") }
        }
        Card(Modifier.fillMaxWidth()) {
            Text(logs.takeLast(2500), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
        }

        HorizontalDivider()
        Text("Corpus Carrière Évolutif (Isolé de la Recherche)", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { corpusPicker.launch(arrayOf("*/*")) }) { Text("Importer CV/Corpus") }
            OutlinedButton(onClick = { csvPicker.launch(arrayOf("*/*")) }) { Text("Importer CSV suivi") }
        }
        OutlinedTextField(corpus, { corpus = it }, Modifier.fillMaxWidth().height(170.dp), label = { Text("Corpus Carrière actif") })
        Button(onClick = { vm.saveCareerCorpus(corpus) }) { Text("Sauvegarder Corpus") }
    }
}
