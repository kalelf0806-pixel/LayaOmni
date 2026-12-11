package com.bennoura.laya.cognition

import java.time.Instant

public enum class UtteranceKind { PHATIC_NOISE, EMOTIONAL_STATE, WORKING_HYPOTHESIS, FACTUAL_OR_CONCEPTUAL }
public enum class MemoryGateDecision { DISCARD_NOISE, TRANSIENT_CONTEXT_ONLY, PERSIST_NEW, MERGE_REVISION }

public data class ConversationalPrefilterResult(
    public val originalText: String, public val normalizedText: String, public val lemmas: List<String>,
    public val conceptKeys: Set<String>, public val profiles: List<LexiconPsycholinguisticProfile>,
    public val spatialAndQuantitativeConstraints: List<LexicalPrimitiveProjection>,
    public val utteranceKind: UtteranceKind, public val gateDecision: MemoryGateDecision, public val evaluatedAt: Instant
)

/** Deterministic lexical gate. It only analyses a turn and never writes to memory. */
public class ConversationalPrefilterEngine(
    private val lexicon: SqliteLexiconRepository,
    private val config: PrefilterConfig = PrefilterConfig()
) {
    public fun analyze(
        text: String,
        recentConceptKeys: Set<String>,
        evaluatedAt: Instant
    ): ConversationalPrefilterResult {
        require(text.isNotBlank()) { "A conversational turn cannot be blank" }
        require(text.length <= config.maximumInputCharacters) {
            "Conversational turn exceeds the configured character limit of " + config.maximumInputCharacters
        }
        // Preserve diacritics for exact indexed Lexique lookups; deaccent only for policy matching.
        val normalized = LexicalTokenPolicy.normalize(text)
        val surfaceText = text.lowercase(java.util.Locale.ROOT).replace('’', '\'')
            .replace(Regex("[^\\p{L}\\p{N}' -]+"), " ")
            .replace(Regex("\\s+"), " ").trim()
        val rawTokens = TOKEN.findAll(surfaceText).take(config.maximumAnalyzedTokens + 1)
            .map { it.value }.toList()
        require(rawTokens.size <= config.maximumAnalyzedTokens) {
            "Conversational turn exceeds the configured token limit of " + config.maximumAnalyzedTokens
        }
        val policyTokens = rawTokens.map(LexicalTokenPolicy::normalize)
        val projections = LexicalPrimitiveVocabulary.projectAllInText(normalized)
        val retainedTokens = rawTokens.filter(config::shouldRetain)
        val lexicalEntries = retainedTokens.asSequence()
            .filter { LexicalPrimitiveVocabulary.project(it) == null }
            .distinct()
            .flatMap { lexicon.searchMorphology(it, config.morphologyLimit).asSequence() }
            .toList()
        val lemmas = (lexicalEntries.map { it.lemma.trim().lowercase(java.util.Locale.ROOT) } + retainedTokens)
            .filter(config::shouldRetain)
            .distinct()
            .sorted()
        val profiles = lemmas.mapNotNull(lexicon::psycholinguisticProfile)
            .distinctBy { it.word }.sortedBy { it.word }
        val keys = lemmas.map(::conceptKey).toSet()
        val recent = recentConceptKeys.map(::conceptKey).toSet()
        val kind = classify(normalized, policyTokens)
        val gate = when (kind) {
            UtteranceKind.PHATIC_NOISE -> MemoryGateDecision.DISCARD_NOISE
            UtteranceKind.EMOTIONAL_STATE, UtteranceKind.WORKING_HYPOTHESIS ->
                MemoryGateDecision.TRANSIENT_CONTEXT_ONLY
            UtteranceKind.FACTUAL_OR_CONCEPTUAL ->
                if (keys.any { it in recent }) MemoryGateDecision.MERGE_REVISION
                else MemoryGateDecision.PERSIST_NEW
        }
        return ConversationalPrefilterResult(
            text, normalized, lemmas, keys, profiles, projections, kind, gate, evaluatedAt
        )
    }

    private fun classify(normalized: String, tokens: List<String>): UtteranceKind {
        if (normalized in config.phaticPhrases || (tokens.isNotEmpty() && tokens.all { it in config.phaticPhrases })) {
            return UtteranceKind.PHATIC_NOISE
        }
        if (config.hypothesisMarkers.any(normalized::contains)) return UtteranceKind.WORKING_HYPOTHESIS
        if (tokens.any { it in config.emotionalMarkers }) return UtteranceKind.EMOTIONAL_STATE
        return UtteranceKind.FACTUAL_OR_CONCEPTUAL
    }

    private fun conceptKey(value: String): String =
        LexicalTokenPolicy.normalize(value).replace(' ', '_')

    private companion object {
        val TOKEN: Regex = Regex("[\\p{L}\\p{N}]+(?:['’-][\\p{L}\\p{N}]+)*")
    }
}

public enum class ResolutionStopReason { COMPLETENESS_REACHED, CONVERGED, MAX_ITERATIONS, MAX_DISCOVERED_TERMS }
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
    private val lexicon: SqliteLexiconRepository,
    private val rome: SqliteRomeRepository,
    private val prefilter: ConversationalPrefilterEngine,
    private val config: ResolverConfig = ResolverConfig()
) {
    public constructor(
        lexicon: SqliteLexiconRepository,
        rome: SqliteRomeRepository,
        prefilter: ConversationalPrefilterEngine,
        maxIterations: Int
    ) : this(lexicon, rome, prefilter, ResolverConfig(maxIterations = maxIterations))

    public fun resolve(request: String, recentConceptKeys: Set<String>, evaluatedAt: Instant): IterativeKnowledgeResolution {
        require(request.isNotBlank())
        val initial = prefilter.analyze(request, recentConceptKeys, evaluatedAt)
        val discoveredTerms = sortedSetOf<String>().apply { addAll(initial.lemmas) }
        val visitedTerms = sortedSetOf<String>()
        val semanticAssociations = sortedSetOf<String>()
        val occupationsByCode = sortedMapOf<String, RomeImportedOccupation>()
        val profilesByWord = sortedMapOf<String, LexiconPsycholinguisticProfile>()
        val expandedProfiles = mutableSetOf<String>()
        initial.profiles.forEach { profilesByWord[it.word] = it }
        require(discoveredTerms.size <= config.maximumDiscoveredTerms) {
            "Initial conversational terms exceed the configured discovery limit"
        }
        var frontier = initial.lemmas.filter { LexicalPrimitiveVocabulary.project(it) == null }.toSortedSet()
        var iterations = 0
        var stopReason = ResolutionStopReason.MAX_ITERATIONS

        while (iterations < config.maxIterations) {
            iterations++
            val beforeTerms = discoveredTerms.size
            val beforeOccupations = occupationsByCode.size
            val beforeProfiles = profilesByWord.size
            val current = frontier.filter { visitedTerms.add(it) }.sorted()
            if (current.isEmpty()) { stopReason = ResolutionStopReason.CONVERGED; break }
            val hits = current.flatMap { rome.search(it, config.romeSearchLimit) }
                .distinctBy { Triple(it.entityType, it.referenceCode, it.title) }
                .sortedWith(compareBy<RomeSearchHit> { it.entityType }.thenBy { it.referenceCode }.thenBy { it.title })
            hits.filter { it.entityType == "metier" || it.entityType == "appellation" }
                .map { it.referenceCode }.distinct().sorted().forEach { code ->
                    if (code !in occupationsByCode) rome.occupationByCode(code, evaluatedAt)?.let {
                        occupationsByCode[code] = RomeDraftCompetencyFactory.enforceDraft(it)
                    }
                }
            val nextTerms = sortedSetOf<String>()
            hits.forEach { hit ->
                tokenize(hit.title + " " + hit.content).filter { it !in visitedTerms && LexicalTokenPolicy.shouldRetain(it) }
                    .forEach(nextTerms::add)
            }
            current.forEach { term ->
                val profilesToExpand = mutableListOf<LexiconPsycholinguisticProfile>()
                profilesByWord[term]?.let(profilesToExpand::add)
                if (term !in profilesByWord) {
                    lexicon.psycholinguisticProfile(term)?.let { profile ->
                        if (profilesByWord.putIfAbsent(profile.word, profile) == null) {
                            profilesToExpand += profile
                        }
                    }
                }
                lexicon.searchSemanticAssociations(term, config.semanticAssociationLimit).forEach { hit ->
                    val profile = profilesByWord.putIfAbsent(hit.profile.word, hit.profile) ?: hit.profile
                    profilesToExpand += profile
                }
                profilesToExpand.distinctBy { it.word }
                    .filter { expandedProfiles.add(it.word) }
                    .forEach { profile ->
                        addAssociations(profile.associations, visitedTerms, nextTerms, semanticAssociations)
                    }
            }
            val remainingTerms = config.maximumDiscoveredTerms - discoveredTerms.size
            val acceptedNextTerms = nextTerms.take(remainingTerms.coerceAtLeast(0)).toSortedSet()
            discoveredTerms.addAll(acceptedNextTerms)
            if (isComplete(occupationsByCode.values.toList())) {
                stopReason = ResolutionStopReason.COMPLETENESS_REACHED
                break
            }
            if (acceptedNextTerms.size < nextTerms.size) {
                stopReason = ResolutionStopReason.MAX_DISCOVERED_TERMS
                break
            }
            val changed = discoveredTerms.size != beforeTerms ||
                occupationsByCode.size != beforeOccupations || profilesByWord.size != beforeProfiles
            if (!changed || acceptedNextTerms.isEmpty()) {
                stopReason = ResolutionStopReason.CONVERGED
                break
            }
            frontier = acceptedNextTerms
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
                tokenize(normalized).filter { it !in visited && LexicalTokenPolicy.shouldRetain(it) }.forEach(next::add)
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
        val competencies = occupations.flatMap { it.competencies }
            .distinctBy { it.id }
            .sortedWith(compareBy<CognitiveCompetency> { it.domain }.thenBy { it.name })
            .map(RomeDraftCompetencyFactory::enforceDraft)
        val steps = competencies.mapIndexed { index, competency ->
            GuidanceStep(index + 1, competency.name, competency.method, competency.preconditions.distinct().sorted())
        }
        val resources = competencies.flatMap { it.requiredResources }.distinct().sorted()
        val risks = competencies.flatMap { it.risks }.distinct().sorted()
        val knowledge = occupations.flatMap { occupation ->
            occupation.concept.definitions.values.flatMap { definition ->
                definition.lineSequence().filter { it.contains(config.knowledgeMetadataPrefix, true) }
                    .flatMap { it.substringAfter(config.knowledgeMetadataPrefix).trim().split(';').asSequence() }
                    .map(String::trim).filter(String::isNotBlank).toList()
            }
        }.distinct().sorted()
        val domains = occupations.map { occupation ->
            val label = occupation.concept.labels[config.languageTag] ?: occupation.romeCode
            label + " (" + occupation.romeCode + ")"
        }.distinct().sorted()
        val goal = request.trim() + if (domains.isEmpty()) "" else " — domaines ROME : " + domains.joinToString(", ")
        val safety = buildList {
            add("Ce plan est documentaire uniquement et ne constitue pas une autorisation d'exécution.")
            add("Aucune exécution physique n'est autorisée par ce plan.")
            add("Une validation humaine explicite (APPROVED) et une validation indépendante par safety-core sont requises avant toute commande d'actionneur.")
            if (competencies.isNotEmpty()) {
                add("Les compétences importées de ROME restent au statut DRAFT avec les tests NOT_RUN.")
            }
        }
        return StructuredGuidancePlan(goal, steps, resources, knowledge, (risks + safety).distinct().sorted(),
            projections.distinct().sortedWith(compareBy<LexicalPrimitiveProjection> { it.kind.name }.thenBy { it.primitiveId }),
            ExecutionReadinessStatus.GUIDANCE_ONLY_UNAPPROVED)
    }

    private fun tokenize(value: String): List<String> = TOKEN.findAll(normalize(value))
        .map { it.value }.filter(LexicalTokenPolicy::shouldRetain).distinct().sorted().toList()
    private fun normalize(value: String): String = LexicalTokenPolicy.normalize(value)
    private companion object {
        val TOKEN = Regex("[\\p{L}\\p{N}]+")

    }
}
