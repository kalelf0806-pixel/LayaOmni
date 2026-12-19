package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.skills.agri.AgriChronoEngine
import com.bennoura.laya.skills.agri.CropFicha
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AgriFarmNativeSkill(
    private val engine: AgriChronoEngine
) : NativeSkill {
    override val id = "agri_farm"

    // Grammaire documentée du skill (formats structurés, pas une
    // détection d'intention) : `parcelle <nom> <lat>, <lon>` enregistre
    // une parcelle ; `ajouter <Nom> | ...` enregistre une fiche ; sinon
    // la demande telle quelle est le sujet du rapport mensuel.
    override suspend fun execute(input: String, ctx: SkillContext): SkillResult = withContext(Dispatchers.IO) {
        val raw = input.trim()
        val low = raw.lowercase()

        if (low.startsWith("parcelle ")) {
            val m = Regex("""parcelle\s+(.+?)\s+(-?\d+(?:\.\d+)?)\s*[,;\s]\s*(-?\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).find(raw)
            if (m != null) {
                val pName = m.groupValues[1].trim()
                val lat = m.groupValues[2].toDouble()
                val lon = m.groupValues[3].toDouble()
                engine.saveParcelCoordinates(pName, lat, lon)
                val report = engine.buildMonthlyReport("", lat, lon)
                return@withContext SkillResult.Markdown("Parcelle $pName ($lat, $lon)", report, "AgriChrono Vault")
            }
        }

        if (low.startsWith("ajouter ") || low.startsWith("modifier ") || low.startsWith("editer ") || low.startsWith("éditer ")) {
            val body = raw.substringAfter(" ").trim()
            val parts = body.split("|").map { it.trim() }
            val name = parts.getOrNull(0).orEmpty()
            if (name.isBlank()) return@withContext SkillResult.Error("Format : ajouter <Nom> | <Catégorie> | semis:3,4 | repiquage:5 | récolte:7,8 | taille:2 | eau:Modéré | gel:5 | notes:...")
            val existing = engine.loadStoredCrops(name).firstOrNull { it.cropName.equals(name, true) }
            val cat = parts.getOrNull(1)?.takeIf { ":" !in it && it.isNotBlank() } ?: existing?.category ?: "Culture"
            val kv = parts.filter { ":" in it }.associate {
                it.substringBefore(":").trim().lowercase() to it.substringAfter(":").trim()
            }
            val ficha = CropFicha(
                cropName = existing?.cropName ?: name,
                category = cat,
                sowingMonths = kv["semis"] ?: existing?.sowingMonths.orEmpty(),
                transplantMonths = kv["repiquage"] ?: existing?.transplantMonths.orEmpty(),
                harvestMonths = kv["récolte"] ?: kv["recolte"] ?: existing?.harvestMonths.orEmpty(),
                pruningMonths = kv["taille"] ?: existing?.pruningMonths.orEmpty(),
                waterNeeds = kv["eau"] ?: existing?.waterNeeds ?: "Modéré",
                minTempC = kv["gel"]?.toIntOrNull() ?: existing?.minTempC ?: 5,
                notes = kv["notes"] ?: existing?.notes.orEmpty()
            )
            engine.saveCropToVault(ficha, "AgriFarm Manuel")
            return@withContext SkillResult.Markdown("Mémoire Agricole mise à jour", "✅ **${ficha.cropName}** enregistrée dans `laya_cognitive_v3.db`.", "AgriChrono Vault")
        }

        val gpsMatch = Regex("""(-?\d{1,2}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)""").find(raw)
        val lat = gpsMatch?.groupValues?.get(1)?.toDoubleOrNull()
        val lon = gpsMatch?.groupValues?.get(2)?.toDoubleOrNull()

        // ZÉRO mot-clé (2026-12-09) : la liste de mots à effacer est
        // supprimée. Le sujet est la demande telle quelle (cleanArg de la
        // décision sémantique), dont on retire seulement les coordonnées
        // GPS — structurelles — déjà extraites ci-dessus.
        val cleanQuery = raw
            .replace(Regex("""(-?\d{1,2}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)"""), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val report = engine.buildMonthlyReport(cleanQuery, lat, lon)
        SkillResult.Markdown("Moteur Agricole & Saisonnier", report, "AgriChrono Vault")
    }
}
