package com.bennoura.laya.core.ai

import com.bennoura.laya.core.db.SkillDao
import com.bennoura.laya.core.db.SkillEntity
import com.bennoura.laya.core.storage.StorageGuard
import com.bennoura.laya.skills.core.SkillCatalogSeeder
import com.bennoura.laya.skills.core.SkillStagingStore
import com.bennoura.laya.skills.core.SkillStatus
import java.text.Normalizer

data class AlgorithmicMatch(
    val skillId: String,
    val arg: String,
    val score: Int,
    val reason: String
)

/**
 * ÉTAPE 6 — Moteur de décision algorithmique local (0 token).
 *
 * C'est la PREMIÈRE étape du pipeline d'orchestration : avant toute
 * sollicitation du modèle décisionnel Cloud (Gemini Decision), on
 * vérifie de façon déterministe si une compétence VALIDÉE répond à la
 * demande. Le cloud n'est appelé que si ce moteur ne trouve rien.
 *
 * Règles de validation (mêmes que le verrou d'exécution de
 * SkillRegistry) : une compétence native est validée par construction ;
 * une compétence dynamique l'est si son identifiant fait partie du
 * catalogue livré, si son manifeste de production est APPROVED, ou si
 * c'est un héritage pré-Étape 3 sans manifeste (il reçoit son manifeste
 * APPROVED au prochain sync). Une compétence en staging (non approuvée)
 * ne peut JAMAIS être dispatchée ici.
 *
 * Score déterministe (aucun modèle, aucun appel réseau) :
 * - +10 si la requête contient l'identifiant de la compétence,
 * - +6 par mot-clé (champ `keywords`, séparés par `|`) présent,
 * - +3 par mot significatif du nom présent,
 * - +2 par mot du domaine présent,
 * - +2 si la compétence est épinglée par l'utilisateur.
 * Dispatch si le meilleur score est >= 6, avec au moins un déclencheur
 * fort (identifiant ou mot-clé exact) et une marge >= 3 sur le deuxième
 * score — pour éviter toute ambiguïté. Le seuil 6 (au lieu de 8) permet
 * aux commandes naturelles de passer en local : un seul mot-clé exact
 * suffit, par exemple « calcule 42 * 18 » → `math_calc` (mot-clé
 * `calcul`), au lieu de partir vers Gemini Cloud.
 * Tolérance morphologique : un mot-clé de 4 lettres ou plus correspond
 * aussi si un mot de la requête commence par lui (ou l'inverse) —
 * « calcule » déclenche le mot-clé « calcul », « mathématiques »
 * déclenche « math ». Les mots-clés courts (< 4 lettres) restent
 * exacts pour éviter les faux positifs.
 */
class AlgorithmicSkillMatcher(
    private val skillDao: SkillDao,
    storageGuard: StorageGuard? = null
) {
    private val stagingStore = storageGuard?.let { SkillStagingStore(it) }

    private fun isApproved(entity: SkillEntity): Boolean {
        if (entity.isNative) return true
        if (!entity.isDynamic) return true
        if (entity.workflowJson.isNullOrBlank()) return true
        if (entity.id in SkillCatalogSeeder.BUILTIN_DYNAMIC_IDS) return true
        val manifest = stagingStore?.readProductionManifest(entity.id)
        if (manifest == null) return true // héritage pré-Étape 3
        return manifest.status == SkillStatus.APPROVED
    }

    private fun normalize(text: String): String {
        val noAccents = Normalizer.normalize(text, Normalizer.Form.NFD)
            .replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
        return noAccents.lowercase()
            .replace('_', ' ')
            .replace(Regex("[^a-z0-9 ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private val stopwords = setOf(
        "le", "la", "les", "des", "une", "un", "de", "du", "au", "aux",
        "pour", "avec", "sans", "dans", "par", "sur", "est", "sont", "qui",
        "que", "quoi", "comment", "peut", "peux", "tu", "vous", "moi", "mon",
        "mes", "est", "the", "and", "for", "with", "from", "that", "this",
        "connecteur", "outil", "skill", "laya", "assistant"
    )

    private fun significantWords(text: String): List<String> =
        normalize(text).split(" ").filter { it.length >= 3 && it !in stopwords }

    /** Un mot de mot-clé correspond : exact, ou par préfixe si >= 4 lettres. */
    private fun wordMatches(kwWord: String, queryWords: Set<String>): Boolean {
        if (kwWord in queryWords) return true
        if (kwWord.length < 4) return false
        return queryWords.any { qw -> qw.length >= 4 && (qw.startsWith(kwWord) || kwWord.startsWith(qw)) }
    }

    suspend fun match(query: String, pinnedSkillIds: Set<String> = emptySet()): AlgorithmicMatch? {
        val q = normalize(query)
        if (q.isBlank()) return null
        val queryWords = q.split(" ").filter { it.length >= 2 }.toSet()
        val skills = runCatching { skillDao.getAllSnapshot() }.getOrDefault(emptyList())
            .filter { isApproved(it) }
        if (skills.isEmpty()) return null

        val scored = skills.map { entity ->
            var score = 0
            var strongHit = false
            val idPhrase = normalize(entity.id)
            if (idPhrase.isNotBlank() && idPhrase in q) {
                score += 10
                strongHit = true
            }
            val keywords = entity.keywords.split("|", ",")
                .map { normalize(it) }.filter { it.isNotBlank() }
            for (kw in keywords) {
                val kwWords = kw.split(" ").filter { it.length >= 2 }
                if (kwWords.isNotEmpty() && kwWords.all { wordMatches(it, queryWords) }) {
                    score += 6
                    strongHit = true
                }
            }
            for (w in significantWords(entity.name)) {
                if (w in queryWords) score += 3
            }
            for (w in significantWords(entity.domain)) {
                if (w in queryWords) score += 2
            }
            if (entity.id in pinnedSkillIds) score += 2
            Triple(entity, score, strongHit)
        }.filter { it.second > 0 && it.third }.sortedByDescending { it.second }

        if (scored.isEmpty()) return null
        val (best, bestScore, _) = scored[0]
        val secondScore = scored.getOrNull(1)?.second ?: 0
        if (bestScore < 6) return null
        if (bestScore - secondScore < 3) return null // ambigu : on laisse le cloud arbitrer
        return AlgorithmicMatch(
            skillId = best.id,
            arg = query,
            score = bestScore,
            reason = "Décision algorithmique locale : compétence validée « ${best.name} » (score $bestScore, marge ${bestScore - secondScore})."
        )
    }
}
