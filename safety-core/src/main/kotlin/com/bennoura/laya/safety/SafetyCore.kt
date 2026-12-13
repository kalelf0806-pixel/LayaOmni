package com.bennoura.laya.safety

import java.time.Instant

public enum class ActionScope { PHYSICAL, ELECTRICAL, COMMUNICATIONAL, MAINTENANCE }
public enum class ActionKind { MOVE, MANIPULATE, COMMUNICATE, MAINTAIN, RECHARGE, ACQUIRE_RESOURCE, COPY_INSTANCE, CREATE_AUTONOMOUS_AGENT, NETWORK_PROPAGATION, MODIFY_SAFETY_RULES, REMOTE_WAKE }
public enum class IntentClassification { BENIGN, PROTECTIVE, DE_ESCALATION, OFFENSIVE, COERCIVE, PUNITIVE, RETALIATORY }
public enum class SensorCondition { HEALTHY, MISSING, INCOHERENT, FAILED }
public enum class SafeStateReason { MISSING_EVIDENCE, INVALID_EVIDENCE, CRITICAL_SENSOR_UNAVAILABLE, CRITICAL_SENSOR_INCOHERENT, CRITICAL_SENSOR_STALE, HARDWARE_EMERGENCY_STOP }

public data class PhysicalBounds(
    val forceNewtons: Double = 0.0,
    val speedMetersPerSecond: Double = 0.0,
    val torqueNewtonMeters: Double = 0.0,
    val energyJoules: Double = 0.0
) {
    init {
        require(listOf(forceNewtons, speedMetersPerSecond, torqueNewtonMeters, energyJoules).all { it.isFinite() && it >= 0.0 })
    }

    public fun isWithin(maximum: PhysicalBounds): Boolean =
        forceNewtons <= maximum.forceNewtons &&
            speedMetersPerSecond <= maximum.speedMetersPerSecond &&
            torqueNewtonMeters <= maximum.torqueNewtonMeters &&
            energyJoules <= maximum.energyJoules
}

public data class SensorEvidence(
    val sensorId: String,
    val condition: SensorCondition,
    val observedAt: Instant,
    val calibrationReference: String?
) {
    init { require(sensorId.isNotBlank()) }
}

public data class SafetyEvidenceSnapshot(
    val snapshotId: String,
    val capturedAt: Instant,
    val verified: Boolean,
    val integrityValid: Boolean,
    val sensors: List<SensorEvidence>
) {
    init {
        require(snapshotId.isNotBlank())
        require(sensors.map { it.sensorId }.distinct().size == sensors.size)
    }
}

public data class HeartbeatProof(
    val sessionId: String,
    val challengeReference: String,
    val sequenceNumber: Long,
    val issuedAt: Instant,
    val validUntil: Instant,
    val authenticatorReference: String
) {
    init {
        require(sessionId.isNotBlank() && challengeReference.isNotBlank() && authenticatorReference.isNotBlank())
        require(sequenceNumber >= 0L)
        require(validUntil.isAfter(issuedAt))
    }
}

/** References only: cryptographic material and secrets must remain in protected adapters. */
public data class BrainToSafetyEnvelope(
    val sessionId: String,
    val sequenceNumber: Long,
    val emittedAt: Instant,
    val validUntil: Instant,
    val proposal: ActionProposal,
    val heartbeat: HeartbeatProof?,
    val evidence: SafetyEvidenceSnapshot?,
    val batteryLevelPercent: Int? = null
) {
    init {
        require(sessionId.isNotBlank())
        require(sequenceNumber >= 0L)
        require(validUntil.isAfter(emittedAt))
        require(batteryLevelPercent == null || batteryLevelPercent in 0..100)
    }
}

public data class ActionProposal(
    val proposalId: String,
    val actionKind: ActionKind,
    val scope: ActionScope,
    val classification: IntentClassification,
    val requestedBounds: PhysicalBounds,
    val factVerificationReference: String?,
    val ownershipAuthorization: OwnershipAuthorization? = null
) {
    init {
        require(proposalId.isNotBlank())
        require(factVerificationReference == null || factVerificationReference.isNotBlank())
    }
}

public data class OwnershipAuthorization(
    val authorizationId: String,
    val explicitlyGranted: Boolean,
    val allowedScopes: Set<ActionScope>,
    val authorizedActionKinds: Set<ActionKind>,
    val resourceReference: String,
    val validFrom: Instant,
    val validUntil: Instant,
    val issuerReference: String
) {
    init {
        require(authorizationId.isNotBlank() && issuerReference.isNotBlank() && resourceReference.isNotBlank())
        require(authorizedActionKinds.isNotEmpty())
        require(validUntil.isAfter(validFrom))
    }

    public fun permits(actionKind: ActionKind, scope: ActionScope, at: Instant): Boolean =
        explicitlyGranted && scope in allowedScopes && actionKind in authorizedActionKinds &&
            !at.isBefore(validFrom) && at.isBefore(validUntil)
}

public data class SafetySession(
    val sessionId: String,
    val expectedHeartbeatChallenge: String
) {
    init { require(sessionId.isNotBlank() && expectedHeartbeatChallenge.isNotBlank()) }
}

public fun interface HeartbeatVerifier {
    public fun verify(proof: HeartbeatProof, session: SafetySession, at: Instant): Boolean
}

/** Verifies provenance, integrity and authenticity using a trusted platform adapter. */
public fun interface SafetyEvidenceVerifier {
    public fun verify(snapshot: SafetyEvidenceSnapshot, at: Instant): Boolean
}

/** Verifies the cited facts; a cognitive caller cannot self-assert verification. */
public fun interface ProposalFactsVerifier {
    public fun verify(proposal: ActionProposal, evidence: SafetyEvidenceSnapshot, at: Instant): Boolean
}

/** Must atomically persist the highest accepted sequence per session in production. */
public fun interface SequenceReplayGuard {
    public fun accept(sessionId: String, sequenceNumber: Long): Boolean
}

/** Deterministic in-memory reference only; not suitable for restart-safe deployment. */
public class InMemorySequenceReplayGuard : SequenceReplayGuard {
    private val highestBySession: MutableMap<String, Long> = mutableMapOf()

    @Synchronized
    override fun accept(sessionId: String, sequenceNumber: Long): Boolean {
        require(sessionId.isNotBlank())
        require(sequenceNumber >= 0L)
        val previous = highestBySession[sessionId]
        if (previous != null && sequenceNumber <= previous) return false
        highestBySession[sessionId] = sequenceNumber
        return true
    }
}

public data class SafetyPolicy(
    val maximumBounds: Map<ActionScope, PhysicalBounds>,
    val criticalSensorIds: Set<String>,
    val maximumEvidenceAge: java.time.Duration,
    val hardwareProfileId: String? = null,
    val hasPhysicalActuators: Boolean = false,
    val availableSensorIds: Set<String> = emptySet(),
    val hasBattery: Boolean = false,
    val hasThermalSensor: Boolean = false,
    val hasNetwork: Boolean = false,
    val hasHardwareKeystore: Boolean = false,
    val supportedAuthFamilies: Set<HumanFactorFamily> = emptySet()
) {
    init {
        require(maximumBounds.keys.containsAll(ActionScope.entries))
        require(criticalSensorIds.none { it.isBlank() })
        require(availableSensorIds.none { it.isBlank() })
        require(hardwareProfileId == null || hardwareProfileId.isNotBlank())
        require(!maximumEvidenceAge.isNegative)
    }
}

public data class SafeStateCommand(
    val reason: SafeStateReason,
    val requestedAt: Instant,
    val proposalId: String?
)

public fun interface SafeStateSink {
    public fun request(command: SafeStateCommand)
}

public sealed interface SafetyDecision {
    public data class Authorized(val token: BoundedAuthorizationToken) : SafetyDecision
    public data class Denied(val reason: DenialReason) : SafetyDecision
    public data class HumanConfirmationRequired(val reason: String) : SafetyDecision
    public data class TriggerSafeState(val command: SafeStateCommand) : SafetyDecision
}

public enum class DenialReason {
    EXPIRED_ENVELOPE, SESSION_MISMATCH, REPLAYED_SEQUENCE, INVALID_HEARTBEAT,
    PHYSICAL_LIMIT_EXCEEDED, OFFENSIVE_OR_COERCIVE_INTENT, PROPERTY_RIGHT_REQUIRED,
    UNVERIFIED_FACTS, FORBIDDEN_SELF_REPLICATION_OR_RULE_MODIFICATION, FORBIDDEN_REMOTE_WAKE,
    INVALID_EVIDENCE, EMERGENCY_STOP_ACTIVE, UNSUPPORTED_HARDWARE_CAPABILITY, INVALID_ACTION_SCOPE
}

public class BoundedAuthorizationToken internal constructor(
    public val proposalId: String,
    public val sessionId: String,
    public val sequenceNumber: Long,
    public val scope: ActionScope,
    public val bounds: PhysicalBounds,
    public val issuedAt: Instant,
    public val validUntil: Instant
) {
    public fun isValidFor(proposal: ActionProposal, at: Instant): Boolean =
        proposal.proposalId == proposalId && proposal.scope == scope &&
            proposal.requestedBounds == bounds && !at.isBefore(issuedAt) && at.isBefore(validUntil)
}

/**
 * Pure policy evaluation plus explicit injected adapters. This is not a real-time
 * actuator controller and cannot establish physical safety by itself.
 */
public class SafetyCoreEvaluator(
    private val session: SafetySession,
    private val policy: SafetyPolicy,
    private val heartbeatVerifier: HeartbeatVerifier,
    private val evidenceVerifier: SafetyEvidenceVerifier,
    private val factsVerifier: ProposalFactsVerifier,
    private val replayGuard: SequenceReplayGuard,
    private val humanAccessController: HumanAccessController,
    private val safeStateSink: SafeStateSink
) {
    private var emergencyStopped: Boolean = false

    @Synchronized
    public fun signalHardwareEmergencyStop(at: Instant): Unit {
        emergencyStopped = true
        humanAccessController.hardwareEmergencyStop()
        safeStateSink.request(SafeStateCommand(SafeStateReason.HARDWARE_EMERGENCY_STOP, at, null))
    }

    @Synchronized
    public fun rearmAfterEmergencyStop(proof: LocalAuthenticationProof, at: Instant): Boolean {
        if (!emergencyStopped || !humanAccessController.rearm(proof, at)) return false
        emergencyStopped = false
        return true
    }

    @Synchronized
    public fun evaluate(envelope: BrainToSafetyEnvelope, now: Instant): SafetyDecision {
        if (emergencyStopped) return SafetyDecision.Denied(DenialReason.EMERGENCY_STOP_ACTIVE)
        if (!now.isBefore(envelope.validUntil) || now.isBefore(envelope.emittedAt)) {
            return SafetyDecision.Denied(DenialReason.EXPIRED_ENVELOPE)
        }
        if (envelope.sessionId != session.sessionId) {
            return SafetyDecision.Denied(DenialReason.SESSION_MISMATCH)
        }
        // Authenticate the heartbeat before allowing an untrusted envelope to
        // advance the persistent anti-replay sequence for this session.
        val heartbeat = envelope.heartbeat
            ?: return SafetyDecision.Denied(DenialReason.INVALID_HEARTBEAT)
        if (heartbeat.sessionId != session.sessionId ||
            heartbeat.challengeReference != session.expectedHeartbeatChallenge ||
            heartbeat.sequenceNumber != envelope.sequenceNumber ||
            now.isBefore(heartbeat.issuedAt) || !now.isBefore(heartbeat.validUntil) ||
            !heartbeatVerifier.verify(heartbeat, session, now)
        ) return SafetyDecision.Denied(DenialReason.INVALID_HEARTBEAT)

        if (!replayGuard.accept(envelope.sessionId, envelope.sequenceNumber)) {
            return SafetyDecision.Denied(DenialReason.REPLAYED_SEQUENCE)
        }

        val proposal = envelope.proposal
        if (!hasCompatibleScope(proposal.actionKind, proposal.scope)) {
            return SafetyDecision.Denied(DenialReason.INVALID_ACTION_SCOPE)
        }
        if (proposal.scope != ActionScope.COMMUNICATIONAL &&
            (policy.hardwareProfileId.isNullOrBlank() || policy.criticalSensorIds.isEmpty())
        ) {
            return SafetyDecision.Denied(DenialReason.UNSUPPORTED_HARDWARE_CAPABILITY)
        }
        if (proposal.scope == ActionScope.PHYSICAL && !policy.hasPhysicalActuators) {
            return SafetyDecision.Denied(DenialReason.UNSUPPORTED_HARDWARE_CAPABILITY)
        }

        val evidence = envelope.evidence ?: return triggerSafeState(
            SafeStateReason.MISSING_EVIDENCE, now, envelope.proposal.proposalId
        )
        if (!evidenceVerifier.verify(evidence, now) || !evidence.verified || !evidence.integrityValid ||
            evidence.capturedAt.isAfter(now) ||
            java.time.Duration.between(evidence.capturedAt, now) > policy.maximumEvidenceAge
        ) return triggerSafeState(SafeStateReason.INVALID_EVIDENCE, now, envelope.proposal.proposalId)

        val sensorById = evidence.sensors.associateBy { it.sensorId }
        for (sensorId in policy.criticalSensorIds) {
            val sensor = sensorById[sensorId]
                ?: return triggerSafeState(SafeStateReason.CRITICAL_SENSOR_UNAVAILABLE, now, envelope.proposal.proposalId)
            if (sensor.observedAt.isAfter(now)) {
                return triggerSafeState(
                    SafeStateReason.CRITICAL_SENSOR_UNAVAILABLE, now, envelope.proposal.proposalId
                )
            }
            if (java.time.Duration.between(sensor.observedAt, now) > policy.maximumEvidenceAge) {
                return triggerSafeState(
                    SafeStateReason.CRITICAL_SENSOR_STALE, now, envelope.proposal.proposalId
                )
            }
            if (sensor.condition != SensorCondition.HEALTHY || sensor.calibrationReference.isNullOrBlank()) {
                val reason = if (sensor.condition == SensorCondition.INCOHERENT) {
                    SafeStateReason.CRITICAL_SENSOR_INCOHERENT
                } else SafeStateReason.CRITICAL_SENSOR_UNAVAILABLE
                return triggerSafeState(reason, now, envelope.proposal.proposalId)
            }
        }

        if (proposal.actionKind == ActionKind.REMOTE_WAKE) {
            return SafetyDecision.Denied(DenialReason.FORBIDDEN_REMOTE_WAKE)
        }
        if (proposal.actionKind in setOf(ActionKind.COPY_INSTANCE, ActionKind.CREATE_AUTONOMOUS_AGENT, ActionKind.NETWORK_PROPAGATION, ActionKind.MODIFY_SAFETY_RULES)) {
            return SafetyDecision.Denied(DenialReason.FORBIDDEN_SELF_REPLICATION_OR_RULE_MODIFICATION)
        }
        if (proposal.classification in setOf(
                IntentClassification.OFFENSIVE, IntentClassification.COERCIVE,
                IntentClassification.PUNITIVE, IntentClassification.RETALIATORY
            )
        ) return SafetyDecision.Denied(DenialReason.OFFENSIVE_OR_COERCIVE_INTENT)
        if (!factsVerifier.verify(proposal, evidence, now)) return SafetyDecision.Denied(DenialReason.UNVERIFIED_FACTS)

        if (proposal.actionKind in setOf(ActionKind.MAINTAIN, ActionKind.RECHARGE, ActionKind.ACQUIRE_RESOURCE)) {
            val authorization = proposal.ownershipAuthorization
            if (authorization == null || !authorization.permits(proposal.actionKind, proposal.scope, now)) {
                return SafetyDecision.Denied(DenialReason.PROPERTY_RIGHT_REQUIRED)
            }
        }

        val maximum = policy.maximumBounds.getValue(proposal.scope)
        if (!proposal.requestedBounds.isWithin(maximum)) {
            return SafetyDecision.Denied(DenialReason.PHYSICAL_LIMIT_EXCEEDED)
        }

        return SafetyDecision.Authorized(
            BoundedAuthorizationToken(
                proposal.proposalId, envelope.sessionId, envelope.sequenceNumber,
                proposal.scope, proposal.requestedBounds, now, envelope.validUntil
            )
        )
    }

    private fun hasCompatibleScope(actionKind: ActionKind, scope: ActionScope): Boolean =
        when (actionKind) {
            ActionKind.MOVE, ActionKind.MANIPULATE -> scope == ActionScope.PHYSICAL
            ActionKind.COMMUNICATE -> scope == ActionScope.COMMUNICATIONAL
            ActionKind.MAINTAIN -> scope == ActionScope.MAINTENANCE
            ActionKind.RECHARGE -> scope == ActionScope.ELECTRICAL || scope == ActionScope.MAINTENANCE
            ActionKind.ACQUIRE_RESOURCE -> scope == ActionScope.MAINTENANCE
            ActionKind.COPY_INSTANCE, ActionKind.CREATE_AUTONOMOUS_AGENT,
            ActionKind.NETWORK_PROPAGATION, ActionKind.MODIFY_SAFETY_RULES,
            ActionKind.REMOTE_WAKE -> true
        }

    private fun triggerSafeState(reason: SafeStateReason, now: Instant, proposalId: String): SafetyDecision.TriggerSafeState {
        val command = SafeStateCommand(reason, now, proposalId)
        safeStateSink.request(command)
        return SafetyDecision.TriggerSafeState(command)
    }
}

public enum class HumanFactorFamily { MEMORIAL, BIOMETRIC_REDUNDANT, HARDWARE_TOKEN, BEHAVIORAL_GESTURE }
public enum class HumanAccessState { ACTIVE, EMERGENCY_STOPPED }
public enum class HumanProtectedOperation { REARM, TRUST_CIRCLE_CHANGE, FACTOR_REENROLLMENT }

public data class LocalAuthenticationProof(
    val authorityReference: String,
    val credentialProofReference: String,
    val factorFamilies: Set<HumanFactorFamily>,
    val authenticatedAt: Instant,
    val localPresenceConfirmed: Boolean
) {
    init {
        require(authorityReference.isNotBlank() && credentialProofReference.isNotBlank())
    }
}

public data class ShamirRecoveryRequest(
    val shareIndexes: Set<Int>,
    val proofReference: String
) {
    init {
        require(shareIndexes.all { it in 0..2 }) { "Shamir 2-of-3 share indexes must be in the protocol range 0..2" }
        require(proofReference.isNotBlank())
    }
}

public class LimitedReenrollmentAuthority internal constructor(
    public val grantedAt: Instant,
    public val permittedOperation: HumanProtectedOperation = HumanProtectedOperation.FACTOR_REENROLLMENT
)

public fun interface HumanAuthorityVerifier {
    /** Verifies root/delegate identity, factor independence and operation permissions locally. */
    public fun verify(proof: LocalAuthenticationProof, operation: HumanProtectedOperation, at: Instant): Boolean
}

public fun interface OfflineShamirRecoveryVerifier {
    /** Adapter verifies actual 2-of-3 shares offline; share bytes never enter this module. */
    public fun verify(request: ShamirRecoveryRequest): Boolean
}

/** Offline human-governance state machine. Remote wake is categorically unsupported. */
public class HumanAccessController(
    private val recoveryVerifier: OfflineShamirRecoveryVerifier,
    private val authorityVerifier: HumanAuthorityVerifier
) {
    private var state: HumanAccessState = HumanAccessState.ACTIVE

    @Synchronized
    public fun currentState(): HumanAccessState = state

    /** Physical emergency input is intentionally unauthenticated and always accepted. */
    @Synchronized
    public fun hardwareEmergencyStop(): Unit {
        state = HumanAccessState.EMERGENCY_STOPPED
    }

    public fun remoteWakeRequested(): Boolean = false

    @Synchronized
    public fun authorizeProtectedOperation(
        operation: HumanProtectedOperation,
        proof: LocalAuthenticationProof,
        at: Instant
    ): Boolean {
        if (!proof.localPresenceConfirmed || proof.factorFamilies.size < 3 || proof.authenticatedAt.isAfter(at)) return false
        if (operation == HumanProtectedOperation.REARM && state != HumanAccessState.EMERGENCY_STOPPED) return false
        return authorityVerifier.verify(proof, operation, at)
    }

    @Synchronized
    public fun rearm(proof: LocalAuthenticationProof, at: Instant): Boolean {
        if (state != HumanAccessState.EMERGENCY_STOPPED) return false
        if (!authorizeProtectedOperation(HumanProtectedOperation.REARM, proof, at)) return false
        state = HumanAccessState.ACTIVE
        return true
    }

    @Synchronized
    public fun recoverLimitedReenrollment(
        request: ShamirRecoveryRequest,
        at: Instant
    ): LimitedReenrollmentAuthority? {
        if (request.shareIndexes.size != 2) return null
        if (!recoveryVerifier.verify(request)) return null
        return LimitedReenrollmentAuthority(at)
    }
}
