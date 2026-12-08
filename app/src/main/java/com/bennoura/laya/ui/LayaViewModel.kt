package com.bennoura.laya.ui

import android.content.*
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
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
import com.bennoura.laya.skills.science.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

data class ChatEntry(val isUser: Boolean, val title: String, val body: String, val meta: String = "", val imagePath: String? = null, val audioPath: String? = null, val webContext: String? = null, val filePathToOpen: String? = null)
data class PendingAttachment(val id: String = UUID.randomUUID().toString(), val displayName: String, val file: File?, val mimeType: String, val extractedText: String? = null)

data class QuotaModelRow(
    val id: String,
    val usedToday: Int,
    val rpdLimit: Int,
    val remaining: Int,
    val blocked: Boolean,
    val cooldownSec: Int,
    val rpmUsed: Int = 0,
    val rpmLimit: Int = 0,
    val tpmUsed: Int = 0,
    val tpmLimit: Int = 0,
    val markovPct: Int = 50,
    val latencyMs: Long = 0L
)

data class QuotaKeySummary(
    val keyIndex: Int,
    val totalModels: Int,
    val activeModels: Int,
    val geminiRemainingRpd: Int,
    val geminiTotalRpd: Int,
    val gemmaRemainingRpd: Int,
    val gemmaTotalRpd: Int,
    val blockedCount: Int,
    val cooldownCount: Int,
    val models: List<QuotaModelRow>
)

data class OrchestratorModelOption(
    val id: String,
    val nature: ModelNature,
    val healthyKeys: Int,
    val totalKeys: Int,
    val remainingRpd: Int,
    val totalRpd: Int,
    val rpmPerKey: Int,
    val rpmRemainingSum: Int,
    val tpmPerKey: Int,
    val maxCooldownSec: Int,
    val inputLimit: Int,
    val outputLimit: Int,
    val supportsThinking: Boolean,
    val markovPct: Int = 50,
    val avgLatencyMs: Long = 0L
)

data class QuotaDashboardState(
    val pacificDay: String,
    val nextResetEpochMs: Long,
    val nextResetParisLabel: String,
    val keys: List<QuotaKeySummary>,
    val liveAudioModels: List<String>,
    val mediaModelsSummary: String = "",
    val loading: Boolean = false
)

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

    private val _webSearchEnabled = MutableStateFlow(true)
    val webSearchEnabled: StateFlow<Boolean> = _webSearchEnabled.asStateFlow()

    fun toggleWebSearch() { _webSearchEnabled.value = !_webSearchEnabled.value }

    private val _themeMode = MutableStateFlow(c.vault.getThemeMode())
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    private val _llmConfig = MutableStateFlow(c.vault.getLocalLlmConfig())
    val llmConfig: StateFlow<LocalLlmConfig> = _llmConfig.asStateFlow()

    private val _hwReport = MutableStateFlow(c.hardwareProfiler.inspect())
    val hwReport: StateFlow<HardwareReport> = _hwReport.asStateFlow()

    private val _folderStats = MutableStateFlow<List<FolderStats>>(emptyList())
    val folderStats: StateFlow<List<FolderStats>> = _folderStats.asStateFlow()

    private val _outlookConnected = MutableStateFlow(c.outlookImap.isConnected())
    val outlookConnected: StateFlow<Boolean> = _outlookConnected.asStateFlow()

    private val _chat = MutableStateFlow<List<ChatEntry>>(emptyList())
    val chat: StateFlow<List<ChatEntry>> = _chat.asStateFlow()

    private val _pendingAttachments = MutableStateFlow<List<PendingAttachment>>(emptyList())
    val pendingAttachments: StateFlow<List<PendingAttachment>> = _pendingAttachments.asStateFlow()

    private val _activeSkill = MutableStateFlow<SkillEntity?>(null)
    val activeSkill: StateFlow<SkillEntity?> = _activeSkill.asStateFlow()

    private val _pinnedSkillIds = MutableStateFlow(c.vault.getPinnedSkillIds())
    val pinnedSkillIds: StateFlow<Set<String>> = _pinnedSkillIds.asStateFlow()

    private val _quotaDashboard = MutableStateFlow<QuotaDashboardState?>(null)
    val quotaDashboard: StateFlow<QuotaDashboardState?> = _quotaDashboard.asStateFlow()

    private val _probeSummary = MutableStateFlow<String?>(null)
    val probeSummary: StateFlow<String?> = _probeSummary.asStateFlow()

    private val _orchestratorModelId = MutableStateFlow(c.vault.getOrchestratorModelId())
    val orchestratorModelId: StateFlow<String> = _orchestratorModelId.asStateFlow()

    private val _orchestratorOptions = MutableStateFlow<List<OrchestratorModelOption>>(emptyList())
    val orchestratorOptions: StateFlow<List<OrchestratorModelOption>> = _orchestratorOptions.asStateFlow()

    private val _ttsVoiceName = MutableStateFlow(c.vault.getTtsVoiceName())
    val ttsVoiceName: StateFlow<String> = _ttsVoiceName.asStateFlow()

    private val _memoryEnabled = MutableStateFlow(c.vault.getMemoryEnabled())
    val memoryEnabled: StateFlow<Boolean> = _memoryEnabled.asStateFlow()

    private val _memoryTraces = MutableStateFlow<List<MemoryTrace>>(emptyList())
    val memoryTraces: StateFlow<List<MemoryTrace>> = _memoryTraces.asStateFlow()

    private val _toolResult = MutableStateFlow<ChatEntry?>(null)
    val toolResult: StateFlow<ChatEntry?> = _toolResult.asStateFlow()

    private val _activeDirectorySkill = MutableStateFlow<SkillEntity?>(null)
    val activeDirectorySkill: StateFlow<SkillEntity?> = _activeDirectorySkill.asStateFlow()

    private val _toolConversation = MutableStateFlow<List<ChatEntry>>(emptyList())
    val toolConversation: StateFlow<List<ChatEntry>> = _toolConversation.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _isRecordingVoice = MutableStateFlow(false)
    val isRecordingVoice: StateFlow<Boolean> = _isRecordingVoice.asStateFlow()

    private val _isDictating = MutableStateFlow(false)
    val isDictating: StateFlow<Boolean> = _isDictating.asStateFlow()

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

    // Science multi-fichiers & Médical Akinator
    private val _scienceLocalFiles = MutableStateFlow<List<LocalSourceDoc>>(emptyList())
    val scienceLocalFiles: StateFlow<List<LocalSourceDoc>> = _scienceLocalFiles.asStateFlow()

    private val _medicalSearchResults = MutableStateFlow<List<MedicalRecord>>(emptyList())
    val medicalSearchResults: StateFlow<List<MedicalRecord>> = _medicalSearchResults.asStateFlow()

    private val _selectedMedicalRecord = MutableStateFlow<MedicalRecord?>(null)
    val selectedMedicalRecord: StateFlow<MedicalRecord?> = _selectedMedicalRecord.asStateFlow()

    private val _akinatorSession = MutableStateFlow<AkinatorSession?>(null)
    val akinatorSession: StateFlow<AkinatorSession?> = _akinatorSession.asStateFlow()

    private val _medicalAiExplanation = MutableStateFlow<String?>(null)
    val medicalAiExplanation: StateFlow<String?> = _medicalAiExplanation.asStateFlow()

    private var activeTaskJob: Job? = null

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _folderStats.value = c.storageGuard.inspectSubfolders()
        }
        if (c.vault.getExecutionMode() != ExecutionMode.LOCAL_ONLY && c.vault.getGeminiApiKeys().isNotEmpty()) {
            refreshQuotaDashboard(forceDiscover = false)
        }
        refreshMemoryTraces()
    }

    fun onAppBackgrounded() {
        if (_isRecordingVoice.value) { c.wavRecorder.stop(); _isRecordingVoice.value = false }
        if (_isDictating.value) { c.speechHelper.stop(); _isDictating.value = false }
        c.voiceEngine.stopAndRelease()
        if (!_busy.value) {
            c.localGemma.unload()
        }
    }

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
            _pinnedSkillIds.value = c.vault.getPinnedSkillIds()
            _orchestratorModelId.value = c.vault.getOrchestratorModelId()
            _ttsVoiceName.value = c.vault.getTtsVoiceName()
            _memoryEnabled.value = c.vault.getMemoryEnabled()
            refreshMemoryTraces()
            viewModelScope.launch { c.dynamicFactory.syncSkillsFromDisk(); c.legacyImporter.autoImportFromEmploiDirIfNeeded(c.storageGuard.emploiDir) }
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
        if (_isDictating.value) { c.speechHelper.stop(); _isDictating.value = false }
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
        _chat.value = emptyList(); clearAllPendingAttachments(); c.localGemma.resetConversation()
        _activeSkill.value = null
        _statusMessage.value = "Nouvelle discussion démarrée."
    }

    fun activateSkillInChat(skill: SkillEntity) {
        _activeSkill.value = skill
        if (_activeDirectorySkill.value?.id == skill.id && _toolConversation.value.isNotEmpty()) {
            _chat.value = _toolConversation.value
        }
        _statusMessage.value = "Skill actif : ${skill.name}. Envoie ta demande ou appuie sur Quitter."
    }

    fun exitActiveSkill() {
        val prev = _activeSkill.value?.name
        if (_busy.value) activeTaskJob?.cancel()
        _busy.value = false
        _activeSkill.value = null
        _activeDirectorySkill.value = null
        _toolConversation.value = emptyList()
        _toolResult.value = null
        _statusMessage.value = if (prev != null) "Sorti du skill « $prev »." else "Skill fermé."
    }

    fun clearToolResult() { _toolResult.value = null; _activeDirectorySkill.value = null; _toolConversation.value = emptyList() }

    fun probeLiveModels(silent: Boolean = false) {
        val keys = c.vault.getGeminiApiKeys()
        if (keys.isEmpty()) { if (!silent) _statusMessage.value = "Aucune clé API Gemini."; return }
        viewModelScope.launch {
            _quotaDashboard.update { it?.copy(loading = true) }
            val ptDay = c.aiRouter.pacificDay()
            val report = c.discovery.probeAllKeysMatrix(keys, c.aiRouter::keyHash8, ptDay, c.db.aiQuotaDao())
            c.vault.setLastProbeDay(ptDay)
            _probeSummary.value = report
            refreshQuotaDashboard(forceDiscover = false)
            if (!silent) _statusMessage.value = "Matrice Live terminée sur ${keys.size} clé(s) (zéro quarantaine)."
        }
    }

    fun clearProbeSummary() { _probeSummary.value = null }

    fun setOrchestratorModel(id: String) {
        c.vault.setOrchestratorModelId(id)
        _orchestratorModelId.value = id
        _statusMessage.value = if (id.isBlank()) "Orchestrateur désactivé (routage direct 0 appel extra)." else "Orchestrateur sélectionné : $id"
    }

    fun setTtsVoice(name: String) {
        c.vault.setTtsVoiceName(name)
        _ttsVoiceName.value = name
        _statusMessage.value = "Voix Google TTS sélectionnée : $name"
    }

    fun testTtsVoice(name: String) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _progressText.value = "Test voix $name..."
            c.vault.setTtsVoiceName(name)
            _ttsVoiceName.value = name
            val res = c.aiRouter.generate(
                prompt = "génère un audio : Bonjour Ali, voici la voix $name de LayaOmni.",
                mode = AiMode.FAST_ECONOMY,
                allowLocalFallback = false
            )
            _progressText.value = null
            _busy.value = false
            res.onSuccess { r ->
                val p = r.generatedAudioPath
                if (!p.isNullOrBlank()) {
                    runCatching {
                        MediaPlayer().apply {
                            setDataSource(p)
                            prepare()
                            setOnCompletionListener { it.release() }
                            setOnErrorListener { mp, _, _ -> mp.release(); true }
                            start()
                        }
                    }.onFailure { _statusMessage.value = "Audio créé : ${File(p).name}" }
                }
            }.onFailure { _statusMessage.value = "Erreur TTS : ${it.message}" }
        }
    }

    fun toggleMemoryEnabled() {
        val next = !_memoryEnabled.value
        c.vault.setMemoryEnabled(next)
        _memoryEnabled.value = next
        _statusMessage.value = if (next) "Mémoire Cognitive activée (FTS5 + BM25)." else "Mémoire Cognitive en pause (0 token injecté)."
    }

    fun refreshMemoryTraces() {
        viewModelScope.launch { _memoryTraces.value = c.cognitiveMemory.listAll(40) }
    }

    fun addManualMemoryTrace(domaine: String, entites: String, statut: String, contenu: String) {
        if (contenu.isBlank()) return
        viewModelScope.launch {
            c.cognitiveMemory.addTrace(domaine, entites, entites, "", statut, 4, "Manuel", contenu)
                .onSuccess {
                    refreshMemoryTraces()
                    _folderStats.value = c.storageGuard.inspectSubfolders()
                    _statusMessage.value = "Souvenir enregistré dans Memoire/laya_memory_fts.db"
                }
                .onFailure { _statusMessage.value = "Erreur mémoire : ${it.message}" }
        }
    }

    fun toggleMemoryTraceStatus(rowId: Long) {
        viewModelScope.launch {
            val next = c.cognitiveMemory.toggleStatus(rowId)
            refreshMemoryTraces()
            if (next != null) _statusMessage.value = "Souvenir passé en statut : $next"
        }
    }

    fun deleteSavedChat(sc: SavedChatEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            File(sc.filePath).delete()
            c.db.savedChatDao().deleteById(sc.id)
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "Archive supprimée."
        }
    }

    fun loadSavedChatIntoChat(sc: SavedChatEntity) {
        val blocks = sc.markdownBody.split(Regex("(?=^### )", RegexOption.MULTILINE)).map { it.trim() }.filter { it.isNotBlank() }
        val entries = blocks.map { blk ->
            val nl = blk.indexOf('\n')
            val hdr = (if (nl >= 0) blk.substring(0, nl) else blk).removePrefix("### ").trim()
            val body = if (nl >= 0) blk.substring(nl + 1).trim() else ""
            ChatEntry(isUser = hdr.startsWith("Toi"), title = hdr, body = body)
        }
        if (entries.isNotEmpty()) {
            _chat.value = entries.takeLast(40)
            _activeSkill.value = null
            _statusMessage.value = "Archive « ${sc.title} » rechargée dans Laya."
        }
    }

    fun deleteMemoryTrace(rowId: Long) {
        viewModelScope.launch {
            c.cognitiveMemory.deleteTrace(rowId)
            refreshMemoryTraces()
        }
    }

    fun memorizeCurrentChat() {
        val msgs = _chat.value
        if (msgs.isEmpty() || _busy.value) { _statusMessage.value = "Rien à mémoriser."; return }
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            _progressText.value = "Consolidation mémoire cognitive..."
            val transcript = msgs.takeLast(10).joinToString("\n") { "${it.title}: ${it.body.take(800)}" }
            val prompt = """Extrais UNE trace mnésique structurée de cette discussion en appliquant la Charte Cognitive (Règle de la Mention : si une piste a échoué/été abandonnée, mets statut="ABANDONNÉ", sinon "ACTIF").
JSON strict : {"domaine":"","entites":"entité1, entité2","mots_cles":"mot1, mot2, mot3","liens_assoc":"concept lié","statut":"ACTIF|ABANDONNÉ","valence":4,"contenu":"résumé factuel concis et datable"}

DISCUSSION :
$transcript"""
            val aiRes = c.aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, allowLocalFallback = true)
            val parsed = aiRes.getOrNull()?.let { r ->
                runCatching {
                    val s = r.text.indexOf('{'); val e = r.text.lastIndexOf('}')
                    val raw = if (s >= 0 && e > s) r.text.substring(s, e + 1) else r.text
                    Json { ignoreUnknownKeys = true }.parseToJsonElement(raw).jsonObject
                }.getOrNull()
            }
            val dom = parsed?.get("domaine")?.jsonPrimitive?.contentOrNull?.ifBlank { "Discussion" } ?: "Discussion"
            val ent = parsed?.get("entites")?.jsonPrimitive?.contentOrNull.orEmpty()
            val kw = parsed?.get("mots_cles")?.jsonPrimitive?.contentOrNull.orEmpty()
            val liens = parsed?.get("liens_assoc")?.jsonPrimitive?.contentOrNull.orEmpty()
            val stat = parsed?.get("statut")?.jsonPrimitive?.contentOrNull ?: "ACTIF"
            val valScore = parsed?.get("valence")?.jsonPrimitive?.intOrNull ?: 3
            val body = parsed?.get("contenu")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: msgs.lastOrNull { !it.isUser }?.body?.take(500)
                ?: msgs.last().body.take(500)

            c.cognitiveMemory.addTrace(dom, ent, kw, liens, stat, valScore, "Chat Laya", body)
                .onSuccess {
                    refreshMemoryTraces()
                    _folderStats.value = c.storageGuard.inspectSubfolders()
                    _statusMessage.value = "Mémoire consolidée [${it.statut}] dans Memoire/ !"
                }
                .onFailure { _statusMessage.value = "Erreur mémorisation : ${it.message}" }
            _progressText.value = null
            _busy.value = false
        }
    }

    private data class LocalDecisionResult(
        val skillId: String,
        val skillArg: String,
        val needsLlmFollowUp: Boolean
    )

    private fun evaluateLocalDecisionEngine(rawQuery: String): LocalDecisionResult? {
        val q = rawQuery.trim()
        val low = q.lowercase()
        if (q.isBlank()) return null

        val unitRx = Regex("""^convert(?:is|ir)?\s+[-0-9.,]+\s+(dbm|mw|w|bar|pa|psi|deg|rad|c|°c|f|°f|k|mbps|mo/s|go|gb|mo|mb|km/h|m/s)\s+(?:en|to|->|vers)\s+(dbm|mw|w|bar|pa|psi|deg|rad|c|°c|f|°f|k|mbps|mo/s|go|gb|mo|mb|km/h|m/s)\b""", RegexOption.IGNORE_CASE)
        val wordsCount = q.split(Regex("\\s+")).size

        return when {
            low.startsWith("vidéo tiktok:") || low.startsWith("video tiktok:") || low.startsWith("script tiktok:") || low.startsWith("tiktok studio:") ->
                LocalDecisionResult("tiktok_studio", q.substringAfter(":").trim().ifBlank { q }, needsLlmFollowUp = false)
            low.startsWith("chaîne ") || low.startsWith("chaine ") || low.startsWith("enchaîne ") || low.startsWith("enchaine ") ->
                LocalDecisionResult("agent_chain", q.substringAfter(" ").trim(), needsLlmFollowUp = false)
            low.startsWith("ping ") && wordsCount <= 3 ->
                LocalDecisionResult("ping_diag", q.drop(5).trim(), needsLlmFollowUp = false)
            low.startsWith("scrape ") ->
                LocalDecisionResult("web_scrape", q, needsLlmFollowUp = false)
            (low.startsWith("météo") || low.startsWith("meteo")) && wordsCount <= 4 ->
                LocalDecisionResult("weather_now", q.replace(Regex("^(météo|meteo)\\s*(à|a|de|pour)?\\s*", RegexOption.IGNORE_CASE), "").trim(), needsLlmFollowUp = false)
            low == "job radar" || low.startsWith("lance le job radar") || low.startsWith("scanne les offres") ->
                LocalDecisionResult("job_radar", "", needsLlmFollowUp = false)
            low == "synchro outlook" || low == "sync outlook" || low.startsWith("synchronise outlook") ->
                LocalDecisionResult("imap_sync", "", needsLlmFollowUp = false)
            low == "briefing vocal" || low == "briefing emploi" ->
                LocalDecisionResult("voice_briefing", "", needsLlmFollowUp = false)
            low in setOf("nettoyer ram", "nettoie ram", "purger ram", "vider cache") ->
                LocalDecisionResult("storage_cleaner", "", needsLlmFollowUp = false)
            low in setOf("santé système", "sante systeme", "état système", "etat systeme", "état ram") ->
                LocalDecisionResult("device_health", "", needsLlmFollowUp = false)
            low.startsWith("medical:") || low.startsWith("médical:") ->
                LocalDecisionResult("medical_fts_lookup", q.substringAfter(":").trim(), needsLlmFollowUp = false)
            low.startsWith("calc ") || low.startsWith("calcule ") || low.startsWith("=") || low.startsWith("stats ") ||
                (Regex("^[-+*/^()0-9.,\\s]+$").matches(q) && q.any { it in "+-*/^" } && q.any { it.isDigit() }) ||
                unitRx.containsMatchIn(q) ->
                LocalDecisionResult("math_calc", q, needsLlmFollowUp = false)
            low in setOf("lister", "ls", "lister fichiers", "lister layaomni") ||
                Regex("^lister\\s+(chat|images|audio|science|skills|emploi|memoire)$", RegexOption.IGNORE_CASE).matches(q) ->
                LocalDecisionResult("laya_files", q, needsLlmFollowUp = false)
            else -> null
        }
    }

    fun togglePinSkill(skillId: String) {
        _pinnedSkillIds.value = c.vault.togglePinnedSkill(skillId)
    }

    fun refreshQuotaDashboard(forceDiscover: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val pacificZone = ZoneId.of("America/Los_Angeles")
            val parisZone = ZoneId.of("Europe/Paris")
            val nowPt = ZonedDateTime.now(pacificZone)
            val nextMidnightPt = nowPt.toLocalDate().plusDays(1).atStartOfDay(pacificZone)
            val nextResetParis = nextMidnightPt.withZoneSameInstant(parisZone)
            val parisLabel = nextResetParis.format(DateTimeFormatter.ofPattern("HH'h'mm")) + " Paris"
            val nextEpoch = nextMidnightPt.toInstant().toEpochMilli()
            val ptDay = c.aiRouter.pacificDay()

            _quotaDashboard.update { cur ->
                cur?.copy(loading = true, pacificDay = ptDay, nextResetEpochMs = nextEpoch, nextResetParisLabel = parisLabel)
                    ?: QuotaDashboardState(ptDay, nextEpoch, parisLabel, emptyList(), emptyList(), loading = true)
            }

            val keys = c.vault.getGeminiApiKeys()
            if (forceDiscover) {
                c.discovery.clearHealthCache()
                c.db.aiQuotaDao().getAllStates().filter { it.dailyBlocked }.forEach { st ->
                    c.db.aiQuotaDao().upsert(st.copy(dailyBlocked = false, cooldownUntilMs = 0L))
                }
            }
            val states = c.db.aiQuotaDao().getAllStates().associateBy { it.modelKey }
            val nowMs = System.currentTimeMillis()

            val parallelAll = c.discovery.discoverAllKeysParallel(keys, forceRefresh = forceDiscover)
            val summaries = keys.mapIndexed { idx, apiKey ->
                val discovered = parallelAll.getOrElse(idx) { emptyList() }
                    .filter { it.nature in setOf(ModelNature.DECISION, ModelNature.TEXT_CHAT) }
                val hash = c.aiRouter.keyHash8(apiKey)
                val rows = discovered.map { spec ->
                    val st = states["$hash|${spec.id}"]?.takeIf { it.pacificDay == ptDay }
                    val used = st?.dailyCount ?: 0
                    val blocked = st?.dailyBlocked == true
                    val cdSec = (((st?.cooldownUntilMs ?: 0L) - nowMs) / 1000L).coerceAtLeast(0L).toInt()
                    val rem = if (blocked) 0 else (spec.rpdLimit - used).coerceAtLeast(0)
                    val hist = runCatching { Json.decodeFromString<List<QuotaCallEntry>>(st?.minuteCallsJson ?: "[]") }
                        .getOrDefault(emptyList()).filter { nowMs - it.ts < 60_500L }
                    val mk = c.discovery.getMarkovStats(hash, spec.id)
                    val mkPct = ((mk?.reliabilityProb(nowMs) ?: 0.5) * 100.0).toInt().coerceIn(1, 99)
                    QuotaModelRow(spec.id, used, spec.rpdLimit, rem, blocked, cdSec, hist.size, spec.rpmLimit, hist.sumOf { it.tokens }, spec.tpmLimit, mkPct, mk?.lastLatencyMs ?: 0L)
                }
                val geminiRows = rows.filter { "gemma" !in it.id.lowercase() }
                val gemmaRows = rows.filter { "gemma" in it.id.lowercase() }
                QuotaKeySummary(
                    keyIndex = idx + 1,
                    totalModels = rows.size,
                    activeModels = rows.count { !it.blocked && it.remaining > 0 },
                    geminiRemainingRpd = geminiRows.sumOf { it.remaining },
                    geminiTotalRpd = geminiRows.sumOf { it.rpdLimit },
                    gemmaRemainingRpd = gemmaRows.sumOf { it.remaining },
                    gemmaTotalRpd = gemmaRows.sumOf { it.rpdLimit },
                    blockedCount = rows.count { it.blocked },
                    cooldownCount = rows.count { it.cooldownSec > 0 },
                    models = rows
                )
            }

            val firstKey = keys.firstOrNull().orEmpty()
            val allFirst = if (firstKey.isNotBlank()) c.discovery.discoverAllModels(firstKey, forceRefresh = false) else emptyList()
            val decCnt = allFirst.count { it.nature == ModelNature.DECISION }
            val textCnt = allFirst.count { it.nature == ModelNature.TEXT_CHAT }
            val imgCnt = allFirst.count { it.nature == ModelNature.IMAGE_GEN }
            val ttsCnt = allFirst.count { it.nature == ModelNature.TTS_AUDIO }
            val okCnt = allFirst.count { c.discovery.isModelVerifiedHealthy(it.id) }
            val versStr = c.discovery.activeApiVersions.joinToString(", ")
            val summaryTxt = "API ($versStr) : Décision:$decCnt • Texte:$textCnt • Image:$imgCnt • TTS:$ttsCnt • Live:${c.discovery.liveAudioModels.size}" +
                if (okCnt > 0) " | OK: $okCnt" else ""

            val byModelId = linkedMapOf<String, MutableList<Pair<DiscoveredModel, QuotaModelRow>>>()
            keys.forEachIndexed { idx, k ->
                val discList = c.discovery.discoverAllModels(k, forceRefresh = false)
                    .filter { it.nature in setOf(ModelNature.DECISION, ModelNature.TEXT_CHAT) }
                val rowMap = summaries.getOrNull(idx)?.models?.associateBy { it.id }.orEmpty()
                discList.forEach { sp ->
                    val rw = rowMap[sp.id] ?: QuotaModelRow(sp.id, 0, sp.rpdLimit, sp.rpdLimit, false, 0)
                    byModelId.getOrPut(sp.id) { mutableListOf() } += sp to rw
                }
            }
            _orchestratorOptions.value = byModelId.entries.mapNotNull { (mid, list) ->
                val firstSp = list.first().first
                if (firstSp.rpmLimit <= 0) return@mapNotNull null
                val anyProbed = keys.any { k -> c.discovery.getPairHealth(c.aiRouter.keyHash8(k), mid) != null }
                val healthyCnt = keys.indices.count { i ->
                    val kh = c.aiRouter.keyHash8(keys[i])
                    c.discovery.getPairHealth(kh, mid) == true
                }
                if (anyProbed && healthyCnt == 0) return@mapNotNull null
                val rpmRem = list.sumOf { (sp, rw) -> if (rw.cooldownSec > 0) 0 else (sp.rpmLimit - rw.rpmUsed).coerceAtLeast(0) }
                val maxCd = list.maxOfOrNull { it.second.cooldownSec } ?: 0
                val avgMk = list.map { it.second.markovPct }.average().toInt().coerceIn(1, 99)
                val latList = list.mapNotNull { it.second.latencyMs.takeIf { l -> l > 0L } }
                val avgLat = if (latList.isEmpty()) 0L else latList.average().toLong()
                OrchestratorModelOption(
                    id = mid,
                    nature = firstSp.nature,
                    healthyKeys = healthyCnt,
                    totalKeys = list.size,
                    remainingRpd = list.sumOf { it.second.remaining },
                    totalRpd = list.sumOf { it.second.rpdLimit },
                    rpmPerKey = firstSp.rpmLimit,
                    rpmRemainingSum = rpmRem,
                    tpmPerKey = firstSp.tpmLimit,
                    maxCooldownSec = maxCd,
                    inputLimit = firstSp.inputLimit,
                    outputLimit = firstSp.outputLimit,
                    supportsThinking = firstSp.supportsThinking,
                    markovPct = avgMk,
                    avgLatencyMs = avgLat
                )
            }.sortedWith(
                compareByDescending<OrchestratorModelOption> { it.healthyKeys > 0 }
                    .thenByDescending { it.rpmPerKey }
                    .thenByDescending { it.tpmPerKey }
                    .thenByDescending { it.remainingRpd }
            )

            _quotaDashboard.value = QuotaDashboardState(
                pacificDay = ptDay,
                nextResetEpochMs = nextEpoch,
                nextResetParisLabel = parisLabel,
                keys = summaries,
                liveAudioModels = c.discovery.liveAudioModels,
                mediaModelsSummary = summaryTxt,
                loading = false
            )
        }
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

    fun attachUri(uri: Uri) = attachUris(listOf(uri))

    private fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[/\\\\:*?\"<>|\\r\\n]+"), "_").trim().ifBlank { "fichier" }

    private fun ephemeralFileFor(originalName: String): File {
        val slotDir = File(c.storageGuard.tempDir, "slot_${System.nanoTime()}").apply { mkdirs() }
        return File(slotDir, sanitizeFileName(originalName))
    }

    private fun compressImageToTemp(cr: ContentResolver, uri: Uri, originalName: String): File? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
        if (maxDim <= 0) return null
        var sample = 1
        while (maxDim / sample > 1280) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val cleanBase = sanitizeFileName(originalName).substringBeforeLast('.')
        val outFile = ephemeralFileFor("$cleanBase.jpg")
        try {
            val w = bmp.width; val h = bmp.height
            val finalBmp = if (maxOf(w, h) > 1280) {
                val ratio = 1280f / maxOf(w, h)
                Bitmap.createScaledBitmap(bmp, (w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), true)
            } else bmp
            FileOutputStream(outFile).use { out -> finalBmp.compress(Bitmap.CompressFormat.JPEG, 78, out) }
            if (finalBmp !== bmp) finalBmp.recycle()
        } finally {
            bmp.recycle()
        }
        return outFile
    }

    fun attachUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val cr = appContext.contentResolver
            val added = mutableListOf<PendingAttachment>()
            var totalBytes = _pendingAttachments.value.sumOf { it.file?.length() ?: (it.extractedText?.length?.toLong() ?: 0L) }
            val maxBytes = 14_000_000L
            val maxFiles = 40
            val slotsLeft = (maxFiles - _pendingAttachments.value.size).coerceAtLeast(0)
            var skippedForSize = 0

            for (uri in uris.take(slotsLeft)) {
                val mime = cr.getType(uri) ?: "application/octet-stream"
                val name = cr.query(uri, null, null, null, null)?.use { cur ->
                    val idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (cur.moveToFirst() && idx >= 0) cur.getString(idx) else "fichier"
                } ?: "fichier"

                runCatching {
                    val att = when {
                        mime == "application/pdf" || name.endsWith(".pdf", true) -> {
                            val txt = cr.openInputStream(uri)?.use { c.pdfRenderer.extractTextFromPdfStream(it) }.orEmpty()
                            PendingAttachment(displayName = name, file = null, mimeType = "text/plain", extractedText = txt.take(3_500_000))
                        }
                        mime.startsWith("text/") || listOf(".txt", ".md", ".json", ".py", ".kt", ".c", ".h", ".cpp", ".sh", ".csv", ".sql", ".xml", ".yaml", ".yml").any { name.endsWith(it, true) } -> {
                            val txt = cr.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                            PendingAttachment(displayName = name, file = null, mimeType = "text/plain", extractedText = txt.take(3_500_000))
                        }
                        mime.startsWith("image/") -> {
                            val jpg = compressImageToTemp(cr, uri, name)
                            if (jpg != null) PendingAttachment(displayName = name, file = jpg, mimeType = "image/jpeg")
                            else {
                                val tmp = ephemeralFileFor(name)
                                cr.openInputStream(uri)?.use { inp -> FileOutputStream(tmp).use { inp.copyTo(it) } }
                                PendingAttachment(displayName = name, file = tmp, mimeType = mime)
                            }
                        }
                        mime.startsWith("video/") -> {
                            val tmpVid = ephemeralFileFor(name)
                            cr.openInputStream(uri)?.use { inp -> FileOutputStream(tmpVid).use { inp.copyTo(it) } }
                            if (c.vault.getExecutionMode() == ExecutionMode.LOCAL_ONLY || tmpVid.length() > 10_000_000L) {
                                val mmr = MediaMetadataRetriever()
                                val bmp = try { mmr.setDataSource(tmpVid.absolutePath); mmr.getFrameAtTime(1_000_000L) } finally { runCatching { mmr.release() }; tmpVid.parentFile?.deleteRecursively() }
                                val frame = ephemeralFileFor("${sanitizeFileName(name).substringBeforeLast('.')}_keyframe.jpg")
                                bmp?.let { FileOutputStream(frame).use { out -> it.compress(Bitmap.CompressFormat.JPEG, 82, out) }; it.recycle() }
                                PendingAttachment(displayName = "$name (image)", file = frame, mimeType = "image/jpeg")
                            } else PendingAttachment(displayName = name, file = tmpVid, mimeType = mime)
                        }
                        else -> {
                            val tmp = ephemeralFileFor(name)
                            cr.openInputStream(uri)?.use { inp -> FileOutputStream(tmp).use { inp.copyTo(it) } }
                            PendingAttachment(displayName = name, file = tmp, mimeType = mime)
                        }
                    }
                    val size = att.file?.length() ?: (att.extractedText?.length?.toLong() ?: 0L)
                    if (totalBytes + size <= maxBytes) {
                        totalBytes += size
                        added += att
                    } else {
                        att.file?.delete()
                        skippedForSize++
                    }
                }.onFailure {
                    c.logger.error("Attach", "Erreur pièce jointe $name", it)
                    _statusMessage.value = "Erreur pièce jointe ($name) : ${it.message}"
                }
            }
            if (added.isNotEmpty()) {
                _pendingAttachments.update { (it + added).take(maxFiles) }
                if (skippedForSize > 0) _statusMessage.value = "${added.size} ajoutée(s), $skippedForSize ignorée(s) (plafond 14 Mo atteint)."
            } else if (skippedForSize > 0) {
                _statusMessage.value = "Plafond API 14 Mo atteint."
            }
        }
    }

    fun removePendingAttachment(index: Int) {
        _pendingAttachments.update { list ->
            list.getOrNull(index)?.file?.let { f -> f.delete(); if (f.parentFile?.name?.startsWith("slot_") == true) f.parentFile?.deleteRecursively() }
            list.filterIndexed { i, _ -> i != index }
        }
    }

    fun clearAllPendingAttachments() {
        _pendingAttachments.value.forEach { it.file?.let { f -> f.delete(); if (f.parentFile?.name?.startsWith("slot_") == true) f.parentFile?.deleteRecursively() } }
        _pendingAttachments.value = emptyList()
    }

    fun toggleVoiceDictation(onResultText: (String) -> Unit) {
        if (_isDictating.value) {
            c.speechHelper.stop()
            _isDictating.value = false
            return
        }
        c.voiceEngine.stopOnly()
        _isDictating.value = true
        c.speechHelper.startListening(
            onResult = { txt ->
                _isDictating.value = false
                onResultText(txt)
            },
            onError = { err ->
                _isDictating.value = false
                _statusMessage.value = err
            }
        )
    }

    fun toggleVoicePushToTalk() {
        if (_busy.value) return
        if (!_isRecordingVoice.value) {
            c.voiceEngine.stopOnly()
            val isLocal = _execMode.value == ExecutionMode.LOCAL_ONLY || c.vault.getGeminiApiKeys().isEmpty()
            val ext = if (isLocal) "wav" else "m4a"
            val ts = java.text.SimpleDateFormat("HHmmss", java.util.Locale.FRANCE).format(java.util.Date())
            val recFile = ephemeralFileFor("note_vocale_$ts.$ext")
            c.wavRecorder.start(recFile, compressedM4a = !isLocal)
                .onSuccess { _isRecordingVoice.value = true; _statusMessage.value = "Parle maintenant, puis appuie sur Envoyer Vocal." }
                .onFailure { c.logger.error("Voice", "Start rec failed", it); _statusMessage.value = it.message }
        } else {
            val audio = c.wavRecorder.stop()
            _isRecordingVoice.value = false
            if (audio == null) { _statusMessage.value = "Audio trop court ou vide."; return }
            val mime = if (audio.extension.equals("m4a", true)) "audio/mp4" else "audio/wav"
            _pendingAttachments.update { (it + PendingAttachment(displayName = audio.name, file = audio, mimeType = mime)) }
            sendChatMessage("Écoute cet enregistrement vocal et réponds directement à l'utilisateur en français de façon concise et naturelle.", autoSpeakReply = true)
        }
    }

    fun sendChatMessage(query: String, autoSpeakReply: Boolean = false) {
        val atts = _pendingAttachments.value
        val curSkill = _activeSkill.value
        if ((query.isBlank() && atts.isEmpty()) || _busy.value) return
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            val labelText = buildString {
                if (atts.isNotEmpty()) {
                    val previewNames = atts.take(2).joinToString { it.displayName.take(26) }
                    val extra = if (atts.size > 2) " +${atts.size - 2} autre(s)" else ""
                    append("[${atts.size} pièce(s) jointe(s) : $previewNames$extra]\n")
                }
                append(query)
            }.trim()
            val history = _chat.value.map { ChatMessageTurn(if (it.isUser) "user" else "model", it.body) }
            _chat.update { (it + ChatEntry(true, if (curSkill != null) "Toi → ${curSkill.name}" else "Toi", labelText)).takeLast(40) }

            val isLocalRun = _execMode.value == ExecutionMode.LOCAL_ONLY || c.vault.getGeminiApiKeys().isEmpty()
            val needMemory = query.isNotBlank() && (_memoryEnabled.value || c.cognitiveMemory.isExplicitRecallQuery(query))
            val memoryBlock = if (needMemory) {
                val maxMemChars = if (isLocalRun) ((_llmConfig.value.maxNumTokens - 512) * 0.25 * 3).toInt().coerceAtLeast(350) else Int.MAX_VALUE
                val limitMem = if (isLocalRun) 3 else 8
                val traces = c.cognitiveMemory.recallRelevant(query, limit = limitMem, maxChars = maxMemChars)
                c.cognitiveMemory.formatForPrompt(traces, maxMemChars)
            } else ""

            val effectivePrompt = buildString {
                atts.filter { !it.extractedText.isNullOrBlank() }.forEachIndexed { idx, a ->
                    append("=== FICHIER ${idx + 1}: '${a.displayName}' ===\n${a.extractedText}\n\n")
                }
                append(query.ifBlank { "Analyse ces pièces jointes de manière précise et structurée." })
            }
            val personaText = runCatching { c.storageGuard.personaFile.readText(Charsets.UTF_8) }.getOrDefault("")
            val prof = careerProfile.value
            val userIdentity = if (prof != null && prof.fullName.isNotBlank()) {
                "Utilisateur : ${prof.fullName} | ${prof.contactLine} | ${prof.locationLine}"
            } else ""
            val sysBase = buildString {
                append(personaText)
                append("\nDate du jour : ${LocalDate.now()}.")
                if (userIdentity.isNotBlank()) append("\n").append(userIdentity)
                if (memoryBlock.isNotBlank()) append("\n\n").append(memoryBlock)
            }
            val media = atts.mapNotNull { a -> a.file?.let { MultimodalMedia(it, a.mimeType, a.displayName) } }

            if (curSkill != null) {
                val lastBot = _chat.value.lastOrNull { !it.isUser }
                val isCoderQuestionnaire = curSkill.id == "polyglot_coder" &&
                    (lastBot?.title?.contains("Cadrage requis", true) == true || lastBot?.body?.contains("Avant de coder, réponds", true) == true)
                val isFollowUpInSkill = lastBot != null && !isCoderQuestionnaire && history.isNotEmpty()

                if (isFollowUpInSkill) {
                    _progressText.value = "Suite (${curSkill.name})..."
                    val res = c.aiRouter.generate(
                        prompt = effectivePrompt,
                        systemInstruction = "Tu agis en tant que skill '${curSkill.name}' (${curSkill.description}). Date du jour : ${LocalDate.now()}. Poursuis l'échange en t'appuyant sur la conversation précédente.",
                        mode = AiMode.FAST_ECONOMY, allowLocalFallback = c.vault.getGeminiApiKeys().isEmpty(),
                        history = history, media = media, keepLocalConversation = true,
                        useGoogleSearch = _webSearchEnabled.value
                    )
                    _progressText.value = null
                    atts.forEach { it.file?.delete() }; _pendingAttachments.value = emptyList()
                    res.onSuccess { r ->
                        _chat.update { (it + ChatEntry(false, curSkill.name, r.text, r.modelUsed)).takeLast(40) }
                        if (autoSpeakReply) c.voiceEngine.speakFrench(r.text.take(900))
                    }.onFailure { e ->
                        _chat.update { (it + ChatEntry(false, "Erreur (${curSkill.name})", e.message ?: "Échec IA")).takeLast(40) }
                    }
                } else {
                    _progressText.value = "Exécution : ${curSkill.name}..."
                    val res = c.skillRegistry.executeSkillById(curSkill.id, effectivePrompt, c.skillContext)
                    _progressText.value = null
                    atts.forEach { it.file?.delete() }; _pendingAttachments.value = emptyList()
                    val reply = when (res) {
                        is SkillResult.Markdown -> ChatEntry(false, res.title, res.content, res.modelUsed.orEmpty())
                        is SkillResult.Files -> ChatEntry(false, res.title, "${res.message}\n${res.paths.joinToString("\n")}")
                        is SkillResult.Error -> ChatEntry(false, "Erreur (${curSkill.name})", res.message)
                    }
                    _chat.update { (it + reply).takeLast(40) }
                    if (autoSpeakReply && res is SkillResult.Markdown) c.voiceEngine.speakFrench(res.content.take(900))
                }
            } else {
                val localDec = if (atts.isEmpty()) evaluateLocalDecisionEngine(query) else null
                if (localDec != null) {
                    val (sid, sArg, needsLlmFollowUp) = localDec
                    _progressText.value = if (needsLlmFollowUp) "Decision Offline → $sid → IA..." else "Decision Offline → $sid..."
                    val sRes = c.skillRegistry.executeSkillById(sid, sArg, c.skillContext)
                    if (!needsLlmFollowUp || sRes is SkillResult.Error) {
                        _progressText.value = null
                        val reply = when (sRes) {
                            is SkillResult.Markdown -> ChatEntry(false, sRes.title, sRes.content, sRes.modelUsed ?: "Decision Offline (0 token)")
                            is SkillResult.Files -> ChatEntry(false, sRes.title, "${sRes.message}\n${sRes.paths.joinToString("\n")}", "Decision Offline (0 token)", filePathToOpen = sRes.paths.firstOrNull())
                            is SkillResult.Error -> ChatEntry(false, "Erreur ($sid)", sRes.message)
                        }
                        _chat.update { (it + reply).takeLast(40) }
                    } else {
                        val toolOut = when (sRes) {
                            is SkillResult.Markdown -> "${sRes.title}\n\n${sRes.content}"
                            is SkillResult.Files -> "${sRes.title} : ${sRes.message}\n${sRes.paths.joinToString("\n")}"
                            is SkillResult.Error -> sRes.message
                        }
                        val enrichedPrompt = """[Fichier ou outil local ouvert avec succès ($sid) — voici son contenu réel :] 
$toolOut

Demande de l'utilisateur : $query
(Réponds directement et précisément en te basant sur le contenu réel ci-dessus.)"""
                        val finalRes = c.aiRouter.generate(
                            prompt = enrichedPrompt,
                            systemInstruction = sysBase,
                            mode = if (isLocalRun) AiMode.OFFLINE_LOCAL else AiMode.HIGH_QUALITY,
                            allowLocalFallback = true,
                            history = history,
                            keepLocalConversation = true,
                            useGoogleSearch = false,
                            onProgress = { _progressText.value = it },
                            enableOrchestrator = false
                        )
                        _progressText.value = null
                        finalRes.onSuccess { fr ->
                            _chat.update { (it + ChatEntry(false, "Laya", fr.text, "Decision Offline → $sid → ${fr.modelUsed}")).takeLast(40) }
                            if (autoSpeakReply) c.voiceEngine.speakFrench(fr.text.take(900))
                        }.onFailure {
                            _chat.update { (it + ChatEntry(false, "Laya ($sid)", toolOut, "Decision Offline (0 token)")).takeLast(40) }
                        }
                    }
                } else {
                    _progressText.value = if (media.isNotEmpty()) "Envoi de ${media.size} fichier(s)..." else "Réflexion Laya..."
                    val routable = if (!isLocalRun && atts.isEmpty()) {
                        allSkills.value.filter { it.isNative || it.isDynamic }
                            .map { RoutableToolSpec(it.id, it.name, it.description) }
                    } else emptyList()
                    val res = c.aiRouter.generate(
                        prompt = effectivePrompt,
                        systemInstruction = sysBase,
                        mode = if (isLocalRun) AiMode.OFFLINE_LOCAL else AiMode.FAST_ECONOMY,
                        allowLocalFallback = c.vault.getGeminiApiKeys().isEmpty(),
                        history = history, media = media, keepLocalConversation = true,
                        useGoogleSearch = if (isLocalRun) false else _webSearchEnabled.value,
                        onProgress = { _progressText.value = it },
                        routableTools = routable,
                        enableOrchestrator = !isLocalRun,
                        routingHintQuery = query.ifBlank { "Analyse les pièces jointes." },
                        hasAttachments = atts.isNotEmpty()
                    )
                    atts.forEach { it.file?.let { f -> f.delete(); if (f.parentFile?.name?.startsWith("slot_") == true) f.parentFile?.deleteRecursively() } }
                    _pendingAttachments.value = emptyList()
                    res.onSuccess { r ->
                        if (!r.preSkillId.isNullOrBlank()) {
                            _progressText.value = "Lecture outil (${r.preSkillId}) → Analyse IA..."
                            val ctxInput = if (history.isNotEmpty()) {
                                "Contexte récent :\n" + history.takeLast(2).joinToString("\n") { it.text.take(400) } + "\n\nDemande : $query"
                            } else query
                            val toolOut = when (val sRes = c.skillRegistry.executeSkillById(r.preSkillId, ctxInput, c.skillContext)) {
                                is SkillResult.Markdown -> sRes.content
                                is SkillResult.Files -> "${sRes.message}\n${sRes.paths.joinToString("\n")}"
                                is SkillResult.Error -> "Erreur outil (${r.preSkillId}) : ${sRes.message}"
                            }
                            val enrichedPrompt = """=== RÉSULTAT RÉEL DE L'OUTIL ${r.preSkillId} ===
$toolOut
==========================================

Demande de l'utilisateur : $query
(Réponds directement en te basant uniquement sur les données réelles ci-dessus.)"""
                            val finalRes = c.aiRouter.generate(
                                prompt = enrichedPrompt,
                                systemInstruction = sysBase,
                                mode = AiMode.FAST_ECONOMY,
                                allowLocalFallback = c.vault.getGeminiApiKeys().isEmpty(),
                                history = history,
                                keepLocalConversation = true,
                                useGoogleSearch = false,
                                onProgress = { _progressText.value = it },
                                enableOrchestrator = false
                            )
                            _progressText.value = null
                            finalRes.onSuccess { fr ->
                                _chat.update { (it + ChatEntry(false, "Laya", fr.text, "${r.modelUsed} → ${r.preSkillId} → ${fr.modelUsed}")).takeLast(40) }
                                if (autoSpeakReply) c.voiceEngine.speakFrench(fr.text.take(900))
                            }.onFailure { fe ->
                                _chat.update { (it + ChatEntry(false, "Laya (${r.preSkillId})", toolOut, r.modelUsed)).takeLast(40) }
                            }
                        } else if (!r.skillDispatchId.isNullOrBlank()) {
                            _progressText.value = "Skill routé → ${r.skillDispatchId}..."
                            val sRes = c.skillRegistry.executeSkillById(r.skillDispatchId, if (r.skillDispatchId == "laya_files" && history.isNotEmpty()) "Contexte récent :\n" + history.takeLast(2).joinToString("\n") { it.text.take(400) } + "\n\nDemande : $query" else query, c.skillContext)
                            _progressText.value = null
                            val reply = when (sRes) {
                                is SkillResult.Markdown -> ChatEntry(false, sRes.title, sRes.content, "${r.modelUsed} → ${sRes.modelUsed ?: "Natif"}")
                                is SkillResult.Files -> ChatEntry(false, sRes.title, "${sRes.message}\n${sRes.paths.joinToString("\n")}", r.modelUsed, filePathToOpen = sRes.paths.firstOrNull())
                                is SkillResult.Error -> ChatEntry(false, "Erreur (${r.skillDispatchId})", sRes.message)
                            }
                            _chat.update { (it + reply).takeLast(40) }
                        } else {
                            _progressText.value = null
                            _chat.update { (it + ChatEntry(false, "Laya", r.text, r.modelUsed, r.generatedImagePath, r.generatedAudioPath, r.webContextUsed)).takeLast(40) }
                            if (autoSpeakReply) c.voiceEngine.speakFrench(r.text.take(900))
                        }
                    }.onFailure { e ->
                        _progressText.value = null
                        c.logger.error("Chat", "Erreur génération", e)
                        _chat.update { (it + ChatEntry(false, "Erreur", e.message ?: "Échec IA")).takeLast(40) }
                    }
                }
            }
            _hwReport.value = c.hardwareProfiler.inspect(); _busy.value = false
        }
    }

    fun runToolInDirectory(skillId: String, arg: String) {
        if (_busy.value) return
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            val skillEntity = c.db.skillDao().getById(skillId)
            _activeDirectorySkill.value = skillEntity
            val initialTurns = if (arg.isNotBlank()) listOf(ChatEntry(true, "Toi", arg)) else emptyList()
            _toolConversation.value = initialTurns
            _progressText.value = "Exécution : ${skillEntity?.name ?: skillId}..."
            val res = c.skillRegistry.executeSkillById(skillId, arg, c.skillContext)
            _progressText.value = null
            if (res is SkillResult.Error) c.logger.error("Tool:$skillId", res.message)
            val reply = when (res) {
                is SkillResult.Markdown -> ChatEntry(false, res.title, res.content, res.modelUsed.orEmpty())
                is SkillResult.Files -> ChatEntry(false, res.title, "${res.message}\n${res.paths.joinToString("\n")}")
                is SkillResult.Error -> ChatEntry(false, "Erreur", res.message)
            }
            _toolResult.value = reply
            _toolConversation.value = (initialTurns + reply).takeLast(20)
            if (skillId == "gemini_quota_diag") refreshQuotaDashboard(forceDiscover = false)
            _folderStats.value = c.storageGuard.inspectSubfolders(); _busy.value = false
        }
    }

    fun replyInDirectorySkill(replyText: String) {
        val sk = _activeDirectorySkill.value ?: return
        val clean = replyText.trim()
        if (clean.isBlank() || _busy.value) return
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            val prevTurns = _toolConversation.value
            val lastAssistant = prevTurns.lastOrNull { !it.isUser }
            val wasQuestionnaire = lastAssistant?.title?.contains("Cadrage requis", true) == true ||
                lastAssistant?.title?.contains("Questions Cible", true) == true ||
                lastAssistant?.body?.contains("Avant de coder, réponds", true) == true
            val effectiveInput = if (wasQuestionnaire || prevTurns.isEmpty()) {
                val firstUser = prevTurns.firstOrNull { it.isUser }?.body.orEmpty()
                if (firstUser.isNotBlank() && firstUser !in clean) "$firstUser | $clean" else clean
            } else {
                "Contexte précédent (${lastAssistant?.title ?: sk.name}) :\n${lastAssistant?.body?.take(5000).orEmpty()}\n\nNouvelle demande / précision utilisateur :\n$clean"
            }
            _toolConversation.update { (it + ChatEntry(true, "Toi", clean)).takeLast(20) }
            val res = c.skillRegistry.executeSkillById(sk.id, effectiveInput, c.skillContext)
            if (res is SkillResult.Error) c.logger.error("Tool:${sk.id}", res.message)
            val reply = when (res) {
                is SkillResult.Markdown -> ChatEntry(false, res.title, res.content, res.modelUsed.orEmpty())
                is SkillResult.Files -> ChatEntry(false, res.title, "${res.message}\n${res.paths.joinToString("\n")}")
                is SkillResult.Error -> ChatEntry(false, "Erreur", res.message)
            }
            _toolResult.value = reply
            _toolConversation.update { (it + reply).takeLast(20) }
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

    fun syncSkillsFromDisk() {
        viewModelScope.launch {
            val cnt = c.dynamicFactory.syncSkillsFromDisk()
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "$cnt skill(s)/connecteur(s) rechargé(s) depuis Skills/ !"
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
            _progressText.value = null; _busy.value = false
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
            _progressText.value = null; _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "$ok/${pending.size} dossier(s) CV+LM PDF générés !"
            _busy.value = false
        }
    }

    fun saveCodeBlock(lang: String, code: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ext = when (lang.lowercase()) { "python", "py" -> "py"; "sh", "bash" -> "sh"; "kotlin", "kt" -> "kt"; "json" -> "json"; "sql" -> "sql"; "c" -> "c"; "cpp" -> "cpp"; else -> "txt" }
            val file = File(c.storageGuard.chatDir, "script_${System.currentTimeMillis() / 1000}.$ext")
            file.writeText(code, Charsets.UTF_8)
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "Téléchargé : Download/LayaOmni/Chat/${file.name}"
        }
    }

    fun saveEntryAsFile(entry: ChatEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = File(c.storageGuard.chatDir, "laya_${System.currentTimeMillis() / 1000}.md")
            file.writeText("# ${entry.title}\n\n${entry.body}\n", Charsets.UTF_8)
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "Enregistré : Download/LayaOmni/Chat/${file.name}"
        }
    }

    // === MEDICAL BIDIRECTIONNEL & AKINATOR ===
    fun searchMedicalByDisease(query: String) {
        if (query.isBlank()) return
        viewModelScope.launch {
            _busy.value = true; _medicalAiExplanation.value = null
            c.medicalAkinator.searchByDiseaseName(query, 12)
                .onSuccess { list ->
                    _medicalSearchResults.value = list
                    _selectedMedicalRecord.value = list.firstOrNull()
                    if (list.isEmpty()) _statusMessage.value = "Aucune pathologie trouvée pour '$query'."
                }
                .onFailure { _statusMessage.value = "Erreur base médicale : ${it.message}" }
            _busy.value = false
        }
    }

    fun selectMedicalRecord(rec: MedicalRecord?) {
        _selectedMedicalRecord.value = rec
        _medicalAiExplanation.value = null
    }

    fun startMedicalAkinator(symptoms: String) {
        if (symptoms.isBlank()) return
        viewModelScope.launch {
            _busy.value = true; _medicalAiExplanation.value = null; _selectedMedicalRecord.value = null
            c.medicalAkinator.startAkinator(symptoms)
                .onSuccess { _akinatorSession.value = it }
                .onFailure { _statusMessage.value = it.message ?: "Aucun candidat trouvé." }
            _busy.value = false
        }
    }

    fun answerMedicalAkinator(answer: AkinatorAnswer) {
        val cur = _akinatorSession.value ?: return
        _akinatorSession.value = c.medicalAkinator.answerQuestion(cur, answer)
    }

    fun resetMedicalAkinator() {
        _akinatorSession.value = null
        _medicalAiExplanation.value = null
    }

    fun explainMedicalRecord(rec: MedicalRecord, symptomContext: String = "") {
        if (_busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            c.medicalAkinator.explainRecordWithAi(rec, symptomContext)
                .onSuccess { _medicalAiExplanation.value = it }
                .onFailure { _statusMessage.value = "Erreur explication IA : ${it.message}" }
            _busy.value = false
        }
    }

    fun exportMedicalPdf(context: Context, title: String, rec: MedicalRecord?, session: AkinatorSession? = null) {
        viewModelScope.launch {
            _busy.value = true
            runCatching {
                c.medicalAkinator.exportToPdf(title, rec, session, _medicalAiExplanation.value)
            }.onSuccess { file ->
                _folderStats.value = c.storageGuard.inspectSubfolders()
                _statusMessage.value = "PDF médical exporté : ${file.name}"
                openFile(context, file.absolutePath, "application/pdf")
            }.onFailure {
                _statusMessage.value = "Erreur export PDF médical : ${it.message}"
            }
            _busy.value = false
        }
    }

    suspend fun searchMedicalRaw(query: String): String =
        c.offlineReader.searchDatabase(c.medicalAkinator.resolveDbPath(), query, limit = 5)
            .getOrElse { "Erreur : ${it.localizedMessage}" }

    // === SCIENCE MULTI-FICHIERS & MULTI-BASES ===
    fun addScienceFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val cr = appContext.contentResolver
            val docs = mutableListOf<LocalSourceDoc>()
            for (uri in uris) {
                val mime = cr.getType(uri) ?: ""
                val name = cr.query(uri, null, null, null, null)?.use { cur ->
                    val idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (cur.moveToFirst() && idx >= 0) cur.getString(idx) else "doc"
                } ?: "doc"
                runCatching {
                    val txt = if (mime == "application/pdf" || name.endsWith(".pdf", true)) {
                        cr.openInputStream(uri)?.use { c.pdfRenderer.extractTextFromPdfStream(it) }.orEmpty()
                    } else {
                        cr.openInputStream(uri)?.bufferedReader()?.readText().orEmpty()
                    }
                    if (txt.isNotBlank()) docs += LocalSourceDoc(name, txt.take(12_000))
                }.onFailure { _statusMessage.value = "Erreur lecture $name : ${it.message}" }
            }
            if (docs.isNotEmpty()) {
                _scienceLocalFiles.update { cur ->
                    val byName = cur.associateBy { it.name }.toMutableMap()
                    docs.forEach { byName[it.name] = it }
                    byName.values.toList()
                }
                _statusMessage.value = "${docs.size} fichier(s) ajouté(s) au Labo Science."
            }
        }
    }

    fun removeScienceFile(index: Int) {
        _scienceLocalFiles.update { list -> list.filterIndexed { i, _ -> i != index } }
    }

    fun clearScienceFiles() { _scienceLocalFiles.value = emptyList() }

    fun runMultiScienceResearch(query: String, deliverables: List<String>, sources: List<String>) {
        val localDocs = _scienceLocalFiles.value
        if ((query.isBlank() && localDocs.isEmpty()) || _busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            c.scienceEngine.runMultiResearch(query, deliverables, sources, localDocs) { _progressText.value = it }
                .onSuccess { reps ->
                    _folderStats.value = c.storageGuard.inspectSubfolders()
                    _statusMessage.value = "${reps.size} livrable(s) généré(s) (${reps.firstOrNull()?.docCount ?: 0} sources) dans Science/ !"
                }
                .onFailure { c.logger.error("Science", "Échec recherche", it); _statusMessage.value = "Erreur Science : ${it.message}" }
            _progressText.value = null; _busy.value = false
        }
    }

    fun runScienceResearch(query: String, deliverableType: String) =
        runMultiScienceResearch(query, listOf(deliverableType), SciencePipelineEngine.ALL_SOURCES)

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

    fun deleteScienceReport(report: ScienceReportEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val mdF = File(report.markdownPath)
            val parent = mdF.parentFile
            mdF.delete(); report.pdfPath?.let { File(it).delete() }
            if (parent != null && parent.parentFile?.absolutePath == c.storageGuard.scienceRecherchesDir.absolutePath && parent.listFiles().isNullOrEmpty()) {
                parent.delete()
            }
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
            c.discovery.refreshActiveApiVersions(force = true)
            val sb = StringBuilder("Versions API actives (0 token) : ${c.discovery.activeApiVersions.joinToString(", ")}\n")
            val allByKey = c.discovery.discoverAllKeysParallel(keys, forceRefresh = true)
            keys.forEachIndexed { idx, k ->
                val all = allByKey.getOrElse(idx) { emptyList() }
                val byNat = all.groupBy { it.nature }.entries.joinToString(" • ") { "${it.key.name}:${it.value.size}" }
                sb.append("Clé #${idx + 1}: ${all.size} modèles → $byNat\n")
            }
            if (c.discovery.liveAudioModels.isNotEmpty()) sb.append("API Live: ${c.discovery.liveAudioModels.joinToString()}")
            _localModels.value = c.discovery.discoverLocalModels(File("/storage/emulated/0/Download"))
            _discoveredInfo.value = sb.toString().trim().ifBlank { "Aucune clé API Gemini renseignée." }
            refreshQuotaDashboard(forceDiscover = true)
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

    override fun onCleared() {
        super.onCleared()
        clearAllPendingAttachments()
    }

    companion object {
        fun factory(container: AppContainer, context: Context) = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = LayaViewModel(container, context.applicationContext) as T
        }
    }
}
