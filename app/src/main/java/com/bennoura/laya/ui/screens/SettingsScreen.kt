package com.bennoura.laya.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.ui.LayaViewModel

@Composable
fun SettingsScreen(vm: LayaViewModel) {
    val profile by vm.careerProfile.collectAsState()
    val discovered by vm.discoveredModels.collectAsState()
    val locals by vm.localModels.collectAsState()
    val ctx = LocalContext.current

    var geminiKey by remember { mutableStateOf("") }
    var openAlexKey by remember { mutableStateOf("") }
    var ftId by remember { mutableStateOf("") }
    var ftSec by remember { mutableStateOf("") }
    var outlookEmail by remember { mutableStateOf("ali.bennoura@hotmail.fr") }
    var gemmaPath by remember { mutableStateOf(SecretVault.DEFAULT_GEMMA_PATH) }
    var medDb by remember { mutableStateOf(SecretVault.DEFAULT_MEDICAL_DB) }
    var obsDb by remember { mutableStateOf(SecretVault.DEFAULT_OBSIDIAN_DB) }
    var corpus by remember(profile) { mutableStateOf(profile?.corpusText.orEmpty()) }

    val corpusPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importCareerCorpus(it) }
    }
    val csvPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importCandidaturesCsv(it) }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Clés API (Android Keystore) & Stockage", style = MaterialTheme.typography.titleMedium)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            Button(onClick = {
                val i = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                runCatching { ctx.startActivity(i) }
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
                    if (locals.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text("Modèles locaux détectés :", style = MaterialTheme.typography.labelLarge)
                        locals.forEach { f ->
                            TextButton(onClick = { gemmaPath = f.absolutePath; vm.selectLocalModel(f.absolutePath) }) {
                                Text("Utiliser ${f.name} (${f.length() / 1048576} Mo)")
                            }
                        }
                    }
                }
            }
        }

        HorizontalDivider()
        Text("Corpus Carrière Évolutif (Isolé de la Recherche)", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { corpusPicker.launch(arrayOf("text/plain", "application/pdf", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "*/*")) }) {
                Text("Importer CV/Corpus")
            }
            OutlinedButton(onClick = { csvPicker.launch(arrayOf("text/*", "*/*")) }) {
                Text("Importer CSV suivi")
            }
        }
        OutlinedTextField(corpus, { corpus = it }, Modifier.fillMaxWidth().height(200.dp), label = { Text("Corpus Carrière actif") })
        Button(onClick = { vm.saveCareerCorpus(corpus) }) { Text("Sauvegarder Corpus") }
    }
}
