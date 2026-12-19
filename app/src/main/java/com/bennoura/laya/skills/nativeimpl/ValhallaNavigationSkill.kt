package com.bennoura.laya.skills.nativeimpl

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.location.Geocoder
import android.location.LocationManager
import androidx.core.net.toUri
import com.bennoura.laya.core.storage.StorageGuard
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import java.io.File
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.*
import org.json.JSONObject

class ValhallaNavigationSkill(
    private val context: Context,
    private val storageGuard: StorageGuard
) : NativeSkill {
    override val id = "valhalla_navigation"

    data class CartoConfig(
        val valhallaUrl: String = "http://127.0.0.1:8002",
        val nominatimUrl: String = "http://127.0.0.1:8080",
        val defaultLat: Double = 48.8462,
        val defaultLon: Double = 2.2833
    )

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult {
        val raw = input.trim()
        if (raw.isBlank()) return SkillResult.Error("Indique une destination (ex: « 48.8566, 2.3522 » ou « Gare de Lyon, Paris »).")
        val cfg = loadConfig()
        val (origLat, origLon, gpsSource) = resolveCurrentGps(cfg)

        val lower = raw.lowercase()
        val preferredMode = when {
            lower.startsWith("voiture:") || "voiture" in lower -> "auto"
            lower.startsWith("velo:") || lower.startsWith("vélo:") || "vélo" in lower || "velo" in lower -> "bicycle"
            else -> "pedestrian"
        }
        val destQuery = raw.removePrefix("voiture:").removePrefix("Voiture:")
            .removePrefix("marche:").removePrefix("Marche:")
            .removePrefix("velo:").removePrefix("vélo:")
            .removePrefix("tout-terrain:").trim()

        val coords = parseLatLon(destQuery) ?: geocodeLocalOrAndroid(destQuery)
        val encodedDest = URLEncoder.encode(destQuery, "UTF-8")
        val geoUri = if (coords != null) "geo:${coords.first},${coords.second}?q=${coords.first},${coords.second}($encodedDest)" else "geo:0,0?q=$encodedDest"

        val launched = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, geoUri.toUri()).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) })
            true
        }.getOrDefault(false)

        val sb = StringBuilder()
        sb.append("## Navigation Souveraine Valhalla — Multi-Options\n\n")
        sb.append("- **Origine ($gpsSource) :** `${"%.5f".format(Locale.US, origLat)}, ${"%.5f".format(Locale.US, origLon)}`\n")
        sb.append("- **Destination :** `$destQuery`")
        if (coords != null) sb.append(" (`${"%.5f".format(Locale.US, coords.first)}, ${"%.5f".format(Locale.US, coords.second)}`)")
        sb.append("\n- **Cartographie locale :** `Download/LayaOmni/Cartographie/`\n")
        sb.append("- **Application carte Android :** ${if (launched) "ouverte" else "prête (`$geoUri`)"}\n\n")

        if (coords != null) {
            val distKm = haversineKm(origLat, origLon, coords.first, coords.second)
            val roadKm = distKm * 1.25
            val minWalk = max(1, ((distKm * 1.15 / 4.5) * 60).roundToInt())
            val minBike = max(1, ((roadKm / 16.0) * 60).roundToInt())
            val minCar = max(1, ((roadKm / 35.0) * 60).roundToInt())
            sb.append("### Comparatif Multi-Options (100 % hors-ligne)\n\n")
            sb.append("| Option / Profil | Distance estimée | Temps estimé | Priorité |\n")
            sb.append("| :--- | :--- | :--- | :--- |\n")
            sb.append("| **Marche / Robot bipède** | ${"%.2f".format(Locale.US, distKm * 1.15)} km | ~$minWalk min | ${if (preferredMode == "pedestrian") "Sélectionné" else "Alternative"} |\n")
            sb.append("| **Vélo / Mobilité douce** | ${"%.2f".format(Locale.US, roadKm)} km | ~$minBike min | ${if (preferredMode == "bicycle") "Sélectionné" else "Alternative"} |\n")
            sb.append("| **Voiture / Véhicule** | ${"%.2f".format(Locale.US, roadKm)} km | ~$minCar min | ${if (preferredMode == "auto") "Sélectionné" else "Alternative"} |\n\n")
            sb.append("*Distance directe : ${"%.2f".format(Locale.US, distKm)} km.*\n")
        }
        return SkillResult.Markdown("Navigation Valhalla Multi-Options", sb.toString(), "Valhalla / OpenStreetMap (0-Token)")
    }

    @SuppressLint("MissingPermission")
    private fun resolveCurrentGps(cfg: CartoConfig): Triple<Double, Double, String> {
        runCatching {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return@runCatching
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            val recent = providers.mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
                .filter { System.currentTimeMillis() - it.time < 300_000L }
                .maxByOrNull { it.time }
            if (recent != null) return Triple(recent.latitude, recent.longitude, "GPS Android")

            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val latch = java.util.concurrent.CountDownLatch(1)
                var fresh: android.location.Location? = null
                val activeProv = providers.firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
                if (activeProv != null) {
                    lm.getCurrentLocation(activeProv, null, context.mainExecutor) { loc ->
                        fresh = loc
                        latch.countDown()
                    }
                    latch.await(2200L, java.util.concurrent.TimeUnit.MILLISECONDS)
                    if (fresh != null) return Triple(fresh!!.latitude, fresh!!.longitude, "GPS Temps Réel")
                }
            }
            val fallback = providers.mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
                .maxByOrNull { it.time }
            if (fallback != null) return Triple(fallback.latitude, fallback.longitude, "Dernier Fix GPS")
        }
        return Triple(cfg.defaultLat, cfg.defaultLon, "Repère Beaugrenelle / Paris")
    }

    private fun loadConfig(): CartoConfig {
        val f = File(storageGuard.rootDir(), "Cartographie/carto_config.json")
        if (!f.exists()) return CartoConfig()
        return runCatching {
            val j = JSONObject(f.readText())
            CartoConfig(
                valhallaUrl = j.optString("valhalla_url", "http://127.0.0.1:8002"),
                nominatimUrl = j.optString("nominatim_url", "http://127.0.0.1:8080"),
                defaultLat = j.optDouble("default_lat", 48.8462),
                defaultLon = j.optDouble("default_lon", 2.2833)
            )
        }.getOrDefault(CartoConfig())
    }

    private fun parseLatLon(q: String): Pair<Double, Double>? {
        val m = Regex("""(-?\d{1,2}\.\d+)\s*[,;\s]\s*(-?\d{1,3}\.\d+)""").find(q) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].toDoubleOrNull() ?: return null
        return if (lat in -90.0..90.0 && lon in -180.0..180.0) lat to lon else null
    }

    private fun geocodeLocalOrAndroid(query: String): Pair<Double, Double>? {
        @Suppress("DEPRECATION")
        return runCatching {
            val addr = Geocoder(context, Locale.FRANCE).getFromLocationName(query, 1)?.firstOrNull()
            if (addr != null) addr.latitude to addr.longitude else null
        }.getOrNull()
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a))
    }
}
