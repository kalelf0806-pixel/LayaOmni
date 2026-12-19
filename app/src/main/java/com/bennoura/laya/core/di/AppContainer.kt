package com.bennoura.laya.core.di

import android.content.Context
import com.bennoura.laya.core.agent.CognitiveEventStream
import com.bennoura.laya.core.agent.MemoryAgent
import com.bennoura.laya.core.agent.SelfCorrectionLoop
import com.bennoura.laya.core.agent.SuccessCapitalizer
import com.bennoura.laya.core.cognition.CognitiveKnowledgeBridge
import com.bennoura.laya.core.ai.*
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.robot.RobotBody
import com.bennoura.laya.core.robot.android.AndroidRobotBody
import com.bennoura.laya.core.hardware.HardwareProfiler
import com.bennoura.laya.core.pdf.NativePdfRenderer
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.*
import com.bennoura.laya.core.voice.SpeechListenHelper
import com.bennoura.laya.core.voice.GeminiTtsEngine
import com.bennoura.laya.core.voice.VoiceBriefingEngine
import com.bennoura.laya.core.voice.WavAudioRecorder
import com.bennoura.laya.skills.agri.AgriChronoEngine
import com.bennoura.laya.skills.coder.PolyglotCoderEngine
import com.bennoura.laya.skills.core.*
import com.bennoura.laya.skills.nativeimpl.*
import com.bennoura.laya.skills.python.PythonSandboxNativeSkill
import com.bennoura.laya.skills.science.MedicalAkinatorEngine
import com.bennoura.laya.skills.science.SciencePipelineEngine
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .callTimeout(210, TimeUnit.SECONDS)
        .connectionPool(ConnectionPool(4, 2, TimeUnit.MINUTES))
        .build()

    // Client dédié au Live : pas de callTimeout — une session vocale doit
    // rester ouverte indéfiniment (le client partagé coupe à 210 s).
    val liveHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .build()

    val storageGuard = StorageGuard(appContext)
    // Référentiels Lexique + ROME : ouverture SQLite paresseuse et strictement en lecture seule.
    val cognitiveKnowledge = CognitiveKnowledgeBridge(storageGuard)
    val logger = LayaLogger(storageGuard)
    // Agent autonome — bus d'événements cognitifs unifié (OpenHands) :
    // créé tôt, il consigne perceptions, décisions, actions et
    // observations pour le cockpit et pour un futur corps robotique.
    val eventStream = CognitiveEventStream(storageGuard)
    val vault = SecretVault(appContext, storageGuard)
    val backupRestore = BackupRestore(storageGuard, vault)
    val geminiTts = GeminiTtsEngine(secretVault, storageGuard, logger)
    val voiceEngine = VoiceBriefingEngine(appContext)
    val speechHelper = SpeechListenHelper(appContext)
    val wavRecorder = WavAudioRecorder(appContext)
    // Bascule Room : si l'app démarre avant l'octroi de
    // MANAGE_EXTERNAL_STORAGE, la base vit en RAM ; dès que la
    // permission arrive, [switchDatabaseToDiskIfReady] rebascule sur
    // le fichier disque sans relancer l'application.
    @Volatile var db = LayaDatabase.build(appContext, storageGuard)
        private set
    @Volatile var dbIsInMemory: Boolean = !storageGuard.isStorageReady
        private set
    private val databaseSwitchMutex = Mutex()

    /**
     * Rebascule Room RAM → disque dès que `MANAGE_EXTERNAL_STORAGE`
     * est accordée. Reconstruit la base sur
     * `Download/LayaOmni/Memoire/laya_unified.db`, rebranche les DAO
     * de tous les détenteurs (routeur, décision locale, registre,
     * fabrique, moteur scientifique), referme l'ancienne base RAM et
     * réensemence le catalogue sur le disque. Renvoie true si la
     * bascule a eu lieu.
     */
    suspend fun switchDatabaseToDiskIfReady(): Boolean = databaseSwitchMutex.withLock {
        if (!dbIsInMemory || !storageGuard.isStorageReady) return@withLock false
        var newDb: LayaDatabase? = null
        try {
            val diskDb = withContext(Dispatchers.IO) { LayaDatabase.build(appContext, storageGuard) }
            newDb = diskDb
            val oldDb = db
            // Les conversations archivées en RAM doivent survivre à la bascule
            // vers Download/LayaOmni/Memoire/laya_unified.db.
            oldDb.savedChatDao().getAllSnapshot().forEach { chat ->
                val existingFile = chat.filePath.takeIf { it.isNotBlank() }?.let(::File)
                val persisted = if (existingFile == null || !existingFile.exists()) {
                    runCatching {
                        val file = File(storageGuard.chatDir, "chat_${chat.id}.md")
                        file.writeText("# ${chat.title}\n\n${chat.markdownBody}\n", Charsets.UTF_8)
                        chat.copy(filePath = file.absolutePath)
                    }.getOrDefault(chat)
                } else chat
                diskDb.savedChatDao().upsert(persisted)
            }
            aiRouter.rebindQuotaDao(diskDb.aiQuotaDao())
            if (lazyLocalDec.isInitialized()) localDecision.rebindSkillDao(diskDb.skillDao())
            skillRegistry.rebindSkillDao(diskDb.skillDao())
            dynamicFactory.rebindSkillDao(diskDb.skillDao())
            liveDuplex.rebindSkillDao(diskDb.skillDao())
            scienceEngine.rebindReportDao(diskDb.scienceReportDao())
            db = diskDb
            dbIsInMemory = false
            runCatching { oldDb.close() }
            appScope.launch { runCatching { SkillCatalogSeeder.seedIfEmpty(diskDb.skillDao(), storageGuard) } }
            logger.info("RoomDB", "Bascule RAM → disque : ${LayaDatabase.resolveExternalDbFile(appContext).absolutePath}")
            true
        } catch (cancelled: CancellationException) {
            runCatching { newDb?.close() }
            throw cancelled
        } catch (error: Exception) {
            runCatching { newDb?.close() }
            logger.info("RoomDB", "Échec bascule RAM → disque : ${error.message}")
            false
        }
    }
    /** Serialize saved-chat DAO access with the RAM → disk database switch. */
    suspend fun findSavedChat(id: String): SavedChatEntity? =
        databaseSwitchMutex.withLock { db.savedChatDao().getById(id) }

    suspend fun upsertSavedChat(chat: SavedChatEntity) {
        databaseSwitchMutex.withLock { db.savedChatDao().upsert(chat) }
    }

    suspend fun deleteSavedChat(id: String) {
        databaseSwitchMutex.withLock { db.savedChatDao().deleteById(id) }
    }

    val offlineReader = OfflineVaultReader()
    val discovery = DynamicModelDiscovery(httpClient, storageGuard, vault.getDiscoveryDirectoryUrl(), vault.getDiscoveryApiName(), vault.getDiscoveryDocUrls(), vault.getDiscoveryMaxPages(), vault.getDecisionsEndpointPath()).apply { orchestratorModelId = vault.getOrchestratorModelId() }
    val hardwareProfiler = HardwareProfiler(appContext, httpClient, storageGuard, vault.getNpuSocFolders())
    val safetyBridge = com.bennoura.laya.core.security.LayaSafetyBridge(storageGuard, hardwareProfiler)
    private val lazyLocal = lazy(LazyThreadSafetyMode.SYNCHRONIZED) { LocalGemmaEngine(appContext, vault, hardwareProfiler, logger, storageGuard) }
    val localGemma: LocalGemmaEngine get() = lazyLocal.value
    fun isLocalEngineInitialized(): Boolean = lazyLocal.isInitialized()
    // Décision sémantique en 2 passes (2026-12-09) : Gemma Decision locale
    // (Passe 1) et Gemini Decision cloud — zéro mot-clé, zéro matcher.
    private val lazyLocalDec = lazy(LazyThreadSafetyMode.SYNCHRONIZED) { LocalGemmaDecision(localGemma, db.skillDao(), storageGuard) }
    val localDecision: LocalGemmaDecision get() = lazyLocalDec.value
    val aiRouter = UnifiedAiRouter(httpClient, vault, db.aiQuotaDao(), discovery, { localGemma }, logger, { localDecision }, storageGuard)
    val cognitiveMemory = CognitiveMemoryVault(storageGuard, logger)
    val liveDuplex = LiveDuplexClient(liveHttpClient, discovery, vault, storageGuard, logger, cognitiveMemory, db.skillDao(), { skillRegistry }, { skillContext })
    // ÉTAPE 6 — corps Plug-and-Play : le cerveau ne parle qu'aux contrats.
    val robotBody: RobotBody = AndroidRobotBody(voiceEngine, wavRecorder, storageGuard, hardwareProfiler)
    val pdfRenderer = NativePdfRenderer(appContext)
    // Extraction du module Emploi / Carrière / Outlook IMAP (2026-12-09) :
    // LegacyImporter, JobRadarEngine, CareerApplicationGenerator et
    // OutlookImapEngine sont supprimés (application Android séparée).
    val scienceEngine = SciencePipelineEngine(httpClient, aiRouter, db.scienceReportDao(), pdfRenderer, storageGuard)
    val medicalAkinator = MedicalAkinatorEngine(vault, offlineReader, aiRouter, pdfRenderer, storageGuard)
    val polyglotCoder = PolyglotCoderEngine(httpClient, vault, aiRouter, storageGuard)
    val ssrfValidator = com.bennoura.laya.core.security.SsrfUrlValidator(vault)
    val dynamicFactory = DynamicSkillFactory(aiRouter, db.skillDao(), storageGuard, ssrfValidator)
    // Agent autonome (2026-12-09) : mémoire auto-éditable (Letta),
    // boucle d'auto-correction (Claude Code) et capitalisation des
    // réussites (Voyager). Le budget de correction est calculé depuis
    // la capacité matérielle réelle (RAM, thermique) à chaque appel.
    val memoryAgent = MemoryAgent(cognitiveMemory, aiRouter, eventStream)
    val selfCorrection = SelfCorrectionLoop(aiRouter, eventStream, storageGuard) {
        val cfg = vault.getLocalLlmConfig()
        val cap = hardwareProfiler.computeCapacity(
            vault.getLocalModelPath().takeIf { it.isNotBlank() },
            cfg.backend,
            cfg
        )
        when {
            cap.thermalDerate < 0.5f -> 0
            cap.maxTokens < 1024 -> 1
            else -> 2
        }
    }
    val capitalizer = SuccessCapitalizer(eventStream, dynamicFactory)
    val zipArchiveSkill = ZipArchiveNativeSkill(appContext, pdfRenderer)
    val agriChrono = AgriChronoEngine(appContext, cognitiveMemory, aiRouter)

    private val nativeSkills: List<NativeSkill> = listOf(
        ScienceResearchNativeSkill(scienceEngine),
        MedicalFtsNativeSkill(medicalAkinator),
        PolyglotCoderNativeSkill(polyglotCoder),
        ElephantGoldfishNativeSkill(),
        WebScrapeNativeSkill(),
        PingDiagNativeSkill(),
        WeatherNativeSkill(),
        StorageCleanerNativeSkill(localGemma, voiceEngine),
        DeviceHealthNativeSkill(appContext),
        DeviceSensorsNativeSkill(hardwareProfiler),
        GeminiQuotaDiagNativeSkill(vault, discovery),
        MatlabCalcNativeSkill(),
        PythonSandboxNativeSkill(appContext),
        MemoryUpdateNativeSkill(memoryAgent),
        MemoryConsolidateNativeSkill(memoryAgent),
        MemorySaveNativeSkill(memoryAgent),
        FileVaultNativeSkill(pdfRenderer),
        AgentChainNativeSkill({ skillRegistry }, pdfRenderer),
        zipArchiveSkill,
        AgriFarmNativeSkill(agriChrono),
        ValhallaNavigationSkill(appContext, storageGuard),
        RomeGuidanceNativeSkill(cognitiveKnowledge),
        CognitionReferenceNativeSkill(cognitiveKnowledge)
    )

    val skillRegistry: SkillRegistry = SkillRegistry(db.skillDao(), aiRouter, nativeSkills, storageGuard, ssrfValidator)
    val skillContext = SkillContext(aiRouter, httpClient, storageGuard, vault, cognitiveMemory, offlineReader)

    init {
        // Rappel hybride mémoire : l'embedder délègue au routeur.
        cognitiveMemory.embedder = { text -> aiRouter.embedText(text) }
        // CORRECTIF DÉMARRAGE : le démarrage en arrière-plan ne doit jamais
        // faire crasher l'application — chaque étape est isolée.
        appScope.launch {
            runCatching { storageGuard.cleanOrphanedTempFiles() }
            runCatching { cognitiveMemory.verifyCharterIntegrity() }
            // Auto-restauration (lecture seule) : base médicale et clés.
            runCatching { backupRestore.restoreIfNeeded() }
            runCatching { SkillCatalogSeeder.seedIfEmpty(db.skillDao(), storageGuard) }
            runCatching { dynamicFactory.syncSkillsFromDisk() }
            runCatching { logger.info("Boot", "LayaOmni demarre | rootDir=${storageGuard.rootDir().absolutePath} | stockage pret=${storageGuard.isStorageReady}") }
        }
    }
}
