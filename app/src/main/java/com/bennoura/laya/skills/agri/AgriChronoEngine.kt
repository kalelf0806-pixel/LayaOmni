package com.bennoura.laya.skills.agri

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.CognitiveMemoryVault
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.*

data class AstroSnapshot(
    val date: LocalDate, val latitude: Double, val longitude: Double, val gpsSource: String,
    val season: String, val solarDeclinationDeg: Double, val dayLengthHours: Double,
    val nextEventName: String, val nextEventDate: LocalDate, val daysToNextEvent: Long
)

@Serializable
data class CropFicha(
    val cropName: String = "", val category: String = "Culture",
    val sowingMonths: String = "", val transplantMonths: String = "",
    val harvestMonths: String = "", val pruningMonths: String = "",
    val waterNeeds: String = "Modéré", val minTempC: Int = 5, val notes: String = ""
)

class AgriChronoEngine(
    private val context: Context,
    private val memoryVault: CognitiveMemoryVault,
    private val aiRouter: UnifiedAiRouter
) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    suspend fun resolveCoordinates(explicitLat: Double? = null, explicitLon: Double? = null): Triple<Double, Double, String>? {
        if (explicitLat != null && explicitLon != null) return Triple(explicitLat, explicitLon, "Coordonnées manuelles")
        val hasPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (hasPerm) {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val loc = runCatching { lm?.getProviders(true)?.firstNotNullOfOrNull { p -> lm.getLastKnownLocation(p) } }.getOrNull()
            if (loc != null) return Triple(loc.latitude, loc.longitude, "GPS Android hors-ligne")
        }
        val saved = memoryVault.recallRelevant("parcelle gps", limit = 2, maxChars = 400).firstOrNull()
        val coords = saved?.liensAssoc?.split(",")?.mapNotNull { it.trim().toDoubleOrNull() }
        if (coords != null && coords.size == 2) return Triple(coords[0], coords[1], "Parcelle mémorisée (${saved.entites})")
        return null
    }

    fun computeAstro(date: LocalDate = LocalDate.now(), lat: Double, lon: Double, source: String): AstroSnapshot {
        val n = date.dayOfYear.toDouble()
        val declDeg = 23.44 * sin(2.0 * PI * (n - 81.0) / 365.2422)
        val cosHa = (-tan(Math.toRadians(lat)) * tan(Math.toRadians(declDeg))).coerceIn(-1.0, 1.0)
        val dayHours = (2.0 / 15.0) * Math.toDegrees(acos(cosHa))
        val y = date.year
        val eqPrintemps = LocalDate.of(y, 3, 20); val solEte = LocalDate.of(y, 6, 21)
        val eqAutomne = LocalDate.of(y, 9, 22); val solHiver = LocalDate.of(y, 12, 21)
        val northSeason = when {
            date.isBefore(eqPrintemps) || !date.isBefore(solHiver) -> "Hiver"
            date.isBefore(solEte) -> "Printemps"
            date.isBefore(eqAutomne) -> "Été"
            else -> "Automne"
        }
        val season = if (lat >= 0) northSeason else when (northSeason) {
            "Hiver" -> "Été"; "Printemps" -> "Automne"; "Été" -> "Hiver"; else -> "Printemps"
        }
        val events = listOf("Équinoxe de printemps" to eqPrintemps, "Solstice d'été" to solEte, "Équinoxe d'automne" to eqAutomne, "Solstice d'hiver" to solHiver, "Équinoxe de printemps" to LocalDate.of(y + 1, 3, 20))
        val (evName, evDate) = events.first { !it.second.isBefore(date) }
        return AstroSnapshot(date, lat, lon, source, season, declDeg, dayHours, evName, evDate, ChronoUnit.DAYS.between(date, evDate))
    }
    suspend fun saveCropToVault(ficha: CropFicha, sourceRef: String) {
        val clean = ficha.copy(
            cropName = ficha.cropName.trim(),
            sowingMonths = ficha.sowingMonths.replace(" ", ""),
            transplantMonths = ficha.transplantMonths.replace(" ", ""),
            harvestMonths = ficha.harvestMonths.replace(" ", ""),
            pruningMonths = ficha.pruningMonths.replace(" ", "")
        )
        val encoded = "crop_json:" + json.encodeToString(clean)
        memoryVault.recallRelevant("Agriculture ${clean.cropName}", limit = 10, maxChars = 4000)
            .filter { it.entites.equals(clean.cropName, true) && it.liensAssoc.startsWith("crop_json:") }
            .forEach { memoryVault.deleteTrace(it.rowId) }
        memoryVault.addTrace(
            domaine = "Agriculture", entites = clean.cropName,
            motsCles = "${clean.cropName}, ${clean.category}, semis, récolte, plante, culture",
            liensAssoc = encoded, statut = "ACTIF", valence = 4, sourceRef = sourceRef,
            contenu = "${clean.cropName} (${clean.category}) : Semis M[${clean.sowingMonths}], Repiquage M[${clean.transplantMonths}], Récolte M[${clean.harvestMonths}], Taille M[${clean.pruningMonths}], Eau ${clean.waterNeeds}, Gel min ${clean.minTempC}°C. ${clean.notes}"
        )
    }

    suspend fun loadStoredCrops(queryCrop: String = ""): List<CropFicha> {
        val q = if (queryCrop.isBlank()) "Agriculture semis récolte" else "Agriculture $queryCrop"
        return memoryVault.recallRelevant(q, limit = 30, maxChars = 12_000).mapNotNull { tr ->
            val raw = tr.liensAssoc.substringAfter("crop_json:", "")
            if (raw.isBlank()) null else runCatching { json.decodeFromString<CropFicha>(raw) }.getOrNull()
        }.distinctBy { it.cropName.lowercase() }.filter { queryCrop.isBlank() || it.cropName.contains(queryCrop, ignoreCase = true) }
    }

    suspend fun learnAndStoreCrop(cropName: String, astro: AstroSnapshot): Result<CropFicha> {
        val prompt = """Tu es un agronome expert. Extrais la fiche culturale précise pour "$cropName" (hémisphère ${if (astro.latitude >= 0) "Nord" else "Sud"}, latitude ${"%.2f".format(astro.latitude)}).
Les mois sont des entiers 1..12 séparés par des virgules (ex: "3,4,5" ou "" si non applicable).
Réponds STRICTEMENT en JSON valide :
{"cropName":"$cropName","category":"Légume|Fruit|Céréale|Aromatique|Plante|Autre","sowingMonths":"","transplantMonths":"","harvestMonths":"","pruningMonths":"","waterNeeds":"Faible|Modéré|Élevé","minTempC":5,"notes":"conseils pratiques clés"}"""
        val res = aiRouter.generate(prompt = prompt, mode = AiMode.FAST_ECONOMY, jsonOutput = true, useGoogleSearch = true, allowLocalFallback = true).getOrElse { return Result.failure(it) }
        val rawJson = res.text.let { t -> val s = t.indexOf('{'); val e = t.lastIndexOf('}'); if (s >= 0 && e > s) t.substring(s, e + 1) else t }
        val parsed = runCatching { json.decodeFromString<CropFicha>(rawJson) }.getOrElse { return Result.failure(IllegalStateException("JSON invalide : ${it.message}")) }
        val finalFicha = parsed.copy(cropName = parsed.cropName.ifBlank { cropName }.trim())
        saveCropToVault(finalFicha, "AgriChrono (${res.modelUsed})")
        return Result.success(finalFicha)
    }

    suspend fun buildMonthlyReport(queryCrop: String = "", explicitLat: Double? = null, explicitLon: Double? = null): String {
        val resolved = resolveCoordinates(explicitLat, explicitLon)
            ?: return "📍 Position GPS indisponible et aucune parcelle enregistrée en mémoire. Indique ta parcelle (ex: `parcelle Jardin 48.85, 2.35`) ou active la localisation Android."
        val (lat, lon, src) = resolved
        val astro = computeAstro(LocalDate.now(), lat, lon, src)
        val month = astro.date.monthValue
        var crops = loadStoredCrops(queryCrop)
        var learnedNote = ""
        if (queryCrop.isNotBlank() && crops.isEmpty()) {
            val learned = learnAndStoreCrop(queryCrop, astro)
            if (learned.isSuccess) {
                val c = learned.getOrThrow(); crops = listOf(c)
                learnedNote = "\n✨ **Appris dynamiquement (Web + IA) et mémorisé dans `laya_cognitive_v3.db`** : `${c.cropName}`\n"
            } else {
                learnedNote = "\n⚠️ Culture « $queryCrop » absente de la mémoire (${learned.exceptionOrNull()?.message}).\n"
            }
        }
        val hoursInt = astro.dayLengthHours.toInt(); val minsInt = ((astro.dayLengthHours - hoursInt) * 60).roundToInt()
        val sb = StringBuilder()
        sb.append("## ☀️ Éphéméride Astronomique Hors-Ligne (${astro.date})\n")
        sb.append("- **Position** : ${String.format(Locale.US, "%.4f°, %.4f°", astro.latitude, astro.longitude)} *($src)*\n")
        sb.append("- **Saison** : **${astro.season}** • **Jour** : **${hoursInt}h${"%02d".format(minsInt)}** • **Cap** : ${astro.nextEventName} (J-${astro.daysToNextEvent})\n")
        if (learnedNote.isNotBlank()) sb.append(learnedNote)
        sb.append("\n")
        if (crops.isEmpty()) return sb.append("Aucune plante enregistrée dans `laya_cognitive_v3.db`. Demande une plante (ex: `tomate`, `basilic`) ou envoie sa photo pour l'identifier.").toString()
        val mStr = month.toString()
        fun hasMonth(csv: String) = csv.split(",").map { it.trim() }.contains(mStr)
        if (queryCrop.isBlank()) {
            sb.append("## 🌱 Travaux du mois (Mois #$month)\n")
            sb.append("- **À semer** : ${crops.filter { hasMonth(it.sowingMonths) }.joinToString { it.cropName }.ifBlank { "Aucune" }}\n")
            sb.append("- **À repiquer** : ${crops.filter { hasMonth(it.transplantMonths) }.joinToString { it.cropName }.ifBlank { "Aucune" }}\n")
            sb.append("- **À tailler** : ${crops.filter { hasMonth(it.pruningMonths) }.joinToString { it.cropName }.ifBlank { "Aucune" }}\n")
            sb.append("- **À récolter** : ${crops.filter { hasMonth(it.harvestMonths) }.joinToString { it.cropName }.ifBlank { "Aucune" }}\n\n")
        }
        sb.append("## 📋 Fiches Cultures (${crops.size})\n")
        crops.take(20).forEach { c ->
            val actions = buildList { if (hasMonth(c.sowingMonths)) add("Semis"); if (hasMonth(c.transplantMonths)) add("Repiquage"); if (hasMonth(c.pruningMonths)) add("Taille"); if (hasMonth(c.harvestMonths)) add("Récolte") }
            val badge = if (actions.isNotEmpty()) " **[Ce mois : ${actions.joinToString(", ")}]**" else ""
            sb.append("- **${c.cropName}** (${c.category})$badge — Semis: M[${c.sowingMonths.ifBlank { "-" }}] | Repiquage: M[${c.transplantMonths.ifBlank { "-" }}] | Récolte: M[${c.harvestMonths.ifBlank { "-" }}] | Eau: ${c.waterNeeds} | Gel: ${c.minTempC}°C\n")
            if (c.notes.isNotBlank()) sb.append("  _${c.notes}_\n")
        }
        return sb.toString().trim()
    }

    suspend fun saveParcelCoordinates(parcelName: String, lat: Double, lon: Double) {
        memoryVault.addTrace(domaine = "Agriculture", entites = parcelName, motsCles = "parcelle, gps, agriculture, $parcelName", liensAssoc = "$lat,$lon", statut = "ACTIF", valence = 5, sourceRef = "AgriChronoEngine", contenu = "Parcelle '$parcelName' enregistrée aux coordonnées GPS : $lat, $lon")
    }
}
