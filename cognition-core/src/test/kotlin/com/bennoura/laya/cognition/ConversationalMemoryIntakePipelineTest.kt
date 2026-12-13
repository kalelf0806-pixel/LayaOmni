package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ConversationalMemoryIntakePipelineTest {
    private val now: Instant = Instant.parse("2026-12-11T12:00:00Z")
    private val evaluator = ConversationalIntakeEvaluator(
        conflictDetector = ConversationalMemoryConflictDetector { emptyList() },
        speakerRoleVerifier = TrustedSpeakerRoleVerifier { _, _ -> true }
    )

    @Test
    fun completeUserStatementProducesTypedCanonicalCandidateWithVerbatimTestimony() {
        val draft = claimDraft(completeFrame(), fullAxes())
        val decision = evaluator.evaluate(draft)

        val ready = assertIs<IntakeDecision.ReadyForCanonicalStorage>(decision)
        assertEquals(draft.candidateObject, ready.candidateObject)
        assertEquals(draft.source, ready.source)
        assertEquals(draft.evidence, ready.evidence)
        assertEquals(draft.originalUtterance, ready.evidence.content)
        assertTrue(draft.unknownAxes.isEmpty())
    }

    @Test
    fun incompleteMeasurementAsksForValueUnitAndUncertaintyInsteadOfGuessing() {
        val answers = mapOf(
            InquiryAxis.WHAT to InquiryAnswer("La température du moteur"),
            InquiryAxis.QUANTITY_MEASURE to InquiryAnswer("Elle est élevée")
        )
        val frame = CognitiveInquiryFrame(answers)
        val draft = claimDraft(frame, answers.keys)

        val clarification = assertIs<IntakeDecision.ClarificationRequired>(evaluator.evaluate(draft))
        assertEquals(setOf(InquiryAxis.QUANTITY_MEASURE), clarification.missingAxes)
        assertTrue(clarification.targetedQuestions.getValue(InquiryAxis.QUANTITY_MEASURE)
            .contains("unité"))
        assertTrue(draft.unknownAxes.contains(InquiryAxis.WHO))
    }

    @Test
    fun intentionWithoutBeneficiaryOrSafetyLimitsRequiresTargetedClarification() {
        val frame = CognitiveInquiryFrame(
            mapOf(InquiryAxis.WHAT to InquiryAnswer("Inspecter le moteur"))
        )
        val draft = intentionDraft(frame, setOf(InquiryAxis.WHAT))
        val clarification = assertIs<IntakeDecision.ClarificationRequired>(evaluator.evaluate(draft))
        assertEquals(
            setOf(InquiryAxis.FOR_WHOM, InquiryAxis.UNDER_WHAT_LIMITS),
            clarification.missingAxes
        )
        assertTrue(clarification.targetedQuestions.containsKey(InquiryAxis.FOR_WHOM))
    }

    @Test
    fun contradictoryBelnapComparisonBlocksStorageAndReturnsConflictingIds() {
        val conflictingId = id("00000000-0000-0000-0000-000000000091")
        val detector = ConversationalMemoryConflictDetector {
            listOf(
                IntakeMemoryComparison(id("00000000-0000-0000-0000-000000000092"), BelnapTruthValue.FALSE),
                IntakeMemoryComparison(conflictingId, BelnapTruthValue.CONTRADICTORY)
            )
        }
        val intake = ConversationalIntakeEvaluator(
            detector,
            TrustedSpeakerRoleVerifier { _, _ -> true }
        )
        val decision = intake.evaluate(claimDraft(completeFrame(), fullAxes()))

        val conflict = assertIs<IntakeDecision.ConflictDetected>(decision)
        assertEquals(setOf(conflictingId), conflict.conflictingSubjectIds)
        assertTrue(conflict.clarificationPrompt.contains("contredit"))
    }

    @Test
    fun unaccreditedThirdPartyCannotInjectAnActiveIntention() {
        val draft = intentionDraft(
            completeFrame(),
            fullAxes(),
            role = TrustedSpeakerRole.UNTRUSTED_THIRD_PARTY,
            active = true
        )
        val decision = evaluator.evaluate(draft)
        val rejected = assertIs<IntakeDecision.RejectedByTrustPolicy>(decision)
        assertEquals(
            TrustRejectionReason.UNTRUSTED_SPEAKER_CANNOT_WRITE_CANONICAL_MEMORY,
            rejected.reason
        )
    }

    @Test
    fun unverifiedRoleAndObserverIntentionAreRejectedIndependently() {
        val unverified = ConversationalIntakeEvaluator(
            ConversationalMemoryConflictDetector { emptyList() },
            TrustedSpeakerRoleVerifier { _, _ -> false }
        )
        val first = assertIs<IntakeDecision.RejectedByTrustPolicy>(
            unverified.evaluate(claimDraft(completeFrame(), fullAxes()))
        )
        assertEquals(TrustRejectionReason.SPEAKER_ROLE_NOT_VERIFIED, first.reason)

        val observerDraft = intentionDraft(
            completeFrame(),
            fullAxes(),
            role = TrustedSpeakerRole.TRUSTED_OBSERVER
        )
        val second = assertIs<IntakeDecision.RejectedByTrustPolicy>(evaluator.evaluate(observerDraft))
        assertEquals(
            TrustRejectionReason.OBSERVER_CANNOT_PROPOSE_OBJECTIVES_OR_INTENTIONS,
            second.reason
        )
    }

    @Test
    fun conversationDraftCannotClaimExternalCorroboration() {
        val utterance = "Le moteur est en surchauffe."
        val source = source()
        val evidence = evidence(source, utterance)
        val claim = CognitiveClaim(
            id = id("00000000-0000-0000-0000-000000000101"),
            statement = utterance,
            domain = "robotique",
            status = EpistemicStatus.CORROBORATED,
            evidence = listOf(ClaimEvidenceLink(evidence.id, EvidenceRelation.SUPPORTS)),
            recordedAt = now
        )
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            NaturalLanguageIntakeDraft(
                utterance,
                completeFrame(),
                fullAxes(),
                CanonicalIntakeCandidate.Claim(claim),
                EpistemicStatus.CORROBORATED,
                IntakeSpeaker("root", TrustedSpeakerRole.ROOT_AUTHORITY),
                source,
                evidence,
                now
            )
        }
    }

    private fun claimDraft(
        frame: CognitiveInquiryFrame,
        explicitAxes: Set<InquiryAxis>
    ): NaturalLanguageIntakeDraft {
        val utterance = "Le moteur présente une surchauffe."
        val source = source()
        val evidence = evidence(source, utterance)
        val claim = CognitiveClaim(
            id = id("00000000-0000-0000-0000-000000000001"),
            statement = "Le moteur présente une surchauffe.",
            domain = "robotique",
            status = EpistemicStatus.TESTIMONY,
            evidence = listOf(ClaimEvidenceLink(evidence.id, EvidenceRelation.SUPPORTS)),
            recordedAt = now
        )
        return NaturalLanguageIntakeDraft(
            utterance,
            frame,
            explicitAxes,
            CanonicalIntakeCandidate.Claim(claim),
            EpistemicStatus.TESTIMONY,
            IntakeSpeaker("owner", TrustedSpeakerRole.ROOT_AUTHORITY),
            source,
            evidence,
            now
        )
    }

    private fun intentionDraft(
        frame: CognitiveInquiryFrame,
        explicitAxes: Set<InquiryAxis>,
        role: TrustedSpeakerRole = TrustedSpeakerRole.ROOT_AUTHORITY,
        active: Boolean = false
    ): NaturalLanguageIntakeDraft {
        val utterance = "Je souhaite faire inspecter le moteur."
        val source = source()
        val evidence = evidence(source, utterance)
        val intention = CognitiveIntention(
            id = id("00000000-0000-0000-0000-000000000002"),
            intendedAction = "Inspecter le moteur",
            status = if (active) IntentionStatus.ACTIVE else IntentionStatus.PENDING,
            createdAt = now,
            reviewedAt = if (active) now else null
        )
        return NaturalLanguageIntakeDraft(
            utterance,
            frame,
            explicitAxes,
            CanonicalIntakeCandidate.Intention(intention),
            EpistemicStatus.TESTIMONY,
            IntakeSpeaker("speaker", role),
            source,
            evidence,
            now
        )
    }

    private fun completeFrame(): CognitiveInquiryFrame {
        val answers = InquiryAxis.entries.associateWith { axis ->
            if (axis == InquiryAxis.QUANTITY_MEASURE) {
                InquiryAnswer("Température", InquiryMeasurement(92.5, "°C", 0.5))
            } else {
                InquiryAnswer("Information explicitement fournie pour $axis")
            }
        }
        return CognitiveInquiryFrame(answers)
    }

    private fun fullAxes(): Set<InquiryAxis> = InquiryAxis.entries.toSet()

    private fun source(): CognitiveSource = CognitiveSource(
        id = id("00000000-0000-0000-0000-000000000011"),
        kind = CognitiveSourceKind.INTERACTION,
        locator = "conversation://session-1/turn-1"
    )

    private fun evidence(source: CognitiveSource, utterance: String): CognitiveEvidence =
        CognitiveEvidence(
            id = id("00000000-0000-0000-0000-000000000012"),
            sourceId = source.id,
            kind = EvidenceKind.TESTIMONY,
            locator = "conversation://session-1/turn-1",
            content = utterance,
            observedAt = now
        )

    private fun id(value: String): CognitiveId = CognitiveId.parse(value)
}
