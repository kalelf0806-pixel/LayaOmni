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
import com.bennoura.laya.skills.core.SkillResult
import com.bennoura.laya.skills.outlook.DeviceAuthChallenge
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import java.io.File

data class ChatEntry(val isUser: Boolean, val title: String, val body: String, val meta: String = "")

class LayaViewModel(private val c: AppContainer) : ViewModel() {
    val jobs: StateFlow<List<JobEntity>> = c.db.jobDao().observeActiveJobs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val mailDrafts: StateFlow<List<MailEventEntity>> = c.db.mailEventDao().observePendingDrafts()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val scienceReports: StateFlow<List<ScienceReportEntity>> = c.db.scienceReportDao().observeReports()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allSkills: StateFlow<List<SkillEntity>> = c.db.skillDao().observeAllSkills()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val careerProfile: StateFlow<CareerProfileEntity?> = c.db.careerProfileDao().observeProfile()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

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

    fun sendQuery(query: String) {
        if (query.isBlank() || _busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _chat.update { (it + ChatEntry(true, "Toi", query)).takeLast(40) }
            val res = c.skillRegistry.routeAndExecute(query, c.skillContext)
            appendResult(res)
            _busy.value = false
        }
    }

    fun runSkill(skillId: String, arg: String) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _chat.update { (it + ChatEntry(true, "Skill [$skillId]", arg.ifBlank { "(défaut)" })).takeLast(40) }
            val res = c.skillRegistry.executeSkillById(skillId, arg, c.skillContext)
            appendResult(res)
            _busy.value = false
        }
    }

    fun speakLastAnswer() {
        val last = _chat.value.lastOrNull { !it.isUser } ?: return
        c.voiceEngine.speakFrench(last.body.take(1200))
    }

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

    fun deleteDynamicSkill(id: String) {
        viewModelScope.launch { c.db.skillDao().deleteDynamicSkill(id) }
    }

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
            c.outlookImap.startDeviceAuth()
                .onSuccess { _deviceChallenge.value = it }
                .onFailure { _statusMessage.value = "Erreur OAuth Outlook : ${it.message}" }
            _busy.value = false
        }
    }

    fun completeOutlookAuth() {
        val code = _deviceChallenge.value?.deviceCode ?: return
        viewModelScope.launch {
            _busy.value = true
            c.outlookImap.completeDeviceAuth(code)
                .onSuccess { _deviceChallenge.value = null; _statusMessage.value = it }
                .onFailure { _statusMessage.value = it.message }
            _busy.value = false
        }
    }

    fun syncOutlookImap() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            c.outlookImap.syncInboxAndDrafts()
                .onSuccess { _statusMessage.value = it }
                .onFailure { _statusMessage.value = it.message }
            _busy.value = false
        }
    }

    fun archiveMailDraft(id: String) {
        viewModelScope.launch { c.db.mailEventDao().archive(id) }
    }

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
            c.scienceEngine.runResearch(query, deliverableType) { step -> _progressText.value = step }
                .onSuccess { _statusMessage.value = "Livrable prêt (${it.docCount} docs) !" }
                .onFailure { _statusMessage.value = "Erreur Science : ${it.message}" }
            _progressText.value = null
            _busy.value = false
        }
    }

    fun deleteScienceReport(report: ScienceReportEntity) {
        viewModelScope.launch {
            File(report.markdownPath).delete()
            report.pdfPath?.let { File(it).delete() }
            c.db.scienceReportDao().deleteById(report.id)
        }
    }

    fun importCareerCorpus(uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            c.legacyImporter.importCareerCorpusFromUri(uri)
                .onSuccess { _statusMessage.value = "Corpus carrière importé ($it car.)." }
                .onFailure { _statusMessage.value = "Erreur import corpus : ${it.message}" }
            _busy.value = false
        }
    }

    fun importCandidaturesCsv(uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            c.legacyImporter.importCandidaturesCsvFromUri(uri)
                .onSuccess { _statusMessage.value = "$it candidature(s) importée(s) du CSV." }
                .onFailure { _statusMessage.value = "Erreur import CSV : ${it.message}" }
            _busy.value = false
        }
    }

    fun saveCareerCorpus(text: String) {
        viewModelScope.launch {
            val cur = careerProfile.value ?: return@launch
            c.db.careerProfileDao().saveProfile(cur.copy(corpusText = text, updatedAt = System.currentTimeMillis()))
            _statusMessage.value = "Corpus carrière sauvegardé (isolé de la recherche)."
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
        _statusMessage.value = "Configuration chiffrée et enregistrée."
    }

    fun refreshZeroTokenModels() {
        viewModelScope.launch {
            val key = c.vault.getGeminiApiKey().orEmpty()
            if (key.isBlank()) {
                _statusMessage.value = "Enregistre d'abord ta clé API Gemini."
                return@launch
            }
            _busy.value = true
            _discoveredModels.value = c.discovery.discoverGeminiModels(key, preferQuality = false, forceRefresh = true)
            _localModels.value = c.discovery.discoverLocalModels(File("/storage/emulated/0/Download"))
            _busy.value = false
            _statusMessage.value = "${_discoveredModels.value.size} modèle(s) Gemini (0 token) + ${_localModels.value.size} local(aux)."
        }
    }

    fun selectLocalModel(path: String) {
        c.vault.setLocalModelPath(path)
        _statusMessage.value = "Modèle local sélectionné : ${File(path).name}"
    }

    fun purgeRamAndTemp() {
        c.localGemma.unload()
        c.voiceEngine.stopAndRelease()
        c.storageGuard.cleanOrphanedTempFiles()
        System.gc()
        _statusMessage.value = "Gemma 4 / TTS déchargés et caches nettoyés."
    }

    fun clearStatus() { _statusMessage.value = null }

    fun openFile(context: Context, path: String, mime: String) {
        val file = File(path)
        if (!file.exists()) { _statusMessage.value = "Fichier introuvable."; return }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching { context.startActivity(intent) }.onFailure { _statusMessage.value = "Aucune application compatible." }
    }

    fun openUrl(context: Context, url: String) {
        if (url.isNotBlank()) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    fun copyText(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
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
