package com.bennoura.laya.core.di

import android.content.Context
import com.bennoura.laya.core.ai.*
import com.bennoura.laya.core.db.*
import com.bennoura.laya.core.robot.RobotBody
import com.bennoura.laya.core.robot.android.AndroidRobotBody
import com.bennoura.laya.core.hardware.HardwareProfiler
import com.bennoura.laya.core.pdf.NativePdfRenderer
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.*
import com.bennoura.laya.core.voice.SpeechListenHelper
import com.bennoura.laya.core.voice.VoiceBriefingEngine
import com.bennoura.laya.core.voice.WavAudioRecorder
import com.bennoura.laya.skills.agri.AgriChronoEngine
import com.bennoura.laya.skills.career.*
import com.bennoura.laya.skills.coder.PolyglotCoderEngine
import com.bennoura.laya.skills.core.*
import com.bennoura.laya.skills.nativeimpl.*
import com.bennoura.laya.skills.outlook.OutlookImapEngine
import com.bennoura.laya.skills.science.MedicalAkinatorEngine
import com.bennoura.laya.skills.science.SciencePipelineEngine
import kotlinx.coroutines.*
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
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

    val storageGuard = StorageGuard(appContext)
    val logger = LayaLogger(storageGuard)
    val vault = SecretVault(appContext, storageGuard)
    val backupRestore = BackupRestore(storageGuard, vault)
    val voiceEngine = VoiceBriefingEngine(appContext)
    val speechHelper = SpeechListenHelper(appContext)
    val wavRecorder = WavAudioRecorder(appContext)
    val db = LayaDatabase.build(appContext, storageGuard)
    val offlineReader = OfflineVaultReader()
    val discovery = DynamicModelDiscovery(httpClient, storageGuard)
    val hardwareProfiler = HardwareProfiler(appContext, httpClient, storageGuard, vault.getNpuSocFolders())
    val localGemma = LocalGemmaEngine(appContext, vault, hardwareProfiler, logger, storageGuard)
    // ÉTAPE 6 — décision algorithmique locale, vérifiée avant le cloud.
    val skillMatcher = AlgorithmicSkillMatcher(db.skillDao(), storageGuard)
    val aiRouter = UnifiedAiRouter(httpClient, vault, db.aiQuotaDao(), discovery, localGemma, logger, skillMatcher)
    // ÉTAPE 6 — corps Plug-and-Play : le cerveau ne parle qu'aux contrats.
    val robotBody: RobotBody = AndroidRobotBody(voiceEngine, wavRecorder, storageGuard)
    val pdfRenderer = NativePdfRenderer(appContext)
    val legacyImporter = LegacyImporter(appContext, pdfRenderer, db.careerProfileDao(), db.jobDao())
    val jobRadarEngine = JobRadarEngine(httpClient, db.jobDao(), vault)
    val appGenerator = CareerApplicationGenerator(aiRouter, db.careerProfileDao(), db.jobDao(), pdfRenderer, storageGuard)
    val outlookImap = OutlookImapEngine(httpClient, vault, aiRouter, db.jobDao(), db.mailEventDao(), appGenerator)
    val scienceEngine = SciencePipelineEngine(httpClient, aiRouter, db.scienceReportDao(), pdfRenderer, storageGuard)
    val medicalAkinator = MedicalAkinatorEngine(vault, offlineReader, aiRouter, pdfRenderer, storageGuard)
    val polyglotCoder = PolyglotCoderEngine(httpClient, vault, aiRouter, storageGuard)
    val cognitiveMemory = CognitiveMemoryVault(storageGuard)
    val ssrfValidator = com.bennoura.laya.core.security.SsrfUrlValidator(vault)
    val dynamicFactory = DynamicSkillFactory(aiRouter, db.skillDao(), storageGuard, ssrfValidator)
    val zipArchiveSkill = ZipArchiveNativeSkill(appContext, pdfRenderer)
    val agriChrono = AgriChronoEngine(appContext, cognitiveMemory, aiRouter)

    private val nativeSkills: List<NativeSkill> = listOf(
        JobRadarNativeSkill(),
        ImapSyncNativeSkill(outlookImap),
        VoiceBriefingNativeSkill(db.jobDao(), db.mailEventDao(), voiceEngine),
        ScienceResearchNativeSkill(scienceEngine),
        MedicalFtsNativeSkill(medicalAkinator),
        PolyglotCoderNativeSkill(polyglotCoder),
        ElephantGoldfishNativeSkill(),
        WebScrapeNativeSkill(),
        PingDiagNativeSkill(),
        WeatherNativeSkill(),
        StorageCleanerNativeSkill(localGemma, voiceEngine),
        DeviceHealthNativeSkill(appContext),
        GeminiQuotaDiagNativeSkill(vault, discovery),
        MathCalcNativeSkill(),
        FileVaultNativeSkill(pdfRenderer),
        TikTokStudioNativeSkill(),
        AgentChainNativeSkill({ skillRegistry }, pdfRenderer),
        zipArchiveSkill,
        AgriFarmNativeSkill(agriChrono),
        HereNavigationSkill(appContext)
    )

    val skillRegistry: SkillRegistry = SkillRegistry(db.skillDao(), aiRouter, nativeSkills, storageGuard, ssrfValidator)
    val skillContext = SkillContext(aiRouter, httpClient, storageGuard, jobRadarEngine, appGenerator, vault, cognitiveMemory, offlineReader)

    init {
        // CORRECTIF DÉMARRAGE : le démarrage en arrière-plan ne doit jamais
        // faire crasher l'application — chaque étape est isolée.
        appScope.launch {
            runCatching { storageGuard.cleanOrphanedTempFiles() }
            // Auto-restauration (lecture seule) AVANT l'import emploi :
            // base médicale, corpus, suivi CSV et clés de la sauvegarde.
            runCatching { backupRestore.restoreIfNeeded() }
            runCatching { SkillCatalogSeeder.seedIfEmpty(db.skillDao(), storageGuard) }
            runCatching { dynamicFactory.syncSkillsFromDisk() }
            runCatching { legacyImporter.autoImportFromEmploiDirIfNeeded(storageGuard.emploiDir) }
            runCatching {
                if (db.careerProfileDao().getProfile() == null) {
                    db.careerProfileDao().saveProfile(
                        CareerProfileEntity(1, "", "", "", "", "Importe ton Corpus_Carriere depuis l'onglet Système ou Emploi.")
                    )
                }
            }
            runCatching { logger.info("Boot", "LayaOmni demarre | rootDir=${storageGuard.rootDir().absolutePath} | stockage pret=${storageGuard.isStorageReady}") }
        }
    }
}
