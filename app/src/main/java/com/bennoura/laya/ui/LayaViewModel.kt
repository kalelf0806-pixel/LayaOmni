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
import com.bennoura.laya.skills.core.SkillFunnelStepResult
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
    val id: String, val usedToday: Int, val rpdLimit: Int, val remaining: Int, val blocked: Boolean, val cooldownSec: Int,
    val rpmUsed: Int = 0, val rpmLimit: Int = 0, val tpmUsed: Int = 0, val tpmLimit: Int = 0, val markovPct: Int = 50, val latencyMs: Long = 0L
)

data class QuotaKeySummary(
    val keyIndex: Int, val totalModels: Int, val activeModels: Int, val geminiRemainingRpd: Int, val geminiTotalRpd: Int,
    val gemmaRemainingRpd: Int, val gemmaTotalRpd: Int, val blockedCount: Int, val cooldownCount: Int, val models: List<QuotaModelRow>
)

data class OrchestratorModelOption(
    val id: String, val nature: ModelNature, val healthyKeys: Int, val totalKeys: Int, val remainingRpd: Int, val totalRpd: Int,
    val rpmPerKey: Int, val rpmRemainingSum: Int, val tpmPerKey: Int, val maxCooldownSec: Int, val inputLimit: Int, val outputLimit: Int,
    val supportsThinking: Boolean, val markovPct: Int = 50, val avgLatencyMs: Long = 0L
)

data class QuotaDashboardState(
    val pacificDay: String, val nextResetEpochMs: Long, val nextResetParisLabel: String, val keys: List<QuotaKeySummary>,
    val liveAudioModels: List<String>, val mediaModelsSummary: String = "", val loading: Boolean = false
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
    private val _skillFunnel = MutableStateFlow<SkillFunnelStepResult?>(null)
    val skillFunnel: StateFlow<SkillFunnelStepResult?> = _skillFunnel.asStateFlow()
    private val funnelHistory = mutableListOf<String>()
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
        viewModelScope.launch(Dispatchers.IO) { _folderStats.value = c.storageGuard.inspectSubfolders() }
        if (c.vault.getExecutionMode() != ExecutionMode.LOCAL_ONLY && c.vault.getGeminiApiKeys().isNotEmpty()) {
            refreshQuotaDashboard(forceDiscover = false)
        }
        refreshMemoryTraces()
    }

    fun onAppBackgrounded() {
        if (_isRecordingVoice.value) { c.wavRecorder.stop(); _isRecordingVoice.value = false }
        if (_isDictating.value) { c.speechHelper.stop(); _isDictating.value = false }
        c.voiceEngine.stopAndRelease()
        if (!_busy.value) c.localGemma.unload()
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
            if (changed) { c.vault.syncToConfigTxt(); _statusMessage.value = "Accès fichiers activé : Download/LayaOmni/ & Gemma 4 prêts !" }
        }
        _hwReport.value = c.hardwareProfiler.inspect()
        viewModelScope.launch(Dispatchers.IO) { _folderStats.value = c.storageGuard.inspectSubfolders() }
    }

    fun refreshLogs() { _debugLogs.value = c.logger.readTail() }
    fun clearLogs() { c.logger.clear(); _debugLogs.value = "Logs vidés." }

    fun emergencyStopAll() {
        activeTaskJob?.cancel(); activeTaskJob = null
        c.httpClient.dispatcher.cancelAll()
        if (_isRecordingVoice.value) { c.wavRecorder.stop(); _isRecordingVoice.value = false }
        if (_isDictating.value) { c.speechHelper.stop(); _isDictating.value = false }
        c.voiceEngine.stopOnly(); c.localGemma.unload(); c.storageGuard.cleanOrphanedTempFiles()
        _busy.value = false; _progressText.value = null
        _statusMessage.value = "ARRÊT D'URGENCE : tâches, réseau, voix et modèle stoppés."
    }

    fun editMessageAndRegenerate(index: Int, newText: String) {
        val clean = newText.trim()
        if (clean.isBlank() || _busy.value) return
        _chat.value = _chat.value.take(index); c.localGemma.resetConversation(); sendChatMessage(clean)
    }

    fun newConversation() {
        _chat.value = emptyList(); clearAllPendingAttachments(); c.localGemma.resetConversation()
        _activeSkill.value = null; _statusMessage.value = "Nouvelle discussion démarrée."
    }

    fun activateSkillInChat(skill: SkillEntity) {
        _activeSkill.value = skill
        if (_activeDirectorySkill.value?.id == skill.id && _toolConversation.value.isNotEmpty()) _chat.value = _toolConversation.value
        _statusMessage.value = "Skill actif : ${skill.name}."
    }

    fun exitActiveSkill() {
        val prev = _activeSkill.value?.name
        if (_busy.value) activeTaskJob?.cancel()
        _busy.value = false; _activeSkill.value = null; _activeDirectorySkill.value = null; _toolConversation.value = emptyList(); _toolResult.value = null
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
            c.vault.setLastProbeDay(ptDay); _probeSummary.value = report; refreshQuotaDashboard(forceDiscover = false)
            if (!silent) _statusMessage.value = "Matrice Live terminée sur ${keys.size} clé(s)."
        }
    }

    fun clearProbeSummary() { _probeSummary.value = null }
    fun setOrchestratorModel(id: String) { c.vault.setOrchestratorModelId(id); _orchestratorModelId.value = id; _statusMessage.value = if (id.isBlank()) "Orchestrateur désactivé." else "Orchestrateur : $id" }
    fun setTtsVoice(name: String) { c.vault.setTtsVoiceName(name); _ttsVoiceName.value = name; _statusMessage.value = "Voix TTS : $name" }

    fun testTtsVoice(name: String) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true; _progressText.value = "Test voix $name..."
            c.vault.setTtsVoiceName(name); _ttsVoiceName.value = name
            val res = c.aiRouter.generate(prompt = "génère un audio : Bonjour, voici la voix $name de LayaOmni.", mode = AiMode.FAST_ECONOMY, allowLocalFallback = false)
            _progressText.value = null; _busy.value = false
            res.onSuccess { r ->
                r.generatedAudioPath?.takeIf { it.isNotBlank() }?.let { p ->
                    runCatching { MediaPlayer().apply { setDataSource(p); prepare(); setOnCompletionListener { it.release() }; setOnErrorListener { mp, _, _ -> mp.release(); true }; start() } }
                }
            }.onFailure { _statusMessage.value = "Erreur TTS : ${it.message}" }
        }
    }

    fun toggleMemoryEnabled() { val next = !_memoryEnabled.value; c.vault.setMemoryEnabled(next); _memoryEnabled.value = next; _statusMessage.value = if (next) "Mémoire activée." else "Mémoire en pause." }
    fun refreshMemoryTraces() { viewModelScope.launch { _memoryTraces.value = c.cognitiveMemory.listAll(40) } }

    fun addManualMemoryTrace(domaine: String, entites: String, statut: String, contenu: String) {
        if (contenu.isBlank()) return
        viewModelScope.launch {
            c.cognitiveMemory.addTrace(domaine, entites, entites, "", statut, 4, "Manuel", contenu)
                .onSuccess { refreshMemoryTraces(); _folderStats.value = c.storageGuard.inspectSubfolders(); _statusMessage.value = "Souvenir enregistré." }
                .onFailure { _statusMessage.value = "Erreur mémoire : ${it.message}" }
        }
    }

    fun toggleMemoryTraceStatus(rowId: Long) { viewModelScope.launch { c.cognitiveMemory.toggleStatus(rowId); refreshMemoryTraces() } }
    fun deleteMemoryTrace(rowId: Long) { viewModelScope.launch { c.cognitiveMemory.deleteTrace(rowId); refreshMemoryTraces() } }

    fun deleteSavedChat(sc: SavedChatEntity) {
        viewModelScope.launch(Dispatchers.IO) { File(sc.filePath).delete(); c.db.savedChatDao().deleteById(sc.id); _folderStats.value = c.storageGuard.inspectSubfolders(); _statusMessage.value = "Archive supprimée." }
    }

    fun loadSavedChatIntoChat(sc: SavedChatEntity) {
        val blocks = sc.markdownBody.split(Regex("(?=^### )", RegexOption.MULTILINE)).map { it.trim() }.filter { it.isNotBlank() }
        val entries = blocks.map { blk ->
            val nl = blk.indexOf('\n'); val hdr = (if (nl >= 0) blk.substring(0, nl) else blk).removePrefix("### ").trim()
            ChatEntry(isUser = hdr.startsWith("Toi"), title = hdr, body = if (nl >= 0) blk.substring(nl + 1).trim() else "")
        }
        if (entries.isNotEmpty()) { _chat.value = entries.takeLast(40); _activeSkill.value = null; _statusMessage.value = "Archive « ${sc.title} » rechargée." }
    }

    fun memorizeCurrentChat() {
        val msgs = _chat.value
        if (msgs.isEmpty() || _busy.value) return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true; _progressText.value = "Consolidation mémoire..."
            val transcript = msgs.takeLast(10).joinToString("\n") { "${it.title}: ${it.body.take(800)}" }
            val prompt = """Extrais UNE trace mnésique structurée. JSON strict : {"domaine":"","entites":"","mots_cles":"","liens_assoc":"","statut":"ACTIF|ABANDONNÉ","valence":4,"contenu":"résumé factuel"}
DISCUSSION :
$transcript"""
            val aiRes = c.aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, allowLocalFallback = true)
            val parsed = aiRes.getOrNull()?.let { r -> runCatching { val s = r.text.indexOf('{'); val e = r.text.lastIndexOf('}'); Json { ignoreUnknownKeys = true }.parseToJsonElement(if (s >= 0 && e > s) r.text.substring(s, e + 1) else r.text).jsonObject }.getOrNull() }
            val body = parsed?.get("contenu")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: msgs.last().body.take(500)
            c.cognitiveMemory.addTrace(parsed?.get("domaine")?.jsonPrimitive?.contentOrNull ?: "Discussion", parsed?.get("entites")?.jsonPrimitive?.contentOrNull.orEmpty(), parsed?.get("mots_cles")?.jsonPrimitive?.contentOrNull.orEmpty(), parsed?.get("liens_assoc")?.jsonPrimitive?.contentOrNull.orEmpty(), parsed?.get("statut")?.jsonPrimitive?.contentOrNull ?: "ACTIF", 4, "Chat Laya", body)
                .onSuccess { refreshMemoryTraces(); _statusMessage.value = "Mémoire consolidée !" }
            _progressText.value = null; _busy.value = false
        }
    }
    private data class LocalDecisionResult(val skillId: String, val skillArg: String, val needsLlmFollowUp: Boolean)

    private fun evaluateLocalDecisionEngine(rawQuery: String): LocalDecisionResult? {
        val q = rawQuery.trim(); val low = q.lowercase()
        if (q.isBlank()) return null
        val unitRx = Regex("""^convert(?:is|ir)?\s+[-0-9.,]+\s+(dbm|mw|w|bar|pa|psi|deg|rad|c|°c|f|°f|k|mbps|mo/s|go|gb|mo|mb|km/h|m/s)\s+(?:en|to|->|vers)\s+(dbm|mw|w|bar|pa|psi|deg|rad|c|°c|f|°f|k|mbps|mo/s|go|gb|mo|mb|km/h|m/s)\b""", RegexOption.IGNORE_CASE)
        val wordsCount = q.split(Regex("\\s+")).size
        return when {
            low.startsWith("vidéo tiktok:") || low.startsWith("video tiktok:") || low.startsWith("script tiktok:") || low.startsWith("tiktok studio:") -> LocalDecisionResult("tiktok_studio", q.substringAfter(":").trim().ifBlank { q }, false)
            low.startsWith("chaîne ") || low.startsWith("chaine ") || low.startsWith("enchaîne ") || low.startsWith("enchaine ") -> LocalDecisionResult("agent_chain", q.substringAfter(" ").trim(), false)
            low.startsWith("ping ") && wordsCount <= 3 -> LocalDecisionResult("ping_diag", q.drop(5).trim(), false)
            low.startsWith("scrape ") -> LocalDecisionResult("web_scrape", q, false)
            (low.startsWith("météo") || low.startsWith("meteo")) && wordsCount <= 4 -> LocalDecisionResult("weather_now", q.replace(Regex("^(météo|meteo)\\s*(à|a|de|pour)?\\s*", RegexOption.IGNORE_CASE), "").trim(), false)
            low == "job radar" || low.startsWith("lance le job radar") || low.startsWith("scanne les offres") -> LocalDecisionResult("job_radar", "", false)
            low == "synchro outlook" || low == "sync outlook" || low.startsWith("synchronise outlook") -> LocalDecisionResult("imap_sync", "", false)
            low == "briefing vocal" || low == "briefing emploi" -> LocalDecisionResult("voice_briefing", "", false)
            low in setOf("nettoyer ram", "nettoie ram", "purger ram", "vider cache") -> LocalDecisionResult("storage_cleaner", "", false)
            low in setOf("santé système", "sante systeme", "état système", "etat systeme", "état ram") -> LocalDecisionResult("device_health", "", false)
            low.startsWith("medical:") || low.startsWith("médical:") -> LocalDecisionResult("medical_fts_lookup", q.substringAfter(":").trim(), false)
            low.startsWith("calc ") || low.startsWith("calcule ") || low.startsWith("=") || low.startsWith("stats ") || (Regex("^[-+*/^()0-9.,\\s]+$").matches(q) && q.any { it in "+-*/^" } && q.any { it.isDigit() }) || unitRx.containsMatchIn(q) -> LocalDecisionResult("math_calc", q, false)
            low in setOf("lister", "ls", "lister fichiers", "lister layaomni") || Regex("^lister\\s+(chat|images|audio|science|skills|emploi|memoire)$", RegexOption.IGNORE_CASE).matches(q) -> LocalDecisionResult("laya_files", q, false)
            else -> null
        }
    }

    fun togglePinSkill(skillId: String) { _pinnedSkillIds.value = c.vault.togglePinnedSkill(skillId) }

    fun refreshQuotaDashboard(forceDiscover: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val pacificZone = ZoneId.of("America/Los_Angeles"); val parisZone = ZoneId.of("Europe/Paris")
            val nowPt = ZonedDateTime.now(pacificZone); val nextMidnightPt = nowPt.toLocalDate().plusDays(1).atStartOfDay(pacificZone)
            val parisLabel = nextMidnightPt.withZoneSameInstant(parisZone).format(DateTimeFormatter.ofPattern("HH'h'mm")) + " Paris"
            val nextEpoch = nextMidnightPt.toInstant().toEpochMilli(); val ptDay = c.aiRouter.pacificDay()
            _quotaDashboard.update { cur -> cur?.copy(loading = true, pacificDay = ptDay, nextResetEpochMs = nextEpoch, nextResetParisLabel = parisLabel) ?: QuotaDashboardState(ptDay, nextEpoch, parisLabel, emptyList(), emptyList(), loading = true) }
            val keys = c.vault.getGeminiApiKeys()
            if (forceDiscover) {
                c.discovery.clearHealthCache()
                c.db.aiQuotaDao().getAllStates().filter { it.dailyBlocked }.forEach { st -> c.db.aiQuotaDao().upsert(st.copy(dailyBlocked = false, cooldownUntilMs = 0L)) }
            }
            val states = c.db.aiQuotaDao().getAllStates().associateBy { it.modelKey }; val nowMs = System.currentTimeMillis()
            val parallelAll = c.discovery.discoverAllKeysParallel(keys, forceRefresh = forceDiscover)
            val summaries = keys.mapIndexed { idx, apiKey ->
                val discovered = parallelAll.getOrElse(idx) { emptyList() }.filter { it.nature in setOf(ModelNature.DECISION, ModelNature.TEXT_CHAT) }
                val hash = c.aiRouter.keyHash8(apiKey)
                val rows = discovered.map { spec ->
                    val st = states["$hash|${spec.id}"]?.takeIf { it.pacificDay == ptDay }
                    val used = st?.dailyCount ?: 0; val blocked = st?.dailyBlocked == true
                    val cdSec = (((st?.cooldownUntilMs ?: 0L) - nowMs) / 1000L).coerceAtLeast(0L).toInt()
                    val rem = if (blocked) 0 else (spec.rpdLimit - used).coerceAtLeast(0)
                    val hist = runCatching { Json.decodeFromString<List<QuotaCallEntry>>(st?.minuteCallsJson ?: "[]") }.getOrDefault(emptyList()).filter { nowMs - it.ts < 60_500L }
                    val mk = c.discovery.getMarkovStats(hash, spec.id)
                    val mkPct = ((mk?.reliabilityProb(nowMs) ?: 0.5) * 100.0).toInt().coerceIn(1, 99)
                    QuotaModelRow(spec.id, used, spec.rpdLimit, rem, blocked, cdSec, hist.size, spec.rpmLimit, hist.sumOf { it.tokens }, spec.tpmLimit, mkPct, mk?.lastLatencyMs ?: 0L)
                }
                val geminiRows = rows.filter { "gemma" !in it.id.lowercase() }; val gemmaRows = rows.filter { "gemma" in it.id.lowercase() }
                QuotaKeySummary(idx + 1, rows.size, rows.count { !it.blocked && it.remaining > 0 }, geminiRows.sumOf { it.remaining }, geminiRows.sumOf { it.rpdLimit }, gemmaRows.sumOf { it.remaining }, gemmaRows.sumOf { it.rpdLimit }, rows.count { it.blocked }, rows.count { it.cooldownSec > 0 }, rows)
            }
            val firstKey = keys.firstOrNull().orEmpty()
            val allFirst = if (firstKey.isNotBlank()) c.discovery.discoverAllModels(firstKey, forceRefresh = false) else emptyList()
            val okCnt = allFirst.count { c.discovery.isModelVerifiedHealthy(it.id) }
            val summaryTxt = "API (${c.discovery.activeApiVersions.joinToString(", ")}) : Décision:${allFirst.count { it.nature == ModelNature.DECISION }} • Texte:${allFirst.count { it.nature == ModelNature.TEXT_CHAT }} • Image:${allFirst.count { it.nature == ModelNature.IMAGE_GEN }} • TTS:${allFirst.count { it.nature == ModelNature.TTS_AUDIO }} • Live:${c.discovery.liveAudioModels.size}" + if (okCnt > 0) " | OK: $okCnt" else ""
            val byModelId = linkedMapOf<String, MutableList<Pair<DiscoveredModel, QuotaModelRow>>>()
            keys.forEachIndexed { idx, k ->
                val discList = c.discovery.discoverAllModels(k, forceRefresh = false).filter { it.nature in setOf(ModelNature.DECISION, ModelNature.TEXT_CHAT) }
                val rowMap = summaries.getOrNull(idx)?.models?.associateBy { it.id }.orEmpty()
                discList.forEach { sp -> byModelId.getOrPut(sp.id) { mutableListOf() } += sp to (rowMap[sp.id] ?: QuotaModelRow(sp.id, 0, sp.rpdLimit, sp.rpdLimit, false, 0)) }
            }
            _orchestratorOptions.value = byModelId.entries.mapNotNull { (mid, list) ->
                val firstSp = list.first().first; if (firstSp.rpmLimit <= 0) return@mapNotNull null
                val anyProbed = keys.any { k -> c.discovery.getPairHealth(c.aiRouter.keyHash8(k), mid) != null }
                val healthyCnt = keys.indices.count { i -> c.discovery.getPairHealth(c.aiRouter.keyHash8(keys[i]), mid) == true }
                if (anyProbed && healthyCnt == 0) return@mapNotNull null
                val rpmRem = list.sumOf { (sp, rw) -> if (rw.cooldownSec > 0) 0 else (sp.rpmLimit - rw.rpmUsed).coerceAtLeast(0) }
                val latList = list.mapNotNull { it.second.latencyMs.takeIf { l -> l > 0L } }
                OrchestratorModelOption(mid, firstSp.nature, healthyCnt, list.size, list.sumOf { it.second.remaining }, list.sumOf { it.second.rpdLimit }, firstSp.rpmLimit, rpmRem, firstSp.tpmLimit, list.maxOfOrNull { it.second.cooldownSec } ?: 0, firstSp.inputLimit, firstSp.outputLimit, firstSp.supportsThinking, list.map { it.second.markovPct }.average().toInt().coerceIn(1, 99), if (latList.isEmpty()) 0L else latList.average().toLong())
            }.sortedWith(compareByDescending<OrchestratorModelOption> { it.healthyKeys > 0 }.thenByDescending { it.rpmPerKey }.thenByDescending { it.tpmPerKey }.thenByDescending { it.remainingRpd })
            _quotaDashboard.value = QuotaDashboardState(ptDay, nextEpoch, parisLabel, summaries, c.discovery.liveAudioModels, summaryTxt, false)
        }
    }
    fun saveConversationToDb() {
        val msgs = _chat.value; if (msgs.isEmpty()) { _statusMessage.value = "Rien à sauvegarder."; return }
        viewModelScope.launch(Dispatchers.IO) {
            val title = msgs.firstOrNull { it.isUser }?.body?.take(50)?.ifBlank { "Discussion" } ?: "Discussion"
            val md = msgs.joinToString("\n\n") { "### ${it.title}\n${it.body}" }
            val id = UUID.randomUUID().toString().take(12)
            val file = File(c.storageGuard.chatDir, "chat_${id}.md").apply { writeText("# $title\n\n$md\n", Charsets.UTF_8) }
            c.db.savedChatDao().upsert(SavedChatEntity(id, title, md, file.absolutePath))
            _folderStats.value = c.storageGuard.inspectSubfolders(); _statusMessage.value = "Discussion sauvée !"
        }
    }

    fun attachUri(uri: Uri) = attachUris(listOf(uri))
    private fun sanitizeFileName(raw: String) = raw.replace(Regex("[/\\\\:*?\"<>|\\r\\n]+"), "_").trim().ifBlank { "fichier" }
    private fun ephemeralFileFor(originalName: String) = File(File(c.storageGuard.tempDir, "slot_${System.nanoTime()}").apply { mkdirs() }, sanitizeFileName(originalName))

    private fun compressImageToTemp(cr: ContentResolver, uri: Uri, originalName: String): File? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val maxDim = maxOf(bounds.outWidth, bounds.outHeight); if (maxDim <= 0) return null
        var sample = 1; while (maxDim / sample > 1280) sample *= 2
        val bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
        val outFile = ephemeralFileFor("${sanitizeFileName(originalName).substringBeforeLast('.')}.jpg")
        try {
            val w = bmp.width; val h = bmp.height
            val finalBmp = if (maxOf(w, h) > 1280) { val r = 1280f / maxOf(w, h); Bitmap.createScaledBitmap(bmp, (w * r).toInt().coerceAtLeast(1), (h * r).toInt().coerceAtLeast(1), true) } else bmp
            FileOutputStream(outFile).use { out -> finalBmp.compress(Bitmap.CompressFormat.JPEG, 78, out) }
            if (finalBmp !== bmp) finalBmp.recycle()
        } finally { bmp.recycle() }
        return outFile
    }

    fun attachUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val cr = appContext.contentResolver; val added = mutableListOf<PendingAttachment>()
            var totalBytes = _pendingAttachments.value.sumOf { it.file?.length() ?: (it.extractedText?.length?.toLong() ?: 0L) }
            val slotsLeft = (40 - _pendingAttachments.value.size).coerceAtLeast(0)
            for (uri in uris.take(slotsLeft)) {
                val mime = cr.getType(uri) ?: "application/octet-stream"
                val name = cr.query(uri, null, null, null, null)?.use { cur -> val idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (cur.moveToFirst() && idx >= 0) cur.getString(idx) else "fichier" } ?: "fichier"
                runCatching {
                    val att = when {
                        mime == "application/pdf" || name.endsWith(".pdf", true) -> PendingAttachment(displayName = name, file = null, mimeType = "text/plain", extractedText = cr.openInputStream(uri)?.use { c.pdfRenderer.extractTextFromPdfStream(it) }.orEmpty().take(3_500_000))
                        mime.startsWith("text/") || listOf(".txt", ".md", ".json", ".py", ".kt", ".c", ".h", ".cpp", ".sh", ".csv", ".sql", ".xml", ".yaml", ".yml").any { name.endsWith(it, true) } -> PendingAttachment(displayName = name, file = null, mimeType = "text/plain", extractedText = cr.openInputStream(uri)?.bufferedReader()?.readText().orEmpty().take(3_500_000))
                        mime.startsWith("image/") -> { val jpg = compressImageToTemp(cr, uri, name); if (jpg != null) PendingAttachment(displayName = name, file = jpg, mimeType = "image/jpeg") else { val tmp = ephemeralFileFor(name); cr.openInputStream(uri)?.use { inp -> FileOutputStream(tmp).use { inp.copyTo(it) } }; PendingAttachment(displayName = name, file = tmp, mimeType = mime) } }
                        mime.startsWith("video/") -> {
                            val tmpVid = ephemeralFileFor(name); cr.openInputStream(uri)?.use { inp -> FileOutputStream(tmpVid).use { inp.copyTo(it) } }
                            if (c.vault.getExecutionMode() == ExecutionMode.LOCAL_ONLY || tmpVid.length() > 10_000_000L) {
                                val mmr = MediaMetadataRetriever(); val bmp = try { mmr.setDataSource(tmpVid.absolutePath); mmr.getFrameAtTime(1_000_000L) } finally { runCatching { mmr.release() }; tmpVid.parentFile?.deleteRecursively() }
                                val frame = ephemeralFileFor("${sanitizeFileName(name).substringBeforeLast('.')}_keyframe.jpg")
                                bmp?.let { FileOutputStream(frame).use { out -> it.compress(Bitmap.CompressFormat.JPEG, 82, out) }; it.recycle() }
                                PendingAttachment(displayName = "$name (image)", file = frame, mimeType = "image/jpeg")
                            } else PendingAttachment(displayName = name, file = tmpVid, mimeType = mime)
                        }
                        else -> { val tmp = ephemeralFileFor(name); cr.openInputStream(uri)?.use { inp -> FileOutputStream(tmp).use { inp.copyTo(it) } }; PendingAttachment(displayName = name, file = tmp, mimeType = mime) }
                    }
                    val size = att.file?.length() ?: (att.extractedText?.length?.toLong() ?: 0L)
                    if (totalBytes + size <= 14_000_000L) { totalBytes += size; added += att } else att.file?.delete()
                }
            }
            if (added.isNotEmpty()) _pendingAttachments.update { (it + added).take(40) }
        }
    }

    fun removePendingAttachment(index: Int) {
        _pendingAttachments.update { list -> list.getOrNull(index)?.file?.let { f -> f.delete(); if (f.parentFile?.name?.startsWith("slot_") == true) f.parentFile?.deleteRecursively() }; list.filterIndexed { i, _ -> i != index } }
    }

    fun clearAllPendingAttachments() {
        _pendingAttachments.value.forEach { it.file?.let { f -> f.delete(); if (f.parentFile?.name?.startsWith("slot_") == true) f.parentFile?.deleteRecursively() } }
        _pendingAttachments.value = emptyList()
    }

    fun toggleVoiceDictation(onResultText: (String) -> Unit) {
        if (_isDictating.value) { c.speechHelper.stop(); _isDictating.value = false; return }
        c.voiceEngine.stopOnly(); _isDictating.value = true
        c.speechHelper.startListening(onResult = { _isDictating.value = false; onResultText(it) }, onError = { _isDictating.value = false; _statusMessage.value = it })
    }

    fun toggleVoicePushToTalk() {
        if (_busy.value) return
        if (!_isRecordingVoice.value) {
            c.voiceEngine.stopOnly()
            val isLocal = _execMode.value == ExecutionMode.LOCAL_ONLY || c.vault.getGeminiApiKeys().isEmpty()
            val ext = if (isLocal) "wav" else "m4a"
            val ts = java.text.SimpleDateFormat("HHmmss", java.util.Locale.FRANCE).format(java.util.Date())
            c.wavRecorder.start(ephemeralFileFor("note_vocale_$ts.$ext"), compressedM4a = !isLocal)
                .onSuccess { _isRecordingVoice.value = true; _statusMessage.value = "Parle maintenant..." }
                .onFailure { _statusMessage.value = it.message }
        } else {
            val audio = c.wavRecorder.stop(); _isRecordingVoice.value = false
            if (audio == null) { _statusMessage.value = "Audio trop court."; return }
            _pendingAttachments.update { it + PendingAttachment(displayName = audio.name, file = audio, mimeType = if (audio.extension.equals("m4a", true)) "audio/mp4" else "audio/wav") }
            sendChatMessage("Écoute cet enregistrement vocal et réponds directement à l'utilisateur en français.", autoSpeakReply = true)
        }
    }
    fun sendChatMessage(query: String, autoSpeakReply: Boolean = false) {
        val atts = _pendingAttachments.value; val curSkill = _activeSkill.value
        if ((query.isBlank() && atts.isEmpty()) || _busy.value) return
        val qLow = query.trim().lowercase()
        if (atts.isEmpty() && Regex("""^(cr[eé]e|fabrique|fais|construis|forge|invente).{0,25}(outil|skill|connecteur|module)""").containsMatchIn(qLow)) {
            _chat.update { (it + ChatEntry(true, "Toi", query)).takeLast(40) }
            createDynamicSkill(query)
            return
        }
        if (atts.isEmpty() && Regex("""^(modifie|am[eé]liore|corrige|mets [àa] jour|adapte).{0,25}(outil|skill)""").containsMatchIn(qLow)) {
            _chat.update { (it + ChatEntry(true, "Toi", query)).takeLast(40) }
            activeTaskJob = viewModelScope.launch {
                _busy.value = true; _progressText.value = "Mise à jour de l'outil..."
                val targetHint = curSkill?.id ?: query
                c.dynamicFactory.modifySkillFromIntent(targetHint, query).onSuccess { sk ->
                    _activeSkill.value = sk
                    _chat.update { (it + ChatEntry(false, "Outil mis à jour : ${sk.name}", "✅ L'outil **${sk.name}** a été modifié et rechargé.")).takeLast(40) }
                }.onFailure { e -> _chat.update { (it + ChatEntry(false, "Erreur modification", e.message ?: "Échec")).takeLast(40) } }
                _progressText.value = null; _busy.value = false
            }
            return
        }
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            val labelText = buildString {
                if (atts.isNotEmpty()) append("[${atts.size} pièce(s) jointe(s) : ${atts.take(2).joinToString { it.displayName.take(26) }}]\n")
                append(query)
            }.trim()
            val history = _chat.value.map { ChatMessageTurn(if (it.isUser) "user" else "model", it.body) }
            _chat.update { (it + ChatEntry(true, if (curSkill != null) "Toi → ${curSkill.name}" else "Toi", labelText)).takeLast(40) }

            val isLocalRun = _execMode.value == ExecutionMode.LOCAL_ONLY || c.vault.getGeminiApiKeys().isEmpty()
            val needMemory = query.isNotBlank() && (_memoryEnabled.value || c.cognitiveMemory.isExplicitRecallQuery(query))
            val memoryBlock = if (needMemory) {
                val maxMemChars = if (isLocalRun) ((_llmConfig.value.maxNumTokens - 512) * 0.25 * 3).toInt().coerceAtLeast(350) else Int.MAX_VALUE
                c.cognitiveMemory.formatForPrompt(c.cognitiveMemory.recallRelevant(query, limit = if (isLocalRun) 3 else 8, maxChars = maxMemChars), maxMemChars)
            } else ""

            val effectivePrompt = buildString {
                atts.filter { !it.extractedText.isNullOrBlank() }.forEachIndexed { idx, a -> append("=== FICHIER ${idx + 1}: '${a.displayName}' ===\n${a.extractedText}\n\n") }
                append(query.ifBlank { "Analyse ces pièces jointes de manière précise et structurée." })
            }
            val personaText = runCatching { c.storageGuard.personaFile.readText(Charsets.UTF_8) }.getOrDefault("")
            val prof = careerProfile.value
            val userIdentity = if (prof != null && prof.fullName.isNotBlank()) "Utilisateur : ${prof.fullName} | ${prof.contactLine} | ${prof.address}" else ""
            val sysBase = buildString {
                append(personaText); append("\nDate du jour : ${LocalDate.now()}.")
                if (userIdentity.isNotBlank()) append("\n").append(userIdentity)
                if (memoryBlock.isNotBlank()) append("\n\n").append(memoryBlock)
            }
            val media = atts.mapNotNull { a -> a.file?.let { MultimodalMedia(it, a.mimeType, a.displayName) } }

            if (curSkill != null) {
                val lastBot = _chat.value.lastOrNull { !it.isUser }
                val isCoderQ = curSkill.id == "polyglot_coder" && (lastBot?.title?.contains("Cadrage requis", true) == true || lastBot?.body?.contains("Avant de coder, réponds", true) == true)
                if (lastBot != null && !isCoderQ && history.isNotEmpty()) {
                    _progressText.value = "Suite (${curSkill.name})..."
                    val res = c.aiRouter.generate(effectivePrompt, "Tu agis en tant que skill '${curSkill.name}' (${curSkill.description}). Date : ${LocalDate.now()}.", AiMode.FAST_ECONOMY, allowLocalFallback = c.vault.getGeminiApiKeys().isEmpty(), history = history, media = media, keepLocalConversation = true, useGoogleSearch = _webSearchEnabled.value)
                    _progressText.value = null; atts.forEach { it.file?.delete() }; _pendingAttachments.value = emptyList()
                    res.onSuccess { r -> _chat.update { (it + ChatEntry(false, curSkill.name, r.text, r.modelUsed)).takeLast(40) }; if (autoSpeakReply) c.voiceEngine.speakFrench(r.text.take(900)) }
                        .onFailure { e -> _chat.update { (it + ChatEntry(false, "Erreur (${curSkill.name})", e.message ?: "Échec IA")).takeLast(40) } }
                } else {
                    _progressText.value = "Exécution : ${curSkill.name}..."
                    val res = c.skillRegistry.executeSkillById(curSkill.id, effectivePrompt, c.skillContext)
                    _progressText.value = null; atts.forEach { it.file?.delete() }; _pendingAttachments.value = emptyList()
                    val reply = when (res) { is SkillResult.Markdown -> ChatEntry(false, res.title, res.content, res.modelUsed.orEmpty()); is SkillResult.Files -> ChatEntry(false, res.title, "${res.message}\n${res.paths.joinToString("\n")}"); is SkillResult.Error -> ChatEntry(false, "Erreur (${curSkill.name})", res.message) }
                    _chat.update { (it + reply).takeLast(40) }
                }
            } else {
                val localDec = if (atts.isEmpty()) evaluateLocalDecisionEngine(query) else null
                if (localDec != null) {
                    val (sid, sArg, _) = localDec
                    _progressText.value = "Decision Offline → $sid..."
                    val sRes = c.skillRegistry.executeSkillById(sid, sArg, c.skillContext)
                    _progressText.value = null
                    val reply = when (sRes) { is SkillResult.Markdown -> ChatEntry(false, sRes.title, sRes.content, sRes.modelUsed ?: "Decision Offline"); is SkillResult.Files -> ChatEntry(false, sRes.title, "${sRes.message}\n${sRes.paths.joinToString("\n")}", "Decision Offline", filePathToOpen = sRes.paths.firstOrNull()); is SkillResult.Error -> ChatEntry(false, "Erreur ($sid)", sRes.message) }
                    _chat.update { (it + reply).takeLast(40) }
                } else {
                    _progressText.value = if (media.isNotEmpty()) "Envoi de ${media.size} fichier(s)..." else "Réflexion Laya..."
                    val routable = if (!isLocalRun && atts.isEmpty()) allSkills.value.filter { it.isNative || it.isDynamic }.map { RoutableToolSpec(it.id, it.name, it.description) } else emptyList()
                    val res = c.aiRouter.generate(effectivePrompt, sysBase, if (isLocalRun) AiMode.OFFLINE_LOCAL else AiMode.FAST_ECONOMY, allowLocalFallback = c.vault.getGeminiApiKeys().isEmpty(), history = history, media = media, keepLocalConversation = true, useGoogleSearch = if (isLocalRun) false else _webSearchEnabled.value, onProgress = { _progressText.value = it }, routableTools = routable, enableOrchestrator = !isLocalRun, routingHintQuery = query.ifBlank { "Analyse les pièces jointes." }, hasAttachments = atts.isNotEmpty())
                    atts.forEach { it.file?.let { f -> f.delete(); if (f.parentFile?.name?.startsWith("slot_") == true) f.parentFile?.deleteRecursively() } }; _pendingAttachments.value = emptyList()
                    res.onSuccess { r ->
                        if (!r.preSkillId.isNullOrBlank()) {
                            _progressText.value = "Lecture outil (${r.preSkillId})..."
                            val toolOut = when (val sRes = c.skillRegistry.executeSkillById(r.preSkillId, query, c.skillContext)) { is SkillResult.Markdown -> sRes.content; is SkillResult.Files -> "${sRes.message}\n${sRes.paths.joinToString("\n")}"; is SkillResult.Error -> sRes.message }
                            val finalRes = c.aiRouter.generate("=== RÉSULTAT ${r.preSkillId} ===\n$toolOut\n\nDemande : $query", sysBase, AiMode.FAST_ECONOMY, allowLocalFallback = c.vault.getGeminiApiKeys().isEmpty(), history = history, keepLocalConversation = true, enableOrchestrator = false)
                            _progressText.value = null
                            finalRes.onSuccess { fr -> _chat.update { (it + ChatEntry(false, "Laya", fr.text, "${r.modelUsed} → ${r.preSkillId}")).takeLast(40) } }
                                .onFailure { _chat.update { (it + ChatEntry(false, "Laya (${r.preSkillId})", toolOut, r.modelUsed)).takeLast(40) } }
                        } else if (r.skillDispatchId == "__CREATE_TOOL__") {
                            _progressText.value = null; _busy.value = false
                            createDynamicSkill(query)
                            return@launch
                        } else if (r.skillDispatchId == "__MODIFY_TOOL__") {
                            _progressText.value = "Mise à jour de l'outil..."
                            c.dynamicFactory.modifySkillFromIntent(curSkill?.id ?: query, query).onSuccess { sk ->
                                _activeSkill.value = sk
                                _chat.update { (it + ChatEntry(false, "Outil mis à jour : ${sk.name}", "✅ L'outil **${sk.name}** a été adapté selon ta demande.")).takeLast(40) }
                            }.onFailure { e -> _chat.update { (it + ChatEntry(false, "Erreur", e.message ?: "Échec")).takeLast(40) } }
                            _progressText.value = null
                        } else if (!r.skillDispatchId.isNullOrBlank()) {
                            _progressText.value = "Skill routé → ${r.skillDispatchId}..."
                            val sRes = c.skillRegistry.executeSkillById(r.skillDispatchId, query, c.skillContext)
                            _progressText.value = null
                            val reply = when (sRes) { is SkillResult.Markdown -> ChatEntry(false, sRes.title, sRes.content, "${r.modelUsed} → ${sRes.modelUsed ?: "Natif"}"); is SkillResult.Files -> ChatEntry(false, sRes.title, "${sRes.message}\n${sRes.paths.joinToString("\n")}", r.modelUsed, filePathToOpen = sRes.paths.firstOrNull()); is SkillResult.Error -> ChatEntry(false, "Erreur (${r.skillDispatchId})", sRes.message) }
                            _chat.update { (it + reply).takeLast(40) }
                        } else {
                            _progressText.value = null
                            _chat.update { (it + ChatEntry(false, "Laya", r.text, r.modelUsed, r.generatedImagePath, r.generatedAudioPath, r.webContextUsed)).takeLast(40) }
                            if (autoSpeakReply) c.voiceEngine.speakFrench(r.text.take(900))
                        }
                    }.onFailure { e -> _progressText.value = null; _chat.update { (it + ChatEntry(false, "Erreur", e.message ?: "Échec IA")).takeLast(40) } }
                }
            }
            _hwReport.value = c.hardwareProfiler.inspect(); _busy.value = false
        }
    }
    fun runToolInDirectory(skillId: String, arg: String) {
        if (_busy.value) return; activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            _busy.value = true; val sk = c.db.skillDao().getById(skillId); _activeDirectorySkill.value = sk
            val initTurns = if (arg.isNotBlank()) listOf(ChatEntry(true, "Toi", arg)) else emptyList(); _toolConversation.value = initTurns
            _progressText.value = "Exécution : ${sk?.name ?: skillId}..."
            val res = c.skillRegistry.executeSkillById(skillId, arg, c.skillContext); _progressText.value = null
            val reply = when (res) { is SkillResult.Markdown -> ChatEntry(false, res.title, res.content, res.modelUsed.orEmpty()); is SkillResult.Files -> ChatEntry(false, res.title, "${res.message}\n${res.paths.joinToString("\n")}"); is SkillResult.Error -> ChatEntry(false, "Erreur", res.message) }
            _toolResult.value = reply; _toolConversation.value = (initTurns + reply).takeLast(20)
            if (skillId == "gemini_quota_diag") refreshQuotaDashboard(false)
            _folderStats.value = c.storageGuard.inspectSubfolders(); _busy.value = false
        }
    }

    fun replyInDirectorySkill(replyText: String) {
        val sk = _activeDirectorySkill.value ?: return; val clean = replyText.trim(); if (clean.isBlank() || _busy.value) return
        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            _busy.value = true; _toolConversation.update { (it + ChatEntry(true, "Toi", clean)).takeLast(20) }
            val res = c.skillRegistry.executeSkillById(sk.id, clean, c.skillContext)
            val reply = when (res) { is SkillResult.Markdown -> ChatEntry(false, res.title, res.content, res.modelUsed.orEmpty()); is SkillResult.Files -> ChatEntry(false, res.title, "${res.message}\n${res.paths.joinToString("\n")}"); is SkillResult.Error -> ChatEntry(false, "Erreur", res.message) }
            _toolResult.value = reply; _toolConversation.update { (it + reply).takeLast(20) }; _busy.value = false
        }
    }

    fun toggleExecutionMode(mode: ExecutionMode) { c.vault.setExecutionMode(mode); _execMode.value = mode }
    fun setThemeMode(t: AppThemeMode) { c.vault.setThemeMode(t); _themeMode.value = t }
    fun updateLocalLlmConfig(cfg: LocalLlmConfig) { c.vault.saveLocalLlmConfig(cfg); _llmConfig.value = cfg; _statusMessage.value = "Hyperparamètres sauvegardés." }
    fun scanHardwareAndRecommend(applySuggested: Boolean) { val rep = c.hardwareProfiler.inspect(); _hwReport.value = rep; if (applySuggested) updateLocalLlmConfig(rep.recommendedConfig) else _statusMessage.value = "Hardware : ${rep.socModel}" }

    fun downloadNpuLibsForCurrentSoc(githubPat: String) {
        val folder = _hwReport.value.suggestedNpuFolder ?: return
        activeTaskJob = viewModelScope.launch {
            _busy.value = true; if (githubPat.isNotBlank()) c.vault.setGithubPat(githubPat)
            c.hardwareProfiler.downloadNpuLibsFromRepo(folder, githubPat.ifBlank { c.vault.getGithubPat() }).onSuccess { _hwReport.value = c.hardwareProfiler.inspect(); _statusMessage.value = it }.onFailure { _statusMessage.value = "Erreur NPU : ${it.message}" }
            _busy.value = false
        }
    }

    fun createDynamicSkill(description: String) {
        if (description.isBlank() || _busy.value) return
        funnelHistory.clear()
        funnelHistory += "Demande initiale : $description"
        advanceSkillFunnel()
    }

    fun submitSkillFunnelAnswers(answersSummary: String) {
        if (_busy.value) return
        funnelHistory += "Réponses utilisateur :\n$answersSummary"
        _chat.update { (it + ChatEntry(true, "Toi (Cadrage Outil)", answersSummary)).takeLast(40) }
        advanceSkillFunnel()
    }

    fun cancelSkillFunnel() {
        _skillFunnel.value = null
        funnelHistory.clear()
    }

    private fun advanceSkillFunnel() {
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            _progressText.value = "Analyse en entonnoir (Macro -> Micro)..."
            val res = c.dynamicFactory.evaluateSkillFunnelStep(funnelHistory.joinToString("\n\n"))
            res.onSuccess { step ->
                if (step.readyToBuild && step.synthesizedSpecPrompt.isNotBlank()) {
                    _progressText.value = "Forge de l'outil sur mesure..."
                    c.dynamicFactory.createSkillFromIntent(step.synthesizedSpecPrompt).onSuccess { sk ->
                        _skillFunnel.value = null
                        funnelHistory.clear()
                        _activeSkill.value = sk
                        _chat.update { (it + ChatEntry(false, "Outil forgé : ${sk.name}", "✅ L'outil **${sk.name}** est créé dans `Download/LayaOmni/Skills/${sk.id}/` et activé !\n\nTu peux l'utiliser dès maintenant ou me demander de le modifier.")).takeLast(40) }
                    }.onFailure { e -> _statusMessage.value = "Erreur forge : ${e.message}" }
                } else {
                    _skillFunnel.value = step
                    if (step.stageSummary.isNotBlank()) {
                        _chat.update { (it + ChatEntry(false, "Cadrage Entonnoir", step.stageSummary)).takeLast(40) }
                    }
                }
            }.onFailure { e -> _statusMessage.value = "Erreur cadrage : ${e.message}" }
            _progressText.value = null
            _busy.value = false
        }
    }

    fun syncSkillsFromDisk() { viewModelScope.launch { val cnt = c.dynamicFactory.syncSkillsFromDisk(); _folderStats.value = c.storageGuard.inspectSubfolders(); _statusMessage.value = "$cnt skill(s) rechargé(s)." } }
    fun deleteDynamicSkill(id: String) { viewModelScope.launch { c.db.skillDao().deleteDynamicSkill(id) } }
    fun scanJobsAndAutoPdf(extraQuery: String = "", autoPdf: Boolean = true) {
        if (_busy.value) return; activeTaskJob = viewModelScope.launch {
            _busy.value = true; _progressText.value = "Radar en cours..."
            val found = runCatching { c.jobRadarEngine.scanAndStore(extraQuery) }.getOrDefault(0)
            if (autoPdf) { val pending = c.db.jobDao().getAllJobsSnapshot().filter { it.status == JobStatus.NEW }; pending.forEach { c.appGenerator.generateForJob(it.uid) } }
            _progressText.value = null; _statusMessage.value = "Radar : $found offre(s)."; _busy.value = false
        }
    }

    fun generateAllPendingPdfs() { if (_busy.value) return; activeTaskJob = viewModelScope.launch { _busy.value = true; c.db.jobDao().getAllJobsSnapshot().filter { it.status == JobStatus.NEW }.forEach { c.appGenerator.generateForJob(it.uid) }; _busy.value = false } }
    fun saveCodeBlock(lang: String, code: String) { viewModelScope.launch(Dispatchers.IO) { val f = File(c.storageGuard.chatDir, "script_${System.currentTimeMillis() / 1000}.txt"); f.writeText(code, Charsets.UTF_8); _statusMessage.value = "Sauvé : ${f.name}" } }
    fun saveEntryAsFile(entry: ChatEntry) { viewModelScope.launch(Dispatchers.IO) { val f = File(c.storageGuard.chatDir, "laya_${System.currentTimeMillis() / 1000}.md"); f.writeText("# ${entry.title}\n\n${entry.body}\n", Charsets.UTF_8); _statusMessage.value = "Sauvé : ${f.name}" } }

    fun searchMedicalByDisease(query: String) { if (query.isBlank()) return; viewModelScope.launch { _busy.value = true; c.medicalAkinator.searchByDiseaseName(query, 12).onSuccess { _medicalSearchResults.value = it; _selectedMedicalRecord.value = it.firstOrNull() }; _busy.value = false } }
    fun selectMedicalRecord(rec: MedicalRecord?) { _selectedMedicalRecord.value = rec; _medicalAiExplanation.value = null }
    fun startMedicalAkinator(symptoms: String) { if (symptoms.isBlank()) return; viewModelScope.launch { _busy.value = true; c.medicalAkinator.startAkinator(symptoms).onSuccess { _akinatorSession.value = it }; _busy.value = false } }
    fun answerMedicalAkinator(answer: AkinatorAnswer) { _akinatorSession.value = _akinatorSession.value?.let { c.medicalAkinator.answerQuestion(it, answer) } }
    fun resetMedicalAkinator() { _akinatorSession.value = null; _medicalAiExplanation.value = null }
    fun explainMedicalRecord(rec: MedicalRecord, symptomContext: String = "") { if (_busy.value) return; activeTaskJob = viewModelScope.launch { _busy.value = true; c.medicalAkinator.explainRecordWithAi(rec, symptomContext).onSuccess { _medicalAiExplanation.value = it }; _busy.value = false } }
    fun exportMedicalPdf(context: Context, title: String, rec: MedicalRecord?, session: AkinatorSession? = null) { viewModelScope.launch { _busy.value = true; runCatching { c.medicalAkinator.exportToPdf(title, rec, session, _medicalAiExplanation.value) }.onSuccess { openFile(context, it.absolutePath, "application/pdf") }; _busy.value = false } }
    suspend fun searchMedicalRaw(query: String): String = c.offlineReader.searchDatabase(c.medicalAkinator.resolveDbPath(), query, limit = 5).getOrElse { "Erreur : ${it.localizedMessage}" }

    fun addScienceFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return; viewModelScope.launch(Dispatchers.IO) {
            val cr = appContext.contentResolver; val docs = mutableListOf<LocalSourceDoc>()
            for (uri in uris) {
                val name = cr.query(uri, null, null, null, null)?.use { cur -> val idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (cur.moveToFirst() && idx >= 0) cur.getString(idx) else "doc" } ?: "doc"
                runCatching { val txt = if (name.endsWith(".pdf", true)) cr.openInputStream(uri)?.use { c.pdfRenderer.extractTextFromPdfStream(it) }.orEmpty() else cr.openInputStream(uri)?.bufferedReader()?.readText().orEmpty(); if (txt.isNotBlank()) docs += LocalSourceDoc(name, txt.take(12_000)) }
            }
            if (docs.isNotEmpty()) _scienceLocalFiles.update { it + docs }
        }
    }
    fun removeScienceFile(index: Int) { _scienceLocalFiles.update { it.filterIndexed { i, _ -> i != index } } }
    fun clearScienceFiles() { _scienceLocalFiles.value = emptyList() }
    fun runMultiScienceResearch(query: String, deliverables: List<String>, sources: List<String>) { if (_busy.value) return; activeTaskJob = viewModelScope.launch { _busy.value = true; c.scienceEngine.runMultiResearch(query, deliverables, sources, _scienceLocalFiles.value) { _progressText.value = it }; _progressText.value = null; _busy.value = false } }
    fun runScienceResearch(query: String, deliverableType: String) = runMultiScienceResearch(query, listOf(deliverableType), SciencePipelineEngine.ALL_SOURCES)
    fun scanJobs(extraQuery: String = "") = scanJobsAndAutoPdf(extraQuery, false)
    fun generateApplicationPdfs(jobUid: String) { if (_busy.value) return; activeTaskJob = viewModelScope.launch { _busy.value = true; c.appGenerator.generateForJob(jobUid).onSuccess { _statusMessage.value = "PDF générés !" }; _busy.value = false } }
    fun clearJobsDatabase() { viewModelScope.launch(Dispatchers.IO) { c.db.jobDao().clearAll() } }
    fun finalizeJobAndCleanFiles(jobUid: String, applied: Boolean) { viewModelScope.launch(Dispatchers.IO) { c.db.jobDao().getById(jobUid)?.let { c.appGenerator.recordStatusInCsv(it, if (applied) "POSTULE" else "IGNORE") }; c.storageGuard.deleteApplicationArtifacts(jobUid); c.db.jobDao().markFinalizedAndClearPaths(jobUid, if (applied) JobStatus.APPLIED else JobStatus.IGNORED, if (applied) System.currentTimeMillis() else null) } }
    fun startOutlookAuth() { activeTaskJob = viewModelScope.launch { _busy.value = true; c.outlookImap.startDeviceAuth().onSuccess { _deviceChallenge.value = it }; _busy.value = false } }
    fun completeOutlookAuth() { val code = _deviceChallenge.value?.deviceCode ?: return; activeTaskJob = viewModelScope.launch { _busy.value = true; c.outlookImap.completeDeviceAuth(code).onSuccess { _deviceChallenge.value = null; _outlookConnected.value = c.outlookImap.isConnected(); _statusMessage.value = it }; _busy.value = false } }
    fun syncOutlookImap() { if (_busy.value) return; activeTaskJob = viewModelScope.launch { _busy.value = true; c.outlookImap.syncInboxAndDrafts().onSuccess { _statusMessage.value = it }; _busy.value = false } }
    fun archiveMailDraft(id: String) { viewModelScope.launch { c.db.mailEventDao().archive(id) } }
    fun speakBriefing() { viewModelScope.launch { c.skillRegistry.executeSkillById("voice_briefing", "", c.skillContext) } }
    fun speakLastAnswer() { _chat.value.lastOrNull { !it.isUser }?.let { c.voiceEngine.speakFrench(it.body.take(1000)) } }
    fun deleteScienceReport(report: ScienceReportEntity) { viewModelScope.launch(Dispatchers.IO) { File(report.markdownPath).delete(); report.pdfPath?.let { File(it).delete() }; c.db.scienceReportDao().deleteById(report.id) } }
    fun importCareerCorpus(uri: Uri) { viewModelScope.launch { _busy.value = true; c.legacyImporter.importCareerCorpusFromUri(uri).onSuccess { _statusMessage.value = "Corpus importé ($it car.)." }; _busy.value = false } }
    fun importCandidaturesCsv(uri: Uri) { viewModelScope.launch { _busy.value = true; c.legacyImporter.importCandidaturesCsvFromUri(uri).onSuccess { _statusMessage.value = "$it candidature(s) importée(s)." }; _busy.value = false } }
    fun saveCareerCorpus(text: String) { viewModelScope.launch { val cur = careerProfile.value ?: return@launch; c.db.careerProfileDao().saveProfile(cur.copy(corpusText = text, updatedAt = System.currentTimeMillis())); _statusMessage.value = "Corpus sauvegardé." } }
    fun saveConfig(geminiKeysRaw: String, ftId: String, ftSec: String, outlookEmail: String, gemmaPath: String, medDb: String) { c.vault.setGeminiKeysRaw(geminiKeysRaw); c.vault.setFtClientId(ftId); c.vault.setFtClientSecret(ftSec); if (outlookEmail.isNotBlank()) c.vault.setOutlookEmail(outlookEmail); if (gemmaPath.isNotBlank()) c.vault.setLocalModelPath(gemmaPath); if (medDb.isNotBlank()) c.vault.setMedicalDbPath(medDb); c.vault.syncToConfigTxt(); _statusMessage.value = "Config sauvegardée." }
    fun refreshZeroTokenMultiKeyTest() { viewModelScope.launch { _busy.value = true; refreshQuotaDashboard(forceDiscover = true); _busy.value = false } }
    fun selectLocalModel(path: String) { c.vault.setLocalModelPath(path); _statusMessage.value = "Modèle local : ${File(path).name}" }
    fun purgeRamAndTemp() { c.localGemma.unload(); c.voiceEngine.stopAndRelease(); c.storageGuard.cleanOrphanedTempFiles(); System.gc(); _hwReport.value = c.hardwareProfiler.inspect(); _statusMessage.value = "RAM libérée." }
    fun clearStatus() { _statusMessage.value = null }
    fun openFile(context: Context, path: String, mime: String) { val f = File(path); if (f.exists()) runCatching { val u = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f); context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } }
    fun openUrl(context: Context, url: String) { if (url.isNotBlank()) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
    fun copyText(context: Context, label: String, text: String) { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text)); _statusMessage.value = "$label copié !" }
    override fun onCleared() { super.onCleared(); clearAllPendingAttachments() }
    companion object { fun factory(container: AppContainer, context: Context) = object : ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = LayaViewModel(container, context.applicationContext) as T } }
}
