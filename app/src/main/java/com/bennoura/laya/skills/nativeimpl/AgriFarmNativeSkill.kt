package com.bennoura.laya.skills.nativeimpl

import com.bennoura.laya.core.db.AgriCropDao
import com.bennoura.laya.core.db.AgriCropEntity
import com.bennoura.laya.skills.agri.AgriChronoEngine
import com.bennoura.laya.skills.core.NativeSkill
import com.bennoura.laya.skills.core.SkillContext
import com.bennoura.laya.skills.core.SkillResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AgriFarmNativeSkill(
    private val engine: AgriChronoEngine,
    private val cropDao: AgriCropDao
) : NativeSkill {
    override val id = "agri_farm"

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
                return@withContext SkillResult.Markdown("Parcelle $pName ($lat, $lon)", report, "AgriChrono Dynamique")
            }
        }

        if (low.startsWith("ajouter ") || low.startsWith("modifier ") || low.startsWith("editer ") || low.startsWith("éditer ")) {
            val body = raw.substringAfter(" ").trim()
            val parts = body.split("|").map { it.trim() }
            val name = parts.getOrNull(0).orEmpty()
            if (name.isBlank()) return@withContext SkillResult.Error("Format : modifier/ajouter <Nom> | <Catégorie> | semis:3,4 | repiquage:5 | récolte:7,8 | taille:2 | eau:Modéré | gel:5 | notes:...")
            val existing = cropDao.search(name).firstOrNull { it.cropName.equals(name, true) }
            val cat = parts.getOrNull(1)?.takeIf { ":" !in it && it.isNotBlank() } ?: existing?.category ?: "Culture"
            val kv = parts.filter { ":" in it }.associate {
                it.substringBefore(":").trim().lowercase() to it.substringAfter(":").trim()
            }
            val entity = AgriCropEntity(
                id = existing?.id ?: name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_'),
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
            cropDao.upsert(entity)
            return@withContext SkillResult.Markdown("BDD Agricole mise à jour", "✅ **${entity.cropName}** enregistrée/modifiée à chaud dans `agri_crops`.", "AgriChrono Dynamique")
        }

        val gpsMatch = Regex("""(-?\d{1,2}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)""").find(raw)
        val lat = gpsMatch?.groupValues?.get(1)?.toDoubleOrNull()
        val lon = gpsMatch?.groupValues?.get(2)?.toDoubleOrNull()

        val cleanQuery = raw
            .replace(Regex("""\b(calendrier|agricole|agriculture|saison|éphéméride|ephemeride|aujourd'hui|quoi|planter|semer|recolter|récolter|arroser|tailler|culture|je veux|de la|du|des|le|la|les|un|une)\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""(-?\d{1,2}\.\d+)\s*,\s*(-?\d{1,3}\.\d+)"""), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        val report = engine.buildMonthlyReport(cleanQuery, lat, lon)
        SkillResult.Markdown("Moteur Agricole & Saisonnier", report, "AgriChrono Dynamique")
    }
}
