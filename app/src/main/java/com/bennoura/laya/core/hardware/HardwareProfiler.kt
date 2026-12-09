package com.bennoura.laya.core.hardware

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import com.bennoura.laya.core.security.LocalBackendChoice
import com.bennoura.laya.core.security.LocalLlmConfig
import com.bennoura.laya.core.storage.StorageGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/**
 * Capacité d'inférence locale calculée dynamiquement — ÉTAPE 5.
 *
 * AUCUN palier fixe (plus de `when { availMb < 3500 -> 768 ... }`, plus
 * de liste de SoC « chauds ») : chaque limite est une fonction des
 * métriques mesurées au moment de l'appel :
 * - RAM libre ([ActivityManager.MemoryInfo.availMem]),
 * - nombre de cœurs ([Runtime.availableProcessors]),
 * - niveau thermique ([PowerManager.currentThermalStatus], 0..5),
 * - taille du fichier modèle (poids quantifiés ≈ empreinte mémoire),
 * - backend actif et configuration demandée (plafonds utilisateur).
 *
 * Modèle de calcul (documenté, pas arbitraire) :
 * - `thermalDerate = 1 - 0.18 * thermalLevel`, borné à [0.1, 1.0] :
 *   chaque cran thermique Android réduit la capacité de 18 %.
 * - Cache KV : on estime ~2 octets par Mo de poids + 2 Ko de plancher
 *   par token (le cache KV croît avec la taille du modèle) ; le budget
 *   KV est 40 % de la RAM libre.
 * - Vision : chaque image coûte ~10 % de la taille du modèle (encodeur
 *   vision) + 32 Mo de tenseurs ; le budget vision est 30 % de la RAM
 *   libre. Le nombre d'images n'est donc plus plafonné à 5 : il suit
 *   la RAM, le modèle et la température.
 * - `autoUnloadSec` : le délai de déchargement se raccourcit avec la
 *   chaleur (déchargement plus tôt quand le téléphone chauffe).
 */
data class DynamicCapacity(
    val maxTokens: Int,
    val maxPromptChars: Int,
    val maxImages: Int,
    val autoUnloadSec: Int,
    val thermalDerate: Float,
    val kvBytesPerToken: Long,
    val ramBudgetMb: Long,
    val backend: LocalBackendChoice,
    val reason: String
)

data class CameraLensSpec(val id: String, val facing: String, val role: String, val megapixels: Double, val focalLengthsMm: List<Float>, val minFocusDistanceDiopters: Float)
data class PhysicalSensorSpec(val type: Int, val name: String, val vendor: String, val powerMa: Float)

data class HardwareReport(
    val modelName: String,
    val socModel: String,
    val boardPlatform: String,
    val cpuCores: Int,
    val totalRamMb: Long,
    val availRamMb: Long,
    val hasOpenCl: Boolean,
    val hasCdspRpc: Boolean,
    val thermalStatusLabel: String,
    val thermalLevel: Int,
    val suggestedNpuFolder: String?,
    val installedNpuLibs: List<String>,
    val hasQualcommDispatchLib: Boolean,
    val recommendedConfig: LocalLlmConfig,
    val capacity: DynamicCapacity,
    val cameras: List<CameraLensSpec> = emptyList(),
    val sensors: List<PhysicalSensorSpec> = emptyList(),
    val adviceSummary: String
)

class HardwareProfiler(
    context: Context,
    private val http: OkHttpClient,
    private val storageGuard: StorageGuard? = null,
    private val npuSocFolders: Map<String, String> = emptyMap()
) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Binaires NPU (QNN) — ÉTAPE 5 : stockés dans
     * `Download/LayaOmni/System/npu_libs/` quand le stockage est prêt.
     * Le repli `filesDir` ne sert que si aucun StorageGuard n'est fourni
     * (construction hors conteneur) ; dans l'application, c'est toujours
     * le dossier Download qui est utilisé.
     */
    val npuLibsDir: File = if (storageGuard != null) {
        File(storageGuard.systemDir, "npu_libs")
    } else {
        File(appContext.filesDir, "npu_libs")
    }

    private fun memoryInfo(): ActivityManager.MemoryInfo {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
    }

    private fun thermalLevel(): Int {
        val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.currentThermalStatus
    }

    fun thermalDerate(level: Int): Float = (1.0f - 0.18f * level).coerceIn(0.1f, 1.0f)

    /**
     * Calcule la capacité d'inférence pour un modèle et une configuration
     * donnés, à partir des métriques réelles mesurées maintenant.
     * `modelPath = null` : capacité générique (sans poids de modèle).
     */
    fun computeCapacity(
        modelPath: String?,
        backend: LocalBackendChoice,
        configured: LocalLlmConfig
    ): DynamicCapacity {
        val mi = memoryInfo()
        val availMb = mi.availMem / 1_048_576L
        val totalMb = mi.totalMem / 1_048_576L
        val cores = Runtime.getRuntime().availableProcessors()
        val thermal = thermalLevel()
        val derate = thermalDerate(thermal)

        val modelSizeBytes = modelPath?.let { File(it) }
            ?.takeIf { it.exists() && it.isFile }?.length() ?: 0L
        val modelSizeMb = modelSizeBytes / 1_048_576L

        // Cache KV : ~2 octets par Mo de poids + 2 Ko de plancher par token.
        val kvBytesPerToken = (modelSizeMb * 2L + 2048L).coerceAtLeast(2048L)
        // Budget KV : 40 % de la RAM libre.
        val ramBudgetMb = (availMb * 0.40).toLong()
        val maxTokensByRam = ((ramBudgetMb * 1_048_576L) / kvBytesPerToken).toInt()
        val maxTokens = (minOf(configured.maxNumTokens, maxTokensByRam) * derate)
            .toInt().coerceAtLeast(256)

        // Prompt : 2 caractères par token en moyenne (estimation prudente
        // pour le français), borné par le plafond utilisateur.
        val maxPromptChars = minOf(configured.maxPromptChars, maxTokens * 2).coerceAtLeast(512)

        // Vision : 10 % de la taille du modèle + 32 Mo par image,
        // budget vision = 30 % de la RAM libre.
        val perImageBytes = (modelSizeBytes / 10L) + 32L * 1_048_576L
        val visionBudgetBytes = (availMb * 1_048_576L * 0.30).toLong()
        val maxImages = ((visionBudgetBytes / perImageBytes).toInt() * derate)
            .toInt().coerceAtLeast(0)

        // Déchargement : plus tôt quand ça chauffe (délai × derate).
        val autoUnloadSec = (configured.autoUnloadSec * derate).toInt().coerceAtLeast(15)

        val reason = buildString {
            append("RAM libre $availMb Mo / $totalMb Mo, $cores cœurs, ")
            append("thermique $thermal (derate ${"%.2f".format(derate)}), ")
            append("modèle ${modelSizeMb} Mo, backend $backend -> ")
            append("$maxTokens tokens, $maxImages image(s), $maxPromptChars car. prompt, ")
            append("déchargement ${autoUnloadSec}s.")
        }
        return DynamicCapacity(
            maxTokens = maxTokens,
            maxPromptChars = maxPromptChars,
            maxImages = maxImages,
            autoUnloadSec = autoUnloadSec,
            thermalDerate = derate,
            kvBytesPerToken = kvBytesPerToken,
            ramBudgetMb = ramBudgetMb,
            backend = backend,
            reason = reason
        )
    }

    fun inspect(): HardwareReport {
        val mi = memoryInfo()
        val totalMb = mi.totalMem / 1_048_576L
        val availMb = mi.availMem / 1_048_576L
        val thermal = thermalLevel()
        val thermalLabel = when (thermal) {
            PowerManager.THERMAL_STATUS_NONE -> "Normal (Frais)"
            PowerManager.THERMAL_STATUS_LIGHT -> "Tiède (Léger)"
            PowerManager.THERMAL_STATUS_MODERATE -> "Chaud (Modéré)"
            PowerManager.THERMAL_STATUS_SEVERE -> "Surchauffe Sévère !"
            PowerManager.THERMAL_STATUS_CRITICAL, PowerManager.THERMAL_STATUS_EMERGENCY -> "CRITIQUE !"
            else -> "Inconnu"
        }

        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else ""
        val platform = getSysProp("ro.board.platform")
        val socUpper = "$soc $platform".uppercase()

        val hasOpenCl = File("/vendor/lib64/libOpenCL.so").exists() || File("/system/vendor/lib64/libOpenCL.so").exists()
        val hasCdsp = File("/vendor/lib64/libcdsprpc.so").exists() || File("/system/vendor/lib64/libcdsprpc.so").exists()

        // Dossier de binaires NPU : table de compatibilité externalisée
        // dans defaults.json / laya_settings.json (npuSocFolders),
        // pas un palier de capacité.
        val suggestedFolder = npuSocFolders.entries
            .firstOrNull { (key, _) -> key.uppercase() in socUpper }?.value

        val installed = npuLibsDir.listFiles()?.filter { it.isFile && it.extension == "so" }?.map { it.name }?.sorted().orEmpty()
        val hasDispatch = File(npuLibsDir, "libLiteRtDispatch_Qualcomm.so").exists() ||
            File(appContext.applicationInfo.nativeLibraryDir, "libLiteRtDispatch_Qualcomm.so").exists()
        val hasQnn = installed.any { it.startsWith("libQnnHtp") }

        val npuReady = hasCdsp && hasQnn && hasDispatch
        val recBackend = when {
            npuReady -> LocalBackendChoice.AUTO
            hasOpenCl -> LocalBackendChoice.GPU
            else -> LocalBackendChoice.CPU
        }

        // Recommandation = capacité dynamique calculée maintenant, sans
        // modèle (capacité générique), plafonnée par la configuration
        // standard de l'application (LocalLlmConfig par défaut).
        val capacity = computeCapacity(
            modelPath = null,
            backend = recBackend,
            configured = LocalLlmConfig(backend = recBackend)
        )
        val recCfg = LocalLlmConfig(
            backend = recBackend,
            maxNumTokens = capacity.maxTokens,
            maxPromptChars = capacity.maxPromptChars,
            temperature = 0.2f,
            topK = 40,
            topP = 0.95f,
            autoUnloadSec = capacity.autoUnloadSec
        )

        // Le résumé ne répète pas SoC / cœurs / RAM : ces faits sont
        // déjà affichés sur les lignes dédiées de l'écran Système —
        // il ne reste que la note NPU (si pertinente) + le diagnostic
        // dynamique (capacity.reason).
        val advice = buildString {
            if (!hasDispatch) {
                append("NPU désactivé par sécurité (libLiteRtDispatch_Qualcomm.so manquante ; GPU OpenCL recommandé). ")
            }
            append(capacity.reason)
        }

        val camSpecs = discoverCameras()
        val senSpecs = discoverSensors()
        return HardwareReport(
            modelName = Build.MODEL,
            socModel = soc.ifBlank { "Inconnu" },
            boardPlatform = platform.ifBlank { Build.HARDWARE },
            cpuCores = Runtime.getRuntime().availableProcessors(),
            totalRamMb = totalMb,
            availRamMb = availMb,
            hasOpenCl = hasOpenCl,
            hasCdspRpc = hasCdsp,
            thermalStatusLabel = thermalLabel,
            thermalLevel = thermal,
            suggestedNpuFolder = suggestedFolder,
            installedNpuLibs = installed,
            hasQualcommDispatchLib = hasDispatch,
            recommendedConfig = recCfg,
            capacity = capacity,
            cameras = camSpecs,
            sensors = senSpecs,
            adviceSummary = advice
        )
    }

    /** Télécharge les binaires QNN (common + dossier SoC) depuis kalelf0806-pixel/noria-npu-bins. */
    suspend fun downloadNpuLibsFromRepo(socFolder: String, githubPat: String? = null): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val folders = listOf("common", socFolder)
            var downloaded = 0
            for (folder in folders) {
                val apiReq = Request.Builder()
                    .url("https://api.github.com/repos/kalelf0806-pixel/noria-npu-bins/contents/$folder")
                    .header("Accept", "application/vnd.github+json")
                    .apply { if (!githubPat.isNullOrBlank()) header("Authorization", "Bearer ${githubPat.trim()}") }
                    .build()
                val raw = http.newCall(apiReq).execute().use { r ->
                    if (!r.isSuccessful) error("GitHub HTTP ${r.code} sur $folder (vérifie si le repo est privé -> ajoute ton PAT)")
                    r.body?.string().orEmpty()
                }
                for (el in json.parseToJsonElement(raw).jsonArray) {
                    val obj = el.jsonObject
                    val name = obj["name"]?.jsonPrimitive?.content.orEmpty()
                    val dlUrl = obj["download_url"]?.jsonPrimitive?.content.orEmpty()
                    // Ignore les .so GGML qui ne servent pas à LiteRT-LM
                    if (!name.endsWith(".so") || name.startsWith("libggml-") || name.startsWith("libstable_diffusion") || dlUrl.isBlank()) continue
                    val target = File(npuLibsDir, name)
                    val dlReq = Request.Builder().url(dlUrl)
                        .apply { if (!githubPat.isNullOrBlank()) header("Authorization", "Bearer ${githubPat.trim()}") }
                        .build()
                    http.newCall(dlReq).execute().use { resp ->
                        if (resp.isSuccessful) {
                            resp.body?.byteStream()?.use { input ->
                                FileOutputStream(target).use { output -> input.copyTo(output) }
                            }
                            downloaded++
                        }
                    }
                }
            }
            "$downloaded librairie(s) QNN téléchargée(s) dans npu_libs/. Note: LiteRT-LM exige aussi libLiteRtDispatch_Qualcomm.so et un modèle *-npu.litertlm."
        }
    }

    fun discoverCameras(): List<CameraLensSpec> = runCatching {
        val cm = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return@runCatching emptyList()
        val allIds = linkedSetOf<String>()
        cm.cameraIdList.forEach { lid -> allIds += lid; if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) runCatching { allIds.addAll(cm.getCameraCharacteristics(lid).physicalCameraIds) } }
        allIds.mapNotNull { cid ->
            runCatching {
                val ch = cm.getCameraCharacteristics(cid)
                val facing = when (ch.get(CameraCharacteristics.LENS_FACING)) { CameraCharacteristics.LENS_FACING_FRONT -> "Frontale"; CameraCharacteristics.LENS_FACING_BACK -> "Arrière"; else -> "Externe" }
                val sz = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                val mp = if (sz != null) ((sz.width.toLong() * sz.height.toLong()) / 100_000.0).roundToInt() / 10.0 else 0.0
                val focals = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty()
                val minFocus = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
                val f0 = focals.firstOrNull() ?: 0f
                val role = when { facing == "Frontale" -> "Selfie / Visio"; minFocus >= 10f -> "Macro"; f0 > 0f && f0 < 2.8f -> "Ultra Grand-Angle"; f0 > 8.0f -> "Téléobjectif"; mp >= 32.0 -> "Principal Haute Résolution"; else -> "Principal" }
                CameraLensSpec(cid, facing, role, mp, focals, minFocus)
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    fun discoverSensors(): List<PhysicalSensorSpec> = runCatching {
        val sm = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return@runCatching emptyList()
        sm.getSensorList(Sensor.TYPE_ALL).map { PhysicalSensorSpec(it.type, it.name, it.vendor, it.power) }
    }.getOrDefault(emptyList())

    suspend fun readLiveSensorsSnapshot(): Map<String, String> = withTimeoutOrNull(650L) {
        suspendCancellableCoroutine { cont ->
            val sm = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            if (sm == null) { cont.resume(emptyMap()); return@suspendCancellableCoroutine }
            val out = linkedMapOf<String, String>()
            var rotVec: FloatArray? = null; var accel: FloatArray? = null; var mag: FloatArray? = null
            val listener = object : SensorEventListener {
                override fun onAccuracyChanged(s: Sensor?, a: Int) {}
                override fun onSensorChanged(ev: SensorEvent) {
                    when (ev.sensor.type) {
                        Sensor.TYPE_ROTATION_VECTOR -> rotVec = ev.values.clone()
                        Sensor.TYPE_ACCELEROMETER -> { accel = ev.values.clone(); out["Accélération (m/s²)"] = "X=${"%.2f".format(ev.values[0])}, Y=${"%.2f".format(ev.values[1])}, Z=${"%.2f".format(ev.values[2])}" }
                        Sensor.TYPE_MAGNETIC_FIELD -> { mag = ev.values.clone(); out["Champ magnétique (µT)"] = "X=${"%.1f".format(ev.values[0])}, Y=${"%.1f".format(ev.values[1])}, Z=${"%.1f".format(ev.values[2])}" }
                        Sensor.TYPE_PRESSURE -> out["Pression atmosphérique"] = "${"%.1f".format(ev.values[0])} hPa"
                        Sensor.TYPE_LIGHT -> out["Luminosité ambiante"] = "${"%.0f".format(ev.values[0])} lux"
                        Sensor.TYPE_PROXIMITY -> out["Proximité"] = "${"%.1f".format(ev.values[0])} cm"
                        Sensor.TYPE_STEP_COUNTER -> out["Podomètre (pas)"] = "${ev.values[0].toLong()}"
                    }
                    val rMat = FloatArray(9); val ori = FloatArray(3)
                    val ok = rotVec?.let { SensorManager.getRotationMatrixFromVector(rMat, it); true } ?: (accel != null && mag != null && SensorManager.getRotationMatrix(rMat, null, accel, mag))
                    if (ok) {
                        SensorManager.getOrientation(rMat, ori)
                        val az = ((Math.toDegrees(ori[0].toDouble()) + 360.0) % 360.0).roundToInt()
                        val dirs = listOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
                        out["Boussole (Azimut)"] = "$az° (${dirs[((az + 22) / 45) % 8]})"
                        out["Inclinaison (Pitch / Roll)"] = "${Math.toDegrees(ori[1].toDouble()).roundToInt()}° / ${Math.toDegrees(ori[2].toDouble()).roundToInt()}°"
                    }
                }
            }
            val types = listOf(Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_MAGNETIC_FIELD, Sensor.TYPE_PRESSURE, Sensor.TYPE_LIGHT, Sensor.TYPE_PROXIMITY, Sensor.TYPE_STEP_COUNTER)
            types.mapNotNull { sm.getDefaultSensor(it) }.forEach { sm.registerListener(listener, it, SensorManager.SENSOR_DELAY_UI) }
            cont.invokeOnCancellation { sm.unregisterListener(listener) }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ sm.unregisterListener(listener); if (cont.isActive) cont.resume(out) }, 450L)
        }
    } ?: emptyMap()

    private fun getSysProp(key: String): String = runCatching {
        val c = Class.forName("android.os.SystemProperties")
        c.getMethod("get", String::class.java, String::class.java).invoke(null, key, "") as String
    }.getOrDefault("")
}
