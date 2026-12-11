package com.bennoura.laya.skills.science

import com.bennoura.laya.core.ai.UnifiedAiRouter
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** Détection fondée uniquement sur les termes réellement présents dans les résumés du corpus. */
object ScienceDisciplineDetector {
    private val signals = linkedMapOf(
        "Mathématiques" to Regex("""\b(mathématique|algèbre|équation|théorème|optimisation|statistique|probabilité|numérique)\w*""", RegexOption.IGNORE_CASE),
        "Physique / Astrophysique" to Regex("""\b(physique|quantique|relativité|astrophysique|particule|champ électromagnétique|mécanique)\w*""", RegexOption.IGNORE_CASE),
        "Thermodynamique" to Regex("""\b(thermodynamique|thermique|chaleur|entropie|dissipation|conduction|convection)\w*""", RegexOption.IGNORE_CASE),
        "Électronique / Informatique" to Regex("""\b(électronique|semi-conducteur|puce|processeur|informatique|algorithme|réseau|architecture)\w*""", RegexOption.IGNORE_CASE),
        "Électrochimie / Matériaux" to Regex("""\b(électrochimie|batterie|électrolyte|matériau|alliage|polymère|catalyse)\w*""", RegexOption.IGNORE_CASE),
        "Biologie / Médecine" to Regex("""\b(biologie|cellule|protéine|génome|médecine|clinique|physiologie|biomédical)\w*""", RegexOption.IGNORE_CASE),
        "Robotique / Mécatronique" to Regex("""\b(robotique|robot|actionneur|capteur|mécatronique|automatique|commande)\w*""", RegexOption.IGNORE_CASE)
    )

    fun detect(corpus: String): List<String> =
        signals.filterValues { it.containsMatchIn(corpus) }.keys.take(4)
}

data class ScienceExpertSlot(val discipline: String, val pinnedKeyIndex: Int)

object ScienceExpertDebatePlan {
    const val TURN_COUNT = 3

    fun experts(disciplines: List<String>, availableGoogleApiKeys: Int): List<ScienceExpertSlot> {
        val count = minOf(disciplines.size, availableGoogleApiKeys.coerceAtLeast(0), 4)
        return disciplines.take(count).mapIndexed { index, discipline ->
            ScienceExpertSlot(discipline, index)
        }
    }

    fun hasSymmetricModel(modelIds: List<String>): Boolean =
        modelIds.isNotEmpty() && modelIds.distinct().size == 1

    fun turnLabel(turn: Int): String = when (turn) {
        1 -> "Tour 1 — Analyse disciplinaire isolée"
        2 -> "Tour 2 — Confrontation croisée"
        3 -> "Tour 3 — Arbitrage et synthèse des pistes sûres"
        else -> "Tour inconnu"
    }

    fun gracefulUnavailable(reason: String): String =
        "Débat multi-clés indisponible : $reason. Le livrable principal reste généré sans présenter d'avis d'experts fictifs."
}

/**
 * Chaque expert utilise le même modèle Gemini et une clé distincte.
 * Le routeur impose réellement le couple (pinnedModelId, pinnedKeyIndex).
 */
class ScienceExpertDebateOrchestrator(
    private val aiRouter: UnifiedAiRouter
) {
    suspend fun run(corpus: String, onProgress: (String) -> Unit): Result<String> = runCatching {
        require(corpus.isNotBlank()) { "Le corpus scientifique est vide." }
        val disciplines = ScienceDisciplineDetector.detect(corpus)
        require(disciplines.isNotEmpty()) { "Aucune discipline identifiable dans les résumés [DOC:...]." }

        val keyCount = aiRouter.availableGeminiApiKeyCount()
        require(keyCount > 0) { "Aucune clé API Gemini configurée." }
        val modelPin = aiRouter.commonGeminiModelPin()
            ?: error("Aucun modèle Gemini commun disponible sur les clés configurées (quota ou découverte indisponible).")
        val modelId = modelPin.first
        val modelApiVersion = modelPin.second
        val experts = ScienceExpertDebatePlan.experts(disciplines, keyCount)
        require(experts.isNotEmpty()) { "Aucun expert ne peut être instancié." }
        check(ScienceExpertDebatePlan.hasSymmetricModel(List(experts.size) { "$modelId@$modelApiVersion" })) {
            "Le collège ne peut pas garantir un modèle et une version API identiques."
        }

        onProgress("${ScienceExpertDebatePlan.turnLabel(1)} — ${experts.size} expert(s), modèle $modelId")
        val round1 = if (experts.size > 1) {
            coroutineScope {
                experts.map { expert ->
                    async { analyzeDiscipline(expert, modelId, modelApiVersion, corpus) }
                }.map { it.await() }
            }
        } else {
            experts.map { analyzeDiscipline(it, modelId, modelApiVersion, corpus) }
        }

        onProgress("${ScienceExpertDebatePlan.turnLabel(2)} — confrontation interdisciplinaire")
        val round2 = if (experts.size > 1) {
            coroutineScope {
                experts.map { expert ->
                    async {
                        val own = round1.first { it.discipline == expert.discipline }
                        val peers = round1.filterNot { it.discipline == expert.discipline }
                            .joinToString("\n\n") { "### ${it.discipline} (clé #${it.keyIndex + 1})\n${it.text}" }
                        val prompt = """
                            Tu es l'expert de discipline : ${expert.discipline}.
                            Même modèle pour tous les experts : $modelId. Tu es épinglé à la clé #${expert.pinnedKeyIndex + 1}.
                            ANALYSE INITIALE DE TA DISCIPLINE :
                            ${own.text}
                            ANALYSES DES CONFRÈRES À CONFRONTER :
                            $peers
                            Identifie les contradictions physiques ou techniques, les hypothèses incompatibles et les couplages inexplorés.
                            Propose au maximum deux pistes nouvelles à l'interface des domaines. Chaque piste doit être falsifiable, sourcée [DOC:ID] si issue du corpus, et accompagnée de limites et contraintes de sécurité.
                        """.trimIndent()
                        val result = aiRouter.generatePinned(prompt, modelId, expert.pinnedKeyIndex, modelApiVersion, temperature = 0.2)
                            .getOrThrow()
                        ExpertTurn(expert.discipline, expert.pinnedKeyIndex, result.text)
                    }
                }.map { it.await() }
            }
        } else {
            val expert = experts.single()
            val own = round1.single()
            val prompt = """
                Tu es l'unique expert disponible en ${expert.discipline}. Aucune analyse de confrère n'est disponible.
                Reprends ton analyse en explicitant les limites de cette absence de confrontation, les incertitudes et les couplages à vérifier.
                Propose au maximum deux pistes falsifiables, sans les présenter comme un consensus.
                CORPUS [DOC:...] :
                $corpus
                ANALYSE :
                ${own.text}
            """.trimIndent()
            val result = aiRouter.generatePinned(prompt, modelId, expert.pinnedKeyIndex, modelApiVersion, temperature = 0.2).getOrThrow()
            listOf(ExpertTurn(expert.discipline, expert.pinnedKeyIndex, result.text))
        }

        onProgress(ScienceExpertDebatePlan.turnLabel(3))
        val arbitrationPrompt = """
            Tu es l'arbitre scientifique. Le modèle utilisé par tous les experts est strictement $modelId.
            Consolide les analyses sans inventer de consensus.
            Produis obligatoirement :
            1. CONSENSUS ÉTABLI : uniquement les points étayés par les sources [DOC:ID].
            2. CONTRADICTIONS INTERDISCIPLINAIRES : désaccords, hypothèses incompatibles et données manquantes.
            3. NOUVELLES PISTES DE RECHERCHE SÛRES : au maximum deux pistes au total. Chaque proposition porte explicitement [HYPOTHÈSE DE RECHERCHE], un protocole de falsifiabilité, les résultats qui la réfuteraient et les contraintes de sécurité.
            Sépare strictement faits, interprétations et hypothèses. N'affirme aucune validation expérimentale non présente dans le corpus.
            DISCIPLINES : ${experts.joinToString { it.discipline }}
            ANALYSES DU TOUR 1 :
            ${round1.joinToString("\n\n") { "### ${it.discipline} [clé #${it.keyIndex + 1}]\n${it.text}" }}
            CONFRONTATIONS DU TOUR 2 :
            ${round2.joinToString("\n\n") { "### ${it.discipline} [clé #${it.keyIndex + 1}]\n${it.text}" }}
        """.trimIndent()
        val final = aiRouter.generatePinned(arbitrationPrompt, modelId, experts.first().pinnedKeyIndex, modelApiVersion, temperature = 0.15)
            .getOrThrow()

        buildString {
            append("Modèle commun : ").append(modelId).append("\n")
            append("Experts : ").append(experts.joinToString { "${it.discipline} (clé #${it.pinnedKeyIndex + 1})" }).append("\n\n")
            append("## Tour 1 — Analyses disciplinaires isolées\n")
            round1.forEach { append("### ").append(it.discipline).append("\n").append(it.text).append("\n\n") }
            append("## Tour 2 — Confrontations croisées\n")
            round2.forEach { append("### ").append(it.discipline).append("\n").append(it.text).append("\n\n") }
            append("## Tour 3 — Arbitrage et pistes sûres\n").append(final.text)
        }
    }

    private suspend fun analyzeDiscipline(
        expert: ScienceExpertSlot,
        modelId: String,
        modelApiVersion: String,
        corpus: String
    ): ExpertTurn {
        val prompt = """
            Tu es un expert scientifique en ${expert.discipline}. Analyse exclusivement le corpus fourni
            selon les lois, équations, paramètres, contraintes physiques et verrous de cette discipline.
            Ne conclus pas au-delà des données disponibles. Cite chaque affirmation documentaire [DOC:ID].
            Distingue faits, hypothèses, limites et données manquantes.
            CORPUS :
            $corpus
        """.trimIndent()
        val response = aiRouter.generatePinned(prompt, modelId, expert.pinnedKeyIndex, modelApiVersion, temperature = 0.2).getOrThrow()
        return ExpertTurn(expert.discipline, expert.pinnedKeyIndex, response.text)
    }

    private data class ExpertTurn(val discipline: String, val keyIndex: Int, val text: String)
}
