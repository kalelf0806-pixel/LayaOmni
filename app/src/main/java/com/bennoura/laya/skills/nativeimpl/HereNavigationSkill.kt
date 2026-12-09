package com.bennoura.laya.skills.nativeimpl

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.net.URLEncoder

class HereNavigationSkill(private val context: Context) : NativeSkill {
    override val id = "here_navigation"
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val raw = input.trim()
        if (raw.isBlank()) {
            return@withContext SkillResult.Markdown(
                "Navigation Hybride HERE WeGo",
                "Fonctionne **99 % hors-ligne** via l'application HERE WeGo (mode marche/robot par défaut, ou voiture si la décision sémantique préfixe la destination par `voiture:`).\n\n**Exemples :**\n- `48.8566, 2.3522`\n- `parcelle nord` *(lit les coordonnées dans la Mémoire Cognitive)*\n- `voiture:Gare de Lyon, Paris`"
            )
        }

        // ZÉRO mot-clé (2026-12-09) : le mode et la destination viennent
        // de cleanArg (décision sémantique). Protocole structuré :
        // cleanArg commence par `voiture:` (mode voiture) ou `marche:`
        // (mode marche/robot) ; sinon la destination est l'entrée telle
        // quelle, en mode marche par défaut.
        val (mode, cleanedDest) = when {
            raw.startsWith("voiture:", ignoreCase = true) -> "d" to raw.substringAfter(":").trim().ifBlank { raw }
            raw.startsWith("marche:", ignoreCase = true) -> "w" to raw.substringAfter(":").trim().ifBlank { raw }
            else -> "w" to raw
        }
        val modeLabel = if (mode == "w") "Marche / Robot (m=w)" else "Voiture (m=d)"

        // 1. Coordonnées GPS explicites dans la requête
        val gpsRx = Regex("""(-?\d{1,2}\.\d+)\s*[,;\s]\s*(-?\d{1,3}\.\d+)""")
        var gpsMatch = gpsRx.find(cleanedDest)
        var lat = gpsMatch?.groupValues?.get(1)?.toDoubleOrNull()
        var lon = gpsMatch?.groupValues?.get(2)?.toDoubleOrNull()
        var sourceNote = if (lat != null && lon != null) "Coordonnées directes" else ""

        // 2. Sinon recherche d'une parcelle / lieu enregistré dans CognitiveMemoryVault (100% hors-ligne)
        if (lat == null || lon == null) {
            val traces = ctx.memoryVault?.recallRelevant(cleanedDest, limit = 3, maxChars = 600).orEmpty()
            for (tr in traces) {
                val m = gpsRx.find("${tr.liensAssoc} ${tr.contenu}")
                if (m != null) {
                    lat = m.groupValues[1].toDoubleOrNull()
                    lon = m.groupValues[2].toDoubleOrNull()
                    if (lat != null && lon != null) {
                        sourceNote = "Mémoire Cognitive (${tr.entites.ifBlank { tr.domaine }})"
                        break
                    }
                }
            }
        }

        // 3. En ligne via HERE Geocoding/Routing API (si clé here.txt + réseau) :
        // géocodage si les coordonnées manquent, estimation d'itinéraire
        // dès qu'elles sont connues — sans détection par mot-clé.
        val hereKey = ctx.vault?.getHereKey().orEmpty()
        var onlineSummary = ""
        if (hereKey.isNotBlank() && isNetworkAvailable()) {
            if (lat == null || lon == null) {
                runCatching {
                    val url = "https://geocode.search.hereapi.com/v1/geocode?q=${URLEncoder.encode(cleanedDest, "UTF-8")}&limit=1&apiKey=$hereKey"
                    ctx.http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val item = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["items"]?.jsonArray?.firstOrNull()?.jsonObject
                            val pos = item?.get("position")?.jsonObject
                            lat = pos?.get("lat")?.jsonPrimitive?.doubleOrNull
                            lon = pos?.get("lng")?.jsonPrimitive?.doubleOrNull
                            if (lat != null && lon != null) sourceNote = "HERE Geocoding API"
                        }
                    }
                }
            }
            if (lat != null && lon != null) {
                runCatching {
                    val transport = if (mode == "w") "pedestrian" else "car"
                    val lm = context.getSystemService(Context.LOCATION_SERVICE) as? android.location.LocationManager
                    val curLoc = runCatching { lm?.getProviders(true)?.firstNotNullOfOrNull { p -> lm.getLastKnownLocation(p) } }.getOrNull()
                    if (curLoc != null) {
                        val rHost = "router.hereapi" + ".com"
                        val rUrl = "https://$rHost/v8/routes?transportMode=$transport&origin=${curLoc.latitude},${curLoc.longitude}&destination=$lat,$lon&return=summary&apiKey=$hereKey"
                    ctx.http.newCall(Request.Builder().url(rUrl).build()).execute().use { resp ->
                        if (resp.isSuccessful) {
                            val sec = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject["routes"]
                                ?.jsonArray?.firstOrNull()?.jsonObject?.get("sections")?.jsonArray?.firstOrNull()?.jsonObject
                                ?.get("summary")?.jsonObject
                            val distM = sec?.get("length")?.jsonPrimitive?.intOrNull
                            val durS = sec?.get("duration")?.jsonPrimitive?.intOrNull
                            if (distM != null && durS != null) {
                                    onlineSummary = "\n- **Estimation HERE API** : ${"%.2f".format(distM / 1000.0)} km • ~${durS / 60} min"
                                }
                            }
                        }
                    }
                }
            }

        }

        val targetUri = if (lat != null && lon != null) {
            Uri.parse("here.directions://v1.0/mylocation/$lat,$lon?m=$mode")
        } else {
            Uri.parse("here.directions://v1.0/mylocation/${URLEncoder.encode(cleanedDest, "UTF-8")}?m=$mode")
        }

        val launched = withContext(Dispatchers.Main) {
            val hereIntent = Intent(Intent.ACTION_VIEW, targetUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val okHere = runCatching { context.startActivity(hereIntent) }.isSuccess
            if (okHere) {
                "HERE WeGo lancé"
            } else {
                val geoUri = if (lat != null && lon != null) {
                    Uri.parse("geo:$lat,$lon?q=$lat,$lon(${Uri.encode(cleanedDest)})")
                } else {
                    Uri.parse("geo:0,0?q=${Uri.encode(cleanedDest)}")
                }
                val okGeo = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, geoUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
                if (okGeo) "Application carte Android lancée (HERE WeGo non détecté)"
                else "Impossible d'ouvrir une application de navigation"
            }
        }

        val coordsTxt = if (lat != null && lon != null) "$lat, $lon ($sourceNote)" else cleanedDest
        SkillResult.Markdown(
            "Navigation HERE WeGo",
            "- **Destination** : $coordsTxt\n- **Mode** : $modeLabel\n- **Statut** : $launched$onlineSummary\n- **URI** : `$targetUri`",
            "HERE WeGo Hybride"
        )
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val net = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(net) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
