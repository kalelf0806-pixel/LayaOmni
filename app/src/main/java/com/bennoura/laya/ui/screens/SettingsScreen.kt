package com.bennoura.laya.ui.screens

import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import android.os.Environment
import android.provider.Settings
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bennoura.laya.R
import com.bennoura.laya.core.security.AppThemeMode
import com.bennoura.laya.core.security.LocalBackendChoice
import com.bennoura.laya.ui.LayaViewModel
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/** Quota affiché : « ∞ » tant que la limite vaut encore la sentinelle (aucun quota réel appris), sinon « valeur/limite » (avec diviseur/suffixe optionnels, ex. TPM en milliers). */
private fun fmtQuota(value: Long, limit: Long, divisor: Long = 1L, suffix: String = ""): String =
    if (limit >= Int.MAX_VALUE.toLong()) "∞" else "${value / divisor}/${limit / divisor}$suffix"

@Composable
fun SettingsScreen(vm: LayaViewModel) {
    val v = remember { vm.getVaultSnapshot() }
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
    val stagedSkills by vm.stagedSkills.collectAsState()
    val ctx = LocalContext.current

    var geminiKeys by remember { mutableStateOf(v.getGeminiKeysRaw()) }
    var tavilyApiKey by remember { mutableStateOf(v.getTavilyApiKey()) }
    var githubPat by remember { mutableStateOf(v.getGithubPat()) }
    var gemmaPath by remember { mutableStateOf(v.getLocalModelPath()) }
    var cogDb by remember { mutableStateOf(v.getCognitiveDbPath()) }
    var medDb by remember { mutableStateOf(v.getMedicalDbPath()) }
    var romeDb by remember { mutableStateOf(v.getRomeDbPath()) }
    var lexDb by remember { mutableStateOf(v.getLexiconDbPath()) }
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

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TelemetryBar(vm)

        CockpitCard {
            Text(stringResource(R.string.settings_appearance), style = MaterialTheme.typography.titleMedium, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                AppThemeMode.entries.forEach { m ->
                    FilterChip(themeMode == m, { vm.setThemeMode(m) }, label = {
                        Text(
                            when (m) {
                                AppThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
                                AppThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
                                AppThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
                            }
                        )
                    })
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
                Button(onClick = { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${ctx.packageName}".toUri())) }.onFailure { runCatching { ctx.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } } }) {
                    Text(stringResource(R.string.settings_files_access))
                }
            }
        }

        if (stagedSkills.isNotEmpty()) {
            CockpitCard {
                Text(stringResource(R.string.settings_staging_title), style = MaterialTheme.typography.titleMedium)
                stagedSkills.forEach { staged -> StagingApprovalCard(staged, vm) }
            }
        }

        CockpitCard {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.settings_hardware_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { vm.scanHardwareAndRecommend(applySuggested = true) }) { Text(stringResource(R.string.settings_recommended), maxLines = 1) }
            }
            Text("${hw.modelName} | SoC: ${hw.socModel} (${hw.boardPlatform}) | ${hw.cpuCores} cœurs", style = MaterialTheme.typography.labelLarge)
            Text("RAM libre: ${hw.availRamMb}/${hw.totalRamMb} Mo | ${hw.thermalStatusLabel}", style = MaterialTheme.typography.bodySmall)
            Text("OpenCL GPU: ${if (hw.hasOpenCl) "OK" else "Non"} | CDSP NPU: ${if (hw.hasCdspRpc) "OK" else "Non"} | Libs QNN: ${hw.installedNpuLibs.size}", style = MaterialTheme.typography.bodySmall)
            Text(hw.adviceSummary, style = MaterialTheme.typography.bodySmall)
            // `hw` est une propriété déléguée (collectAsState) : le
            // compilateur ne peut pas smart-caster `hw.suggestedNpuFolder`
            // après un test de nullité — on capture d'abord en local.
            val npuFolder = hw.suggestedNpuFolder
            if (npuFolder != null) {
                OutlinedTextField(githubPat, { githubPat = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.settings_github_pat_label)) }, singleLine = true)
                OutlinedButton(onClick = { vm.downloadNpuLibsForCurrentSoc(githubPat) }) { Text(stringResource(R.string.settings_npu_download, npuFolder)) }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(LocalBackendChoice.entries) { b -> FilterChip(editCfg.backend == b, { editCfg = editCfg.copy(backend = b) }, label = { Text(b.name) }) }
            }
            Text(stringResource(R.string.settings_context_tokens, editCfg.maxNumTokens), style = MaterialTheme.typography.labelMedium)
            Slider(value = tokIdx.toFloat(), onValueChange = { editCfg = editCfg.copy(maxNumTokens = tokenSteps[it.roundToInt().coerceIn(0, 3)]) }, valueRange = 0f..3f, steps = 2)
            Text(stringResource(R.string.settings_prompt_chars, editCfg.maxPromptChars), style = MaterialTheme.typography.labelMedium)
            Slider(value = prmIdx.toFloat(), onValueChange = { editCfg = editCfg.copy(maxPromptChars = promptSteps[it.roundToInt().coerceIn(0, 3)]) }, valueRange = 0f..3f, steps = 2)
            Text("Température : ${editCfg.temperature}", style = MaterialTheme.typography.labelMedium)
            Slider(value = editCfg.temperature, onValueChange = { editCfg = editCfg.copy(temperature = it) }, valueRange = 0.0f..1.2f)
            Text("Déchargement automatique : ${editCfg.autoUnloadSec}s", style = MaterialTheme.typography.labelMedium)
            Slider(value = editCfg.autoUnloadSec.toFloat(), onValueChange = { editCfg = editCfg.copy(autoUnloadSec = (it.roundToInt() / 15) * 15) }, valueRange = 15f..300f)
            Button(onClick = { vm.updateLocalLlmConfig(editCfg) }) { Text(stringResource(R.string.settings_save_hyperparams)) }
        }

        CockpitCard {
            Text(stringResource(R.string.settings_quotas_title), style = MaterialTheme.typography.titleMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_discovery_title), style = MaterialTheme.typography.titleSmall)
                    val qState = quotaDash
                    if (qState != null) {
                        val remMs = (qState.nextResetEpochMs - nowTick).coerceAtLeast(0L)
                        val hrs = remMs / 3_600_000L
                        val mins = (remMs % 3_600_000L) / 60_000L
                        Text(stringResource(R.string.settings_reset_in, hrs, mins, qState.nextResetParisLabel, qState.pacificDay), style = MaterialTheme.typography.labelSmall)
                    } else {
                        Text(stringResource(R.string.settings_loading_servers), style = MaterialTheme.typography.labelSmall)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { showQuotaDetails = !showQuotaDetails }, modifier = Modifier.size(32.dp)) {
                        Icon(if (showQuotaDetails) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown, stringResource(R.string.settings_details), Modifier.size(18.dp))
                    }
                    IconButton(onClick = { vm.refreshQuotaDashboard(forceDiscover = true) }, enabled = quotaDash?.loading != true, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.settings_logs_refresh), Modifier.size(18.dp))
                    }
                }
            }

            if (quotaDash?.loading == true) LinearProgressIndicator(Modifier.fillMaxWidth())

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { vm.refreshZeroTokenMultiKeyTest() }, enabled = quotaDash?.loading != true) {
                    Text(stringResource(R.string.settings_discovery))
                }
                OutlinedButton(onClick = { vm.probeLiveModels(silent = false) }, enabled = quotaDash?.loading != true) {
                    Text(stringResource(R.string.settings_probe_live))
                }
            }
            if (orchId.isNotBlank()) {
                TextButton(onClick = { vm.setOrchestratorModel("") }) { Text(stringResource(R.string.settings_orchestrator_disable)) }
            }

            quotaDash?.let { qState ->
                if (qState.mediaModelsSummary.isNotBlank()) {
                    Text(qState.mediaModelsSummary, style = MaterialTheme.typography.labelSmall)
                }
                qState.keys.forEach { k ->
                    val unlearned = k.geminiTotalRpd >= Int.MAX_VALUE.toLong()
                    val ratio = if (unlearned) 1f else if (k.geminiTotalRpd > 0L) (k.geminiRemainingRpd.toFloat() / k.geminiTotalRpd.toFloat()).coerceIn(0f, 1f) else 0f
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.settings_key_models, k.keyIndex, k.activeModels, k.totalModels), style = MaterialTheme.typography.labelMedium)
                            Text(if (unlearned) "Flash/Pro: ∞ RPD" else stringResource(R.string.settings_key_rpd, k.geminiRemainingRpd, k.geminiTotalRpd), style = MaterialTheme.typography.labelSmall)
                        }
                        LinearProgressIndicator(progress = { ratio }, modifier = Modifier.fillMaxWidth())
                        if (showQuotaDetails) {
                            k.models.take(8).forEach { m ->
                                Text("   • ${m.id} : RPD ${fmtQuota(m.remaining, m.rpdLimit)} | RPM ${fmtQuota(m.rpmUsed, m.rpmLimit)} | TPM ${fmtQuota(m.tpmUsed, m.tpmLimit, 1000L, "k")} | Markov ${m.markovPct}%${if (m.latencyMs > 0) " (${m.latencyMs}ms)" else ""}${if (m.cooldownSec > 0) " | CD ${m.cooldownSec}s" else ""}", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                if (qState.liveAudioModels.isNotEmpty()) {
                    Text(stringResource(R.string.settings_live_audio, qState.liveAudioModels.joinToString(", ")), style = MaterialTheme.typography.labelSmall)
                }

                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.settings_tts_title, ttsVoice), style = MaterialTheme.typography.labelLarge)
                    OutlinedButton(onClick = { vm.testTtsVoice(ttsVoice) }, enabled = !busy, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)) {
                        Text(stringResource(R.string.settings_tts_listen))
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
                    Text(stringResource(R.string.settings_probe_matrix), style = MaterialTheme.typography.labelMedium)
                    Row {
                        TextButton(onClick = { vm.copyText(ctx, "Matrice Quotas", rep) }, contentPadding = PaddingValues(4.dp, 0.dp)) { Text(stringResource(R.string.settings_probe_copy), style = MaterialTheme.typography.labelSmall) }
                        TextButton(onClick = { vm.clearProbeSummary() }, contentPadding = PaddingValues(4.dp, 0.dp)) { Text(stringResource(R.string.settings_probe_hide), style = MaterialTheme.typography.labelSmall) }
                    }
                }
                Box(Modifier.fillMaxWidth().heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                    SelectionContainer { Text(rep, style = MaterialTheme.typography.labelSmall) }
                }
            }

            HorizontalDivider()
            Text(
                if (orchId.isBlank()) stringResource(R.string.settings_orchestrator_disabled)
                else stringResource(R.string.settings_orchestrator_active, orchId),
                style = MaterialTheme.typography.labelLarge
            )
            Text(stringResource(R.string.settings_orchestrator_hint), style = MaterialTheme.typography.bodySmall)

            if (orchOptions.isEmpty()) {
                Text(stringResource(R.string.settings_orchestrator_empty), style = MaterialTheme.typography.labelSmall)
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
                                        "Clés OK: ${opt.healthyKeys}/${opt.totalKeys} • Markov: ${opt.markovPct}%${if (opt.avgLatencyMs > 0) " (${opt.avgLatencyMs}ms)" else ""} • RPM: ${fmtQuota(opt.rpmRemainingSum, opt.rpmPerKey * opt.totalKeys.toLong())} • RPD: ${fmtQuota(opt.remainingRpd, opt.totalRpd)} • in:${opt.inputLimit / 1000}k${if (opt.maxCooldownSec > 0) " • CD ${opt.maxCooldownSec}s" else ""}",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        CockpitCard {
            Text(stringResource(R.string.settings_keys_title), style = MaterialTheme.typography.titleMedium)
            val storedGeminiCount = remember(geminiKeys) { geminiKeys.split(Regex("[,;\\r\\n\\s]+")).count { it.isNotBlank() } }
            if (storedGeminiCount > 0) { Text("Coffre Keystore : $storedGeminiCount cle(s) Gemini chiffree(s) (AES-256)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary) }
            OutlinedTextField(geminiKeys, { geminiKeys = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.settings_gemini_label)) }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            OutlinedTextField(
                value = tavilyApiKey,
                onValueChange = { tavilyApiKey = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Clé API Tavily (facultative)") },
                placeholder = { Text("1 000 recherches gratuites/mois") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation()
            )
            OutlinedTextField(gemmaPath, { gemmaPath = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.settings_gemma_label)) })
            OutlinedTextField(cogDb, { cogDb = it }, Modifier.fillMaxWidth(), label = { Text("Base Cerveau Hybride (laya_cognitive_v3.db)") })
            OutlinedTextField(medDb, { medDb = it }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.settings_meddb_label)) })
            OutlinedTextField(romeDb, { romeDb = it }, Modifier.fillMaxWidth(), label = { Text("Base ROME (annuaire_rom.db)") })
            OutlinedTextField(lexDb, { lexDb = it }, Modifier.fillMaxWidth(), label = { Text("Base Lexique FR (lexicon_fr.db)") })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.saveConfig(geminiKeys, gemmaPath, medDb, tavilyApiKey, cogDb, romeDb, lexDb) }) { Text(stringResource(R.string.settings_save_all)) }
                OutlinedButton(onClick = { vm.purgeRamAndTemp() }) { Text(stringResource(R.string.settings_purge_ram)) }
            }
            if (discoveredInfo.isNotBlank() || locals.isNotEmpty()) {
                Column(Modifier.padding(top = 6.dp)) {
                    if (discoveredInfo.isNotBlank()) Text(discoveredInfo, style = MaterialTheme.typography.bodySmall)
                    locals.forEach { f ->
                        TextButton(onClick = { gemmaPath = f.absolutePath; vm.selectLocalModel(f.absolutePath) }) {
                            Text(stringResource(R.string.settings_local_model_use, f.name, f.length() / 1048576))
                        }
                    }
                }
            }
        }

        CockpitCard {
            Text(stringResource(R.string.settings_logs_title), style = MaterialTheme.typography.titleMedium)
            Text("Fichier : Download/LayaOmni/System/laya_debug.log", style = MaterialTheme.typography.labelSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item { OutlinedButton(onClick = { vm.refreshLogs() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Actu.") } }
                item { OutlinedButton(onClick = { vm.shareLogsFile(ctx) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Partag.") } }
                item { OutlinedButton(onClick = { vm.openLogsFile(ctx) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Ouvrir") } }
                item { OutlinedButton(onClick = { vm.copyText(ctx, "Logs Laya", logs) }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Copier") } }
                item { TextButton(onClick = { vm.clearLogs() }, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) { Text("Vider") } }
            }
            Text(logs.takeLast(2500), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        }
        Spacer(Modifier.height(8.dp))
    }
}
