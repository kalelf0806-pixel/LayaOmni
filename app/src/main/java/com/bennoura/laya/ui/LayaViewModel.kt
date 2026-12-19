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
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.lifecycle.*
import com.bennoura.laya.core.agent.CapitalizationCandidate
import com.bennoura.laya.core.agent.CognitiveEvent
import com.bennoura.laya.core.agent.CognitivePhase
import com.bennoura.laya.core.agent.CognitiveStep
import com.bennoura.laya.core.agent.StepState
import com.bennoura.laya.cognition.UtteranceKind
import com.bennoura.laya.core.ai.*
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.di.AppContainer
import com.bennoura.laya.core.hardware.HardwareReport
import com.bennoura.laya.core.security.*
import com.bennoura.laya.core.storage.FolderStats
import com.bennoura.laya.skills.core.FunnelQuestion
import com.bennoura.laya.skills.core.SkillFunnelStepResult
import com.bennoura.laya.skills.core.SkillResult
import com.bennoura.laya.skills.core.SkillStagingStore
import com.bennoura.laya.skills.nativeimpl.MatlabCalcNativeSkill
import com.bennoura.laya.skills.core.StagedSkill
import com.bennoura.laya.skills.science.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlinx.coroutines.flow.*
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

private val LAYA_JSON: Json = Json { ignoreUnknownKeys = true }

data class ChatEntry(
    val isUser: Boolean,
    val title: String,
    val body: String,
    val meta: String = "",
    val audioPath: String? = null,
    val webContext: String? = null,
    val filePathToOpen: String? = null,
    // Pipeline du tour (instantané par message) : étapes importantes + modèle.
    val pipelineSteps: List<CognitiveStep> = emptyList()
)

data class PendingAttachment(
    val id: String = UUID.randomUUID().toString(),
    val displayName: String,
    val file: File?,
    val mimeType: String,
    val extractedText: String? = null
)

data class QuotaModelRow(
    val id: String, val usedToday: Long, val rpdLimit: Long, val remaining: Long, val blocked: Boolean, val cooldownSec: Int,
    val rpmUsed: Long = 0L, val rpmLimit: Long = 0L, val tpmUsed: Long = 0L, val tpmLimit: Long = 0L, val markovPct: Int = 50, val latencyMs: Long = 0L
)

data class QuotaKeySummary(
    val keyIndex: Int, val totalModels: Int, val activeModels: Int, val geminiRemainingRpd: Long, val geminiTotalRpd: Long,
    val gemmaRemainingRpd: Long, val gemmaTotalRpd: Long, val blockedCount: Int, val cooldownCount: Int, val models: List<QuotaModelRow>
)

data class OrchestratorModelOption(
    val id: String, val nature: ModelNature, val healthyKeys: Int, val totalKeys: Int, val remainingRpd: Long, val totalRpd: Long,
    val rpmPerKey: Long, val rpmRemainingSum: Long, val tpmPerKey: Long, val maxCooldownSec: Int, val inputLimit: Int, val outputLimit: Int,
    val supportsThinking: Boolean, val markovPct: Int = 50, val avgLatencyMs: Long = 0L
)

data class QuotaDashboardState(
    val pacificDay: String, val nextResetEpochMs: Long, val nextResetParisLabel: String, val keys: List<QuotaKeySummary>,
    val liveAudioModels: List<String>, val mediaModelsSummary: String = "", val loading: Boolean = false
)

/** État des capteurs / actionneurs du corps (RobotBody) pour le cockpit. */
data class RobotStatus(
    val visionAvailable: Boolean,
    val audioAvailable: Boolean,
    val speechAvailable: Boolean,
    val mobilityAvailable: Boolean,
    val visionCameraCount: Int = 0
)

internal fun shouldResolveRomeKnowledge(activeSkillId: String?, routedSkillId: String?): Boolean =
    activeSkillId == "rome_guidance" || routedSkillId == "rome_guidance"

private enum class FunnelMode { FORGE_TOOL, CLARIFY_REQUEST }

@OptIn(ExperimentalCoroutinesApi::class)
class LayaViewModel(private val c: AppContainer, private val appContext: Context) : ViewModel() {
    // Extraction du module Emploi / Carrière / Outlook IMAP (2026-12-09) :
    // les flux jobs, historyJobs, mailDrafts et careerProfile sont supprimés.
    // Bascule Room : les flux Room suivent la base courante — quand
    // AppContainer rebascule de la RAM au disque, `_dbVersion` est
    // incrémenté et les trois flux se réabonnent sur la nouvelle base.
    private val _dbVersion = MutableStateFlow(0)
    val scienceReports: StateFlow<List<ScienceReportEntity>> = _dbVersion.flatMapLatest { c.db.scienceReportDao().observeReports() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val savedChats: StateFlow<List<SavedChatEntity>> = _dbVersion.flatMapLatest { c.db.savedChatDao().observeAll() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val allSkills: StateFlow<List<SkillEntity>> = _dbVersion.flatMapLatest { c.db.skillDao().observeAllSkills() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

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
    @Volatile private var activeArchiveId: String? = null
    private val archiveMutex = Mutex()
    private val deletedArchiveIds = mutableSetOf<String>()
    private val _chat = MutableStateFlow<List<ChatEntry>>(emptyList())
    val chat: StateFlow<List<ChatEntry>> = _chat.asStateFlow()
    private val _pendingAttachments = MutableStateFlow<List<PendingAttachment>>(emptyList())
    val pendingAttachments: StateFlow<List<PendingAttachment>> = _pendingAttachments.asStateFlow()
    private val _activeSkill = MutableStateFlow<SkillEntity?>(null)
    val activeSkill: StateFlow<SkillEntity?> = _activeSkill.asStateFlow()
    private val _skillFunnel = MutableStateFlow<SkillFunnelStepResult?>(null)
    val skillFunnel: StateFlow<SkillFunnelStepResult?> = _skillFunnel.asStateFlow()
    // Étape 3 — compétences en staging, en attente d'approbation explicite.
    private val _stagedSkills = MutableStateFlow<List<StagedSkill>>(emptyList())
    val stagedSkills: StateFlow<List<StagedSkill>> = _stagedSkills.asStateFlow()
    private val funnelHistory = mutableListOf<String>()
    private var funnelMode = FunnelMode.FORGE_TOOL
    private var funnelOriginalQuery = ""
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
    private val _memoryEnabled = MutableStateFlow(true)
    val memoryEnabled: StateFlow<Boolean> = _memoryEnabled.asStateFlow()
    private val _memoryTraces = MutableStateFlow<List<MemoryTrace>>(emptyList())
    val memoryTraces: StateFlow<List<MemoryTrace>> = _memoryTraces
    private val _memoryTotalCount = MutableStateFlow(0)
    val memoryTotalCount: StateFlow<Int> = _memoryTotalCount.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _isRecordingVoice = MutableStateFlow(false)
    val isRecordingVoice: StateFlow<Boolean> = _isRecordingVoice.asStateFlow()
    private val _isDictating = MutableStateFlow(false)
    val isDictating: StateFlow<Boolean> = _isDictating.asStateFlow()
    private val _isLocalHandsFreeVoice = MutableStateFlow(false)
    val isLocalHandsFreeVoice: StateFlow<Boolean> = _isLocalHandsFreeVoice.asStateFlow()
    val isLocalMode: Boolean
        get() = _execMode.value == ExecutionMode.LOCAL_ONLY || c.vault.getGeminiApiKeys().isEmpty()
    private val _isLive = MutableStateFlow(false)
    val isLive: StateFlow<Boolean> = _isLive.asStateFlow()
    private val _liveStatus = MutableStateFlow("")
    val liveStatus: StateFlow<String> = _liveStatus.asStateFlow()
    private val _progressText = MutableStateFlow<String?>(null)
    val progressText: StateFlow<String?> = _progressText.asStateFlow()
    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()
    private val _discoveredInfo = MutableStateFlow("")
    val discoveredInfo: StateFlow<String> = _discoveredInfo.asStateFlow()
    private val _localModels = MutableStateFlow<List<File>>(emptyList())
    val localModels: StateFlow<List<File>> = _localModels.asStateFlow()
    private val _debugLogs = MutableStateFlow(c.logger.readTail())
    val debugLogs: StateFlow<String> = _debugLogs.asStateFlow()
    // Agent autonome — bus d'événements cognitifs (cockpit) et état du corps.
    private val _cognitiveSteps = MutableStateFlow<List<CognitiveStep>>(emptyList())
    val cognitiveSteps: StateFlow<List<CognitiveStep>> = _cognitiveSteps.asStateFlow()

    // Instantané par message (2026-12-10) : ids des étapes déjà présentes
    // au début du tour en cours — le pipeline affiché dans chaque bulle
    // ne retient que les étapes créées pendant ce tour-là.
    private var turnStepIdsBefore: Set<String> = emptySet()

    /** Étapes créées pendant le tour en cours uniquement. */
    private fun turnSteps(): List<CognitiveStep> {
        val before = turnStepIdsBefore
        return _cognitiveSteps.value.filter { it.id !in before }
    }
    private val _cognitiveEvents = MutableStateFlow<List<CognitiveEvent>>(emptyList())
    val cognitiveEvents: StateFlow<List<CognitiveEvent>> = _cognitiveEvents.asStateFlow()
    private val _capitalizationCandidates = MutableStateFlow<List<CapitalizationCandidate>>(emptyList())
    val capitalizationCandidates: StateFlow<List<CapitalizationCandidate>> = _capitalizationCandidates.asStateFlow()
    private val _robotStatus = MutableStateFlow(
        RobotStatus(
            c.robotBody.vision.isAvailable,
            c.robotBody.audio.isAvailable,
            c.robotBody.speech.isAvailable,
            c.robotBody.mobility.isAvailable,
            c.robotBody.vision.cameraCount
        )
    )
    val robotStatus: StateFlow<RobotStatus> = _robotStatus.asStateFlow()

    private fun refreshCognitiveFlows() {
        _cognitiveSteps.value = c.eventStream.currentSteps()
        _cognitiveEvents.value = c.eventStream.events().takeLast(50)
        _capitalizationCandidates.value = c.capitalizer.candidates()
    }

    /** Approbation explicite : forge le candidat en staging (jamais actif sans approbation staging). */
    fun approveCapitalization(id: String) {
        viewModelScope.launch {
            c.capitalizer.approve(id)
                .onSuccess { refreshStagedSkills(); refreshCognitiveFlows(); _statusMessage.value = "Candidat forgé en staging — approuve-le dans Outils pour l'activer." }
                .onFailure { _statusMessage.value = "Forge impossible : ${it.message}" }
        }
    }

    fun dismissCapitalization(id: String) {
        c.capitalizer.dismiss(id)
        refreshCognitiveFlows()
    }

    /** Primitives mémoire auto-éditable (Letta) exposées au cockpit. */
    fun updateMemoryTrace(rowId: Long, newContent: String) {
        if (newContent.isBlank()) return
        viewModelScope.launch {
            c.memoryAgent.memoryUpdate(rowId, newContent)
            refreshMemoryTraces(); refreshCognitiveFlows()
            _statusMessage.value = "Trace mise à jour (journalisée)."
        }
    }

    fun archiveMemoryTrace(rowId: Long) {
        viewModelScope.launch {
            c.memoryAgent.memoryArchive(rowId)
            refreshMemoryTraces(); refreshCognitiveFlows()
            _statusMessage.value = "Trace archivée."
        }
    }

    /** Compaction mémoire : budget calculé depuis la fenêtre de prompt
     *  dynamique (capacité matérielle), pas une limite arbitraire. */
    fun consolidateMemory() {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            _progressText.value = "Compaction mémoire..."
            val cap = c.hardwareProfiler.computeCapacity(
                c.vault.getLocalModelPath().takeIf { it.isNotBlank() },
                c.vault.getLocalLlmConfig().backend,
                c.vault.getLocalLlmConfig()
            )
            val budget = (cap.maxPromptChars * 3).coerceAtLeast(1000)
            val report = c.memoryAgent.consolidate(budget)
            refreshMemoryTraces(); refreshCognitiveFlows()
            _statusMessage.value = "Mémoire compactée : ${report.archivedCount} trace(s) archivée(s)."
            _progressText.value = null; _busy.value = false
        }
    }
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
    private var forgeJob: Job? = null
    private var pendingCameraFile: File? = null

    init {
        c.vault.setMemoryEnabled(true)
        _memoryEnabled.value = true
        // Archive at the ViewModel lifecycle level, not from a visible screen:
        // completed turns are saved even if the Assistant composable is not active.
        viewModelScope.launch {
            _busy.drop(1).collect { isBusy ->
                if (!isBusy) archiveCurrentConversation()
            }
        }
        viewModelScope.launch(Dispatchers.IO) { _folderStats.value = c.storageGuard.inspectSubfolders() }
        if (c.vault.getExecutionMode() != ExecutionMode.LOCAL_ONLY && c.vault.getGeminiApiKeys().isNotEmpty()) {
            refreshQuotaDashboard(forceDiscover = false)
        }
        refreshMemoryTraces()
    }

    fun onAppBackgrounded() {
        if (_isRecordingVoice.value) { c.wavRecorder.stop(); _isRecordingVoice.value = false }
        if (_isDictating.value) { c.speechHelper.stop(); _isDictating.value = false }
        if (_isLocalHandsFreeVoice.value) stopLocalHandsFreeVoice()
        c.voiceEngine.stopAndRelease()
        if (!_busy.value) if (c.isLocalEngineInitialized()) c.localGemma.unload()
    }

    fun getVaultSnapshot() = c.vault
    private fun checkAllFilesAccess() = Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()

    fun refreshOnResume() {
        val granted = checkAllFilesAccess()
        val changed = granted != _hasAllFilesAccess.value
        _hasAllFilesAccess.value = granted
        // La bascule RAM → disque est suspendue : les archives en RAM sont
        // copiées avant fermeture de l'ancienne base, sans bloquer le thread UI.
        if (granted) {
            viewModelScope.launch {
                val roomSwitched = withContext(Dispatchers.IO) { c.switchDatabaseToDiskIfReady() }
                if (roomSwitched) _dbVersion.value += 1
                viewModelScope.launch(Dispatchers.IO) { c.cognitiveKnowledge.refresh() }
                c.vault.importLegacySecretsIfPresent()
                _execMode.value = c.vault.getExecutionMode()
                _themeMode.value = c.vault.getThemeMode()
                _llmConfig.value = c.vault.getLocalLlmConfig()
                _pinnedSkillIds.value = c.vault.getPinnedSkillIds()
                _orchestratorModelId.value = c.vault.getOrchestratorModelId()
                _ttsVoiceName.value = c.vault.getTtsVoiceName()
                c.vault.setMemoryEnabled(true)
                _memoryEnabled.value = true
                refreshMemoryTraces()
                refreshStagedSkills()
                viewModelScope.launch { c.backupRestore.restoreIfNeeded(); c.dynamicFactory.syncSkillsFromDisk(); refreshStagedSkills() }
                if (changed) { c.vault.persistNonSecretSettings(); _statusMessage.value = "Accès fichiers activé : Download/LayaOmni/ & Gemma 4 prêts !" + if (roomSwitched) " Base Room basculée sur disque." else "" }
                else if (roomSwitched) { _statusMessage.value = "Base Room basculée sur disque : Download/LayaOmni/Memoire/laya_unified.db" }
            }
        }
        _hwReport.value = c.hardwareProfiler.inspect()
        viewModelScope.launch(Dispatchers.IO) { _folderStats.value = c.storageGuard.inspectSubfolders() }
    }

    fun refreshLogs() { _debugLogs.value = c.logger.readTail() }
    fun clearLogs() { c.logger.clear(); _debugLogs.value = "Logs vidés." }
    fun openLogsFile(context: Context) {
        val f = c.logger.logFile
        if (!f.exists()) { _statusMessage.value = "Fichier log introuvable : ${f.absolutePath}"; return }
        openFile(context, f.absolutePath, "text/plain")
    }
    fun shareLogsFile(context: Context) {
        val f = c.logger.logFile
        if (!f.exists()) { _statusMessage.value = "Fichier log introuvable : ${f.absolutePath}"; return }
        runCatching {
            val u = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, u)
                putExtra(Intent.EXTRA_SUBJECT, "LayaOmni laya_debug.log")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "Partager laya_debug.log"))
        }.onFailure { _statusMessage.value = "Erreur partage log : ${it.message}" }
    }

    fun emergencyStopAll() {
        c.safetyBridge.emergencyStop()
        activeTaskJob?.cancel(); activeTaskJob = null
        forgeJob?.cancel(); forgeJob = null
        stopLive()
        if (_isLocalHandsFreeVoice.value) stopLocalHandsFreeVoice()
        c.httpClient.dispatcher.cancelAll()
        if (_isRecordingVoice.value) { c.wavRecorder.stop(); _isRecordingVoice.value = false }
        if (_isDictating.value) { c.speechHelper.stop(); _isDictating.value = false }
        c.voiceEngine.stopOnly(); if (c.isLocalEngineInitialized()) c.localGemma.unload(); c.storageGuard.cleanOrphanedTempFiles()
        _busy.value = false; _progressText.value = null
        _statusMessage.value = "ARRÊT D'URGENCE : tâches, réseau, voix et modèle stoppés."
    }

    fun editMessageAndRegenerate(index: Int, newText: String) {
        val clean = newText.trim()
        if (clean.isBlank() || _busy.value) return
        _chat.value = _chat.value.take(index); if (c.isLocalEngineInitialized()) c.localGemma.resetConversation(); sendChatMessage(clean)
    }

    fun newConversation() {
        archiveCurrentConversation()
        activeArchiveId = null
        _chat.value = emptyList(); clearAllPendingAttachments(); if (c.isLocalEngineInitialized()) c.localGemma.resetConversation()
        _activeSkill.value = null; _skillFunnel.value = null; _statusMessage.value = "Nouvelle discussion démarrée."
        // Une mention Live périmée (« Live fermé » d'une session passée)
        // ne doit pas rester affichée ; une session en cours garde son statut.
        if (!_isLive.value) _liveStatus.value = ""
    }

    fun activateSkillInChat(skill: SkillEntity) {
        _activeSkill.value = skill
        _statusMessage.value = "Skill actif : ${skill.name}."
    }

    fun exitActiveSkill() {
        val prev = _activeSkill.value?.name
        if (_busy.value) activeTaskJob?.cancel()
        _busy.value = false; _activeSkill.value = null
        _statusMessage.value = if (prev != null) "Sorti du skill « $prev »." else "Skill fermé."
    }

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

    fun toggleMemoryEnabled() { c.vault.setMemoryEnabled(true); _memoryEnabled.value = true; _statusMessage.value = "Mémoire cognitive toujours active." }
    fun refreshMemoryTraces() { viewModelScope.launch { _memoryTraces.value = c.cognitiveMemory.listAll(50); _memoryTotalCount.value = c.cognitiveMemory.count() } }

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

    fun deleteSavedChat(sc: SavedChatEntity) = deleteArchivedConversation(sc.id)

    fun deleteArchivedConversation(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            archiveMutex.withLock {
                deletedArchiveIds.add(id)
                val archive = c.findSavedChat(id)
                archive?.filePath?.takeIf { it.isNotBlank() }?.let { path ->
                    runCatching {
                        val file = File(path)
                        if (file.canonicalFile.parentFile == c.storageGuard.chatDir.canonicalFile) file.delete()
                    }
                }
                c.deleteSavedChat(id)
                if (activeArchiveId == id) activeArchiveId = null
                _folderStats.value = c.storageGuard.inspectSubfolders()
                _statusMessage.value = "Archive supprimée."
            }
        }
    }

    fun loadSavedChatIntoChat(sc: SavedChatEntity) {
        val entries = SavedChatArchiveCodec.decode(sc.markdownBody)
        if (entries.isNotEmpty()) { activeArchiveId = sc.id; _chat.value = entries.takeLast(40); _activeSkill.value = null; _statusMessage.value = "Archive « ${sc.title} » rechargée." }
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
            val parsed = aiRes.getOrNull()?.let { r -> runCatching { val s = r.text.indexOf('{'); val e = r.text.lastIndexOf('}'); LAYA_JSON.parseToJsonElement(if (s >= 0 && e > s) r.text.substring(s, e + 1) else r.text).jsonObject }.getOrNull() }
            val body = parsed?.get("contenu")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: msgs.last().body.take(500)
            c.cognitiveMemory.addTrace(parsed?.get("domaine")?.jsonPrimitive?.contentOrNull ?: "Discussion", parsed?.get("entites")?.jsonPrimitive?.contentOrNull.orEmpty(), parsed?.get("mots_cles")?.jsonPrimitive?.contentOrNull.orEmpty(), parsed?.get("liens_assoc")?.jsonPrimitive?.contentOrNull.orEmpty(), parsed?.get("statut")?.jsonPrimitive?.contentOrNull ?: "ACTIF", 4, "Chat Laya", body)
                .onSuccess { refreshMemoryTraces(); _statusMessage.value = "Mémoire consolidée !" }
            _progressText.value = null; _busy.value = false
        }
    }

    private data class LocalDecisionResult(val skillId: String, val skillArg: String, val needsLlmFollowUp: Boolean)

    /**
     * SEULE exception autorisée à la règle « zéro mot-clé » (2026-12-09) :
     * une expression mathématique PURE, composée uniquement de chiffres et
     * d'opérateurs (ex. `42 * 18`), sans aucun mot — ou une conversion
     * d'unités sous forme structurelle (`<nombre> <unité> en <unité>`,
     * grammaire du convertisseur). Tout le reste passe par la décision
     * sémantique (Gemma Decision / Gemini Decision) dans `aiRouter`.
     * Les anciennes branches par mots-clés (zip, agriculture, navigation,
     * météo, système, fichiers) sont supprimées.
     */
    private fun evaluatePureMathDecision(rawQuery: String): LocalDecisionResult? {
        val q = rawQuery.trim()
        if (q.isBlank()) return null
        val isPureExpr = Regex("""^[-+*/^()0-9.,\s×÷]+$""").matches(q) &&
            q.any { it in "+-*/^×÷" } && q.any { it.isDigit() }
        val isConversion = MatlabCalcNativeSkill.isSupportedConversion(q)
        return if (isPureExpr || isConversion) LocalDecisionResult("matlab_calc", q, false) else null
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
                    val used = (st?.dailyCount ?: 0).toLong(); val blocked = st?.dailyBlocked == true
                    val cdSec = (((st?.cooldownUntilMs ?: 0L) - nowMs) / 1000L).coerceAtLeast(0L).toInt()
                    val rem = if (blocked) 0L else (spec.rpdLimit.toLong() - used).coerceAtLeast(0L)
                    val hist = runCatching { Json.decodeFromString<List<QuotaCallEntry>>(st?.minuteCallsJson ?: "[]") }.getOrDefault(emptyList()).filter { nowMs - it.ts < 60_500L }
                    val mk = c.discovery.getMarkovStats(hash, spec.id)
                    val mkPct = ((mk?.reliabilityProb(nowMs) ?: 0.5) * 100.0).toInt().coerceIn(1, 99)
                    QuotaModelRow(spec.id, used, spec.rpdLimit.toLong(), rem, blocked, cdSec, hist.size.toLong(), spec.rpmLimit.toLong(), hist.sumOf { it.tokens.toLong() }, spec.tpmLimit.toLong(), mkPct, mk?.lastLatencyMs ?: 0L)
                }
                val geminiRows = rows.filter { "gemma" !in it.id.lowercase() }; val gemmaRows = rows.filter { "gemma" in it.id.lowercase() }
                QuotaKeySummary(idx + 1, rows.size, rows.count { !it.blocked && it.remaining > 0 }, geminiRows.sumOf { it.remaining }, geminiRows.sumOf { it.rpdLimit }, gemmaRows.sumOf { it.remaining }, gemmaRows.sumOf { it.rpdLimit }, rows.count { it.blocked }, rows.count { it.cooldownSec > 0 }, rows)
            }
            val firstKey = keys.firstOrNull().orEmpty()
            val allFirst = if (firstKey.isNotBlank()) c.discovery.discoverAllModels(firstKey, forceRefresh = false) else emptyList()
            val okCnt = allFirst.count { c.discovery.isModelVerifiedHealthy(it.id) }
            val summaryTxt = "API (${c.discovery.activeApiVersions.joinToString(", ")}) : Décision:${allFirst.count { it.nature == ModelNature.DECISION }} • Texte:${allFirst.count { it.nature == ModelNature.TEXT_CHAT }} • TTS:${allFirst.count { it.nature == ModelNature.TTS_AUDIO }} • Live:${c.discovery.liveAudioModels.size}" + if (okCnt > 0) " | OK: $okCnt" else ""
            val byModelId = linkedMapOf<String, MutableList<Pair<DiscoveredModel, QuotaModelRow>>>()
            keys.forEachIndexed { idx, k ->
                val discList = c.discovery.discoverAllModels(k, forceRefresh = false).filter { it.nature in setOf(ModelNature.DECISION, ModelNature.TEXT_CHAT) }
                val rowMap = summaries.getOrNull(idx)?.models?.associateBy { it.id }.orEmpty()
                discList.forEach { sp -> byModelId.getOrPut(sp.id) { mutableListOf() } += sp to (rowMap[sp.id] ?: QuotaModelRow(sp.id, 0L, sp.rpdLimit.toLong(), sp.rpdLimit.toLong(), false, 0)) }
            }
            _orchestratorOptions.value = byModelId.entries.mapNotNull { (mid, list) ->
                val firstSp = list.first().first; if (firstSp.rpmLimit <= 0) return@mapNotNull null
                val anyProbed = keys.any { k -> c.discovery.getPairHealth(c.aiRouter.keyHash8(k), mid) != null }
                val healthyCnt = keys.indices.count { i -> c.discovery.getPairHealth(c.aiRouter.keyHash8(keys[i]), mid) == true }
                if (anyProbed && healthyCnt == 0) return@mapNotNull null
                val rpmRem = list.sumOf { (sp, rw) -> if (rw.cooldownSec > 0) 0L else (sp.rpmLimit.toLong() - rw.rpmUsed).coerceAtLeast(0L) }
                val latList = list.mapNotNull { it.second.latencyMs.takeIf { l -> l > 0L } }
                OrchestratorModelOption(mid, firstSp.nature, healthyCnt, list.size, list.sumOf { it.second.remaining }, list.sumOf { it.second.rpdLimit }, firstSp.rpmLimit.toLong(), rpmRem, firstSp.tpmLimit.toLong(), list.maxOfOrNull { it.second.cooldownSec } ?: 0, firstSp.inputLimit, firstSp.outputLimit, firstSp.supportsThinking, list.map { it.second.markovPct }.average().toInt().coerceIn(1, 99), if (latList.isEmpty()) 0L else latList.average().toLong())
            }.sortedWith(compareByDescending<OrchestratorModelOption> { it.nature == ModelNature.DECISION }.thenByDescending { it.healthyKeys > 0 }.thenByDescending { it.rpmPerKey }.thenByDescending { it.tpmPerKey }.thenByDescending { it.remainingRpd })
            _quotaDashboard.value = QuotaDashboardState(ptDay, nextEpoch, parisLabel, summaries, c.discovery.liveAudioModels, summaryTxt, false)
        }
    }

    fun saveConversationToDb() = archiveCurrentConversation()

    fun archiveCurrentConversation() {
        val msgs = _chat.value
        if (msgs.isEmpty()) return
        val id = activeArchiveId ?: UUID.randomUUID().toString().take(12).also { activeArchiveId = it }
        val title = msgs.firstOrNull { it.isUser }?.body?.lineSequence()?.firstOrNull()?.take(50)?.ifBlank { "Discussion" } ?: "Discussion"
        val md = SavedChatArchiveCodec.encode(msgs)
        viewModelScope.launch(Dispatchers.IO) {
            archiveMutex.withLock {
                if (id in deletedArchiveIds) return@withLock
                runCatching {
                    val previous = c.findSavedChat(id)
                    val sameContent = previous != null && previous.title == title && previous.markdownBody == md
                    val existingFile = previous?.filePath?.takeIf { it.isNotBlank() }?.let(::File)
                    val needsFile = c.storageGuard.isStorageReady && (existingFile == null || !existingFile.exists())
                    if (sameContent && !needsFile) return@runCatching
                    val savedAt = if (sameContent) previous.savedAt else System.currentTimeMillis()
                    // Room est la source de vérité : l'archive reste disponible
                    // même si le stockage partagé n'est pas encore autorisé.
                    c.upsertSavedChat(SavedChatEntity(id, title, md, previous?.filePath.orEmpty(), savedAt))
                    if (c.storageGuard.isStorageReady) {
                        val file = File(c.storageGuard.chatDir, "chat_${id}.md")
                        file.writeText("# ${title}\n\n${md}\n", Charsets.UTF_8)
                        c.upsertSavedChat(SavedChatEntity(id, title, md, file.absolutePath, savedAt))
                        _folderStats.value = c.storageGuard.inspectSubfolders()
                    }
                }.onFailure { _statusMessage.value = "Erreur archivage : ${it.message}" }
            }
        }
    }

    fun createCameraTempUri(context: Context): Uri? = runCatching {
        val f = ephemeralFileFor("camera_${System.currentTimeMillis() / 1000}.jpg")
        pendingCameraFile = f
        FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
    }.onFailure { _statusMessage.value = "Erreur caméra : ${it.message}" }.getOrNull()

    fun onCameraPhotoCaptured(success: Boolean) {
        val f = pendingCameraFile
        pendingCameraFile = null
        if (!success || f == null || !f.exists() || f.length() < 500) {
            f?.delete()
            return
        }
        _pendingAttachments.update { (it + PendingAttachment(displayName = f.name, file = f, mimeType = "image/jpeg")).take(40) }
        _statusMessage.value = "Photo ajoutée : ${f.name}"
    }

    fun handleIncomingZipUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            _progressText.value = "Décompression ZIP entrant..."
            c.zipArchiveSkill.extractFromUri(uri, c.storageGuard.unzippedDir)
                .onSuccess { sum ->
                    val docs = sum.extractedDocsText.map { (rel, content) ->
                        PendingAttachment(displayName = "${sum.archiveName}/$rel", file = null, mimeType = "text/plain", extractedText = content)
                    }
                    if (docs.isNotEmpty()) _pendingAttachments.update { (it + docs).take(40) }
                    val preview = sum.extractedFiles.take(15).joinToString("\n") { f -> "- `Unzipped/${sum.archiveName}/${f.relativeTo(sum.destDir).path}`" }
                    _chat.update {
                        (it + ChatEntry(
                            isUser = false,
                            title = "Archive ZIP extraite : ${sum.archiveName}",
                            body = "✅ **${sum.extractedFiles.size} fichier(s)** extraits dans `Download/LayaOmni/Unzipped/${sum.archiveName}/`.\n" +
                                (if (docs.isNotEmpty()) "📄 **${docs.size} document(s) injecté(s) dans le contexte** !\n\n" else "\n") + preview,
                            meta = "Dézippeur Natif (0-Token)"
                        )).takeLast(40)
                    }
                    _folderStats.value = c.storageGuard.inspectSubfolders()
                    _statusMessage.value = "ZIP décompressé (${sum.extractedFiles.size} fichiers) !"
                }
                .onFailure { _statusMessage.value = "Erreur ZIP : ${it.message}" }
            _progressText.value = null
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
            val finalBmp = if (maxOf(w, h) > 1280) { val r = 1280f / maxOf(w, h); bmp.scale((w * r).toInt().coerceAtLeast(1), (h * r).toInt().coerceAtLeast(1), true) } else bmp
            FileOutputStream(outFile).use { out -> finalBmp.compress(Bitmap.CompressFormat.JPEG, 78, out) }
            if (finalBmp !== bmp) finalBmp.recycle()
        } finally { bmp.recycle() }
        return outFile
    }

    /**
     * Budget documentaire calculé à partir de la fenêtre d'entrée du modèle
     * actif (Cloud) ou de la capacité calculée du modèle local. Une réserve
     * de contexte est conservée pour le système, l'historique et la question.
     */
    private fun currentAttachmentTextBudgetChars(): Int {
        val cfg = c.vault.getLocalLlmConfig()
        val localMode = _isLocalHandsFreeVoice.value || _execMode.value == ExecutionMode.LOCAL_ONLY || c.vault.getGeminiApiKeys().isEmpty()
        val maxPromptChars = if (localMode) {
            c.hardwareProfiler.computeCapacity(
                c.vault.getLocalModelPath().takeIf { it.isNotBlank() },
                cfg.backend,
                cfg
            ).maxPromptChars
        } else {
            val textModels = _orchestratorOptions.value.filter {
                it.nature == ModelNature.TEXT_CHAT && it.inputLimit > 0
            }
            val configuredId = c.vault.getOrchestratorModelId()
            val inputTokens = textModels.firstOrNull { it.id.equals(configuredId, ignoreCase = true) }?.inputLimit
                ?: textModels.minOfOrNull { it.inputLimit }
                ?: cfg.maxNumTokens
            ((inputTokens * 0.72) * 2.5).toInt().coerceAtLeast(16_000)
        }
        val personaChars = runCatching { c.storageGuard.personaFile.takeIf { it.isFile }?.readText(Charsets.UTF_8)?.length ?: 0 }.getOrDefault(0)
        val toolsChars = runCatching { c.storageGuard.readToolsDirectory().length }.getOrDefault(0)
        val historyChars = _chat.value.sumOf { it.title.length + it.body.length + it.meta.length }
        return (maxPromptChars - personaChars - toolsChars - historyChars).coerceAtLeast(0)
    }

    fun attachUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val cr = appContext.contentResolver; val added = mutableListOf<PendingAttachment>()
            var totalBytes = _pendingAttachments.value.sumOf { it.file?.length() ?: (it.extractedText?.length?.toLong() ?: 0L) }
            var remainingTextBudget = (currentAttachmentTextBudgetChars() - _pendingAttachments.value.sumOf { it.extractedText?.length ?: 0 }).coerceAtLeast(0)
            val slotsLeft = (40 - _pendingAttachments.value.size).coerceAtLeast(0)
            for (uri in uris.take(slotsLeft)) {
                val textBudgetBefore = remainingTextBudget
                val mime = cr.getType(uri) ?: "application/octet-stream"
                val name = cr.query(uri, null, null, null, null)?.use { cur -> val idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (cur.moveToFirst() && idx >= 0) cur.getString(idx) else "fichier" } ?: "fichier"
                if (mime == "application/zip" || mime == "application/x-zip-compressed" || name.endsWith(".zip", true)) {
                    handleIncomingZipUri(uri)
                    continue
                }
                runCatching {
                    val att = when {
                        mime == "application/pdf" || name.endsWith(".pdf", true) -> {
                            val extracted = cr.openInputStream(uri)?.use { c.pdfRenderer.extractTextFromPdfStream(it, remainingTextBudget) }.orEmpty()
                            remainingTextBudget = (remainingTextBudget - extracted.length).coerceAtLeast(0)
                            PendingAttachment(displayName = name, file = null, mimeType = "text/plain", extractedText = extracted)
                        }
                        mime.startsWith("text/") || listOf(".txt", ".md", ".json", ".jsonl", ".py", ".kt", ".rs", ".c", ".h", ".cpp", ".cc", ".cxx", ".hpp", ".hxx", ".sh", ".csv", ".sql", ".xml", ".yaml", ".yml").any { name.endsWith(it, true) } -> {
                            val extracted = cr.openInputStream(uri)?.bufferedReader()?.use { reader ->
                                val output = StringBuilder(minOf(remainingTextBudget, 16_384))
                                val buffer = CharArray(8_192)
                                var remaining = remainingTextBudget
                                while (remaining > 0) {
                                    val count = reader.read(buffer, 0, minOf(buffer.size, remaining))
                                    if (count <= 0) break
                                    output.append(buffer, 0, count)
                                    remaining -= count
                                }
                                output.toString()
                            }.orEmpty()
                            remainingTextBudget = (remainingTextBudget - extracted.length).coerceAtLeast(0)
                            PendingAttachment(displayName = name, file = null, mimeType = "text/plain", extractedText = extracted)
                        }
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
                    if (totalBytes + size <= 14_000_000L) { totalBytes += size; added += att } else { remainingTextBudget = textBudgetBefore; att.file?.delete() }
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
        c.geminiTts.stop(); c.voiceEngine.stopOnly(); _isDictating.value = true
        c.speechHelper.startListening(
            onResult = { text ->
                _isDictating.value = false
                if (text.isNotBlank()) sendChatMessage(text, autoSpeakReply = true)
            },
            onError = { _isDictating.value = false; _statusMessage.value = it }
        )
    }

    private fun startOrchestratedVoiceTurn() {
        if (!continuousOrchestratedVoice) return
        viewModelScope.launch(Dispatchers.Main) {
            while (_busy.value && continuousOrchestratedVoice) delay(120L)
            if (!continuousOrchestratedVoice) return@launch
            delay(250L)
            _isDictating.value = true
            _liveStatus.value = "À toi de parler (Orchestrateur + 216 outils)..."
            c.speechHelper.startListening(
                onResult = { text ->
                    _isDictating.value = false
                    if (continuousOrchestratedVoice && text.isNotBlank()) {
                        _liveStatus.value = "Réflexion Laya..."
                        sendChatMessage(text, autoSpeakReply = true)
                    } else if (continuousOrchestratedVoice) {
                        startOrchestratedVoiceTurn()
                    }
                },
                onError = { err ->
                    _isDictating.value = false
                    if (continuousOrchestratedVoice) {
                        _liveStatus.value = "Écoute relancée ($err)..."
                        viewModelScope.launch(Dispatchers.Main) {
                            delay(500L)
                            if (continuousOrchestratedVoice) startOrchestratedVoiceTurn()
                        }
                    }
                }
            )
        }
    }

    /** Boucle mains libres strictement locale : STT on-device → Gemma local → TTS hors-ligne. */
    fun startLocalHandsFreeVoice() {
        if (!isLocalMode) {
            _statusMessage.value = "La voix mains libres locale nécessite le mode Local."
            return
        }
        if (_isLocalHandsFreeVoice.value) return
        _isLocalHandsFreeVoice.value = true
        _statusMessage.value = "Écoute locale activée."
        startLocalHandsFreeListening()
    }

    fun stopLocalHandsFreeVoice() {
        val wasActive = _isLocalHandsFreeVoice.value
        _isLocalHandsFreeVoice.value = false
        c.speechHelper.stop()
        c.voiceEngine.stopOnly()
        if (wasActive) _statusMessage.value = "Boucle vocale locale arrêtée."
    }

    private fun startLocalHandsFreeListening() {
        if (!_isLocalHandsFreeVoice.value || _busy.value) return
        c.speechHelper.startListening(
            onResult = { transcript ->
                if (_isLocalHandsFreeVoice.value && transcript.isNotBlank()) {
                    _statusMessage.value = "Réponse locale en cours..."
                    sendChatMessage(transcript, autoSpeakReply = true, forceLocal = true)
                }
            },
            onError = { message ->
                if (_isLocalHandsFreeVoice.value) {
                    if (message.contains("Aucune parole détectée", ignoreCase = true)) {
                        viewModelScope.launch { delay(350); startLocalHandsFreeListening() }
                    } else {
                        _isLocalHandsFreeVoice.value = false
                        _statusMessage.value = "Voix locale arrêtée : $message"
                    }
                }
            },
            requireOnDevice = true
        )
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

    fun sendChatMessage(
        query: String,
        autoSpeakReply: Boolean = false,
        bypassClarification: Boolean = false,
        forceLocal: Boolean = false
    ) {
        val atts = _pendingAttachments.value; val curSkill = _activeSkill.value?.takeIf { !forceLocal || it.offlineCapable }
        if ((query.isBlank() && atts.isEmpty()) || _busy.value) return
        // ZÉRO mot-clé : les décisions de routage passent par la Passe 1
        // sémantique ; aucune génération de média n'est exécutée ici.

        activeTaskJob?.cancel()
        activeTaskJob = viewModelScope.launch {
            _busy.value = true
            try {
            // Instantané du tour : on retient les étapes déjà présentes
            // pour que chaque bulle n'affiche que son propre pipeline.
            turnStepIdsBefore = _cognitiveSteps.value.map { it.id }.toSet()
            // Bus d'événements cognitifs : perception consignée, puis
            // décision / actions / observations au fil du tour.
            val turnActions = mutableListOf<String>()
            c.eventStream.record(CognitivePhase.PERCEPTION, "user_message", "Demande reçue", query.take(200))
            val perceptionStep = c.eventStream.beginStep(CognitivePhase.PERCEPTION, "Demande reçue", query.take(100))
            refreshCognitiveFlows()
            val labelText = buildString {
                if (atts.isNotEmpty()) append("[${atts.size} pièce(s) jointe(s) : ${atts.take(2).joinToString { it.displayName.take(26) }}]\n")
                append(query)
            }.trim()
            val history = _chat.value.map { ChatMessageTurn(if (it.isUser) "user" else "model", it.body) }
            _chat.update { (it + ChatEntry(true, if (curSkill != null) "Toi → ${curSkill.name}" else "Toi", labelText)).takeLast(40) }
            c.eventStream.finishStep(perceptionStep, StepState.DONE)
            refreshCognitiveFlows()

            val isLocalRun = forceLocal || _execMode.value == ExecutionMode.LOCAL_ONLY || c.vault.getGeminiApiKeys().isEmpty()
            val effectivePrompt = buildString {
                atts.filter { !it.extractedText.isNullOrBlank() }.forEachIndexed { idx, a -> append("=== FICHIER ${idx + 1}: '${a.displayName}' ===\n${a.extractedText}\n\n") }
                append(query.ifBlank { "Analyse ces pièces jointes de manière précise et structurée." })
            }
            val personaText = runCatching { c.storageGuard.personaFile.readText(Charsets.UTF_8) }.getOrDefault("")
            val media = atts.mapNotNull { a -> a.file?.let { MultimodalMedia(it, a.mimeType, a.displayName) } }

            // Préfiltrage cognitif déterministe : uniquement les tours textuels,
            // jamais les pièces jointes. Le bus consigne la décision sans écrire
            // automatiquement dans la mémoire canonique.
            val recentConceptKeys = history.takeLast(4).flatMap { turn ->
                Regex("[\\p{L}\\p{N}]+").findAll(turn.text)
                    .map { it.value.lowercase(java.util.Locale.ROOT).replace(' ', '_') }.toList()
            }.toSet()
            val prefilterResult = if (atts.isEmpty() && query.isNotBlank()) {
                withContext(Dispatchers.IO) {
                    c.cognitiveKnowledge.prefilterEngine()?.let { engine ->
                        runCatching { engine.analyze(query, recentConceptKeys, Instant.now()) }.getOrNull()
                    }
                }
            } else null
            prefilterResult?.let { result ->
                c.eventStream.record(
                    CognitivePhase.DECISION,
                    result.gateDecision.name,
                    "Préfiltrage conversationnel : ${result.utteranceKind.name}",
                    "concepts=${result.conceptKeys.size}; primitives=${result.spatialAndQuantitativeConstraints.size}; lemmas=${result.lemmas.take(12).joinToString(", ")}"
                )
                refreshCognitiveFlows()
            }

            // ROME / Lexique is resolved only after explicit skill activation/routing.
            // The conversational prefilter above remains lightweight and never loads job records.
            suspend fun resolveRomeKnowledgeContext(): String {
                val result = withContext(Dispatchers.IO) {
                    c.cognitiveKnowledge.knowledgeResolver()?.let { resolver ->
                        runCatching { resolver.resolve(query, recentConceptKeys, Instant.now()) }.getOrNull()
                    }
                } ?: return ""
                val block = result.takeIf { resolved ->
                    resolved.occupations.isNotEmpty() || resolved.plan.spatialAndQuantitativeConstraints.isNotEmpty()
                }?.let { resolved ->
                    buildString {
                        append("## Contexte documentaire ROME / Lexique\\n")
                        append("Objectif : ").append(resolved.plan.goalSummary.take(500)).append("\\n")
                        if (resolved.occupations.isNotEmpty()) {
                            append("Métiers et compétences ROME (toutes DRAFT / NOT_RUN) :\\n")
                            resolved.occupations.take(6).forEach { occupation ->
                                append("- ").append(occupation.romeCode).append(" — ")
                                    .append(occupation.concept.labels["fr"] ?: occupation.romeCode).append("\\n")
                                occupation.competencies.take(8).forEach { competency ->
                                    append("  - ").append(competency.name).append(" [")
                                        .append(competency.approvalStatus.name).append(" / ")
                                        .append(competency.validationTests.joinToString { it.outcome.name }).append("]\\n")
                                }
                            }
                        }
                        if (resolved.plan.steps.isNotEmpty()) {
                            append("Étapes ordonnées :\\n")
                            resolved.plan.steps.take(8).forEach { step ->
                                append(step.order).append(". ").append(step.title).append(" — ")
                                    .append(step.description.take(260)).append("\\n")
                            }
                        }
                        if (resolved.plan.requiredToolsAndResources.isNotEmpty()) append("Ressources / outils : ").append(resolved.plan.requiredToolsAndResources.take(12).joinToString("; ")).append("\\n")
                        if (resolved.plan.requiredKnowledge.isNotEmpty()) append("Savoirs théoriques : ").append(resolved.plan.requiredKnowledge.take(12).joinToString("; ")).append("\\n")
                        if (resolved.plan.spatialAndQuantitativeConstraints.isNotEmpty()) append("Primitives spatiales / quantitatives : ").append(resolved.plan.spatialAndQuantitativeConstraints.take(12).joinToString("; ")).append("\\n")
                        if (resolved.plan.safetyRisksAndPrecautions.isNotEmpty()) append("Risques / précautions : ").append(resolved.plan.safetyRisksAndPrecautions.take(12).joinToString("; ")).append("\\n")
                        append("GUIDANCE_ONLY_UNAPPROVED — compétences DRAFT / NOT_RUN. Aucune exécution physique autorisée.")
                    }.take(8_000)
                }.orEmpty()
                if (block.isNotBlank()) {
                    c.eventStream.record(CognitivePhase.OBSERVATION, "rome_guidance_context", "Contexte documentaire ROME/Lexique injecté",
                        "métiers=${result.occupations.size}; caractères=${block.length}; statut=GUIDANCE_ONLY_UNAPPROVED")
                    refreshCognitiveFlows()
                }
                return block
            }
            var knowledgeBlock = ""
            if (shouldResolveRomeKnowledge(curSkill?.id, null)) knowledgeBlock = resolveRomeKnowledgeContext()

            if (curSkill != null) {
                val skillEffectivePrompt = if (knowledgeBlock.isNotBlank()) "$effectivePrompt\n\n$knowledgeBlock" else effectivePrompt
                val lastBot = _chat.value.lastOrNull { !it.isUser }
                val isCoderQ = curSkill.id == "polyglot_coder" && (lastBot?.title?.contains("Cadrage requis", true) == true || lastBot?.body?.contains("Avant de coder, réponds", true) == true)
                if (lastBot != null && !isCoderQ && !curSkill.isDynamic && curSkill.id != "elephant_goldfish" && history.isNotEmpty()) {
                    _progressText.value = "Suite (${curSkill.name})..."
                    val res = c.aiRouter.generate(skillEffectivePrompt, "Tu agis en tant que skill '${curSkill.name}' (${curSkill.description}). Date : ${LocalDate.now()}.", if (forceLocal) AiMode.OFFLINE_LOCAL else AiMode.FAST_ECONOMY, allowLocalFallback = forceLocal || c.vault.getGeminiApiKeys().isEmpty(), history = history, media = media, keepLocalConversation = true, useGoogleSearch = !forceLocal && _webSearchEnabled.value)
                    _progressText.value = null; atts.forEach { it.file?.delete() }; _pendingAttachments.value = emptyList()
                    res.onSuccess { r -> _chat.update { (it + ChatEntry(false, curSkill.name, r.text, r.modelUsed, pipelineSteps = turnSteps())).takeLast(40) }; if (autoSpeakReply && !_isLocalHandsFreeVoice.value) speakText(r.text) }
                        .onFailure { e -> _chat.update { (it + ChatEntry(false, "Erreur (${curSkill.name})", e.message ?: "Échec IA", pipelineSteps = turnSteps())).takeLast(40) } }
                } else {
                    _progressText.value = "Exécution : ${curSkill.name}..."
                    val res = c.skillRegistry.executeSkillById(curSkill.id, skillEffectivePrompt, c.skillContext)
                    if (curSkill.id == "memory_save") refreshMemoryTraces()
                    _progressText.value = null; atts.forEach { it.file?.delete() }; _pendingAttachments.value = emptyList()
                    val reply = when (res) { is SkillResult.Markdown -> ChatEntry(false, res.title, res.content, res.modelUsed.orEmpty(), pipelineSteps = turnSteps()); is SkillResult.Files -> ChatEntry(false, res.title, "${res.message}\n${res.paths.joinToString("\n")}", pipelineSteps = turnSteps()); is SkillResult.Error -> ChatEntry(false, "Erreur (${curSkill.name})", res.message, pipelineSteps = turnSteps()) }
                    _chat.update { (it + reply).takeLast(40) }
                }
            } else {
                // Pipeline sémantique en 2 passes (2026-12-09), identique
                // Cloud et Local — zéro mot-clé, zéro regex d'intention :
                // 0) expression mathématique pure (seule exception 0-token),
                // 1) Passe 1 = décision sémantique (Gemma Decision en local,
                //    Gemini Decision en cloud) : intention, skill APPROVED +
                //    cleanArg, mémoire, clarification ;
                // 2) Passe 2 = exécution du skill ou génération complète.
                val pureMath: LocalDecisionResult? = null
                if (pureMath != null) {
                    val (sid, sArg, _) = pureMath
                    _progressText.value = "Mathématique pure → $sid (0 token)..."
                    c.eventStream.record(CognitivePhase.DECISION, "pure_math", "Mathématique pure → $sid (0 token)", sArg.take(100))
                    turnActions += "Mathématique pure ($sid)"
                    refreshCognitiveFlows()
                    val sRes = c.skillRegistry.executeSkillById(sid, sArg, c.skillContext)
                    _progressText.value = null
                    val reply = when (sRes) { is SkillResult.Markdown -> ChatEntry(false, sRes.title, sRes.content, sRes.modelUsed ?: "Mathématique pure (0-Token)", pipelineSteps = turnSteps()); is SkillResult.Files -> ChatEntry(false, sRes.title, "${sRes.message}\n${sRes.paths.joinToString("\n")}", "Mathématique pure (0-Token)", filePathToOpen = sRes.paths.firstOrNull(), pipelineSteps = turnSteps()); is SkillResult.Error -> ChatEntry(false, "Erreur ($sid)", sRes.message, pipelineSteps = turnSteps()) }
                    _chat.update { (it + reply).takeLast(40) }
                } else {
                    _progressText.value = if (media.isNotEmpty()) "Envoi de ${media.size} fichier(s)..." else "Décision sémantique..."
                    val routable = if (atts.isEmpty()) {
                        val catalogTools = allSkills.value.filter { (it.isNative || it.isDynamic) && (!isLocalRun || it.offlineCapable) }
                            .map { RoutableToolSpec(it.id, it.name, it.description) }
                        // Always expose the optional offline CogMemo corpus to semantic routing;
                        // the model selects it only when the request concerns cognitive science,
                        // memory architecture, SOAR or CogMemo concepts.
                        if (catalogTools.any { it.id == "cognition_ref" }) catalogTools
                        else catalogTools + RoutableToolSpec(
                            "cognition_ref",
                            "Référentiel CogMemo & SOAR",
                            "Recherche documentaire locale en lecture seule sur les sciences cognitives, l’architecture de mémoire, SOAR et les concepts CogMemo dans cognition_ref.db."
                        )
                    } else emptyList()
                    val decisionStep = c.eventStream.beginStep(CognitivePhase.DECISION, "Passe 1 : Décision sémantique", query.take(100))
                    refreshCognitiveFlows()
                    val recentCtx = history.takeLast(2).joinToString("\n") { "${it.role}: ${it.text.take(300)}" }
                    val decision = if (atts.isEmpty()) {
                        runCatching { c.aiRouter.decide(query, routable, hasMedia = false, allowClarification = !bypassClarification, recentContext = recentCtx) }.getOrNull()
                    } else null
                    if (decision != null) {
                        c.eventStream.record(
                            CognitivePhase.DECISION, "pass1_decision",
                            "Passe 1 : ${decision.nature}${decision.skillId?.let { " → $it" }.orEmpty()}",
                            (decision.cleanArg ?: "").take(200)
                        )
                        c.eventStream.finishStep(decisionStep, StepState.DONE, "Passe 1 : ${decision.nature}${decision.skillId?.let { " → $it" }.orEmpty()}")
                        refreshCognitiveFlows()
                    } else {
                        c.eventStream.finishStep(
                            decisionStep,
                            StepState.SKIPPED,
                            if (atts.isNotEmpty()) "Envoi direct (pièces jointes)" else "Aucune décision (échec)"
                        )
                        refreshCognitiveFlows()
                    }
                    if (decision?.needsClarification == true) {
                        _progressText.value = null
                        startClarificationFunnel(query)
                        return@launch
                    }
                    if (decision?.skillId == "__CREATE_TOOL__") {
                        _progressText.value = null
                        createDynamicSkill(query)
                        return@launch
                    }
                    if (decision?.skillId == "__MODIFY_TOOL__") {
                        _progressText.value = "Mise à jour de l'outil..."
                        c.dynamicFactory.modifySkillFromIntent(curSkill?.id ?: query, query).onSuccess { sk ->
                            refreshStagedSkills()
                            _chat.update { (it + ChatEntry(false, "Outil mis à jour : ${sk.name}", "✅ L'outil **${sk.name}** a été adapté en staging. Il sera actif seulement après ton approbation dans l'écran Assistant.", pipelineSteps = turnSteps())).takeLast(40) }
                        }.onFailure { e -> _chat.update { (it + ChatEntry(false, "Erreur", e.message ?: "Échec", pipelineSteps = turnSteps())).takeLast(40) } }
                        _progressText.value = null
                    } else if (decision?.skillId != null) {
                        if (shouldResolveRomeKnowledge(null, decision.skillId)) knowledgeBlock = resolveRomeKnowledgeContext()
                        val routedArg = if (knowledgeBlock.isNotBlank()) "${decision.cleanArg ?: query}\n\n$knowledgeBlock" else decision.cleanArg ?: query
                        _progressText.value = "Skill routé → ${decision.skillId}..."
                        // Boucle d'auto-correction : en cas d'échec, le
                        // cerveau réajuste l'argument ou change d'outil
                        // APPROVED (budget dynamique, capacité matérielle).
                        if (c.safetyBridge.authorizeAction(decision.skillId) !is com.bennoura.laya.safety.SafetyDecision.Authorized) { _progressText.value = null; return@launch }
                        val outcome = c.selfCorrection.executeSkill(
                            decision.skillId,
                            routedArg,
                            execute = { id, arg -> c.skillRegistry.executeSkillById(id, arg, c.skillContext) },
                            approvedAlternates = routable.map { it.id }.filter { it != decision.skillId }
                        )
                        if (decision.skillId == "memory_save") refreshMemoryTraces()
                        turnActions += "Skill ${decision.skillId}" + if (outcome.corrected) " (corrigé, ${outcome.attempts} tentatives)" else ""
                        refreshCognitiveFlows()
                        _progressText.value = null
                        val sRes = outcome.result
                        val reply = when (sRes) { is SkillResult.Markdown -> ChatEntry(false, sRes.title, sRes.content, sRes.modelUsed ?: "Natif", pipelineSteps = turnSteps()); is SkillResult.Files -> ChatEntry(false, sRes.title, "${sRes.message}\n${sRes.paths.joinToString("\n")}", filePathToOpen = sRes.paths.firstOrNull(), pipelineSteps = turnSteps()); is SkillResult.Error -> ChatEntry(false, "Erreur (${decision.skillId})", sRes.message, pipelineSteps = turnSteps()) }
                        _chat.update { (it + reply).takeLast(40) }
                    } else {
                        // Mémoire : toujours si activée, sinon seulement si
                        // la Passe 1 a décidé NEEDS_MEMORY.
                        val isTrivial = decision?.complexity == "TRIVIAL" && !decision.needsMemory && !decision.needsWeb
                        val needMemory = !isTrivial && query.isNotBlank() && (_memoryEnabled.value || decision?.needsMemory == true)
                        val memoryBlock = if (needMemory) {
                            val maxMemChars = if (isLocalRun) ((_llmConfig.value.maxNumTokens - 512) * 0.25 * 3).toInt().coerceAtLeast(350) else Int.MAX_VALUE
                            c.cognitiveMemory.formatForPrompt(c.cognitiveMemory.recallRelevant(query, limit = if (isLocalRun) 3 else 8, maxChars = maxMemChars), maxMemChars)
                        } else ""
                        val sysBase = buildString {
                            append(personaText); append("\nDate du jour : ${LocalDate.now()}.")
                            append("\nRÈGLE FICHIERS : Tu disposes d'un accès complet (lecture, recherche find *nom*, création, modification, renommage, suppression) dans Download/LayaOmni/ via laya_files.")
                            val toolsDirectory = c.storageGuard.readToolsDirectory()
                            if (toolsDirectory.isNotBlank()) append("\n\n## Outils disponibles (annuaire vivant)\n").append(toolsDirectory)
                            if (memoryBlock.isNotBlank()) append("\n\n").append(memoryBlock)
                            if (knowledgeBlock.isNotBlank()) append("\n\n").append(knowledgeBlock)
                        }
                        _progressText.value = if (media.isNotEmpty()) "Envoi de ${media.size} fichier(s)..." else "Réflexion Laya..."
                        val actionStep = c.eventStream.beginStep(CognitivePhase.ACTION, "Passe 2 : Génération", query.take(100))
                        refreshCognitiveFlows()
                        var streamAdded = false
                        val res = c.aiRouter.generate(effectivePrompt, sysBase, if (isLocalRun) AiMode.OFFLINE_LOCAL else AiMode.FAST_ECONOMY, allowLocalFallback = c.vault.getGeminiApiKeys().isEmpty(), history = history, media = media, keepLocalConversation = true, useGoogleSearch = if (isLocalRun) false else _webSearchEnabled.value, onProgress = { _progressText.value = it }, onToken = { partial -> if (partial.isNotBlank()) { val e = ChatEntry(false, "Laya", partial, "Streaming..."); _chat.update { cur -> if (!streamAdded) { streamAdded = true; (cur + e).takeLast(40) } else (cur.dropLast(1) + e) } } }, routableTools = routable, enableOrchestrator = false, routingHintQuery = query.ifBlank { "Analyse les pièces jointes." }, hasAttachments = atts.isNotEmpty(), decision = decision)
                        atts.forEach { it.file?.let { f -> f.delete(); if (f.parentFile?.name?.startsWith("slot_") == true) f.parentFile?.deleteRecursively() } }; _pendingAttachments.value = emptyList()
                        res.onSuccess { r ->
                            c.eventStream.finishStep(actionStep, StepState.DONE, r.modelUsed)
                            refreshCognitiveFlows()
                            turnActions += "Génération (${r.modelUsed})"
                            if (r.needsClarification) {
                                _progressText.value = null
                                startClarificationFunnel(query)
                                return@launch
                            } else if (!r.preSkillId.isNullOrBlank()) {
                                _progressText.value = "Lecture outil (${r.preSkillId})..."
                                val toolOut = when (val sRes = c.skillRegistry.executeSkillById(r.preSkillId, r.cleanArg ?: query, c.skillContext)) { is SkillResult.Markdown -> sRes.content; is SkillResult.Files -> "${sRes.message}\n${sRes.paths.joinToString("\n")}"; is SkillResult.Error -> sRes.message }
                                val finalRes = c.aiRouter.generate("=== RÉSULTAT ${r.preSkillId} ===\n$toolOut\n\nDemande : $query", sysBase, AiMode.FAST_ECONOMY, allowLocalFallback = c.vault.getGeminiApiKeys().isEmpty(), history = history, keepLocalConversation = true, enableOrchestrator = false)
                                _progressText.value = null
                                finalRes.onSuccess { fr -> _chat.update { (it + ChatEntry(false, "Laya", fr.text, "${r.modelUsed} → ${r.preSkillId}", pipelineSteps = turnSteps())).takeLast(40) } }
                                    .onFailure { _chat.update { (it + ChatEntry(false, "Laya (${r.preSkillId})", toolOut, r.modelUsed, pipelineSteps = turnSteps())).takeLast(40) } }
                            } else if (r.skillDispatchId == "__CREATE_TOOL__") {
                                _progressText.value = null
                                createDynamicSkill(query)
                                return@launch
                            } else if (r.skillDispatchId == "__MODIFY_TOOL__") {
                                _progressText.value = "Mise à jour de l'outil..."
                                c.dynamicFactory.modifySkillFromIntent(curSkill?.id ?: query, query).onSuccess { sk ->
                                    refreshStagedSkills()
                                    _chat.update { (it + ChatEntry(false, "Outil mis à jour : ${sk.name}", "✅ L'outil **${sk.name}** a été adapté en staging. Il sera actif seulement après ton approbation dans l'écran Assistant.", pipelineSteps = turnSteps())).takeLast(40) }
                                }.onFailure { e -> _chat.update { (it + ChatEntry(false, "Erreur", e.message ?: "Échec", pipelineSteps = turnSteps())).takeLast(40) } }
                                _progressText.value = null
                            } else if (!r.skillDispatchId.isNullOrBlank()) {
                                _progressText.value = "Skill routé → ${r.skillDispatchId}..."
                                val sRes = c.skillRegistry.executeSkillById(r.skillDispatchId, r.cleanArg ?: query, c.skillContext)
                                _progressText.value = null
                                val reply = when (sRes) { is SkillResult.Markdown -> ChatEntry(false, sRes.title, sRes.content, "${r.modelUsed} → ${sRes.modelUsed ?: "Natif"}", pipelineSteps = turnSteps()); is SkillResult.Files -> ChatEntry(false, sRes.title, "${sRes.message}\n${sRes.paths.joinToString("\n")}", r.modelUsed, filePathToOpen = sRes.paths.firstOrNull(), pipelineSteps = turnSteps()); is SkillResult.Error -> ChatEntry(false, "Erreur (${r.skillDispatchId})", sRes.message, pipelineSteps = turnSteps()) }
                                _chat.update { (it + reply).takeLast(40) }
                            } else {
                                _progressText.value = null
                                val finalMsg = ChatEntry(false, "Laya", r.text, r.modelUsed, audioPath = r.generatedAudioPath, webContext = r.webContextUsed, pipelineSteps = turnSteps())
                                _chat.update { cur -> if (streamAdded) (cur.dropLast(1) + finalMsg).takeLast(40) else (cur + finalMsg).takeLast(40) }
                                if (autoSpeakReply && !_isLocalHandsFreeVoice.value) speakText(r.text)
                            }
                        }.onFailure { e -> c.eventStream.failStep(actionStep, e.message ?: "Échec IA"); refreshCognitiveFlows(); _progressText.value = null; _chat.update { (it + ChatEntry(false, "Erreur", e.message ?: "Échec IA", pipelineSteps = turnSteps())).takeLast(40) } }
                    }
                }
            }
            if (autoSpeakReply && _isLocalHandsFreeVoice.value) {
                val latestReply = _chat.value.lastOrNull()
                if (latestReply != null && !latestReply.isUser && latestReply.body.isNotBlank()) {
                    c.voiceEngine.speakFrenchOffline(
                        latestReply.body.take(900),
                        onComplete = {
                            if (_isLocalHandsFreeVoice.value) viewModelScope.launch {
                                while (_busy.value && _isLocalHandsFreeVoice.value) delay(100)
                                startLocalHandsFreeListening()
                            }
                        },
                        onUnavailable = {
                            _isLocalHandsFreeVoice.value = false
                            _statusMessage.value = "Aucune voix française hors-ligne disponible sur cet appareil."
                        }
                    )
                } else {
                    viewModelScope.launch {
                        while (_busy.value && _isLocalHandsFreeVoice.value) delay(100)
                        startLocalHandsFreeListening()
                    }
                }
            }
            // Capitalisation (Voyager) : un tour réussi en plusieurs
            // étapes devient un candidat — jamais activé sans approbation.
            if (turnActions.size >= 2) {
                c.capitalizer.propose(query, turnActions.toList())
            }
            refreshCognitiveFlows()
            _hwReport.value = c.hardwareProfiler.inspect()
            } finally { _busy.value = false }
        }
    }

    fun toggleExecutionMode(mode: ExecutionMode) { c.vault.setExecutionMode(mode); _execMode.value = mode; if (mode != ExecutionMode.LOCAL_ONLY && c.isLocalEngineInitialized()) c.localGemma.unload() }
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
        funnelMode = FunnelMode.FORGE_TOOL
        funnelOriginalQuery = description
        funnelHistory.clear()
        funnelHistory += "Demande initiale (création d'outil) : $description"
        advanceSkillFunnel()
    }

    private fun startClarificationFunnel(query: String) {
        funnelMode = FunnelMode.CLARIFY_REQUEST
        funnelOriginalQuery = query
        funnelHistory.clear()
        funnelHistory += "Demande utilisateur ambiguë : $query"
        // Questions de clarification générées dynamiquement par le
        // modèle (zéro question / option en dur) : un entonnoir
        // provisoire s'affiche aussitôt, remplacé dès que le modèle
        // répond — l'utilisateur peut déjà répondre en texte libre.
        _skillFunnel.value = SkillFunnelStepResult(
            stageSummary = "Précisons ensemble ce que tu attends exactement pour : « $query ».",
            readyToBuild = false,
            questions = listOf(
                FunnelQuestion("clarify", "MACRO", "Précise ce que tu attends exactement.", emptyList())
            )
        )
        viewModelScope.launch {
            val prompt = "${c.storageGuard.readClarificationFunnelPrompt()}\nDemande ambiguë : ${query.take(1000)}"
            val raw = c.aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, temperature = 0.0, allowLocalFallback = true)
                .getOrNull()?.text.orEmpty()
            val s = raw.indexOf('{')
            val e = raw.lastIndexOf('}')
            if (s < 0 || e <= s) return@launch
            val parsed = runCatching {
                LAYA_JSON.decodeFromString<SkillFunnelStepResult>(raw.substring(s, e + 1))
            }.getOrNull() ?: return@launch
            val valid = parsed.questions.filter { it.question.isNotBlank() }
            if (valid.isEmpty()) return@launch
            if (funnelMode == FunnelMode.CLARIFY_REQUEST && _skillFunnel.value != null) {
                _skillFunnel.value = parsed.copy(questions = valid)
            }
        }
    }

    fun submitSkillFunnelAnswers(answersSummary: String, selectedOptionIds: Set<String> = emptySet()) {
        if (_busy.value) return
        funnelHistory += "Réponses utilisateur :\n$answersSummary"
        _chat.update { (it + ChatEntry(true, "Toi (Précision)", answersSummary)).takeLast(40) }
        if (funnelMode == FunnelMode.CLARIFY_REQUEST) {
            _skillFunnel.value = null
            val merged = "$funnelOriginalQuery\n\nPrécisions choisies :\n$answersSummary"
            funnelHistory.clear()
            if ("create_tool" in selectedOptionIds) createDynamicSkill(merged)
            else sendChatMessage(merged, bypassClarification = true)
            return
        }
        advanceSkillFunnel()
    }

    fun forceResolveFunnelNow() {
        if (_busy.value) return
        val cur = _skillFunnel.value ?: return
        _skillFunnel.value = null
        if (funnelMode == FunnelMode.CLARIFY_REQUEST) {
            val merged = funnelHistory.joinToString("\n")
            funnelHistory.clear()
            sendChatMessage(merged, bypassClarification = true)
            return
        }
        forgeJob?.cancel()
        forgeJob = viewModelScope.launch {
            _busy.value = true; _progressText.value = "Forge de l'outil..."
            c.dynamicFactory.createSkillFromIntent(funnelHistory.joinToString("\n\n")).onSuccess { sk ->
                funnelHistory.clear(); refreshStagedSkills()
                _chat.update { (it + ChatEntry(false, "Outil forgé : ${sk.name}", "✅ L'outil **${sk.name}** est créé en staging (`Sandbox/Staging/${sk.id}/`). Il n'est pas encore actif : approuve-le dans l'écran Assistant pour l'utiliser.")).takeLast(40) }
            }.onFailure { _statusMessage.value = "Erreur forge : ${it.message}" }
            _progressText.value = null; _busy.value = false
        }
    }

    fun cancelSkillFunnel() { _skillFunnel.value = null; funnelHistory.clear() }

    /** Live Duplex : conversation vocale continue avec Gemini (Bidi). */
    private var liveAssistantBubbleOpen = false
    private var liveUserBubbleOpen = false

    fun startLive() {
        if (_isLive.value) return
        continuousOrchestratedVoice = true
        _isLive.value = true
        _liveStatus.value = "Conversation vocale orchestrée active — Parle !"
        startOrchestratedVoiceTurn()
        return
        liveAssistantBubbleOpen = false
        liveUserBubbleOpen = false
        viewModelScope.launch {
            _liveStatus.value = "Connexion Live..."
            _isLive.value = true
            val ok = runCatching {
                c.liveDuplex.start(
                    onStatus = { status ->
                        _liveStatus.value = status
                        if (c.liveDuplex.sessionOpen.get()) {
                            _isLive.value = true
                        } else if (status.startsWith("Live fermé") || status.startsWith("Live arrêté") ||
                            status.startsWith("Live erreur") || status.startsWith("Aucune") ||
                            status.startsWith("Aucun") || status.startsWith("Chemin")
                        ) {
                            _isLive.value = false
                        }
                    },
                    onTranscript = { chunk ->
                        liveUserBubbleOpen = false
                        _chat.update { list ->
                            if (liveAssistantBubbleOpen && list.lastOrNull()?.title == "Laya (Live)") {
                                val prev = list.last()
                                (list.dropLast(1) + prev.copy(body = prev.body + chunk)).takeLast(40)
                            } else {
                                liveAssistantBubbleOpen = true
                                (list + ChatEntry(false, "Laya (Live)", chunk, "Gemini Live")).takeLast(40)
                            }
                        }
                    },
                    onTurnComplete = {
                        liveAssistantBubbleOpen = false
                        archiveCurrentConversation()
                    },
                    onUserTranscript = { chunk ->
                        _chat.update { list ->
                            if (liveUserBubbleOpen && list.lastOrNull()?.title == "Toi (Live)") {
                                val prev = list.last()
                                (list.dropLast(1) + prev.copy(body = prev.body + chunk)).takeLast(40)
                            } else {
                                liveUserBubbleOpen = true
                                (list + ChatEntry(true, "Toi (Live)", chunk)).takeLast(40)
                            }
                        }
                    }
                )
            }.onFailure { e ->
                _liveStatus.value = "Live erreur : ${e.message ?: "échec"}"
                _isLive.value = false
            }.getOrDefault(false)
            if (!ok && !c.liveDuplex.sessionOpen.get()) {
                _isLive.value = false
            }
        }
    }

    fun stopLive() {
        continuousOrchestratedVoice = false
        c.geminiTts.stop()
        c.voiceEngine.stopOnly()
        c.speechHelper.stop()
        _isDictating.value = false
        c.liveDuplex.stop()
        liveAssistantBubbleOpen = false
        liveUserBubbleOpen = false
        _isLive.value = false
        _liveStatus.value = ""
    }

    private fun advanceSkillFunnel() {
        forgeJob?.cancel()
        forgeJob = viewModelScope.launch {
            _busy.value = true; _progressText.value = "Analyse en entonnoir (Macro -> Micro)..."
            val res = c.dynamicFactory.evaluateSkillFunnelStep(funnelHistory.joinToString("\n\n"))
            res.onSuccess { step ->
                if (step.readyToBuild && step.synthesizedSpecPrompt.isNotBlank()) {
                    _progressText.value = "Forge de l'outil sur mesure..."
                    c.dynamicFactory.createSkillFromIntent(step.synthesizedSpecPrompt).onSuccess { sk ->
                        _skillFunnel.value = null; funnelHistory.clear(); refreshStagedSkills()
                        _chat.update { (it + ChatEntry(false, "Outil forgé : ${sk.name}", "✅ L'outil **${sk.name}** est créé en staging (`Sandbox/Staging/${sk.id}/`).\n\nIl n'est pas encore actif : approuve-le dans l'écran Assistant, ou demande-moi de le modifier.")).takeLast(40) }
                    }.onFailure { e -> _statusMessage.value = "Erreur forge : ${e.message}" }
                } else {
                    _skillFunnel.value = step
                    if (step.stageSummary.isNotBlank()) _chat.update { (it + ChatEntry(false, "Cadrage Entonnoir", step.stageSummary)).takeLast(40) }
                }
            }.onFailure { e -> _statusMessage.value = "Erreur cadrage : ${e.message}" }
            _progressText.value = null; _busy.value = false
        }
    }

    fun syncSkillsFromDisk() { viewModelScope.launch { val cnt = c.dynamicFactory.syncSkillsFromDisk(); refreshStagedSkills(); _folderStats.value = c.storageGuard.inspectSubfolders(); _statusMessage.value = "$cnt skill(s) mis en staging (approbation requise)." } }
    fun deleteDynamicSkill(id: String) { viewModelScope.launch { c.db.skillDao().deleteDynamicSkill(id); SkillStagingStore(c.storageGuard).deleteProduction(id) } }

    // Étape 3 — approbation explicite des compétences en staging.
    fun refreshStagedSkills() { viewModelScope.launch { _stagedSkills.value = c.dynamicFactory.listStagedSkills() } }
    fun approveStagedSkill(id: String) {
        viewModelScope.launch {
            c.dynamicFactory.approveSkill(id).onSuccess { sk ->
                com.bennoura.laya.skills.core.SkillCatalogSeeder.writeToolsDirectoryMarkdown(c.db.skillDao(), c.storageGuard)
                refreshStagedSkills()
                _statusMessage.value = "✅ « ${sk.name} » approuvé et activé."
            }.onFailure { e -> _statusMessage.value = "Approbation refusée : ${e.message}" }
        }
    }
    fun rejectStagedSkill(id: String, reason: String = "") {
        viewModelScope.launch {
            if (c.dynamicFactory.rejectSkill(id, reason)) { refreshStagedSkills(); _statusMessage.value = "« $id » rejeté (reste en staging)." }
            else _statusMessage.value = "Rejet impossible : $id introuvable en staging."
        }
    }
    fun deleteStagedSkill(id: String) {
        viewModelScope.launch {
            if (c.dynamicFactory.deleteStagedSkill(id)) { refreshStagedSkills(); _statusMessage.value = "« $id » supprimé du staging." }
        }
    }



    fun saveCodeBlock(lang: String, code: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val ext = when (lang.lowercase()) {
                "python", "py" -> "py"; "sh", "bash", "posix" -> "sh"; "kotlin", "kt" -> "kt"
                "json" -> "json"; "sql" -> "sql"; "c" -> "c"; "cpp", "c++" -> "cpp"
                "rust", "rs" -> "rs"; "go" -> "go"; "javascript", "js" -> "js"; "typescript", "ts" -> "ts"
                "markdown", "md" -> "md"; else -> "txt"
            }
            val f = File(c.storageGuard.chatDir, "script_${System.currentTimeMillis() / 1000}.$ext")
            f.writeText(code, Charsets.UTF_8)
            _folderStats.value = c.storageGuard.inspectSubfolders()
            _statusMessage.value = "Sauvé : ${f.name}"
        }
    }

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
    fun runMultiScienceResearch(query: String, deliverables: List<String>, sources: List<String>, debateEnabled: Boolean = false) { if (_busy.value) return; activeTaskJob = viewModelScope.launch { _busy.value = true; try { c.scienceEngine.runMultiResearch(query, deliverables, sources, _scienceLocalFiles.value, debateEnabled) { _progressText.value = it } } finally { _progressText.value = null; _busy.value = false } } }
    fun runScienceResearch(query: String, deliverableType: String) = runMultiScienceResearch(query, listOf(deliverableType), SciencePipelineEngine.ALL_SOURCES)
    /** Lecture d'une bulle précise (logo haut-parleur en fin de réponse). */
    @Volatile private var continuousOrchestratedVoice = false
    fun speakText(text: String) {
        viewModelScope.launch {
            c.geminiTts.stop()
            c.voiceEngine.stopOnly()
            val firstKey = c.vault.getGeminiApiKeys().firstOrNull().orEmpty()
            val discoveredTts = if (firstKey.isNotBlank()) {
                c.discovery.discoverAllModels(firstKey, forceRefresh = false)
                    .filter { it.nature == ModelNature.TTS_AUDIO }
                    .map { it.id }
            } else emptyList()
            val playedCloud = if (!isLocalMode) c.geminiTts.speakCloud(text, _ttsVoiceName.value, discoveredTts) else false
            if (!playedCloud) {
                val done = CompletableDeferred<Unit>()
                c.voiceEngine.speakFrenchOffline(
                    text.take(1200),
                    onComplete = { done.complete(Unit) },
                    onUnavailable = {
                        c.voiceEngine.speakFrench(text)
                        done.complete(Unit)
                    }
                )
                withTimeoutOrNull(45_000L) { done.await() }
            }
            if (continuousOrchestratedVoice) {
                delay(450L)
                if (continuousOrchestratedVoice) startOrchestratedVoiceTurn()
            }
        }
    }
    fun deleteScienceReport(report: ScienceReportEntity) { viewModelScope.launch(Dispatchers.IO) { File(report.markdownPath).delete(); report.pdfPath?.let { File(it).delete() }; c.db.scienceReportDao().deleteById(report.id) } }
    fun saveConfig(
        geminiKeysRaw: String,
        gemmaPath: String,
        tavilyApiKey: String = c.vault.getTavilyApiKey()
    ) {
        c.vault.setGeminiKeysRaw(geminiKeysRaw)
        c.vault.setTavilyApiKey(tavilyApiKey)
        c.vault.setLocalModelPath(gemmaPath)
        c.vault.persistNonSecretSettings()
        _statusMessage.value = "Configuration sauvegardée dans le coffre chiffré."
    }
    fun refreshZeroTokenMultiKeyTest() { viewModelScope.launch { _busy.value = true; refreshQuotaDashboard(forceDiscover = true); _busy.value = false } }
    fun selectLocalModel(path: String) { c.vault.setLocalModelPath(path); _statusMessage.value = "Modèle local : ${File(path).name}" }
    fun purgeRamAndTemp() { if (c.isLocalEngineInitialized()) c.localGemma.unload(); c.voiceEngine.stopAndRelease(); c.storageGuard.cleanOrphanedTempFiles(); System.gc(); _hwReport.value = c.hardwareProfiler.inspect(); _statusMessage.value = "RAM libérée." }
    fun clearStatus() { _statusMessage.value = null }
    fun openFile(context: Context, path: String, mime: String) { val f = File(path); if (f.exists()) runCatching { val u = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f); context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) } }
    fun openUrl(context: Context, url: String) { if (url.isNotBlank()) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) } }
    fun copyText(context: Context, label: String, text: String) { (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(label, text)); _statusMessage.value = "$label copié !" }
    override fun onCleared() { super.onCleared(); clearAllPendingAttachments() }
    companion object { fun factory(container: AppContainer, context: Context) = object : ViewModelProvider.Factory { @Suppress("UNCHECKED_CAST") override fun <T : ViewModel> create(modelClass: Class<T>): T = LayaViewModel(container, context.applicationContext) as T } }
}
