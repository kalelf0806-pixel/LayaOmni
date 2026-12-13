package com.bennoura.laya.cognition

import java.time.Instant

/** The canonical record family an extractor proposes to create. */
public enum class NaturalLanguageIntakeTarget {
    CLAIM_CANDIDATE,
    EPISODE_RECORD,
    INTENTION_PROPOSAL,
    OBJECTIVE_PROPOSAL
}

/** A role asserted by the authenticated application boundary, never by the language model. */
public enum class TrustedSpeakerRole {
    ROOT_AUTHORITY,
    DELEGATED_OPERATOR,
    TRUSTED_OBSERVER,
    UNTRUSTED_THIRD_PARTY
}

public data class IntakeSpeaker(
    public val speakerId: String,
    public val role: TrustedSpeakerRole
) {
    init { require(speakerId.isNotBlank()) }
}

/** Typed candidate payload; IDs and timestamps must be supplied by the caller. */
public sealed interface CanonicalIntakeCandidate {
    public val id: CognitiveId
    public val target: NaturalLanguageIntakeTarget

    public data class Claim(public val value: CognitiveClaim) : CanonicalIntakeCandidate {
        public override val id: CognitiveId get() = value.id
        public override val target: NaturalLanguageIntakeTarget get() = NaturalLanguageIntakeTarget.CLAIM_CANDIDATE
    }

    public data class Episode(public val value: MemoryEpisode) : CanonicalIntakeCandidate {
        override val id: CognitiveId get() = value.id
        override val target: NaturalLanguageIntakeTarget get() = NaturalLanguageIntakeTarget.EPISODE_RECORD
    }

    public data class Intention(public val value: CognitiveIntention) : CanonicalIntakeCandidate {
        override val id: CognitiveId get() = value.id
        override val target: NaturalLanguageIntakeTarget get() = NaturalLanguageIntakeTarget.INTENTION_PROPOSAL
    }

    public data class Objective(public val value: CognitiveObjective) : CanonicalIntakeCandidate {
        override val id: CognitiveId get() = value.id
        override val target: NaturalLanguageIntakeTarget get() = NaturalLanguageIntakeTarget.OBJECTIVE_PROPOSAL
    }
}

/**
 * Structured extractor output plus the immutable user-origin evidence it is based on.
 * The extractor cannot assert a role: role verification is repeated by the evaluator.
 */
public data class NaturalLanguageIntakeDraft(
    public val originalUtterance: String,
    public val inquiryFrame: CognitiveInquiryFrame,
    public val explicitlyProvidedAxes: Set<InquiryAxis>,
    public val candidateObject: CanonicalIntakeCandidate,
    public val proposedEpistemicStatus: EpistemicStatus,
    public val speaker: IntakeSpeaker,
    public val source: CognitiveSource,
    public val evidence: CognitiveEvidence,
    public val extractedAt: Instant
) {
    init {
        require(originalUtterance.isNotBlank())
        require(explicitlyProvidedAxes == inquiryFrame.answers.keys) {
            "Explicit axes must exactly match axes for which the extractor supplied an answer"
        }
        require(proposedEpistemicStatus != EpistemicStatus.CORROBORATED) {
            "Conversation extraction cannot mark a claim CORROBORATED"
        }
        require(source.kind == CognitiveSourceKind.INTERACTION ||
            source.kind == CognitiveSourceKind.HUMAN_TESTIMONY) {
            "Conversation intake requires an interaction or human-testimony source"
        }
        require(evidence.sourceId == source.id && evidence.kind == EvidenceKind.TESTIMONY) {
            "Intake evidence must be testimony linked to the supplied interaction source"
        }
        require(evidence.content == originalUtterance) {
            "The testimony evidence must preserve the exact original utterance"
        }
        when (val candidate = candidateObject) {
            is CanonicalIntakeCandidate.Claim -> {
                require(candidate.value.status == proposedEpistemicStatus)
                require(candidate.value.status != EpistemicStatus.CORROBORATED)
                require(candidate.value.evidence.any {
                    it.evidenceId == evidence.id && it.relation == EvidenceRelation.SUPPORTS
                }) { "A conversational claim must link its source testimony as supporting evidence" }
            }
            is CanonicalIntakeCandidate.Episode ->
                require(evidence.id in candidate.value.evidenceIds) {
                    "A conversational episode must retain its testimony evidence reference"
                }
            is CanonicalIntakeCandidate.Intention,
            is CanonicalIntakeCandidate.Objective -> Unit
        }
    }

    /** Axes not explicitly supplied by the user; no defaults are synthesized. */
    public val unknownAxes: Set<InquiryAxis>
        get() = InquiryAxis.entries.toSet() - explicitlyProvidedAxes
}

/** A comparison result produced by the deterministic retrieval/comparison adapter. */
public data class IntakeMemoryComparison(
    public val subjectId: CognitiveId,
    public val truthValue: BelnapTruthValue
)

/**
 * The implementation should retrieve relevant canonical records (normally through
 * CognitiveHybridRetriever), compare claims/positions (normally through
 * CognitiveClaimComparator), and return the Belnap result without collapsing UNKNOWN.
 */
public fun interface ConversationalMemoryConflictDetector {
    public fun compareAgainstCanonicalMemory(draft: NaturalLanguageIntakeDraft): List<IntakeMemoryComparison>
}

/** Authenticated application boundary; a draft's role string is not itself authority. */
public fun interface TrustedSpeakerRoleVerifier {
    public fun verify(speakerId: String, assertedRole: TrustedSpeakerRole): Boolean
}

public sealed interface IntakeDecision {
    public data class ClarificationRequired(
        public val missingAxes: Set<InquiryAxis>,
        public val targetedQuestions: Map<InquiryAxis, String>
    ) : IntakeDecision

    public data class ConflictDetected(
        public val conflictingSubjectIds: Set<CognitiveId>,
        public val clarificationPrompt: String
    ) : IntakeDecision

    public data class ReadyForCanonicalStorage(
        public val candidateObject: CanonicalIntakeCandidate,
        public val source: CognitiveSource,
        public val evidence: CognitiveEvidence,
        public val extractedAt: Instant
    ) : IntakeDecision

    public data class RejectedByTrustPolicy(public val reason: TrustRejectionReason) : IntakeDecision
}

public enum class TrustRejectionReason {
    SPEAKER_ROLE_NOT_VERIFIED,
    UNTRUSTED_SPEAKER_CANNOT_WRITE_CANONICAL_MEMORY,
    OBSERVER_CANNOT_PROPOSE_OBJECTIVES_OR_INTENTIONS
}

/** Deterministic clarification and trust/conflict gate; it never writes to a store. */
public class ConversationalIntakeEvaluator(
    private val conflictDetector: ConversationalMemoryConflictDetector,
    private val speakerRoleVerifier: TrustedSpeakerRoleVerifier
) {
    public fun evaluate(draft: NaturalLanguageIntakeDraft): IntakeDecision {
        if (!speakerRoleVerifier.verify(draft.speaker.speakerId, draft.speaker.role)) {
            return IntakeDecision.RejectedByTrustPolicy(TrustRejectionReason.SPEAKER_ROLE_NOT_VERIFIED)
        }

        when (draft.speaker.role) {
            TrustedSpeakerRole.UNTRUSTED_THIRD_PARTY ->
                return IntakeDecision.RejectedByTrustPolicy(
                    TrustRejectionReason.UNTRUSTED_SPEAKER_CANNOT_WRITE_CANONICAL_MEMORY
                )
            TrustedSpeakerRole.TRUSTED_OBSERVER -> {
                if (draft.candidateObject.target == NaturalLanguageIntakeTarget.INTENTION_PROPOSAL ||
                    draft.candidateObject.target == NaturalLanguageIntakeTarget.OBJECTIVE_PROPOSAL
                ) {
                    return IntakeDecision.RejectedByTrustPolicy(
                        TrustRejectionReason.OBSERVER_CANNOT_PROPOSE_OBJECTIVES_OR_INTENTIONS
                    )
                }
            }
            TrustedSpeakerRole.ROOT_AUTHORITY, TrustedSpeakerRole.DELEGATED_OPERATOR -> Unit
        }

        val requiredAxes = requiredAxes(draft.candidateObject.target) +
            draft.inquiryFrame.criticalAxes +
            if (InquiryAxis.QUANTITY_MEASURE in draft.explicitlyProvidedAxes) {
                setOf(InquiryAxis.QUANTITY_MEASURE)
            } else {
                emptySet()
            }
        val assessedFrame = draft.inquiryFrame.copy(criticalAxes = requiredAxes)
        val assessment = CognitiveInquiryEvaluator.assess(assessedFrame)
        if (assessment.blockingAxes.isNotEmpty()) {
            val orderedMissing = InquiryAxis.entries.filter { it in assessment.blockingAxes }
            return IntakeDecision.ClarificationRequired(
                missingAxes = orderedMissing.toSet(),
                targetedQuestions = orderedMissing.associateWith(::questionFor)
            )
        }

        val conflicts = conflictDetector.compareAgainstCanonicalMemory(draft)
            .filter { it.truthValue == BelnapTruthValue.CONTRADICTORY }
            .map { it.subjectId }
            .sortedBy { it.value }
            .toCollection(linkedSetOf())
        if (conflicts.isNotEmpty()) {
            return IntakeDecision.ConflictDetected(
                conflictingSubjectIds = conflicts,
                clarificationPrompt = "Cette information contredit des éléments déjà présents en mémoire. " +
                    "Peux-tu préciser le contexte, la période et la source qui permettent de résoudre cette contradiction ?"
            )
        }

        return IntakeDecision.ReadyForCanonicalStorage(
            candidateObject = draft.candidateObject,
            source = draft.source,
            evidence = draft.evidence,
            extractedAt = draft.extractedAt
        )
    }

    private fun requiredAxes(target: NaturalLanguageIntakeTarget): Set<InquiryAxis> =
        when (target) {
            NaturalLanguageIntakeTarget.CLAIM_CANDIDATE ->
                setOf(InquiryAxis.WHAT)
            NaturalLanguageIntakeTarget.EPISODE_RECORD ->
                setOf(InquiryAxis.WHAT, InquiryAxis.WHEN)
            NaturalLanguageIntakeTarget.INTENTION_PROPOSAL ->
                setOf(InquiryAxis.WHAT, InquiryAxis.FOR_WHOM, InquiryAxis.UNDER_WHAT_LIMITS)
            NaturalLanguageIntakeTarget.OBJECTIVE_PROPOSAL ->
                setOf(InquiryAxis.WHAT, InquiryAxis.FOR_WHOM, InquiryAxis.FOR_WHAT_PURPOSE)
        }

    private fun questionFor(axis: InquiryAxis): String =
        when (axis) {
            InquiryAxis.WHAT -> "Que veux-tu exactement décrire ou proposer ?"
            InquiryAxis.QUANTITY_MEASURE -> "Quelle est la valeur mesurée, dans quelle unité et avec quelle incertitude ?"
            InquiryAxis.WHO -> "Qui est concerné ou qui a effectué cette action ?"
            InquiryAxis.FOR_WHOM -> "Pour qui cette action ou cet objectif est-il destiné ?"
            InquiryAxis.WITH_WHOM -> "Avec qui cette action doit-elle être menée ?"
            InquiryAxis.WHERE -> "Où cela se déroule-t-il ?"
            InquiryAxis.FROM_WHERE_TO_WHERE -> "Quel est le point de départ et quelle est la destination ?"
            InquiryAxis.WHEN -> "Quand cet événement a-t-il eu lieu ou doit-il avoir lieu ?"
            InquiryAxis.SINCE_WHEN_DURATION -> "Depuis quand cela dure-t-il et quelle est la durée concernée ?"
            InquiryAxis.BY_WHEN_DEADLINE -> "Pour quelle date ou échéance précise ?"
            InquiryAxis.FROM_WHAT_CAUSE -> "Quelle cause ou quel déclencheur est identifié ?"
            InquiryAxis.FOR_WHAT_PURPOSE -> "Quel résultat ou quelle finalité est recherché ?"
            InquiryAxis.WITH_WHAT_MEANS -> "Quels moyens, outils ou éléments de preuve sont disponibles ?"
            InquiryAxis.WITHOUT_WHAT_MISSING -> "Quels éléments nécessaires manquent actuellement ?"
            InquiryAxis.HOW_METHOD -> "Quelle méthode ou compétence doit être utilisée ?"
            InquiryAxis.UNDER_WHAT_LIMITS -> "Quelles limites, permissions et contraintes de sûreté s'appliquent ?"
        }
}
