package com.bennoura.laya.core.hardware

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import com.bennoura.laya.core.security.LocalBackendChoice
import com.bennoura.laya.core.security.LocalLlmConfig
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
    val adviceSummary: String
)

class HardwareProfiler(context: Context, private val http: OkHttpClient) {
    private val appContext = context.applicationContext
    private val json = Json { ignoreUnknownKeys = true }
    val npuLibsDir: File = File(appContext.filesDir, "npu_libs").apply { mkdirs() }

    fun inspect(): HardwareReport {
        val am = appContext.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val totalMb = mi.totalMem / 1_048_576L
        val availMb = mi.availMem / 1_048_576L

        val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
        val thermalLevel = pm.currentThermalStatus
        val thermalLabel = when (thermalLevel) {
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

        val suggestedFolder = when {
            "SM8350" in socUpper || "LAHAINA" in socUpper -> "sm8350"
            "SM8450" in socUpper || "SM8475" in socUpper || "TARO" in socUpper -> "sm8450"
            "SM8550" in socUpper || "KALAMA" in socUpper -> "sm8550"
            "SM8650" in socUpper || "SM8750" in socUpper || "PINEAPPLE" in socUpper -> "sm8650"
            else -> null
        }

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

        // Calcul dynamique anti-crash RAM & anti-chauffe
        val isHotSoc = "SM8350" in socUpper || "LAHAINA" in socUpper || "SM8450" in socUpper
        val safeTokens = when {
            availMb < 3500 -> 768
            availMb < 5200 || isHotSoc -> 1280
            availMb < 8000 -> 2048
            else -> 4096
        }
        val safePromptChars = when {
            availMb < 3500 -> 3000
            availMb < 5200 || isHotSoc -> 4500
            else -> 8000
        }
        val safeUnloadSec = if (isHotSoc || thermalLevel >= PowerManager.THERMAL_STATUS_MODERATE) 60 else 180

        val recCfg = LocalLlmConfig(
            backend = recBackend,
            maxNumTokens = safeTokens,
            maxPromptChars = safePromptChars,
            temperature = 0.2f,
            topK = 40,
            topP = 0.95f,
            autoUnloadSec = safeUnloadSec
        )

        val advice = buildString {
            append("SoC détecté : ${soc.ifBlank { platform }} (${Runtime.getRuntime().availableProcessors()} cœurs). ")
            append("RAM libre : $availMb Mo / $totalMb Mo. ")
            if (!hasDispatch) {
                append("NPU désactivé par sécurité (libLiteRtDispatch_Qualcomm.so manquante ; GPU OpenCL recommandé). ")
            }
            if (isHotSoc) {
                append("Snapdragon 888/8G1 détecté : contexte plafonné à $safeTokens tokens et déchargement ${safeUnloadSec}s pour éviter la chauffe et le swap.")
            }
        }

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
            thermalLevel = thermalLevel,
            suggestedNpuFolder = suggestedFolder,
            installedNpuLibs = installed,
            hasQualcommDispatchLib = hasDispatch,
            recommendedConfig = recCfg,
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

    private fun getSysProp(key: String): String = runCatching {
        val c = Class.forName("android.os.SystemProperties")
        c.getMethod("get", String::class.java, String::class.java).invoke(null, key, "") as String
    }.getOrDefault("")
}
