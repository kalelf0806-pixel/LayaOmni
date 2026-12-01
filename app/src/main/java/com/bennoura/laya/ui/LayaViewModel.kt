package com.bennoura.laya.ui

import android.content.*
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import androidx.core.content.FileProvider
import androidx.lifecycle.*
import com.bennoura.laya.core.ai.*
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.di.AppContainer
import com.bennoura.laya.core.hardware.HardwareReport
import com.bennoura.laya.core.security.*
import com.bennoura.laya.core.storage.FolderStats
import com.bennoura.laya.skills.core.SkillResult
import com.bennoura.laya.skills.outlook.DeviceAuthChallenge
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

data class ChatEntry(val isUser: Boolean, val title: String, val body: String, val meta: String = "")
data class PendingAttachment(val displayName: String, val file: File?, val mimeType: String, val extractedText: String? = null)

class LayaViewModel(private val c: AppContainer, private val appContext: Context) : ViewModel() {
    val jobs: StateFlow<List<JobEntity>> = c.db.jobDao().observeActiveJobs().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val historyJobs: StateFlow<List<JobEntity>> = c.db.jobDao().observeHistoryJobs().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val mailDrafts: StateFlow<List<MailEventEntity>> = c.db.mailEventDao().observePendingDrafts().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val scienceReports: StateFlow<List<ScienceReportEntity>> = c.db.scienceReportDao().observeReports().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val savedChats: StateFlow<List<SavedChatEntity>> = c.db.savedChatDao().observeAll().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val allSkills: StateFlow<List<SkillEntity>> = c.db.skillDao().observeAllSkills().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val careerProfile: StateFlow<CareerProfileEntity?> = c.db.careerProfileDao().observeProfile().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _hasAllFilesAccess = MutableStateFlow(checkAllFilesAccess())
    val hasAllFilesAccess: StateFlow<Boolean> = _hasAllFilesAccess.asStateFlow()

    private val _execMode = MutableStateFlow(c.vault.getExecutionMode())
    val execMode: StateFlow<ExecutionMode> = _execMode.asStateFlow()

    private val _themeMode = MutableStateFlow(c.vault.getThemeMode())
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    private val _llmConfig = MutableStateFlow(c.vault.getLocalLlmConfig())
    val llmConfig: StateFlow<LocalLlmConfig> = _llmConfig.asStateFlow()

    private val _hwReport = MutableStateFlow(c.hardwareProfiler.inspect())
    val hwReport: StateFlow<HardwareReport> = _hwReport.asStateFlow()

    private val _folderStats = MutableStateFlow(c.storageGuard.inspectSubfolders())
    val folderStats: StateFlow<List<FolderStats>> = _folderStats.asStateFlow()

    private val _outlookConnected = MutableStateFlow(c.outlookImap.isConnected())
    val outlookConnected: StateFlow<Boolean> = _outlookConnected.asStateFlow()

    private val _chat = MutableStateFlow<List<ChatEntry>>(emptyList())
    val chat: StateFlow<List<ChatEntry>> = _chat.asStateFlow()

    private val _pendingAttachment = MutableStateFlow<PendingAttachment?>(null)
    val pendingAttachment: StateFlow<PendingAttachment?> = _pendingAttachment.asStateFlow()

    private val _toolResult = MutableStateFlow<ChatEntry?>(null)
    val toolResult: StateFlow<ChatEntry?> = _toolResult.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _isRecordingVoice = MutableStateFlow(false)
    val isRecordingVoice: StateFlow<Boolean> = _isRecordingVoice.asStateFlow()

    private val _progressText = MutableStateFlow<String?>(null)
    val progressText: StateFlow<String?> = _progressText.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val _deviceChallenge = MutableStateFlow<DeviceAuthChallenge?>(null)
    val deviceChallenge: StateFlow<DeviceAuthChallenge?> = _deviceChallenge.asStateFlow()

    private val _discoveredInfo = MutableStateFlow("")
    val discoveredInfo: StateFlow<String> = _discoveredInfo.asStateFlow()

    private val _localModels = MutableStateFlow<List<File>>(emptyList())
    val localModels: StateFlow<List<File>> = _localModels.asStateFlow()

    private val _debugLogs = MutableStateFlow(c.logger.readTail())
    val debugLogs: StateFlow<String> = _debugLogs.asStateFlow()

    private var activeTaskJob: Job? = null

    fun getVaultSnapshot() = c.vault
    private fun checkAllFilesAccess() = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    fun refreshOnResume() {
        val granted = checkAllFilesAccess()
        val changed = granted != _hasAllFilesAccess.value
        _hasAllFilesAccess.value = granted
        if (granted) {
            c.vault.loadFromConfigTxtIfPresent()
            _execMode.value = c.vault.getExecutionMode()
            _themeMode.value = c.vault.getThemeMode()
            _llmConfig.value = c.vault.getLocalLlmConfig()
            _outlookConnected.value = c.outlookImap.isConnected()
            if (changed) {
                c.vault.syncToConfigTxt()
                _statusMessage.value = "Accès fichiers activé : Download/LayaOmni/ & Gemma 4 prêts !"
            }
        }
        _hwReport.value = c.hardwareProfiler.inspect()
        _folderStats.value = c.storageGuard.inspectSubfolders()
    }

    fun refreshLogs() { _debugLogs.value = c.logger.readTail() }
    fun clearLogs() { c.logger.clear(); _debugLogs.value = "Logs vidés." }

    fun emergencyStopAll() {
        activeTaskJob?.cancel(); activeTaskJob = null
        c.httpClient.dispatcher.cancelAll()
        if (_isRecordingVoice.value) { c.wavRecorder.stop(); _isRecordingVoice.value = false }
        c.voiceEngine.stopOnly()
        c.localGemma.unload(); c.storageGuard.cleanOrphanedTempFiles()
        _busy.value = false; _progressText.value = null
        c.logger.info("Stop", "Arrêt d'urgence déclenché.")
        _statusMessage.value = "ARRÊT D'URGENCE : tâches, réseau, voix et modèle stoppés."
    }

    fun editMessageAndRegenerate(index: Int, newText: String) {
        val clean = newText.trim()
        if (clean.isBlank() || _busy.value) return
        val kept = _chat.value.take(index)
        _chat.value = kept
        c.localGemma.resetConversation()
        sendChatMessage(clean)
    }

    fun newConversation() {
        _chat.value = emptyList(); clearPendingAttachment(); c.localGemma.resetConversation()
        _statusMessage.value = "Nouvelle discussion démarrée."
    }

    fun saveConversationToDb() {
        val msgs = _chat.value
        if (msgs.isEmpty()) { _statusMessage.value = "Rien à sauvegarder."; return }
        viewModelScope.launch(Dispatchers.IO) {
            val title = msgs.firstOrNull { it.isUser }?.body?.take(50)?.ifBlank { "Discussion" } ?: "Discussion"
            val md = msgs.joinToString("\n\n") { "### ${it.title}\n${it.body}" }
            val id = UUID.randomUUID().toString().take(12)
            val file = File(c.storageGuard.chatDir, "chat_${id}.md").apply { writeText("# $title\n\n$md\n", Charsets.UTF_8) }
            c.db.savedChatDao().upsert(SavedChatEntity(id, title, md, file.absolutePath))
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "Discussion sauvée dans BDD & Download/LayaOmni/Chat/ !"
        }
    }

    fun attachUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val cr = appContext.contentResolver
            val mime = cr.getType(uri) ?: "application/octet-stream"
            val name = cr.query(uri, null, null, null, null)?.use { cur ->
                val idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (cur.moveToFirst() && idx >= 0) cur.getString(idx) else "fichier"
            } ?: "fichier"

            runCatching {
                when {
                    mime == "application/pdf" || name.endsWith(".pdf", true) -> {
                        val txt = cr.openInputStream(uri)?.use { c.pdfRenderer.extractTextFromPdfStream(it) }.orEmpty()
                        _pendingAttachment.value = PendingAttachment(name, null, "text/plain", txt.take(16_000))
                    }
                    mime.startsWith("text/") || name.endsWith(".txt", true) || name.endsWith(".md", true) || name.endsWith(".json", true) || name.endsWith(".py", true) || name.endsWith(".kt", true) -> {
                        val txt = cr.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                        _pendingAttachment.value = PendingAttachment(name, null, "text/plain", txt.take(16_000))
                    }
                    mime.startsWith("video/") -> {
                        val tmpVid = File(c.storageGuard.tempDir, "vid_${System.currentTimeMillis()}.mp4")
                        cr.openInputStream(uri)?.use { inp -> FileOutputStream(tmpVid).use { inp.copyTo(it) } }
                        if (c.vault.getExecutionMode() == ExecutionMode.LOCAL_ONLY || tmpVid.length() > 13_000_000L) {
                            val mmr = MediaMetadataRetriever()
                            val bmp = try { mmr.setDataSource(tmpVid.absolutePath); mmr.getFrameAtTime(1_000_000L) } finally { runCatching { mmr.release() }; tmpVid.delete() }
                            val frame = File(c.storageGuard.tempDir, "frame_${System.currentTimeMillis()}.jpg")
                            bmp?.let { FileOutputStream(frame).use { out -> it.compress(Bitmap.CompressFormat.JPEG, 85, out) }; it.recycle() }
                            _pendingAttachment.value = PendingAttachment("$name (image clé)", frame, "image/jpeg")
                        } else _pendingAttachment.value = PendingAttachment(name, tmpVid, mime)
                    }
                    else -> {
                        val tmp = File(c.storageGuard.tempDir, "att_${System.currentTimeMillis()}.${name.substringAfterLast('.', "bin")}")
                        cr.openInputStream(uri)?.use { inp -> FileOutputStream(tmp).use { inp.copyTo(it) } }
                        _pendingAttachment.value = PendingAttachment(name, tmp, mime)
                    }
                }
            }.onFailure { c.logger.error("Attach", "Erreur pièce jointe", it); _statusMessage.value = "Erreur pièce jointe : ${it.message}" }
        }
    }

    fun clearPendingAttachment() { _pendingAttachment.value?.file?.delete(); _pendingAttachment.value = null }

    /** Speak-to-Speak direct via enregistrement WAV -> IA (Gemini ou Gemma 4 Audio) -> Lecture TTS */
    fun toggleVoicePushToTalk() {
        if (_busy.value) return
        if (!_isRecordingVoice.value) {
            c.voiceEngine.stopOnly()
            val wavFile = File(c.storageGuard.tempDir, "voice_${System.currentTimeMillis()}.wav")
            c.wavRecorder.start(wavFile)
                .onSuccess { _isRecordingVoice.value = true; _statusMessage.value = "Parle maintenant, puis appuie sur Envoyer Vocal." }
                .onFailure { c.logger.error("Voice", "Start rec failed", it); _statusMessage.value = it.message }
        } else {
            val wav = c.wavRecorder.stop()
            _isRecordingVoice.value = false
            if (wav == null) { _statusMessage.value = "Audio trop court ou vide."; return }
            _pendingAttachment.value = PendingAttachment("Message vocal", wav, "audio/wav")
            sendChatMessage("Écoute cet enregistrement vocal et réponds directement à l'utilisateur en français de façon concise et naturelle.", autoSpeakReply = true)
        }
    }

    fun sendChatMessage(query: String, autoSpeakReply: Boolean = false) {
        val att = _pendingAttachment.value
        if ((query.isBlank() && att == null) || _busy.value) return
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            val labelText = buildString { if (att != null) append("[Pièce jointe: ${att.displayName}]\n"); append(query) }.trim()
            val history = _chat.value.map { ChatMessageTurn(if (it.isUser) "user" else "model", it.body) }
            _chat.update { (it + ChatEntry(true, "Toi", labelText)).takeLast(40) }

            val effectivePrompt = buildString {
                if (!att?.extractedText.isNullOrBlank()) append("Contenu du fichier '${att!!.displayName}' :\n${att.extractedText}\n\n")
                append(query.ifBlank { "Analyse cette pièce jointe de manière précise et structurée." })
            }
            val media = att?.file?.let { listOf(MultimodalMedia(it, att.mimeType)) } ?: emptyList()
            val res = c.aiRouter.generate(
                prompt = effectivePrompt,
                systemInstruction = "Tu es LayaOmni, assistant expert polyvalent. Conserve le fil de la discussion et réponds clairement.",
                mode = AiMode.FAST_ECONOMY, allowLocalFallback = true,
                history = history, media = media, keepLocalConversation = true
            )
            att?.file?.delete(); _pendingAttachment.value = null

            res.onSuccess { r ->
                _chat.update { (it + ChatEntry(false, "Laya", r.text, r.modelUsed)).takeLast(40) }
                if (autoSpeakReply) c.voiceEngine.speakFrench(r.text.take(900))
            }.onFailure { e ->
                c.logger.error("Chat", "Erreur génération", e)
                _chat.update { (it + ChatEntry(false, "Erreur", e.message ?: "Échec IA")).takeLast(40) }
            }
            _hwReport.value = c.hardwareProfiler.inspect(); _busy.value = false
        }
    }

    fun runToolInDirectory(skillId: String, arg: String) {
        if (_busy.value) return
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            val res = c.skillRegistry.executeSkillById(skillId, arg, c.skillContext)
            if (res is SkillResult.Error) c.logger.error("Tool:$skillId", res.message)
            _toolResult.value = when (res) {
                is SkillResult.Markdown -> ChatEntry(false, res.title, res.content, res.modelUsed.orEmpty())
                is SkillResult.Files -> ChatEntry(false, res.title, "${res.message}\n${res.paths.joinToString("\n")}")
                is SkillResult.Error -> ChatEntry(false, "Erreur", res.message)
            }
            _folderStats.value = c.storageGuard.inspectSubfolders(); _busy.value = false
        }
    }

    fun toggleExecutionMode(mode: ExecutionMode) { c.vault.setExecutionMode(mode); _execMode.value = mode }
    fun setThemeMode(t: AppThemeMode) { c.vault.setThemeMode(t); _themeMode.value = t }

    fun updateLocalLlmConfig(cfg: LocalLlmConfig) {
        c.vault.saveLocalLlmConfig(cfg); _llmConfig.value = cfg
        _statusMessage.value = "Hyperparamètres sauvegardés (config_laya.txt)."
    }

    fun scanHardwareAndRecommend(applySuggested: Boolean) {
        val rep = c.hardwareProfiler.inspect(); _hwReport.value = rep
        if (applySuggested) updateLocalLlmConfig(rep.recommendedConfig)
        else _statusMessage.value = "Hardware : ${rep.socModel} | RAM libre ${rep.availRamMb} Mo."
    }

    fun downloadNpuLibsForCurrentSoc(githubPat: String) {
        val folder = _hwReport.value.suggestedNpuFolder ?: return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            if (githubPat.isNotBlank()) c.vault.setGithubPat(githubPat)
            c.hardwareProfiler.downloadNpuLibsFromRepo(folder, githubPat.ifBlank { c.vault.getGithubPat() })
                .onSuccess { _hwReport.value = c.hardwareProfiler.inspect(); _statusMessage.value = it }
                .onFailure { c.logger.error("NPU", "Download QNN échoué", it); _statusMessage.value = "Erreur NPU : ${it.message}" }
            _busy.value = false
        }
    }

    fun createDynamicSkill(description: String) {
        if (description.isBlank() || _busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            c.dynamicFactory.createSkillFromIntent(description)
                .onSuccess { _statusMessage.value = "Skill créé : ${it.name}" }
                .onFailure { c.logger.error("SkillFactory", "Échec", it); _statusMessage.value = "Erreur Skill Factory : ${it.message}" }
            _busy.value = false
        }
    }

    fun deleteDynamicSkill(id: String) { viewModelScope.launch { c.db.skillDao().deleteDynamicSkill(id) } }

    fun scanJobsAndAutoPdf(extraQuery: String = "", autoPdf: Boolean = true) {
        if (_busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            _progressText.value = "Radar multi-sources en cours..."
            val found = runCatching { c.jobRadarEngine.scanAndStore(extraQuery) }
                .onFailure { c.logger.error("JobRadar", "Échec scan", it); _statusMessage.value = "Erreur Radar : ${it.message}" }
                .getOrDefault(0)
            if (autoPdf) {
                val pending = c.db.jobDao().getAllJobsSnapshot().filter { it.status == JobStatus.NEW }.sortedByDescending { it.score }
                var ok = 0
                for ((idx, j) in pending.withIndex()) {
                    if (!isActive) break
                    _progressText.value = "Génération PDF ${idx + 1}/${pending.size} : ${j.title.take(35)}..."
                    c.appGenerator.generateForJob(j.uid).onSuccess { ok++ }.onFailure { c.logger.error("BatchPDF", j.title, it) }
                }
                _folderStats.value = c.storageGuard.inspectSubfolders()
                _statusMessage.value = "Radar : $found nouvelle(s) | $ok/${pending.size} dossier(s) PDF prêts."
            } else {
                _statusMessage.value = "Radar terminé : $found nouvelle(s) offre(s)."
            }
            _progressText.value = null
            _busy.value = false
        }
    }

    fun generateAllPendingPdfs() {
        if (_busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            val pending = c.db.jobDao().getAllJobsSnapshot().filter { it.status == JobStatus.NEW }.sortedByDescending { it.score }
            var ok = 0
            for ((idx, j) in pending.withIndex()) {
                if (!isActive) break
                _progressText.value = "Génération PDF ${idx + 1}/${pending.size} : ${j.title.take(35)}..."
                c.appGenerator.generateForJob(j.uid).onSuccess { ok++ }.onFailure { c.logger.error("BatchPDF", j.title, it) }
            }
            _progressText.value = null
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "$ok/${pending.size} dossier(s) CV+LM PDF générés !"
            _busy.value = false
        }
    }

    fun saveCodeBlock(lang: String, code: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ext = when (lang.lowercase()) { "python", "py" -> "py"; "sh", "bash" -> "sh"; "kotlin", "kt" -> "kt"; "json" -> "json"; "sql" -> "sql"; else -> "txt" }
            val file = File(c.storageGuard.chatDir, "script_${System.currentTimeMillis() / 1000}.$ext")
            file.writeText(code, Charsets.UTF_8)
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "Téléchargé : Download/LayaOmni/Chat/${file.name}"
        }
    }

    fun saveEntryAsFile(entry: ChatEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            val fence = "```"
            val sIdx = entry.body.indexOf(fence)
            val eIdx = if (sIdx >= 0) entry.body.indexOf(fence, sIdx + 3) else -1
            val (ext, content) = if (sIdx >= 0 && eIdx > sIdx) {
                val inner = entry.body.substring(sIdx + 3, eIdx)
                val nl = inner.indexOf('\n')
                val lang = if (nl > 0) inner.substring(0, nl).trim().lowercase() else ""
                val code = if (nl >= 0) inner.substring(nl + 1) else inner
                val e = when (lang) { "python", "py" -> "py"; "sh", "bash" -> "sh"; "kotlin", "kt" -> "kt"; "json" -> "json"; else -> "txt" }
                e to code
            } else {
                "md" to "# ${entry.title}\n\n${entry.body}\n"
            }
            val file = File(c.storageGuard.chatDir, "laya_${System.currentTimeMillis() / 1000}.$ext")
            file.writeText(content, Charsets.UTF_8)
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "Enregistré : Download/LayaOmni/Chat/${file.name}"
        }
    }

    suspend fun searchMedicalRaw(query: String): String {
        val medPath = listOf(c.vault.getMedicalDbPath(), "/storage/emulated/0/Download/BDDs/medical_fts.db", "/storage/emulated/0/Download/medical_fts.db")
            .firstOrNull { File(it).exists() } ?: c.vault.getMedicalDbPath()
        return c.offlineReader.searchDatabase(medPath, query, limit = 5).getOrElse { "Erreur : ${it.localizedMessage}" }
    }

    fun scanJobs(extraQuery: String = "") {
        if (_busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            runCatching { c.jobRadarEngine.scanAndStore(extraQuery) }
                .onSuccess { _statusMessage.value = "Radar terminé : $it nouvelle(s) offre(s)." }
                .onFailure { c.logger.error("JobRadar", "Échec scan", it); _statusMessage.value = "Erreur Radar : ${it.message}" }
            _busy.value = false
        }
    }

    fun generateApplicationPdfs(jobUid: String) {
        if (_busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            c.appGenerator.generateForJob(jobUid)
                .onSuccess { (cv, cl) ->
                    c.logger.info("CareerPDF", "Générés : ${cv.name} (${cv.length()}o), ${cl.name} (${cl.length()}o)")
                    _folderStats.value = c.storageGuard.inspectSubfolders()
                    _statusMessage.value = "CV et Lettre PDF prêts (${cv.length() / 1024} Ko) !"
                }
                .onFailure { c.logger.error("CareerPDF", "Échec génération PDF", it); _statusMessage.value = "Erreur PDF : ${it.message}" }
            _busy.value = false
        }
    }

    fun clearJobsDatabase() {
        viewModelScope.launch(Dispatchers.IO) {
            c.db.jobDao().clearAll()
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "Base Emploi réinitialisée (vierge)."
        }
    }

    fun finalizeJobAndCleanFiles(jobUid: String, applied: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            c.db.jobDao().getById(jobUid)?.let { c.appGenerator.recordStatusInCsv(it, if (applied) "POSTULE" else "IGNORE") }
            c.storageGuard.deleteApplicationArtifacts(jobUid)
            c.db.jobDao().markFinalizedAndClearPaths(jobUid, if (applied) JobStatus.APPLIED else JobStatus.IGNORED, if (applied) System.currentTimeMillis() else null)
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = if (applied) "Postulé enregistré dans CSV & fichiers supprimés." else "Offre ignorée & fichiers supprimés."
        }
    }

    fun startOutlookAuth() {
        activeTaskJob = viewModelScope.launch {
            _busy.value = true; c.outlookImap.startDeviceAuth().onSuccess { _deviceChallenge.value = it }.onFailure { c.logger.error("Outlook", "Auth", it); _statusMessage.value = it.message }; _busy.value = false
        }
    }

    fun completeOutlookAuth() {
        val code = _deviceChallenge.value?.deviceCode ?: return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            c.outlookImap.completeDeviceAuth(code).onSuccess {
                _deviceChallenge.value = null; _outlookConnected.value = c.outlookImap.isConnected(); _statusMessage.value = it
            }.onFailure { c.logger.error("Outlook", "Complete auth", it); _statusMessage.value = it.message }
            _busy.value = false
        }
    }

    fun syncOutlookImap() {
        if (_busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true; c.outlookImap.syncInboxAndDrafts().onSuccess { _statusMessage.value = it }.onFailure { c.logger.error("Outlook", "Sync", it); _statusMessage.value = it.message }; _busy.value = false
        }
    }

    fun archiveMailDraft(id: String) { viewModelScope.launch { c.db.mailEventDao().archive(id) } }
    fun speakBriefing() { viewModelScope.launch { c.skillRegistry.executeSkillById("voice_briefing", "", c.skillContext) } }
    fun speakLastAnswer() { _chat.value.lastOrNull { !it.isUser }?.let { c.voiceEngine.speakFrench(it.body.take(1000)) } }

    fun runScienceResearch(query: String, deliverableType: String) {
        if (query.isBlank() || _busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            c.scienceEngine.runResearch(query, deliverableType) { _progressText.value = it }
                .onSuccess { c.logger.info("Science", "OK: ${it.pdfPath}"); _folderStats.value = c.storageGuard.inspectSubfolders(); _statusMessage.value = "Livrable prêt (${it.docCount} docs) dans Science/ !" }
                .onFailure { c.logger.error("Science", "Échec recherche", it); _statusMessage.value = "Erreur Science : ${it.message}" }
            _progressText.value = null; _busy.value = false
        }
    }

    fun deleteScienceReport(report: ScienceReportEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            File(report.markdownPath).delete(); report.pdfPath?.let { File(it).delete() }
            c.db.scienceReportDao().deleteById(report.id); _folderStats.value = c.storageGuard.inspectSubfolders()
        }
    }

    fun importCareerCorpus(uri: Uri) {
        viewModelScope.launch { _busy.value = true; c.legacyImporter.importCareerCorpusFromUri(uri).onSuccess { _statusMessage.value = "Corpus importé ($it car.)." }.onFailure { _statusMessage.value = it.message }; _busy.value = false }
    }

    fun importCandidaturesCsv(uri: Uri) {
        viewModelScope.launch { _busy.value = true; c.legacyImporter.importCandidaturesCsvFromUri(uri).onSuccess { _statusMessage.value = "$it candidature(s) importée(s)." }.onFailure { _statusMessage.value = it.message }; _busy.value = false }
    }

    fun saveCareerCorpus(text: String) {
        viewModelScope.launch {
            val cur = careerProfile.value ?: return@launch
            c.db.careerProfileDao().saveProfile(cur.copy(corpusText = text, updatedAt = System.currentTimeMillis()))
            _statusMessage.value = "Corpus carrière sauvegardé."
        }
    }

    fun saveConfig(geminiKeysRaw: String, ftId: String, ftSec: String, outlookEmail: String, gemmaPath: String, medDb: String) {
        c.vault.setGeminiKeysRaw(geminiKeysRaw); c.vault.setFtClientId(ftId); c.vault.setFtClientSecret(ftSec)
        if (outlookEmail.isNotBlank()) c.vault.setOutlookEmail(outlookEmail)
        if (gemmaPath.isNotBlank()) c.vault.setLocalModelPath(gemmaPath)
        if (medDb.isNotBlank()) c.vault.setMedicalDbPath(medDb)
        c.vault.syncToConfigTxt()
        _statusMessage.value = "Tout sauvegardé dans ${c.storageGuard.configTxtFile.absolutePath}"
    }

    fun refreshZeroTokenMultiKeyTest() {
        viewModelScope.launch {
            val keys = c.vault.getGeminiApiKeys()
            _busy.value = true
            val sb = StringBuilder()
            keys.forEachIndexed { idx, k ->
                val list = c.discovery.discoverGeminiModels(k, preferQuality = false, forceRefresh = true)
                sb.append("Clé #${idx + 1}: ${list.size} modèles (0 token)")
                if (list.isNotEmpty()) sb.append(" [${list.take(3).joinToString { it.id }}]")
                sb.append("\n")
            }
            if (c.discovery.liveAudioModels.isNotEmpty()) sb.append("API Live (Illimité): ${c.discovery.liveAudioModels.joinToString()}")
            _localModels.value = c.discovery.discoverLocalModels(File("/storage/emulated/0/Download"))
            _discoveredInfo.value = sb.toString().trim().ifBlank { "Aucune clé API Gemini renseignée." }
            _busy.value = false
        }
    }

    fun selectLocalModel(path: String) { c.vault.setLocalModelPath(path); _statusMessage.value = "Modèle local : ${File(path).name}" }

    fun purgeRamAndTemp() {
        c.localGemma.unload(); c.voiceEngine.stopAndRelease(); c.storageGuard.cleanOrphanedTempFiles(); System.gc()
        _hwReport.value = c.hardwareProfiler.inspect(); _folderStats.value = c.storageGuard.inspectSubfolders()
        _statusMessage.value = "RAM libérée et dossier Temp/ vidé."
    }

    fun clearStatus() { _statusMessage.value = null }

    fun openFile(context: Context, path: String, mime: String) {
        val file = File(path); if (!file.exists()) { _statusMessage.value = "Fichier introuvable : $path"; return }
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { c.logger.error("OpenFile", "Échec ouverture $path", it); _statusMessage.value = "Ouverture impossible : ${it.message}" }
    }

    fun openUrl(context: Context, url: String) { if (url.isNotBlank()) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }

    fun copyText(context: Context, label: String, text: String) {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text))
        _statusMessage.value = "$label copié !"
    }

    companion object {
        fun factory(container: AppContainer, context: Context) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LayaViewModel(container, context.applicationContext) as T
        }
    }
}
