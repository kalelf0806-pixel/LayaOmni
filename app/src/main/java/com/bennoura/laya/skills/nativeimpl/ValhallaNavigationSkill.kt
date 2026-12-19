package com.bennoura.laya.skills.nativeimpl

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.net.toUri
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import kotlin.math.*

class ValhallaNavigationSkill(private val context: Context) : NativeSkill {
    override val id = "valhalla_navigation"
    private val json = Json { ignoreUnknownKeys = true }

    private data class CartoConfig(
        val valhallaUrl: String = "http://127.0.0.1:8002",
        val osrmUrl: String = "http://127.0.0.1:5000",
        val nominatimUrl: String = "http://127.0.0.1:8080",
        val defaultOriginLat: Double = 48.8566,
        val defaultOriginLon: Double = 2.3522
    )

    private fun loadOrInitCartoConfig(ctx: SkillContext): CartoConfig {
        val root = ctx.storageGuard?.rootDir() ?: File("/storage/emulated/0/Download/LayaOmni")
        val cartoDir = File(root, "Cartographie").apply { mkdirs() }
        val cfgFile = File(cartoDir, "valhalla_config.json")
        if (!cfgFile.exists()) {
            runCatching {
                cfgFile.writeText(
                    """
                    {
                      "valhalla_url": "http://127.0.0.1:8002",
                      "osrm_url": "http://127.0.0.1:5000",
                      "nominatim_url": "http://127.0.0.1:8080",
                      "default_origin_lat": 48.8566,
                      "default_origin_lon": 2.3522,
                      "local_tiles_dir": "${cartoDir.absolutePath}"
                    }
                    """.trimIndent(),
                    Charsets.UTF_8
                )
            }
        }
        return runCatching {
            val obj = json.parseToJsonElement(cfgFile.readText(Charsets.UTF_8)).jsonObject
            CartoConfig(
                valhallaUrl = obj["valhalla_url"]?.jsonPrimitive?.contentOrNull?.trimEnd('/') ?: "http://127.0.0.1:8002",
                osrmUrl = obj["osrm_url"]?.jsonPrimitive?.contentOrNull?.trimEnd('/') ?: "http://127.0.0.1:5000",
                nominatimUrl = obj["nominatim_url"]?.jsonPrimitive?.contentOrNull?.trimEnd('/') ?: "http://127.0.0.1:8080",
                defaultOriginLat = obj["default_origin_lat"]?.jsonPrimitive?.doubleOrNull ?: 48.8566,
                defaultOriginLon = obj["default_origin_lon"]?.jsonPrimitive?.doubleOrNull ?: 2.3522
            )
        }.getOrDefault(CartoConfig())
    }

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val cfg = loadOrInitCartoConfig(ctx)
        val raw = input.trim()
        if (raw.isBlank()) {
            return@withContext SkillResult.Markdown(
                "Navigation Souveraine Valhalla Multi-Options",
                "Moteur principal : **Valhalla local / auto-hébergé** (multi-itinéraires simultanés : plus rapide, plus court, moindre dénivelé) avec repli **OSRM** et cartes libres **OSM**.\n\n" +
                    "- **Configuration locale :** `Download/LayaOmni/Cartographie/valhalla_config.json`\n" +
                    "- **Exemples :** `48.8566, 2.3522` • `parcelle nord` • `voiture:Gare de Lyon` • `velo:Verger`"
            )
        }

        val (costing, modeLabel, cleanedDest) = when {
            raw.startsWith("voiture:", ignoreCase = true) -> Triple("auto", "Voiture / Engin (auto)", raw.substringAfter(":").trim())
            raw.startsWith("velo:", ignoreCase = true) || raw.startsWith("vélo:", ignoreCase = true) -> Triple("bicycle", "Vélo / Léger (bicycle)", raw.substringAfter(":").trim())
            raw.startsWith("marche:", ignoreCase = true) -> Triple("pedestrian", "Marche / Robot bipède (pedestrian)", raw.substringAfter(":").trim())
            else -> Triple("pedestrian", "Marche / Robot bipède (pedestrian)", raw)
        }

        val gpsRx = Regex("""(-?\d{1,2}\.\d+)\s*[,;\s]\s*(-?\d{1,3}\.\d+)""")
        val mDirect = gpsRx.find(cleanedDest)
        var lat = mDirect?.groupValues?.get(1)?.toDoubleOrNull()
        var lon = mDirect?.groupValues?.get(2)?.toDoubleOrNull()
        var sourceNote = if (lat != null && lon != null) "Coordonnées GPS directes" else ""

        if (lat == null || lon == null) {
            val traces = ctx.memoryVault?.recallRelevant(cleanedDest, limit = 4, maxChars = Int.MAX_VALUE).orEmpty()
            for (tr in traces) {
                val m = gpsRx.find("${tr.liensAssoc} ${tr.contenu}")
                if (m != null) {
                    lat = m.groupValues[1].toDoubleOrNull()
                    lon = m.groupValues[2].toDoubleOrNull()
                    if (lat != null && lon != null) {
                        sourceNote = "Cerveau Hybride (${tr.entites.ifBlank { tr.domaine }})"
                        break
                    }
                }
            }
        }

        if (lat == null || lon == null) {
            runCatching {
                val nomUrl = "${cfg.nominatimUrl}/search?q=${URLEncoder.encode(cleanedDest, "UTF-8")}&format=json&limit=1"
                ctx.http.newCall(Request.Builder().url(nomUrl).header("User-Agent", "LayaOmni/1.0").build()).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val first = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray.firstOrNull()?.jsonObject
                        lat = first?.get("lat")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                        lon = first?.get("lon")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
                        if (lat != null && lon != null) sourceNote = "Nominatim local (${cfg.nominatimUrl})"
                    }
                }
            }
        }

        val optionsReport = StringBuilder()
        if (lat != null && lon != null) {
            // 1. Valhalla multi-options (alternates = 2 -> jusqu'a 3 itineraires simultanes)
            val valhallaOk = runCatching {
                val reqJson = buildJsonObject {
                    put("locations", buildJsonArray {
                        add(buildJsonObject { put("lat", cfg.defaultOriginLat); put("lon", cfg.defaultOriginLon) })
                        add(buildJsonObject { put("lat", lat!!); put("lon", lon!!) })
                    })
                    put("costing", costing)
                    put("alternates", 2)
                    put("directions_options", buildJsonObject { put("units", "km"); put("language", "fr-FR") })
                }.toString()
                val req = Request.Builder()
                    .url("${cfg.valhallaUrl}/route")
                    .post(reqJson.toRequestBody("application/json".toMediaType()))
                    .build()
                ctx.http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use false
                    val rootObj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                    val trips = buildList {
                        rootObj["trip"]?.jsonObject?.let { add("Option 1 — Trajet optimal Valhalla" to it) }
                        rootObj["alternates"]?.jsonArray?.forEachIndexed { i, el ->
                            el.jsonObject["trip"]?.jsonObject?.let { add("Option ${i + 2} — Alternative Valhalla" to it) }
                        }
                    }
                    if (trips.isEmpty()) return@use false
                    optionsReport.append("\n### Itinéraires multi-options calculés par Valhalla\n")
                    trips.forEach { (label, tripObj) ->
                        val sum = tripObj["summary"]?.jsonObject
                        val km = sum?.get("length")?.jsonPrimitive?.doubleOrNull ?: 0.0
                        val sec = sum?.get("time")?.jsonPrimitive?.doubleOrNull ?: 0.0
                        optionsReport.append("- **$label :** ${"%.2f".format(km)} km • ~${(sec / 60.0).roundToInt()} min\n")
                    }
                    true
                }
            }.getOrDefault(false)

            // 2. Repli OSRM multi-alternatives si Valhalla est hors ligne
            val osrmOk = if (!valhallaOk) {
                runCatching {
                    val profile = when (costing) { "auto" -> "driving"; "bicycle" -> "bike"; else -> "foot" }
                    val oUrl = "${cfg.osrmUrl}/route/v1/$profile/${cfg.defaultOriginLon},${cfg.defaultOriginLat};$lon,$lat?alternatives=true&overview=false"
                    ctx.http.newCall(Request.Builder().url(oUrl).build()).execute().use { resp ->
                        if (!resp.isSuccessful) return@use false
                        val routes = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["routes"]?.jsonArray.orEmpty()
                        if (routes.isEmpty()) return@use false
                        optionsReport.append("\n### Itinéraires calculés par OSRM (repli local)\n")
                        routes.forEachIndexed { idx, rEl ->
                            val rObj = rEl.jsonObject
                            val km = (rObj["distance"]?.jsonPrimitive?.doubleOrNull ?: 0.0) / 1000.0
                            val min = ((rObj["duration"]?.jsonPrimitive?.doubleOrNull ?: 0.0) / 60.0).roundToInt()
                            optionsReport.append("- **Option ${idx + 1} (OSRM) :** ${"%.2f".format(km)} km • ~$min min\n")
                        }
                        true
                    }
                }.getOrDefault(false)
            } else false

            // 3. Repli geodesique 100% autonome (0 reseau, 0 serveur)
            if (!valhallaOk && !osrmOk) {
                val distKm = haversineKm(cfg.defaultOriginLat, cfg.defaultOriginLon, lat!!, lon!!)
                val speedKmh = when (costing) { "auto" -> 50.0; "bicycle" -> 18.0; else -> 4.5 }
                val estMin = ((distKm / speedKmh) * 60.0).roundToInt()
                optionsReport.append("\n### Estimation géodésique 100 % hors-ligne\n- **Distance directe :** ${"%.2f".format(distKm)} km • **Temps estimé ($modeLabel) :** ~$estMin min\n")
            }
        }

        val launched = withContext(Dispatchers.Main) {
            val geoUri = if (lat != null && lon != null) {
                "geo:$lat,$lon?q=$lat,$lon(${Uri.encode(cleanedDest)})".toUri()
            } else {
                "geo:0,0?q=${Uri.encode(cleanedDest)}".toUri()
            }
            val ok = runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, geoUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.isSuccess
            if (ok) "Carte libre / navigation Android lancée" else "Mode calcul pur (aucune app carte externe ouverte)"
        }

        val coordsTxt = if (lat != null && lon != null) "$lat, $lon ($sourceNote)" else cleanedDest
        SkillResult.Markdown(
            "Navigation Valhalla Multi-Options",
            "- **Destination :** $coordsTxt\n- **Profil :** $modeLabel\n- **Statut :** $launched\n- **Données locales :** `Download/LayaOmni/Cartographie/`$optionsReport",
            "Valhalla Souverain"
        )
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }
}
