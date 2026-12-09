package com.bennoura.laya.skills.science

import com.bennoura.laya.core.ai.AiMode
import com.bennoura.laya.core.ai.UnifiedAiRouter
import com.bennoura.laya.core.db.MedicalRecord
import com.bennoura.laya.core.db.OfflineVaultReader
import com.bennoura.laya.core.pdf.NativePdfRenderer
import com.bennoura.laya.core.pdf.PdfBlock
import com.bennoura.laya.core.security.SecretVault
import com.bennoura.laya.core.storage.StorageGuard
import java.io.File
import kotlin.math.abs

enum class AkinatorAnswer(val label: String) {
    YES("Oui"), NO("Non"), UNKNOWN("Ne sais pas")
}

data class AkinatorQuestion(
    val key: String,
    val label: String,
    val prompt: String
)

data class AkinatorTurn(
    val question: String,
    val answer: AkinatorAnswer
)

data class ScoredCandidate(
    val record: MedicalRecord,
    val score: Double,
    val confidencePct: Int,
    val matchedClues: List<String>
)

data class AkinatorSession(
    val initialQuery: String,
    val allCandidates: List<MedicalRecord>,
    val scores: Map<Long, Double>,
    val askedKeys: Set<String>,
    val history: List<AkinatorTurn>,
    val currentQuestion: AkinatorQuestion?,
    val topResults: List<ScoredCandidate>,
    val finished: Boolean
)

class MedicalAkinatorEngine(
    private val vault: SecretVault,
    private val reader: OfflineVaultReader,
    private val aiRouter: UnifiedAiRouter,
    private val pdfRenderer: NativePdfRenderer,
    private val storageGuard: StorageGuard
) {
    private val curatedClues = listOf(
        "fievre" to ("Fièvre / température élevée" to listOf("fièvre", "fievre", "hyperthermie", "fébrile", "febrile")),
        "douleur_thorax" to ("Douleur thoracique / poitrine" to listOf("thoracique", "poitrine", "thorax", "angineux")),
        "dyspnee" to ("Essoufflement / gêne respiratoire" to listOf("dyspnée", "dyspnee", "essoufflement", "respiratoire", "polypnée")),
        "cephalees" to ("Maux de tête / céphalées" to listOf("céphalée", "cephalee", "maux de tête", "migraine")),
        "nausees" to ("Nausées ou vomissements" to listOf("nausée", "nausee", "vomissement")),
        "fatigue" to ("Fatigue intense / asthénie" to listOf("fatigue", "asthénie", "asthenie", "épuisement")),
        "oedeme" to ("Gonflement / œdème localisé" to listOf("œdème", "oedeme", "gonflement", "tuméfaction")),
        "eruption" to ("Éruption cutanée / rougeur / prurit" to listOf("éruption", "eruption", "cutané", "cutanee", "érythème", "prurit", "rougeur")),
        "vertige" to ("Vertiges ou troubles de l'équilibre" to listOf("vertige", "équilibre", "equilibre", "ataxie")),
        "vision" to ("Troubles de la vision" to listOf("vision", "visuel", "diplopie", "flou", "cécité")),
        "toux" to ("Toux sèche ou grasse" to listOf("toux", "expectoration", "crachat")),
        "diarrhee" to ("Troubles digestifs / diarrhée" to listOf("diarrhée", "diarrhee", "abdominal", "abdominale", "transit")),
        "articulaire" to ("Douleur articulaire ou musculaire" to listOf("articulaire", "arthralgie", "myalgie", "musculaire", "raideur")),
        "neuro" to ("Fourmillements / déficit moteur ou sensitif" to listOf("paresthésie", "engourdissement", "paralysie", "faiblesse", "hémiparésie")),
        "chronique" to ("Évolution chronique ou récidivante" to listOf("chronique", "récidivant", "progressif", "progressive"))
    )

    private val dynamicStopWords = setOf(
        "avec", "dans", "pour", "sans", "plus", "chez", "cette", "sont", "peut", "être", "etre",
        "comme", "mais", "entre", "sous", "tres", "très", "souvent", "parfois", "absence", "présence",
        "presence", "signe", "signes", "symptome", "symptômes", "symptomes", "patient", "maladie",
        "douleur", "douleurs", "trouble", "troubles", "modéré", "modere", "sévère", "severe",
        "légère", "legere", "normal", "normale", "aucun", "aucune", "associé", "associee"
    )

    // Zéro chemin en dur : la base médicale vit dans Memoire/ (le
    // chemin configuré dans les réglages reste prioritaire).
    fun resolveDbPath(): String = listOf(
        vault.getMedicalDbPath(),
        File(storageGuard.memoireDir, "medical_fts.db").absolutePath
    ).firstOrNull { File(it).exists() } ?: File(storageGuard.memoireDir, "medical_fts.db").absolutePath

    suspend fun searchByDiseaseName(query: String, limit: Int = 10): Result<List<MedicalRecord>> =
        reader.searchDiseasesByName(resolveDbPath(), query, limit)

    suspend fun startAkinator(symptomsQuery: String): Result<AkinatorSession> {
        val records = reader.searchBySymptoms(resolveDbPath(), symptomsQuery, limit = 40)
            .getOrElse { return Result.failure(it) }
        if (records.isEmpty()) {
            return Result.failure(IllegalStateException("Aucune pathologie trouvée pour ces symptômes dans medical_fts.db."))
        }
        val tokens = reader.tokenizeFts(symptomsQuery)
        val initialScores = records.mapIndexed { idx, rec ->
            val clin = rec.clinicalText().lowercase()
            val hits = tokens.count { it in clin }
            val richness = listOf("Symptome", "Signe_clinique", "Motif_consultation", "Methode_traitement")
                .count { rec.field(it).isNotBlank() } * 0.35
            val rankBonus = ((records.size - idx).toDouble() / records.size) * 1.5
            rec.rowId to (1.0 + hits * 2.0 + richness + rankBonus)
        }.toMap()

        val asked = tokens.map { "tok:$it" }.toMutableSet()
        val nextQ = pickNextQuestion(records, initialScores, asked)
        val top = buildTopResults(records, initialScores)
        return Result.success(
            AkinatorSession(
                initialQuery = symptomsQuery,
                allCandidates = records,
                scores = initialScores,
                askedKeys = asked,
                history = emptyList(),
                currentQuestion = nextQ,
                topResults = top,
                finished = nextQ == null || records.size == 1
            )
        )
    }

    fun answerQuestion(session: AkinatorSession, answer: AkinatorAnswer): AkinatorSession {
        val q = session.currentQuestion ?: return session.copy(finished = true)
        val nextAsked = session.askedKeys + q.key
        val nextHistory = session.history + AkinatorTurn(q.label, answer)

        val updatedScores = session.scores.toMutableMap()
        if (answer != AkinatorAnswer.UNKNOWN) {
            for (rec in session.allCandidates) {
                val matched = matchesQuestionKey(rec, q.key)
                val cur = updatedScores[rec.rowId] ?: 0.0
                val delta = when (answer) {
                    AkinatorAnswer.YES -> if (matched) 3.2 else -1.2
                    AkinatorAnswer.NO -> if (matched) -2.8 else 0.6
                    AkinatorAnswer.UNKNOWN -> 0.0
                }
                updatedScores[rec.rowId] = cur + delta
            }
        }

        val top = buildTopResults(session.allCandidates, updatedScores)
        val shouldStop = nextHistory.size >= 10 ||
            (top.size >= 2 && (top[0].score - top[1].score) >= 6.5 && nextHistory.size >= 3)
        val nextQ = if (shouldStop) null else pickNextQuestion(session.allCandidates, updatedScores, nextAsked)

        return session.copy(
            scores = updatedScores,
            askedKeys = nextAsked,
            history = nextHistory,
            currentQuestion = nextQ,
            topResults = top,
            finished = nextQ == null || shouldStop
        )
    }

    private fun pickNextQuestion(
        candidates: List<MedicalRecord>,
        scores: Map<Long, Double>,
        asked: Set<String>
    ): AkinatorQuestion? {
        val activePool = candidates
            .sortedByDescending { scores[it.rowId] ?: 0.0 }
            .take(18)
        if (activePool.size <= 1) return null

        val target = activePool.size / 2.0
        var best: Pair<AkinatorQuestion, Double>? = null

        // 1. Pistes cliniques canoniques
        for ((key, pair) in curatedClues) {
            val fullKey = "cur:$key"
            if (fullKey in asked) continue
            val count = activePool.count { matchesQuestionKey(it, fullKey) }
            if (count in 1 until activePool.size) {
                val dist = abs(count - target)
                val q = AkinatorQuestion(fullKey, pair.first, "Présentez-vous ce signe ou symptôme : ${pair.first} ?")
                if (best == null || dist < best.second) best = q to dist
            }
        }
        if (best != null && best.second <= activePool.size * 0.35) return best.first

        // 2. Termes discriminants dynamiques extraits des fiches candidates réelles
        val tokenFreq = mutableMapOf<String, Int>()
        val tokenSourceCol = mutableMapOf<String, String>()
        val inspectCols = listOf("Symptome", "Signe_clinique", "Localisation_anatomique", "Terrain", "Motif_consultation")

        for (rec in activePool) {
            val seenInRec = mutableSetOf<String>()
            for (col in inspectCols) {
                val text = rec.field(col).lowercase()
                if (text.isBlank()) continue
                val toks = text.replace(Regex("[^a-zà-ÿ0-9]+"), " ").trim().split(Regex("\\s+"))
                for (t in toks) {
                    if (t.length >= 5 && t !in dynamicStopWords && "tok:$t" !in asked && seenInRec.add(t)) {
                        tokenFreq[t] = (tokenFreq[t] ?: 0) + 1
                        tokenSourceCol.putIfAbsent(t, col)
                    }
                }
            }
        }

        for ((tok, cnt) in tokenFreq) {
            if (cnt !in 1 until activePool.size) continue
            val dist = abs(cnt - target)
            val col = tokenSourceCol[tok].orEmpty()
            val prompt = when (col) {
                "Localisation_anatomique" -> "La zone concernée touche-t-elle : « $tok » ?"
                "Terrain" -> "Le terrain / profil patient correspond-il à : « $tok » ?"
                else -> "Notez-vous le symptôme ou critère : « $tok » ?"
            }
            val q = AkinatorQuestion("tok:$tok", tok, prompt)
            if (best == null || dist < best.second) best = q to dist
        }
        return best?.first
    }

    private fun matchesQuestionKey(rec: MedicalRecord, key: String): Boolean {
        val hay = rec.clinicalText().lowercase()
        if (key.startsWith("cur:")) {
            val id = key.removePrefix("cur:")
            val words = curatedClues.firstOrNull { it.first == id }?.second?.second ?: return false
            return words.any { it in hay }
        }
        if (key.startsWith("tok:")) {
            val tok = key.removePrefix("tok:")
            return tok in hay
        }
        return false
    }

    private fun buildTopResults(candidates: List<MedicalRecord>, scores: Map<Long, Double>): List<ScoredCandidate> {
        val sorted = candidates.sortedByDescending { scores[it.rowId] ?: 0.0 }.take(5)
        if (sorted.isEmpty()) return emptyList()
        val maxS = (scores[sorted.first().rowId] ?: 1.0).coerceAtLeast(1.0)
        val minS = (scores[sorted.last().rowId] ?: 0.0)
        val span = (maxS - minS).coerceAtLeast(1.0)

        return sorted.mapIndexed { idx, rec ->
            val sc = scores[rec.rowId] ?: 0.0
            val pct = if (sorted.size == 1) 95 else (45 + ((sc - minS) / span * 50.0)).toInt().coerceIn(20, 98) - idx * 2
            val clues = listOf("Symptome", "Signe_clinique", "Localisation_anatomique")
                .mapNotNull { c -> rec.field(c).takeIf { it.isNotBlank() }?.let { "$c: ${it.take(90)}" } }
            ScoredCandidate(rec, sc, pct.coerceIn(15, 99), clues)
        }
    }

    suspend fun explainRecordWithAi(record: MedicalRecord, symptomContext: String = ""): Result<String> {
        val prompt = buildString {
            append("Tu es un assistant documentaire médical pédagogique (hors avis médical personnalisé).\n")
            if (symptomContext.isNotBlank()) append("Symptômes / contexte recherché : $symptomContext\n\n")
            append("Explique de manière claire, structurée et accessible cette fiche issue de medical_fts.db :\n")
            append("1. Ce qu'est la pathologie\n2. Principaux symptômes et signes d'alerte\n3. Examens et diagnostic différentiel\n4. Options de prise en charge documentées\n")
            append("Termine toujours par un rappel invitant à consulter un médecin.\n\n")
            append(record.toDetailedMarkdown().take(10_000))
        }
        return aiRouter.generate(prompt, mode = AiMode.FAST_ECONOMY, allowLocalFallback = true)
            .map { "${it.text}\n\n_(Moteur : ${it.modelUsed})_" }
    }

    suspend fun exportToPdf(
        title: String,
        record: MedicalRecord?,
        session: AkinatorSession? = null,
        aiExplanation: String? = null
    ): File {
        val safeSlug = title.replace(Regex("[^A-Za-zÀ-ÿ0-9]+"), "_").trim('_').take(35).ifBlank { "Fiche" }
        val ts = System.currentTimeMillis() / 1000
        val atomicMedDir = File(storageGuard.scienceMedicalDir, "${safeSlug}_$ts").apply { mkdirs() }
        val outFile = File(atomicMedDir, "Medical_${safeSlug}_$ts.pdf")
        val blocks = mutableListOf<PdfBlock>()
        blocks += PdfBlock.Header(
            leftTitle = title,
            leftHeadline = record?.nature?.ifBlank { "Fiche Clinique Hors-Ligne" } ?: "Orientation Akinator Médical",
            leftSub = listOfNotNull(
                record?.cim10?.takeIf { it.isNotBlank() }?.let { "CIM-10 : $it" },
                record?.specialite?.takeIf { it.isNotBlank() }?.let { "Spécialité : $it" }
            ).joinToString("  |  ").ifBlank { "Source : medical_fts.db" },
            rightBadge = "DOCUMENTAIRE",
            rightSub = "Usage informatif uniquement\nConsulter un médecin"
        )

        if (session != null) {
            blocks += PdfBlock.Section("SYMPTÔMES & INTERROGATOIRE AKINATOR")
            blocks += PdfBlock.Paragraph(session.initialQuery, boldPrefix = "Symptômes initiaux : ")
            session.history.forEach { t ->
                blocks += PdfBlock.Bullet(t.answer.label, t.question)
            }
            if (session.topResults.isNotEmpty()) {
                blocks += PdfBlock.Section("PATHOLOGIES CANDIDATES CLASSÉES")
                session.topResults.forEach { sc ->
                    blocks += PdfBlock.Bullet("${sc.confidencePct}% — ${sc.record.nom}", "${sc.record.nature} ${if (sc.record.cim10.isNotBlank()) "(${sc.record.cim10})" else ""}")
                }
            }
        }

        if (!aiExplanation.isNullOrBlank()) {
            blocks += PdfBlock.Section("SYNTHÈSE EXPLICATIVE")
            aiExplanation.lines().map { it.trim() }.filter { it.isNotBlank() }.forEach { ln ->
                when {
                    ln.startsWith("#") -> blocks += PdfBlock.Paragraph("", boldPrefix = ln.trimStart('#', ' '))
                    ln.startsWith("- ") || ln.startsWith("* ") -> blocks += PdfBlock.Bullet("", ln.drop(2))
                    else -> blocks += PdfBlock.Paragraph(ln)
                }
            }
        }

        if (record != null) {
            val mdLines = record.toDetailedMarkdown().lines()
            for (raw in mdLines) {
                val ln = raw.trim()
                when {
                    ln.isEmpty() || ln.startsWith("# ") -> continue
                    ln.startsWith("## ") -> blocks += PdfBlock.Section(ln.removePrefix("## ").uppercase())
                    ln.startsWith("- **") -> {
                        val rest = ln.removePrefix("- **")
                        val endBold = rest.indexOf("**")
                        if (endBold > 0) {
                            val k = rest.substring(0, endBold)
                            val v = rest.substring(endBold + 2).trimStart(':', ' ')
                            blocks += PdfBlock.Bullet(k, v)
                        } else blocks += PdfBlock.Bullet("", ln.drop(2))
                    }
                    else -> blocks += PdfBlock.Paragraph(ln)
                }
            }
        }
        return pdfRenderer.renderBlocksToPdf(blocks, outFile)
    }
}
