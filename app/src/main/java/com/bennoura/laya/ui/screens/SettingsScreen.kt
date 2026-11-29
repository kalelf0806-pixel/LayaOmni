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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bennoura.laya.core.security.LocalBackendChoice
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.ui.LayaViewModel
import kotlin.math.roundToInt

@Composable
fun SettingsScreen(vm: LayaViewModel) {
    val profile by vm.careerProfile.collectAsState()
    val discovered by vm.discoveredModels.collectAsState()
    val locals by vm.localModels.collectAsState()
    val hw by vm.hwReport.collectAsState()
    val savedCfg by vm.llmConfig.collectAsState()
    val ctx = LocalContext.current

    var geminiKey by remember { mutableStateOf("") }
    var openAlexKey by remember { mutableStateOf("") }
    var ftId by remember { mutableStateOf("") }
    var ftSec by remember { mutableStateOf("") }
    var outlookEmail by remember { mutableStateOf("ali.bennoura@hotmail.fr") }
    var githubPat by remember { mutableStateOf("") }
    var gemmaPath by remember { mutableStateOf(SecretVault.DEFAULT_GEMMA_PATH) }
    var medDb by remember { mutableStateOf(SecretVault.DEFAULT_MEDICAL_DB) }
    var obsDb by remember { mutableStateOf(SecretVault.DEFAULT_OBSIDIAN_DB) }
    var corpus by remember(profile) { mutableStateOf(profile?.corpusText.orEmpty()) }
    var editCfg by remember(savedCfg) { mutableStateOf(savedCfg) }

    val corpusPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importCareerCorpus) }
    val csvPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::importCandidaturesCsv) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Découverte Matérielle & Accélération (NPU/GPU/CPU)", style = MaterialTheme.typography.titleMedium)
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("${hw.modelName} | SoC: ${hw.socModel} (${hw.boardPlatform}) | ${hw.cpuCores} cœurs", style = MaterialTheme.typography.labelLarge)
                Text("RAM libre: ${hw.availRamMb} / ${hw.totalRamMb} Mo | Thermique: ${hw.thermalStatusLabel}", style = MaterialTheme.typography.bodySmall)
                Text("OpenCL GPU: ${if (hw.hasOpenCl) "OK" else "Absent"} | CDSP NPU: ${if (hw.hasCdspRpc) "OK" else "Absent"} | Dispatch QNN: ${if (hw.hasQualcommDispatchLib) "OK" else "Manquant"}", style = MaterialTheme.typography.bodySmall)
                Text("Libs QNN installées (${hw.installedNpuLibs.size}) | Dossier recommandé: ${hw.suggestedNpuFolder ?: "Aucun"}", style = MaterialTheme.typography.bodySmall)
                Text(hw.adviceSummary, style = MaterialTheme.typography.bodySmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(onClick = { vm.scanHardwareAndRecommend(applySuggested = true) }) { Text("Appliquer Recommandés") }
                    OutlinedButton(onClick = { vm.scanHardwareAndRecommend(applySuggested = false) }) { Text("Rescanner") }
                }
                if (hw.suggestedNpuFolder != null) {
                    OutlinedTextField(githubPat, { githubPat = it }, Modifier.fillMaxWidth(), label = { Text("PAT GitHub (si noria-npu-bins est privé)") }, singleLine = true)
                    OutlinedButton(onClick = { vm.downloadNpuLibsForCurrentSoc(githubPat) }) {
                        Text("Télécharger QNN (${hw.suggestedNpuFolder}) depuis GitHub")
                    }
                }
            }
        }

        Text("Hyperparamètres Modèle Local (Anti-Chauffe & Anti-Crash)", style = MaterialTheme.typography.titleMedium)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(LocalBackendChoice.entries) { b ->
                FilterChip(
                    selected = editCfg.backend == b,
                    onClick = { editCfg = editCfg.copy(backend = b) },
                    label = { Text(b.name) }
                )
            }
        }
        Text("Contexte max (tokens) : ${editCfg.maxNumTokens}", style = MaterialTheme.typography.labelMedium)
        Slider(value = editCfg.maxNumTokens.toFloat(), onValueChange = { editCfg = editCfg.copy(maxNumTokens = (it.roundToInt() / 128) * 128) }, valueRange = 512f..4096f)
        Text("Entrée max (caractères) : ${editCfg.maxPromptChars}", style = MaterialTheme.typography.labelMedium)
        Slider(value = editCfg.maxPromptChars.toFloat(), onValueChange = { editCfg = editCfg.copy(maxPromptChars = (it.roundToInt() / 500) * 500) }, valueRange = 1500f..12000f)
        Text("Température : ${"%.2f".format(editCfg.temperature)} | TopK : ${editCfg.topK} | TopP : ${"%.2f".format(editCfg.topP)}", style = MaterialTheme.typography.labelMedium)
        Slider(value = editCfg.temperature, onValueChange = { editCfg = editCfg.copy(temperature = it) }, valueRange = 0.0f..1.2f)
        Text("Auto-déchargement RAM/Refroidissement : ${editCfg.autoUnloadSec}s", style = MaterialTheme.typography.labelMedium)
        Slider(value = editCfg.autoUnloadSec.toFloat(), onValueChange = { editCfg = editCfg.copy(autoUnloadSec = (it.roundToInt() / 15) * 15) }, valueRange = 15f..300f)
        Button(onClick = { vm.updateLocalLlmConfig(editCfg) }) { Text("Enregistrer Hyperparamètres") }

        HorizontalDivider()
        Text("Clés API & Modèles", style = MaterialTheme.typography.titleMedium)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            Button(onClick = {
                runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }
            }) { Text("Autoriser accès fichiers (Gemma 4 Go + DB sans copie)") }
        }
        OutlinedTextField(geminiKey, { geminiKey = it }, Modifier.fillMaxWidth(), label = { Text("Clé API Gemini") }, singleLine = true)
        OutlinedTextField(openAlexKey, { openAlexKey = it }, Modifier.fillMaxWidth(), label = { Text("Clé OpenAlex (optionnel)") }, singleLine = true)
        OutlinedTextField(ftId, { ftId = it }, Modifier.fillMaxWidth(), label = { Text("France Travail Client ID (optionnel)") }, singleLine = true)
        OutlinedTextField(ftSec, { ftSec = it }, Modifier.fillMaxWidth(), label = { Text("France Travail Secret (optionnel)") }, singleLine = true)
        OutlinedTextField(outlookEmail, { outlookEmail = it }, Modifier.fillMaxWidth(), label = { Text("Email Outlook") }, singleLine = true)
        OutlinedTextField(gemmaPath, { gemmaPath = it }, Modifier.fillMaxWidth(), label = { Text("Chemin Gemma 4 (.litertlm)") })
        OutlinedTextField(medDb, { medDb = it }, Modifier.fillMaxWidth(), label = { Text("Chemin medical_fts.db") })
        OutlinedTextField(obsDb, { obsDb = it }, Modifier.fillMaxWidth(), label = { Text("Chemin .brain_memory.db") })

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.saveConfig(geminiKey, openAlexKey, ftId, ftSec, outlookEmail, gemmaPath, medDb, obsDb) }) { Text("Sauver") }
            OutlinedButton(onClick = { vm.refreshZeroTokenModels() }) { Text("Test 0-Token") }
            OutlinedButton(onClick = { vm.purgeRamAndTemp() }) { Text("Purger RAM") }
        }

        if (discovered.isNotEmpty() || locals.isNotEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Text("Modèles Gemini découverts (${discovered.size}) :", style = MaterialTheme.typography.labelLarge)
                    discovered.take(8).forEach { Text("• ${it.id} (score ${"%.1f".format(it.dynamicScore)})", style = MaterialTheme.typography.bodySmall) }
                    locals.forEach { f ->
                        TextButton(onClick = { gemmaPath = f.absolutePath; vm.selectLocalModel(f.absolutePath) }) {
                            Text("Utiliser ${f.name} (${f.length() / 1048576} Mo)")
                        }
                    }
                }
            }
        }

        HorizontalDivider()
        Text("Corpus Carrière Évolutif (Isolé de la Recherche)", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { corpusPicker.launch(arrayOf("*/*")) }) { Text("Importer CV/Corpus") }
            OutlinedButton(onClick = { csvPicker.launch(arrayOf("*/*")) }) { Text("Importer CSV suivi") }
        }
        OutlinedTextField(corpus, { corpus = it }, Modifier.fillMaxWidth().height(180.dp), label = { Text("Corpus Carrière actif") })
        Button(onClick = { vm.saveCareerCorpus(corpus) }) { Text("Sauvegarder Corpus") }
    }
}
