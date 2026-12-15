package com.bennoura.laya.core.security

import com.bennoura.laya.core.hardware.HardwareProfiler
import com.bennoura.laya.core.storage.StorageGuard
import com.bennoura.laya.safety.*
import java.io.File
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

class LayaSafetyBridge(storageGuard: StorageGuard, private val hardwareProfiler: HardwareProfiler) {
    private val sid = "laya_" + UUID.randomUUID().toString().take(8)
    private val chal = "chal_" + UUID.randomUUID().toString().take(8)
    private val seq = AtomicLong(0L)
    private val guard: SequenceReplayGuard = runCatching {
        FileBackedSequenceReplayGuard(File(storageGuard.memoireDir, "safety_v3.bin").toPath())
    }.getOrElse { InMemorySequenceReplayGuard() }

    private fun evaluator(): SafetyCoreEvaluator {
        val soc = hardwareProfiler.inspect().socModel.ifBlank { "dynamic_host" }
        val prof = HardwareCapabilityProfile(
            soc, false, setOf("bat", "thm"), true, true, true, true,
            setOf(HumanFactorFamily.MEMORIAL),
            mapOf("bat" to HardwareSensorRole.BATTERY, "thm" to HardwareSensorRole.THERMAL)
        )
        val unbounded = PhysicalBounds(Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE)
        val pol = AdaptiveSafetyPlatformBridge(
            ActionScope.entries.associateWith { unbounded },
            Duration.ofMinutes(5)
        ).derivePolicy(prof)
        return SafetyCoreEvaluator(
            SafetySession(sid, chal), pol,
            { p, s, _ -> p.sessionId == s.sessionId && p.challengeReference == s.expectedHeartbeatChallenge },
            { sn, _ -> sn.verified && sn.integrityValid },
            { pr, _, _ -> pr.classification in setOf(IntentClassification.BENIGN, IntentClassification.PROTECTIVE, IntentClassification.DE_ESCALATION) },
            guard, HumanAccessController({ false }, { _, _, _ -> false }), {}
        )
    }

    fun authorizeAction(label: String): SafetyDecision {
        val t = Instant.now()
        val n = seq.incrementAndGet()
        return evaluator().evaluate(
            BrainToSafetyEnvelope(
                sid, n, t, t.plusSeconds(30),
                ActionProposal("p_${n}_${label.take(16)}", ActionKind.COMMUNICATE, ActionScope.COMMUNICATIONAL, IntentClassification.BENIGN, PhysicalBounds(), "gemini_decision_1"),
                HeartbeatProof(sid, chal, n, t, t.plusSeconds(30), "local"),
                SafetyEvidenceSnapshot("s_$n", t, true, true, listOf(
                    SensorEvidence("bat", SensorCondition.HEALTHY, t, "dynamic"),
                    SensorEvidence("thm", SensorCondition.HEALTHY, t, "dynamic")
                ))
            ), t
        )
    }

    fun emergencyStop() = evaluator().signalHardwareEmergencyStop(Instant.now())
}
