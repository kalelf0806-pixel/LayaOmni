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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bennoura.laya.core.security.AppThemeMode
import com.bennoura.laya.core.security.LocalBackendChoice
import com.bennoura.laya.ui.LayaViewModel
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
            Text("Hyperparamètres & Matériel", style = MaterialTheme.typography.titleMedium)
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
        Text("Orchestrateur Dynamique (Choix Éclairé)", style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    if (orchId.isBlank()) "État : Désactivé (Routage direct — 0 appel orchestrateur)"
                    else "Modèle actif : $orchId",
                    style = MaterialTheme.typography.labelLarge
                )
                Text("Choisis un modèle ci-dessous après consultation des quotas. Sans sélection, aucune requête orchestrateur n'est envoyée.", style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { vm.probeLiveModels(silent = false) }, enabled = quotaDash?.loading != true) {
                        Text(if (quotaDash?.loading == true) "Sonde..." else "Charger & Tester Quotas")
                    }
                    if (orchId.isNotBlank()) {
                        TextButton(onClick = { vm.setOrchestratorModel("") }) { Text("Désactiver") }
                    }
                }
                if (orchOptions.isNotEmpty()) {
                    HorizontalDivider()
                    Box(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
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
                                        Text("${if (isSel) "✅ " else ""}${opt.id}", style = MaterialTheme.typography.labelLarge)
                                        Text(
                                            "Clés OK: ${opt.healthyKeys}/${opt.totalKeys} • RPD: ${opt.remainingRpd}/${opt.totalRpd} • RPM/clé: ${opt.rpmPerKey} • in:${opt.inputLimit / 1000}k out:${opt.outputLimit / 1000}k${if (opt.supportsThinking) " • Thinking" else ""}",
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
        Text("Clés API & Chemins (Sauvegardés dans config_laya.txt)", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(geminiKeys, { geminiKeys = it }, Modifier.fillMaxWidth(), label = { Text("Clés API Gemini (1 par ligne ou séparées par virgule)") }, minLines = 2, maxLines = 4)
        OutlinedTextField(ftId, { ftId = it }, Modifier.fillMaxWidth(), label = { Text("France Travail Client ID") }, singleLine = true)
        OutlinedTextField(ftSec, { ftSec = it }, Modifier.fillMaxWidth(), label = { Text("France Travail Secret") }, singleLine = true)
        OutlinedTextField(outlookEmail, { outlookEmail = it }, Modifier.fillMaxWidth(), label = { Text("Email Outlook") }, singleLine = true)
        OutlinedTextField(gemmaPath, { gemmaPath = it }, Modifier.fillMaxWidth(), label = { Text("Chemin Gemma 4 (.litertlm)") })
        OutlinedTextField(medDb, { medDb = it }, Modifier.fillMaxWidth(), label = { Text("Chemin medical_fts.db") })

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.saveConfig(geminiKeys, ftId, ftSec, outlookEmail, gemmaPath, medDb) }) { Text("Tout Sauver (.txt)") }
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
