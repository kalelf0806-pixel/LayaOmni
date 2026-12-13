package com.bennoura.laya.cognition

import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** Explicit interpretation of one episode as evidence about a proposed proposition. */
public data class EpisodicConsolidationObservation(
    public val episode: MemoryEpisode,
    public val statement: String,
    public val domain: String,
    public val independenceGroupId: String,
    public val conceptIds: List<CognitiveId> = emptyList(),
    public val scope: String? = null
) {
    init {
        require(statement.isNotBlank()) { "Consolidation statement must not be blank" }
        require(domain.isNotBlank()) { "Consolidation domain must not be blank" }
        require(independenceGroupId.isNotBlank()) { "Independence group must not be blank" }
        require(conceptIds.distinct().size == conceptIds.size) {
            "Consolidation concept references must be unique"
        }
        require(scope == null || scope.isNotBlank()) { "Consolidation scope must not be blank" }
    }
}

public sealed interface EpisodicConsolidationResult {
    public data class InsufficientIndependentEpisodes(
        public val observedIndependentGroups: Int,
        public val requiredIndependentGroups: Int
    ) : EpisodicConsolidationResult

    public data class IncoherentEpisodes(public val reason: String) : EpisodicConsolidationResult

    public data class Candidate(
        public val claim: CognitiveClaim,
        public val relations: List<CognitiveRelation>,
        public val sourceEpisodeIds: List<CognitiveId>,
        public val independentGroupCount: Int
    ) : EpisodicConsolidationResult
}

/**
 * Deterministic CLS-inspired proposal evaluator. It never mutates episodes, writes
 * durable memory, fabricates external evidence or returns a CORROBORATED claim.
 * Proposition equivalence is explicit and exact after whitespace/case normalization.
 */
public object EpisodicToSemanticConsolidator {
    public fun propose(
        observations: List<EpisodicConsolidationObservation>,
        minimumIndependentEpisodes: Int,
        candidateStatus: EpistemicStatus,
        recordedAt: Instant
    ): EpisodicConsolidationResult {
        require(minimumIndependentEpisodes >= 2) {
            "Consolidation threshold must require at least two independent episodes"
        }
        require(candidateStatus == EpistemicStatus.HYPOTHESIS ||
            candidateStatus == EpistemicStatus.INFERENCE) {
            "Only HYPOTHESIS or INFERENCE candidates may be proposed"
        }
        require(observations.map { it.episode.id }.distinct().size == observations.size) {
            "An episode may appear only once in a consolidation proposal"
        }
        if (observations.isEmpty()) {
            return EpisodicConsolidationResult.InsufficientIndependentEpisodes(0, minimumIndependentEpisodes)
        }

        val ordered = observations.sortedBy { it.episode.id.value }
        val first = ordered.first()
        val statementKey = normalize(first.statement)
        val domainKey = normalize(first.domain)
        val scopeKey = first.scope?.let(::normalize)
        val concepts = first.conceptIds.toSet()
        val coherent = ordered.all { observation ->
            normalize(observation.statement) == statementKey &&
                normalize(observation.domain) == domainKey &&
                observation.scope?.let(::normalize) == scopeKey &&
                observation.conceptIds.toSet() == concepts
        }
        if (!coherent) {
            return EpisodicConsolidationResult.IncoherentEpisodes(
                "Episodes differ in explicit statement, domain, scope or concept set"
            )
        }

        val independentCount = ordered.map { it.independenceGroupId }.distinct().size
        if (independentCount < minimumIndependentEpisodes) {
            return EpisodicConsolidationResult.InsufficientIndependentEpisodes(
                independentCount,
                minimumIndependentEpisodes
            )
        }

        val statement = ordered.map { it.statement.trim().replace(WHITESPACE, " ") }.minOrNull()
            ?: error("Observations were verified non-empty")
        val domain = ordered.map { it.domain.trim() }.minOrNull()
            ?: error("Observations were verified non-empty")
        val scope = ordered.mapNotNull { it.scope?.trim() }.minOrNull()
        val episodeIds = ordered.map { it.episode.id }
        val claimId = deterministicId(
            "episodic-claim|$domainKey|$statementKey|${episodeIds.joinToString("|") { it.value }}"
        )
        val claim = CognitiveClaim(
            id = claimId,
            statement = statement,
            domain = domain,
            status = candidateStatus,
            evidence = emptyList(),
            conceptIds = concepts.sortedBy { it.value },
            scope = scope,
            recordedAt = recordedAt
        )

        val relations = ordered.flatMap { observation ->
            listOf(
                relation(claimId, observation.episode.id, CognitiveRelationPredicate.DERIVED_FROM, recordedAt),
                relation(claimId, observation.episode.id, CognitiveRelationPredicate.OBSERVED_IN, recordedAt)
            )
        }.sortedWith(
            compareBy<CognitiveRelation> { it.fromId.value }
                .thenBy { it.predicate.name }
                .thenBy { it.toId.value }
        )

        return EpisodicConsolidationResult.Candidate(
            claim = claim,
            relations = relations,
            sourceEpisodeIds = episodeIds,
            independentGroupCount = independentCount
        )
    }

    private fun relation(
        claimId: CognitiveId,
        episodeId: CognitiveId,
        predicate: CognitiveRelationPredicate,
        recordedAt: Instant
    ): CognitiveRelation = CognitiveRelation(
        id = deterministicId("episodic-relation|${claimId.value}|${predicate.name}|${episodeId.value}"),
        fromId = claimId,
        toId = episodeId,
        predicate = predicate,
        provenance = RelationProvenance(
            sourceId = episodeId,
            rationale = "Candidate semantic consolidation from episodic memory",
            recordedAt = recordedAt
        )
    )

    private fun normalize(value: String): String =
        value.trim().replace(WHITESPACE, " ").lowercase(Locale.ROOT)

    private fun deterministicId(value: String): CognitiveId =
        CognitiveId.parse(UUID.nameUUIDFromBytes(value.toByteArray(StandardCharsets.UTF_8)).toString())

    private val WHITESPACE: Regex = Regex("\\s+")
}
