package com.bennoura.laya.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.bennoura.laya.core.ai.DiscoveredModel
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.di.AppContainer
import com.bennoura.laya.core.hardware.HardwareReport
import com.bennoura.laya.core.security.ExecutionMode
import com.bennoura.laya.core.security.LocalLlmConfig
import com.bennoura.laya.skills.core.SkillResult
import com.bennoura.laya.skills.outlook.DeviceAuthChallenge
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

data class ChatEntry(val isUser: Boolean, val title: String, val body: String, val meta: String = "")

class LayaViewModel(private val c: AppContainer) : ViewModel() {
    val jobs: StateFlow<List<JobEntity>> = c.db.jobDao().observeActiveJobs().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val mailDrafts: StateFlow<List<MailEventEntity>> = c.db.mailEventDao().observePendingDrafts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val scienceReports: StateFlow<List<ScienceReportEntity>> = c.db.scienceReportDao().observeReports().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val allSkills: StateFlow<List<SkillEntity>> = c.db.skillDao().observeAllSkills().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val careerProfile: StateFlow<CareerProfileEntity?> = c.db.careerProfileDao().observeProfile().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _execMode = MutableStateFlow(c.vault.getExecutionMode())
    val execMode: StateFlow<ExecutionMode> = _execMode.asStateFlow()

    private val _llmConfig = MutableStateFlow(c.vault.getLocalLlmConfig())
    val llmConfig: StateFlow<LocalLlmConfig> = _llmConfig.asStateFlow()

    private val _hwReport = MutableStateFlow(c.hardwareProfiler.inspect())
    val hwReport: StateFlow<HardwareReport> = _hwReport.asStateFlow()

    private val _chat = MutableStateFlow<List<ChatEntry>>(emptyList())
    val chat: StateFlow<List<ChatEntry>> = _chat.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _progressText = MutableStateFlow<String?>(null)
    val progressText: StateFlow<String?> = _progressText.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _deviceChallenge = MutableStateFlow<DeviceAuthChallenge?>(null)
    val deviceChallenge: StateFlow<DeviceAuthChallenge?> = _deviceChallenge.asStateFlow()

    private val _discoveredModels = MutableStateFlow<List<DiscoveredModel>>(emptyList())
    val discoveredModels: StateFlow<List<DiscoveredModel>> = _discoveredModels.asStateFlow()

    private val _localModels = MutableStateFlow<List<File>>(emptyList())
    val localModels: StateFlow<List<File>> = _localModels.asStateFlow()

    fun toggleExecutionMode(mode: ExecutionMode) {
        c.vault.setExecutionMode(mode)
        _execMode.value = mode
        _statusMessage.value = if (mode == ExecutionMode.LOCAL_ONLY) "Mode 100% Local activé (résilient hors-ligne)." else "Mode Cloud Auto activé (avec bascule locale si coupure)."
    }

    fun updateLocalLlmConfig(cfg: LocalLlmConfig) {
        c.vault.saveLocalLlmConfig(cfg)
        _llmConfig.value = cfg
        _statusMessage.value = "Hyperparamètres sauvegardés (${cfg.backend}, ${cfg.maxNumTokens} tokens)."
    }

    fun scanHardwareAndRecommend(applySuggested: Boolean = false) {
        val rep = c.hardwareProfiler.inspect()
        _hwReport.value = rep
        if (applySuggested) {
            updateLocalLlmConfig(rep.recommendedConfig)
        } else {
            _statusMessage.value = "Hardware scanné : ${rep.socModel} | RAM libre ${rep.availRamMb} Mo."
        }
    }

    fun downloadNpuLibsForCurrentSoc(githubPat: String) {
        val folder = _hwReport.value.suggestedNpuFolder
        if (folder == null) {
            _statusMessage.value = "Aucun profil NPU QNN connu pour ce SoC (${_hwReport.value.socModel})."
            return
        }
        viewModelScope.launch {
            _busy.value = true
            if (githubPat.isNotBlank()) c.vault.setGithubPat(githubPat)
            c.hardwareProfiler.downloadNpuLibsFromRepo(folder, githubPat.ifBlank { c.vault.getGithubPat() })
                .onSuccess { msg -> _hwReport.value = c.hardwareProfiler.inspect(); _statusMessage.value = msg }
                .onFailure { e -> _statusMessage.value = "Erreur download NPU : ${e.message}" }
            _busy.value = false
        }
    }

    fun sendQuery(query: String) {
        if (query.isBlank() || _busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _chat.update { (it + ChatEntry(true, "Toi", query)).takeLast(40) }
            appendResult(c.skillRegistry.routeAndExecute(query, c.skillContext))
            _hwReport.value = c.hardwareProfiler.inspect()
            _busy.value = false
        }
    }

    fun runSkill(skillId: String, arg: String) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _chat.update { (it + ChatEntry(true, "Skill [$skillId]", arg.ifBlank { "(défaut)" })).takeLast(40) }
            appendResult(c.skillRegistry.executeSkillById(skillId, arg, c.skillContext))
            _hwReport.value = c.hardwareProfiler.inspect()
            _busy.value = false
        }
    }

    fun speakLastAnswer() { _chat.value.lastOrNull { !it.isUser }?.let { c.voiceEngine.speakFrench(it.body.take(1200)) } }

    fun createDynamicSkill(description: String) {
        if (description.isBlank() || _busy.value) return
        viewModelScope.launch {
            _busy.value = true
            c.dynamicFactory.createSkillFromIntent(description)
                .onSuccess { _statusMessage.value = "Skill créé : ${it.name}" }
                .onFailure { _statusMessage.value = "Erreur Skill Factory : ${it.message}" }
            _busy.value = false
        }
    }

    fun deleteDynamicSkill(id: String) { viewModelScope.launch { c.db.skillDao().deleteDynamicSkill(id) } }

    fun scanJobs(extraQuery: String = "") {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            runCatching { c.jobRadarEngine.scanAndStore(extraQuery) }
                .onSuccess { _statusMessage.value = "Radar terminé : $it nouvelle(s) offre(s)." }
                .onFailure { _statusMessage.value = "Erreur Radar : ${it.message}" }
            _busy.value = false
        }
    }

    fun generateApplicationPdfs(jobUid: String) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            c.appGenerator.generateForJob(jobUid)
                .onSuccess { _statusMessage.value = "CV et Lettre PDF générés !" }
                .onFailure { _statusMessage.value = "Erreur PDF : ${it.message}" }
            _busy.value = false
        }
    }

    fun finalizeJobAndCleanFiles(jobUid: String, applied: Boolean) {
        viewModelScope.launch {
            c.storageGuard.deleteApplicationArtifacts(jobUid)
            c.db.jobDao().markFinalizedAndClearPaths(jobUid, if (applied) JobStatus.APPLIED else JobStatus.IGNORED, if (applied) System.currentTimeMillis() else null)
            _statusMessage.value = if (applied) "Candidature archivée & PDF nettoyés." else "Offre ignorée & fichiers supprimés."
        }
    }

    fun startOutlookAuth() {
        viewModelScope.launch {
            _busy.value = true
            c.outlookImap.startDeviceAuth().onSuccess { _deviceChallenge.value = it }.onFailure { _statusMessage.value = it.message }
            _busy.value = false
        }
    }

    fun completeOutlookAuth() {
        val code = _deviceChallenge.value?.deviceCode ?: return
        viewModelScope.launch {
            _busy.value = true
            c.outlookImap.completeDeviceAuth(code).onSuccess { _deviceChallenge.value = null; _statusMessage.value = it }.onFailure { _statusMessage.value = it.message }
            _busy.value = false
        }
    }

    fun syncOutlookImap() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            c.outlookImap.syncInboxAndDrafts().onSuccess { _statusMessage.value = it }.onFailure { _statusMessage.value = it.message }
            _busy.value = false
        }
    }

    fun archiveMailDraft(id: String) { viewModelScope.launch { c.db.mailEventDao().archive(id) } }

    fun speakBriefing() {
        viewModelScope.launch {
            val res = c.skillRegistry.executeSkillById("voice_briefing", "", c.skillContext)
            if (res is SkillResult.Error) _statusMessage.value = res.message
        }
    }

    fun runScienceResearch(query: String, deliverableType: String) {
        if (query.isBlank() || _busy.value) return
        viewModelScope.launch {
            _busy.value = true
            c.scienceEngine.runResearch(query, deliverableType) { _progressText.value = it }
                .onSuccess { _statusMessage.value = "Livrable prêt (${it.docCount} docs) !" }
                .onFailure { _statusMessage.value = "Erreur Science : ${it.message}" }
            _progressText.value = null; _busy.value = false
        }
    }

    fun deleteScienceReport(report: ScienceReportEntity) {
        viewModelScope.launch {
            File(report.markdownPath).delete(); report.pdfPath?.let { File(it).delete() }
            c.db.scienceReportDao().deleteById(report.id)
        }
    }

    fun importCareerCorpus(uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            c.legacyImporter.importCareerCorpusFromUri(uri)
                .onSuccess { _statusMessage.value = "Corpus carrière importé ($it car.)." }
                .onFailure { _statusMessage.value = "Erreur import : ${it.message}" }
            _busy.value = false
        }
    }

    fun importCandidaturesCsv(uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            c.legacyImporter.importCandidaturesCsvFromUri(uri)
                .onSuccess { _statusMessage.value = "$it candidature(s) importée(s)." }
                .onFailure { _statusMessage.value = "Erreur CSV : ${it.message}" }
            _busy.value = false
        }
    }

    fun saveCareerCorpus(text: String) {
        viewModelScope.launch {
            val cur = careerProfile.value ?: return@launch
            c.db.careerProfileDao().saveProfile(cur.copy(corpusText = text, updatedAt = System.currentTimeMillis()))
            _statusMessage.value = "Corpus carrière sauvegardé."
        }
    }

    fun saveConfig(geminiKey: String, openAlexKey: String, ftId: String, ftSec: String, outlookEmail: String, gemmaPath: String, medDb: String, obsDb: String) {
        if (geminiKey.isNotBlank()) c.vault.setGeminiApiKey(geminiKey)
        if (openAlexKey.isNotBlank()) c.vault.setOpenAlexKey(openAlexKey)
        if (ftId.isNotBlank()) c.vault.putSecret("ft_client_id", ftId)
        if (ftSec.isNotBlank()) c.vault.putSecret("ft_client_secret", ftSec)
        if (outlookEmail.isNotBlank()) c.vault.setOutlookEmail(outlookEmail)
        if (gemmaPath.isNotBlank()) c.vault.setLocalModelPath(gemmaPath)
        if (medDb.isNotBlank()) c.vault.setMedicalDbPath(medDb)
        if (obsDb.isNotBlank()) c.vault.setObsidianDbPath(obsDb)
        _statusMessage.value = "Configuration chiffrée enregistrée."
    }

    fun refreshZeroTokenModels() {
        viewModelScope.launch {
            val key = c.vault.getGeminiApiKey().orEmpty()
            _busy.value = true
            if (key.isNotBlank()) _discoveredModels.value = c.discovery.discoverGeminiModels(key, preferQuality = false, forceRefresh = true)
            _localModels.value = c.discovery.discoverLocalModels(File("/storage/emulated/0/Download"))
            _busy.value = false
            _statusMessage.value = "${_discoveredModels.value.size} Gemini (0 token) | ${_localModels.value.size} modèle(s) local(aux)."
        }
    }

    fun selectLocalModel(path: String) {
        c.vault.setLocalModelPath(path)
        _statusMessage.value = "Modèle local : ${File(path).name}"
    }

    fun purgeRamAndTemp() {
        c.localGemma.unload(); c.voiceEngine.stopAndRelease(); c.storageGuard.cleanOrphanedTempFiles(); System.gc()
        _hwReport.value = c.hardwareProfiler.inspect()
        _statusMessage.value = "Gemma 4 / TTS déchargés et caches nettoyés."
    }

    fun clearStatus() { _statusMessage.value = null }

    fun openFile(context: Context, path: String, mime: String) {
        val file = File(path); if (!file.exists()) { _statusMessage.value = "Fichier introuvable."; return }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            .onFailure { _statusMessage.value = "Aucune application compatible." }
    }

    fun openUrl(context: Context, url: String) { if (url.isNotBlank()) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    fun copyText(context: Context, label: String, text: String) {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
        _statusMessage.value = "$label copié !"
    }

    private fun appendResult(res: SkillResult) {
        val entry = when (res) {
            is SkillResult.Markdown -> ChatEntry(false, res.title, res.content, res.modelUsed.orEmpty())
            is SkillResult.Files -> ChatEntry(false, res.title, "${res.message}\n${res.paths.joinToString("\n")}")
            is SkillResult.Error -> ChatEntry(false, "Erreur", res.message)
        }
        _chat.update { (it + entry).takeLast(40) }
    }

    companion object {
        fun factory(container: AppContainer) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LayaViewModel(container) as T
        }
    }
}
