package com.bennoura.laya.safety

import java.nio.file.Files
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class AdaptiveSafetyPlatformBridgeTest {
    private val bounds = ActionScope.entries.associateWith { PhysicalBounds(100.0, 2.0, 50.0, 500.0) }
    private val bridge = AdaptiveSafetyPlatformBridge(bounds, Duration.ofSeconds(3))

    @Test
    fun minimalHostRequiresNoUnavailableSensors() {
        val profile = HardwareCapabilityProfile(
            "minimal", false, emptySet(), false, false, false, false, emptySet()
        )
        assertTrue(bridge.derivePolicy(profile).criticalSensorIds.isEmpty())
        assertFalse(bridge.supportsAuthentication(profile, setOf(HumanFactorFamily.HARDWARE_TOKEN)))
    }

    @Test
    fun mobileHostRequiresOnlyItsPresentBatteryAndThermalSensors() {
        val profile = HardwareCapabilityProfile(
            "mobile", false, setOf("battery-main", "thermal-soc"), true, true, true, true,
            setOf(HumanFactorFamily.MEMORIAL, HumanFactorFamily.HARDWARE_TOKEN),
            mapOf("battery-main" to HardwareSensorRole.BATTERY, "thermal-soc" to HardwareSensorRole.THERMAL)
        )
        val policy = bridge.derivePolicy(profile)
        assertEquals(setOf("battery-main", "thermal-soc"), policy.criticalSensorIds)
        assertEquals("mobile", policy.hardwareProfileId)
        assertEquals(profile.availableSensorIds, policy.availableSensorIds)
        assertTrue(policy.hasBattery && policy.hasThermalSensor && policy.hasNetwork && policy.hasHardwareKeystore)
        assertEquals(profile.supportedAuthFamilies, policy.supportedAuthFamilies)
    }

    @Test
    fun humanoidHostRequiresForceAndCollisionSensorsAndInstalledSafetySensors() {
        val profile = HardwareCapabilityProfile(
            "humanoid", true,
            setOf("battery", "thermal", "left-force", "bumper-front"),
            true, true, true, true,
            HumanFactorFamily.entries.toSet(),
            mapOf(
                "battery" to HardwareSensorRole.BATTERY,
                "thermal" to HardwareSensorRole.THERMAL,
                "left-force" to HardwareSensorRole.FORCE,
                "bumper-front" to HardwareSensorRole.COLLISION
            )
        )
        val policy = bridge.derivePolicy(profile)
        assertEquals(
            setOf("battery", "thermal", "left-force", "bumper-front"),
            policy.criticalSensorIds
        )
        assertTrue(policy.hasPhysicalActuators)
        assertEquals("humanoid", policy.hardwareProfileId)
        assertTrue(bridge.supportsAuthentication(profile, setOf(HumanFactorFamily.MEMORIAL, HumanFactorFamily.HARDWARE_TOKEN)))
    }

    @Test
    fun actuatedHostWithoutForceOrCollisionSensorsFailsClosed() {
        val profile = HardwareCapabilityProfile(
            "incomplete-robot", true, emptySet(), false, false, false, false, emptySet()
        )
        assertEquals(
            setOf("required.force", "required.collision"),
            bridge.derivePolicy(profile).criticalSensorIds
        )
    }



    @Test
    fun mobileProfileCannotAuthorizeMechanicalPhysicalActions() {
        val profile = HardwareCapabilityProfile(
            "mobile-no-actuators", false, emptySet(), false, false, true, true, emptySet()
        )
        val policy = bridge.derivePolicy(profile)
        val now = java.time.Instant.parse("2026-12-11T12:00:00Z")
        val session = SafetySession("mobile-session", "mobile-challenge")
        val access = HumanAccessController(
            OfflineShamirRecoveryVerifier { true },
            HumanAuthorityVerifier { _, _, _ -> true }
        )
        val evaluator = SafetyCoreEvaluator(
            session,
            policy,
            HeartbeatVerifier { _, _, _ -> true },
            SafetyEvidenceVerifier { _, _ -> true },
            ProposalFactsVerifier { _, _, _ -> true },
            InMemorySequenceReplayGuard(),
            access,
            SafeStateSink { }
        )
        val envelope = BrainToSafetyEnvelope(
            sessionId = session.sessionId,
            sequenceNumber = 0,
            emittedAt = now.minusSeconds(1),
            validUntil = now.plusSeconds(5),
            proposal = ActionProposal(
                proposalId = "mobile-move",
                actionKind = ActionKind.MOVE,
                scope = ActionScope.PHYSICAL,
                classification = IntentClassification.BENIGN,
                requestedBounds = PhysicalBounds(),
                factVerificationReference = "verified-facts"
            ),
            heartbeat = HeartbeatProof(
                session.sessionId, session.expectedHeartbeatChallenge, 0,
                now.minusSeconds(1), now.plusSeconds(4), "heartbeat-proof"
            ),
            evidence = SafetyEvidenceSnapshot("mobile-evidence", now, true, true, emptyList())
        )
        val denied = kotlin.test.assertIs<SafetyDecision.Denied>(evaluator.evaluate(envelope, now))
        assertEquals(DenialReason.UNSUPPORTED_HARDWARE_CAPABILITY, denied.reason)
    }

    @Test
    fun declaredBatteryOrThermalCapabilityWithoutDiscoveredSensorFailsClosed() {
        val profile = HardwareCapabilityProfile(
            "inconsistent-mobile", false, emptySet(), true, true, false, false, emptySet()
        )
        assertEquals(
            setOf("required.battery", "required.thermal"),
            bridge.derivePolicy(profile).criticalSensorIds
        )
    }

    @Test
    fun fileReplayGuardRejectsPayloadOverflowBeforeCreatingStateFile() {
        val directory = Files.createTempDirectory("laya-replay-bounded")
        val file = directory.resolve("replay.bin")
        val guard = FileBackedSequenceReplayGuard(
            file,
            SequenceReplayGuardConfig(maximumPayloadBytes = 12, maximumSessions = 4)
        )

        assertFailsWith<IllegalArgumentException> {
            guard.accept("session-a", 1)
        }
        assertFalse(Files.exists(file))
    }

    @Test
    fun fileReplayGuardRejectsSessionOverflowWithoutChangingAcceptedState() {
        val directory = Files.createTempDirectory("laya-replay-session-cap")
        val file = directory.resolve("replay.bin")
        val guard = FileBackedSequenceReplayGuard(
            file,
            SequenceReplayGuardConfig(maximumPayloadBytes = 1_024, maximumSessions = 1)
        )

        assertTrue(guard.accept("session-a", 1))
        assertFailsWith<IllegalArgumentException> {
            guard.accept("session-b", 1)
        }
        assertFalse(guard.accept("session-a", 1))
        assertFailsWith<IllegalArgumentException> {
            guard.accept("session-b", 1)
        }
    }

    @Test
    fun fileReplayGuardRefreshesStateAcrossIndependentInstances() {
        val directory = Files.createTempDirectory("laya-replay-shared")
        val file = directory.resolve("state.bin")
        val first = FileBackedSequenceReplayGuard(file)
        val second = FileBackedSequenceReplayGuard(file)
        assertTrue(first.accept("shared-session", 7))
        assertFalse(second.accept("shared-session", 7))
        assertTrue(second.accept("shared-session", 8))
        assertFalse(first.accept("shared-session", 7))
    }

    @Test
    fun fileReplayGuardSurvivesReconstructionAndFailsClosedOnCorruption() {
        val directory = Files.createTempDirectory("laya-replay-test")
        val file = directory.resolve("replay.bin")
        assertTrue(FileBackedSequenceReplayGuard(file).accept("session-a", 4))
        assertFalse(FileBackedSequenceReplayGuard(file).accept("session-a", 4))
        assertTrue(FileBackedSequenceReplayGuard(file).accept("session-a", 5))
        val bytes = Files.readAllBytes(file)
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 0x01).toByte()
        Files.write(file, bytes)
        assertFailsWith<IllegalStateException> { FileBackedSequenceReplayGuard(file) }
    }
}
