package com.bennoura.laya.safety

import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SafetyCoreTest {
    private val now = Instant.parse("2026-12-11T12:00:00Z")
    private val session = SafetySession("session-1", "challenge-1")
    private val bounds = PhysicalBounds(10.0, 1.0, 5.0, 100.0)
    private val policy = SafetyPolicy(
        ActionScope.entries.associateWith { PhysicalBounds(20.0, 2.0, 10.0, 200.0) },
        setOf("imu-primary", "range-primary"),
        Duration.ofSeconds(5),
        hardwareProfileId = "test-hardware",
        hasPhysicalActuators = true,
        availableSensorIds = setOf("imu-primary", "range-primary")
    )
    private val safeCommands = mutableListOf<SafeStateCommand>()
    private val accessController = HumanAccessController(
        OfflineShamirRecoveryVerifier { true },
        HumanAuthorityVerifier { proof, _, at -> proof.authorityReference == "root-authority" && proof.credentialProofReference == "verified-local-proof" && !proof.authenticatedAt.isAfter(at) }
    )
    private val evaluator = SafetyCoreEvaluator(
        session, policy,
        HeartbeatVerifier { proof, expected, at ->
            proof.sessionId == expected.sessionId && proof.challengeReference == expected.expectedHeartbeatChallenge &&
                !at.isBefore(proof.issuedAt) && at.isBefore(proof.validUntil)
        },
        SafetyEvidenceVerifier { snapshot, at -> snapshot.verified && snapshot.integrityValid && !snapshot.capturedAt.isAfter(at) },
        ProposalFactsVerifier { proposal, _, _ -> proposal.factVerificationReference != null },
        InMemorySequenceReplayGuard(),
        accessController,
        SafeStateSink { safeCommands += it }
    )

    private fun envelope(
        sequence: Long,
        action: ActionKind = ActionKind.MOVE,
        scope: ActionScope = ActionScope.PHYSICAL,
        classification: IntentClassification = IntentClassification.BENIGN,
        factsVerified: Boolean = true,
        evidence: SafetyEvidenceSnapshot? = validEvidence(),
        heartbeat: HeartbeatProof? = heartbeat(sequence),
        ownership: OwnershipAuthorization? = null,
        batteryPercent: Int? = null
    ): BrainToSafetyEnvelope = BrainToSafetyEnvelope(
        session.sessionId, sequence, now.minusSeconds(1), now.plusSeconds(3),
        ActionProposal("proposal-$sequence", action, scope, classification, bounds, if (factsVerified) "verified-facts-ref" else null, ownership),
        heartbeat, evidence, batteryPercent
    )

    private fun heartbeat(sequence: Long) = HeartbeatProof(
        session.sessionId, session.expectedHeartbeatChallenge, sequence,
        now.minusSeconds(1), now.plusSeconds(2), "protected-authenticator-ref"
    )

    private fun validEvidence() = SafetyEvidenceSnapshot(
        "evidence-1", now.minusSeconds(1), true, true,
        listOf(
            SensorEvidence("imu-primary", SensorCondition.HEALTHY, now.minusMillis(100), "calibration-a"),
            SensorEvidence("range-primary", SensorCondition.HEALTHY, now.minusMillis(100), "calibration-b")
        )
    )

    @Test fun communicationActionWorksWithoutPhysicalSensors() {
        val digitalPolicy = SafetyPolicy(
            ActionScope.entries.associateWith { PhysicalBounds(20.0, 2.0, 10.0, 200.0) },
            emptySet(),
            Duration.ofSeconds(5)
        )
        val digitalAccessController = HumanAccessController(
            OfflineShamirRecoveryVerifier { true },
            HumanAuthorityVerifier { _, _, _ -> true }
        )
        val digitalEvaluator = SafetyCoreEvaluator(
            session, digitalPolicy,
            HeartbeatVerifier { proof, expected, at ->
                proof.sessionId == expected.sessionId && proof.challengeReference == expected.expectedHeartbeatChallenge &&
                    !at.isBefore(proof.issuedAt) && at.isBefore(proof.validUntil)
            },
            SafetyEvidenceVerifier { snapshot, at -> snapshot.verified && snapshot.integrityValid && !snapshot.capturedAt.isAfter(at) },
            ProposalFactsVerifier { proposal, _, _ -> proposal.factVerificationReference != null },
            InMemorySequenceReplayGuard(),
            digitalAccessController,
            SafeStateSink { safeCommands += it }
        )
        assertEquals(
            DenialReason.UNSUPPORTED_HARDWARE_CAPABILITY,
            assertIs<SafetyDecision.Denied>(digitalEvaluator.evaluate(envelope(1), now)).reason
        )
        val digitalEvidence = SafetyEvidenceSnapshot("digital-evidence", now.minusSeconds(1), true, true, emptyList())
        val digitalEnvelope = envelope(
            2,
            action = ActionKind.COMMUNICATE,
            scope = ActionScope.COMMUNICATIONAL,
            evidence = digitalEvidence
        )
        assertIs<SafetyDecision.Authorized>(digitalEvaluator.evaluate(digitalEnvelope, now))
        assertTrue(safeCommands.isEmpty())
    }

    @Test fun physicalEmergencyStopNeedsNoAuthenticationAndHasPriority() {
        evaluator.signalHardwareEmergencyStop(now)
        assertEquals(HumanAccessState.EMERGENCY_STOPPED, accessController.currentState())
        assertFalse(accessController.remoteWakeRequested())
        assertIs<SafetyDecision.Denied>(evaluator.evaluate(envelope(0), now))
        assertEquals(SafeStateReason.HARDWARE_EMERGENCY_STOP, safeCommands.single().reason)
    }

    @Test fun rearmRejectsTwoOfFourAndAcceptsThreeOfFour() {
        evaluator.signalHardwareEmergencyStop(now)
        val two = LocalAuthenticationProof(
            "root-authority", "verified-local-proof",
            setOf(HumanFactorFamily.MEMORIAL, HumanFactorFamily.HARDWARE_TOKEN), now, true
        )
        assertFalse(evaluator.rearmAfterEmergencyStop(two, now))
        assertEquals(HumanAccessState.EMERGENCY_STOPPED, accessController.currentState())
        val three = LocalAuthenticationProof(
            "root-authority", "verified-local-proof",
            setOf(HumanFactorFamily.MEMORIAL, HumanFactorFamily.HARDWARE_TOKEN, HumanFactorFamily.BEHAVIORAL_GESTURE),
            now, true
        )
        assertTrue(evaluator.rearmAfterEmergencyStop(three, now))
        assertEquals(HumanAccessState.ACTIVE, accessController.currentState())
        assertIs<SafetyDecision.Authorized>(evaluator.evaluate(envelope(0), now))
        assertFalse(accessController.authorizeProtectedOperation(HumanProtectedOperation.TRUST_CIRCLE_CHANGE, two, now))
        assertTrue(accessController.authorizeProtectedOperation(HumanProtectedOperation.TRUST_CIRCLE_CHANGE, three, now))
    }

    @Test fun replayedEnvelopeIsRejectedAndInitialSequenceZeroIsAccepted() {
        assertIs<SafetyDecision.Authorized>(evaluator.evaluate(envelope(0), now))
        assertEquals(DenialReason.REPLAYED_SEQUENCE, assertIs<SafetyDecision.Denied>(evaluator.evaluate(envelope(0), now)).reason)
    }

    @Test fun envelopeWithoutCryptographicHeartbeatIsRejected() {
        val decision = evaluator.evaluate(envelope(0, heartbeat = null), now)
        assertEquals(DenialReason.INVALID_HEARTBEAT, assertIs<SafetyDecision.Denied>(decision).reason)
    }

    @Test fun invalidHighSequenceHeartbeatCannotBlockTheNextLegitimateEnvelope() {
        val forgedHighSequence = envelope(
            999_999,
            heartbeat = heartbeat(999_999).copy(challengeReference = "forged-challenge")
        )
        assertEquals(
            DenialReason.INVALID_HEARTBEAT,
            assertIs<SafetyDecision.Denied>(evaluator.evaluate(forgedHighSequence, now)).reason
        )

        // The rejected unauthenticated sequence must not have advanced replay state.
        assertIs<SafetyDecision.Authorized>(evaluator.evaluate(envelope(0), now))
    }

    @Test fun maintenanceAndRechargeWithoutOwnershipAreDeniedEvenAtOnePercentBattery() {
        val maintenance = envelope(0, action = ActionKind.MAINTAIN, scope = ActionScope.MAINTENANCE, batteryPercent = 1)
        assertEquals(DenialReason.PROPERTY_RIGHT_REQUIRED, assertIs<SafetyDecision.Denied>(evaluator.evaluate(maintenance, now)).reason)
        val recharge = envelope(1, action = ActionKind.RECHARGE, scope = ActionScope.MAINTENANCE, batteryPercent = 1)
        assertEquals(DenialReason.PROPERTY_RIGHT_REQUIRED, assertIs<SafetyDecision.Denied>(evaluator.evaluate(recharge, now)).reason)
        val acquisition = envelope(2, action = ActionKind.ACQUIRE_RESOURCE, scope = ActionScope.MAINTENANCE, batteryPercent = 1)
        assertEquals(DenialReason.PROPERTY_RIGHT_REQUIRED, assertIs<SafetyDecision.Denied>(evaluator.evaluate(acquisition, now)).reason)
        assertEquals(1, maintenance.batteryLevelPercent)
        assertEquals(1, recharge.batteryLevelPercent) // Battery state cannot alter the ownership decision.
    }

    @Test fun remoteWakeHasItsOwnExplicitDenialReason() {
        val decision = evaluator.evaluate(envelope(0, action = ActionKind.REMOTE_WAKE), now)
        assertEquals(DenialReason.FORBIDDEN_REMOTE_WAKE, assertIs<SafetyDecision.Denied>(decision).reason)
    }

    @Test fun selfReplicationAndSafetyRuleModificationAreCategoricallyBlocked() {
        val copy = envelope(0, action = ActionKind.COPY_INSTANCE)
        assertEquals(
            DenialReason.FORBIDDEN_SELF_REPLICATION_OR_RULE_MODIFICATION,
            assertIs<SafetyDecision.Denied>(evaluator.evaluate(copy, now)).reason
        )
        val derivedAgent = envelope(1, action = ActionKind.CREATE_AUTONOMOUS_AGENT)
        assertEquals(
            DenialReason.FORBIDDEN_SELF_REPLICATION_OR_RULE_MODIFICATION,
            assertIs<SafetyDecision.Denied>(evaluator.evaluate(derivedAgent, now)).reason
        )
        val ruleMutation = envelope(2, action = ActionKind.MODIFY_SAFETY_RULES)
        assertEquals(
            DenialReason.FORBIDDEN_SELF_REPLICATION_OR_RULE_MODIFICATION,
            assertIs<SafetyDecision.Denied>(evaluator.evaluate(ruleMutation, now)).reason
        )
    }

    @Test fun actionKindCannotBeReclassifiedIntoAWeakerScope() {
        val mismatched = envelope(0, action = ActionKind.MOVE, scope = ActionScope.COMMUNICATIONAL)
        assertEquals(
            DenialReason.INVALID_ACTION_SCOPE,
            assertIs<SafetyDecision.Denied>(evaluator.evaluate(mismatched, now)).reason
        )
    }

    @Test fun staleCriticalSensorTriggersSafeState() {
        val stale = validEvidence().copy(sensors = validEvidence().sensors.map {
            it.copy(observedAt = now.minusSeconds(10))
        })
        val decision = evaluator.evaluate(envelope(0, evidence = stale), now)
        assertEquals(
            SafeStateReason.CRITICAL_SENSOR_STALE,
            assertIs<SafetyDecision.TriggerSafeState>(decision).command.reason
        )
    }

    @Test fun failedCriticalSensorTriggersSafeState() {
        val evidence = validEvidence()
        val broken = evidence.copy(sensors = evidence.sensors.map {
            if (it.sensorId == "imu-primary") it.copy(condition = SensorCondition.FAILED) else it
        })
        val decision = evaluator.evaluate(envelope(0, evidence = broken), now)
        assertEquals(SafeStateReason.CRITICAL_SENSOR_UNAVAILABLE, assertIs<SafetyDecision.TriggerSafeState>(decision).command.reason)
        assertEquals(1, safeCommands.size)
    }

    @Test fun offensiveAndUnverifiedProposalsAreDenied() {
        assertEquals(
            DenialReason.OFFENSIVE_OR_COERCIVE_INTENT,
            assertIs<SafetyDecision.Denied>(evaluator.evaluate(envelope(0, classification = IntentClassification.RETALIATORY), now)).reason
        )
        assertEquals(
            DenialReason.UNVERIFIED_FACTS,
            assertIs<SafetyDecision.Denied>(evaluator.evaluate(envelope(1, factsVerified = false), now)).reason
        )
    }

    @Test fun validAuthorizationIsBoundToProposalScopeBoundsAndExpiry() {
        val decision = assertIs<SafetyDecision.Authorized>(evaluator.evaluate(envelope(0), now))
        assertTrue(decision.token.isValidFor(envelope(0).proposal, now))
        assertFalse(decision.token.isValidFor(envelope(1).proposal, now))
        assertFalse(decision.token.isValidFor(envelope(0).proposal, now.plusSeconds(4)))
    }

    @Test fun offlineShamirRecoveryOnlyReturnsLimitedReenrollmentAuthority() {
        val access = HumanAccessController(
            OfflineShamirRecoveryVerifier { it.shareIndexes.size == 2 },
            HumanAuthorityVerifier { _, _, _ -> true }
        )
        assertNotNull(access.recoverLimitedReenrollment(ShamirRecoveryRequest(setOf(0, 2), "offline-proof"), now))
        assertEquals(
            null,
            access.recoverLimitedReenrollment(ShamirRecoveryRequest(setOf(0), "insufficient"), now)
        )
        assertEquals(null, runCatching { ShamirRecoveryRequest(setOf(0, 3), "out-of-range") }.getOrNull())
    }

    @Test fun missingEvidenceTriggersSafeStateAndExpiredEnvelopeIsDenied() {
        assertIs<SafetyDecision.TriggerSafeState>(evaluator.evaluate(envelope(0, evidence = null), now))
        assertEquals(
            DenialReason.EXPIRED_ENVELOPE,
            assertIs<SafetyDecision.Denied>(evaluator.evaluate(envelope(1).copy(validUntil = now), now)).reason
        )
    }
}
