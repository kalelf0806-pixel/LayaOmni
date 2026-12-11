package com.bennoura.laya.cognition

import java.text.Normalizer
import java.time.Instant
import java.util.Locale

public enum class UtteranceKind { PHATIC_NOISE, EMOTIONAL_STATE, WORKING_HYPOTHESIS, FACTUAL_OR_CONCEPTUAL }
public enum class MemoryGateDecision { DISCARD_NOISE, TRANSIENT_CONTEXT_ONLY, PERSIST_NEW, MERGE_REVISION }

public data class ConversationalPrefilterResult(
    public val originalText: String, public val normalizedText: String, public val lemmas: List<String>,
    public val conceptKeys: Set<String>, public val profiles: List<LexiconPsycholinguisticProfile>,
    public val spatialAndQuantitativeConstraints: List<LexicalPrimitiveProjection>,
    public val utteranceKind: UtteranceKind, public val gateDecision: MemoryGateDecision, public val evaluatedAt: Instant
)

/** Deterministic lexical gate. It only analyses a turn and never writes to memory. */
public class ConversationalPrefilterEngine(private val lexicon: SqliteLexiconRepository) {
    private val stopWords = setOf("a", "ai", "as", "au", "aux", "avec", "ce", "ces", "dans", "de", "des", "du",
        "elle", "en", "et", "eux", "il", "ils", "je", "la", "le", "les", "leur", "lui", "ma", "mais", "me",
        "mes", "mon", "ne", "nos", "notre", "nous", "on", "ou", "par", "pas", "pour", "qu", "que", "qui",
        "sa", "se", "ses", "son", "sur", "ta", "te", "tes", "ton", "tu", "un", "une", "vos", "votre", "vous", "y")
    private val phatic = setOf("ok", "okay", "merci", "bonjour", "bonsoir", "salut", "coucou", "d accord",
        "parfait", "super", "oui", "non", "bien", "compris", "entendu", "au revoir")
    private val emotionalMarkers = setOf("peur", "angoisse", "anxieux", "anxieuse", "stress", "stresse",
        "triste", "colere", "furieux", "furieuse", "urgence", "panique", "fatigue", "heureux", "heureuse",
        "inquiet", "inquiete", "douleur")
    private val hypothesisMarkers = setOf("hypothese", "supposons", "supposition", "peut etre", "je pense que",
        "il semblerait", "imaginons", "probablement", "eventuellement")

    public fun analyze(text: String, recentConceptKeys: Set<String>, evaluatedAt: Instant): ConversationalPrefilterResult {
        require(text.isNotBlank()) { "A conversational turn cannot be blank" }
        val normalized = normalize(text)
        val rawTokens = TOKEN.findAll(normalized).map { it.value }.toList()
        val importer = LexiqueV4StreamingImporter()
        val projections = linkedSetOf<LexicalPrimitiveProjection>()
        importer.projectPrimitive(normalized)?.let(projections::add)
        rawTokens.forEach { importer.projectPrimitive(it)?.let(projections::add) }
        val lexicalEntries = rawTokens.asSequence()
            .filter { it !in stopWords || importer.projectPrimitive(it) != null }
            .distinct().flatMap { lexicon.searchMorphology(it).asSequence() }.toList()
        val lemmas = (lexicalEntries.map { normalize(it.lemma) } +
            rawTokens.filter { it !in stopWords || importer.projectPrimitive(it) != null })
            .filter(String::isNotBlank).distinct()
            .filter { it !in stopWords || importer.projectPrimitive(it) != null }.sorted()
        val profiles = lemmas.mapNotNull(lexicon::psycholinguisticProfile).distinctBy { it.word }.sortedBy { it.word }
        val keys = lemmas.map(::conceptKey).toSet()
        val recent = recentConceptKeys.map(::conceptKey).toSet()
        val kind = classify(normalized, rawTokens)
        val gate = when (kind) {
            UtteranceKind.PHATIC_NOISE -> MemoryGateDecision.DISCARD_NOISE
            UtteranceKind.EMOTIONAL_STATE, UtteranceKind.WORKING_HYPOTHESIS -> MemoryGateDecision.TRANSIENT_CONTEXT_ONLY
            UtteranceKind.FACTUAL_OR_CONCEPTUAL ->
                if (keys.any { it in recent }) MemoryGateDecision.MERGE_REVISION else MemoryGateDecision.PERSIST_NEW
        }
        return ConversationalPrefilterResult(text, normalized, lemmas, keys, profiles,
            projections.sortedWith(compareBy<LexicalPrimitiveProjection> { it.kind.name }.thenBy { it.primitiveId }),
            kind, gate, evaluatedAt)
    }

    private fun classify(normalized: String, tokens: List<String>): UtteranceKind {
        val phrase = normalized.replace(Regex("\\s+"), " ")
        if (phrase in phatic || tokens.isNotEmpty() && tokens.all { it in phatic }) return UtteranceKind.PHATIC_NOISE
        if (hypothesisMarkers.any { phrase.contains(it) }) return UtteranceKind.WORKING_HYPOTHESIS
        if (tokens.any { it in emotionalMarkers }) return UtteranceKind.EMOTIONAL_STATE
        return UtteranceKind.FACTUAL_OR_CONCEPTUAL
    }

    private fun normalize(value: String): String = Normalizer.normalize(
        value.lowercase(Locale.ROOT).replace('’', '\'').trim(), Normalizer.Form.NFD
    ).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        .replace(Regex("[^\\p{L}\\p{N}' -]+"), " ").replace(Regex("\\s+"), " ").trim()
    private fun conceptKey(value: String): String = normalize(value).replace(' ', '_')
    private companion object { val TOKEN = Regex("[\\p{L}\\p{N}]+(?:['’-][\\p{L}\\p{N}]+)*") }
}

public enum class ResolutionStopReason { COMPLETENESS_REACHED, CONVERGED, MAX_ITERATIONS }
public enum class ExecutionReadinessStatus { GUIDANCE_ONLY_UNAPPROVED }

public data class GuidanceStep(public val order: Int, public val title: String, public val description: String,
    public val preconditions: List<String>)

public data class StructuredGuidancePlan(
    public val goalSummary: String, public val steps: List<GuidanceStep>,
    public val requiredToolsAndResources: List<String>, public val requiredKnowledge: List<String>,
    public val safetyRisksAndPrecautions: List<String>,
    public val spatialAndQuantitativeConstraints: List<LexicalPrimitiveProjection>,
    public val executionReadiness: ExecutionReadinessStatus
)

public data class IterativeKnowledgeResolution(
    public val occupations: List<RomeImportedOccupation>, public val discoveredTerms: Set<String>,
    public val semanticAssociations: Set<String>, public val lexicalProfiles: List<LexiconPsycholinguisticProfile>,
    public val iterationsExecuted: Int, public val stopReason: ResolutionStopReason,
    public val plan: StructuredGuidancePlan
)

/** Bounded, deterministic, read-only expansion over ROME FTS5 and Lexique associations. */
public class IterativeKnowledgeResolver(
    private val lexicon: SqliteLexiconRepository, private val rome: SqliteRomeRepository,
    private val prefilter: ConversationalPrefilterEngine, private val maxIterations: Int = 5
) {
    init { require(maxIterations > 0) }

    public fun resolve(request: String, recentConceptKeys: Set<String>, evaluatedAt: Instant): IterativeKnowledgeResolution {
        require(request.isNotBlank())
        val initial = prefilter.analyze(request, recentConceptKeys, evaluatedAt)
        val discoveredTerms = sortedSetOf<String>().apply { addAll(initial.lemmas) }
        val visitedTerms = sortedSetOf<String>()
        val semanticAssociations = sortedSetOf<String>()
        val occupationsByCode = sortedMapOf<String, RomeImportedOccupation>()
        val profilesByWord = sortedMapOf<String, LexiconPsycholinguisticProfile>()
        initial.profiles.forEach { profilesByWord[it.word] = it }
        var frontier = initial.lemmas.toSortedSet()
        var iterations = 0
        var stopReason = ResolutionStopReason.MAX_ITERATIONS

        while (iterations < maxIterations) {
            iterations++
            val beforeTerms = discoveredTerms.size
            val beforeOccupations = occupationsByCode.size
            val beforeProfiles = profilesByWord.size
            val current = frontier.filter { visitedTerms.add(it) }.sorted()
            if (current.isEmpty()) { stopReason = ResolutionStopReason.CONVERGED; break }
            val hits = current.flatMap { rome.search(it, 100) }
                .distinctBy { Triple(it.entityType, it.referenceCode, it.title) }
                .sortedWith(compareBy<RomeSearchHit> { it.entityType }.thenBy { it.referenceCode }.thenBy { it.title })
            hits.filter { it.entityType == "metier" || it.entityType == "appellation" }
                .map { it.referenceCode }.distinct().sorted().forEach { code ->
                    if (code !in occupationsByCode) rome.occupationByCode(code, evaluatedAt)?.let {
                        occupationsByCode[code] = enforceUnapproved(it)
                    }
                }
            val nextTerms = sortedSetOf<String>()
            hits.forEach { hit ->
                tokenize(hit.title + " " + hit.content).filter { it !in visitedTerms && it !in STOP_WORDS }
                    .forEach(nextTerms::add)
            }
            current.forEach { term ->
                lexicon.psycholinguisticProfile(term)?.let { profilesByWord[it.word] = it }
                lexicon.searchSemanticAssociations(term, 50).forEach { hit ->
                    profilesByWord[hit.profile.word] = hit.profile
                    addAssociations(hit.profile.associations, visitedTerms, nextTerms, semanticAssociations)
                }
                addAssociations(profilesByWord[term]?.associations.orEmpty(), visitedTerms, nextTerms, semanticAssociations)
            }
            discoveredTerms.addAll(nextTerms)
            if (isComplete(occupationsByCode.values.toList())) {
                stopReason = ResolutionStopReason.COMPLETENESS_REACHED
                break
            }
            val changed = discoveredTerms.size != beforeTerms ||
                occupationsByCode.size != beforeOccupations || profilesByWord.size != beforeProfiles
            if (!changed || nextTerms.isEmpty()) { stopReason = ResolutionStopReason.CONVERGED; break }
            frontier = nextTerms
        }
        val occupations = occupationsByCode.values.toList()
        return IterativeKnowledgeResolution(occupations, discoveredTerms, semanticAssociations,
            profilesByWord.values.toList(), iterations, stopReason,
            buildPlan(request, occupations, initial.spatialAndQuantitativeConstraints))
    }

    private fun addAssociations(associations: List<String>, visited: Set<String>, next: MutableSet<String>,
        all: MutableSet<String>) {
        associations.forEach { association ->
            val normalized = normalize(association)
            if (normalized.isNotBlank()) {
                all += normalized
                tokenize(normalized).filter { it !in visited && it !in STOP_WORDS }.forEach(next::add)
            }
        }
    }

    private fun isComplete(occupations: List<RomeImportedOccupation>): Boolean =
        occupations.any { occupation ->
            occupation.competencies.any { it.method.isNotBlank() } &&
                occupation.competencies.any { it.requiredResources.isNotEmpty() } &&
                occupation.competencies.any { it.risks.isNotEmpty() }
        }

    private fun buildPlan(request: String, occupations: List<RomeImportedOccupation>,
        projections: List<LexicalPrimitiveProjection>): StructuredGuidancePlan {
        val competencies = occupations.flatMap { it.competencies }.distinctBy { it.id }
            .sortedWith(compareBy<CognitiveCompetency> { it.domain }.thenBy { it.name })
            .map { it.copy(approvalStatus = CompetencyApprovalStatus.DRAFT,
                validationTests = it.validationTests.map { test ->
                    test.copy(outcome = CompetencyTestOutcome.NOT_RUN, lastRunAt = null)
                }) }
        val steps = competencies.mapIndexed { index, competency ->
            GuidanceStep(index + 1, competency.name, competency.method, competency.preconditions.distinct().sorted())
        }
        val resources = competencies.flatMap { it.requiredResources }.distinct().sorted()
        val risks = competencies.flatMap { it.risks }.distinct().sorted()
        val knowledge = occupations.flatMap { occupation ->
            occupation.concept.definitions.values.flatMap { definition ->
                definition.lineSequence().filter { it.contains("Savoirs associés :", true) }
                    .flatMap { it.substringAfter(':').split(';').asSequence() }
                    .map(String::trim).filter(String::isNotBlank).toList()
            }
        }.distinct().sorted()
        val domains = occupations.map { occupation ->
            val label = occupation.concept.labels["fr"] ?: occupation.romeCode
            label + " (" + occupation.romeCode + ")"
        }.distinct().sorted()
        val goal = request.trim() + if (domains.isEmpty()) "" else " — domaines ROME : " + domains.joinToString(", ")
        val safety = if (competencies.isEmpty()) emptyList() else listOf(
            "Compétences ROME importées non approuvées : DRAFT / NOT_RUN.",
            "Aucune exécution physique n'est autorisée par ce plan.",
            "Une validation humaine explicite (APPROVED) et une validation indépendante par safety-core sont requises avant toute commande d'actionneur."
        )
        return StructuredGuidancePlan(goal, steps, resources, knowledge, (risks + safety).distinct().sorted(),
            projections.distinct().sortedWith(compareBy<LexicalPrimitiveProjection> { it.kind.name }.thenBy { it.primitiveId }),
            ExecutionReadinessStatus.GUIDANCE_ONLY_UNAPPROVED)
    }

    private fun enforceUnapproved(occupation: RomeImportedOccupation): RomeImportedOccupation =
        occupation.copy(competencies = occupation.competencies.map { competency ->
            competency.copy(approvalStatus = CompetencyApprovalStatus.DRAFT,
                validationTests = competency.validationTests.map { it.copy(outcome = CompetencyTestOutcome.NOT_RUN, lastRunAt = null) })
        })

    private fun tokenize(value: String): List<String> = TOKEN.findAll(normalize(value))
        .map { it.value }.filter { it !in STOP_WORDS }.distinct().sorted()
    private fun normalize(value: String): String = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
    private companion object {
        val TOKEN = Regex("[\\p{L}\\p{N}]+")
        val STOP_WORDS = setOf("a", "au", "aux", "avec", "ce", "de", "des", "du", "en", "et", "la", "le",
            "les", "ou", "par", "pour", "sur", "un", "une", "dans", "qui", "que")
    }
}
