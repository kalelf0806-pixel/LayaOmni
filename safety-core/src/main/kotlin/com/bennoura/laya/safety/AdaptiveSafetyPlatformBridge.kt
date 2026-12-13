package com.bennoura.laya.safety

import java.time.Duration

public enum class HardwareSensorRole {
    BATTERY, THERMAL, FORCE, COLLISION, PROXIMITY, IMU, POSITION, OTHER
}

/** Declarative inventory discovered by a platform adapter; no platform APIs are referenced here. */
public data class HardwareCapabilityProfile(
    public val profileId: String,
    public val hasPhysicalActuators: Boolean,
    public val availableSensorIds: Set<String>,
    public val hasBattery: Boolean,
    public val hasThermalSensor: Boolean,
    public val hasNetwork: Boolean,
    public val hasHardwareKeystore: Boolean,
    public val supportedAuthFamilies: Set<HumanFactorFamily>,
    public val sensorRoles: Map<String, HardwareSensorRole> = emptyMap()
) {
    init {
        require(profileId.isNotBlank())
        require(availableSensorIds.none { it.isBlank() })
        require(sensorRoles.keys.all { it in availableSensorIds })
    }
}

/**
 * Converts a discovered inventory into a policy using caller-supplied physical limits.
 * On non-actuated hosts, only installed battery/thermal sensors are safety-critical.
 * On actuated hosts, force and collision roles are mandatory; missing roles remain
 * explicit required identifiers so evaluation fails closed rather than silently relaxing.
 */
public class AdaptiveSafetyPlatformBridge(
    private val maximumBounds: Map<ActionScope, PhysicalBounds>,
    private val maximumEvidenceAge: Duration
) {
    init {
        require(maximumBounds.keys.containsAll(ActionScope.entries))
        require(!maximumEvidenceAge.isNegative)
    }

    public fun derivePolicy(profile: HardwareCapabilityProfile): SafetyPolicy {
        val critical = linkedSetOf<String>()
        profile.sensorRoles.forEach { (sensorId, role) ->
            when (role) {
                HardwareSensorRole.BATTERY -> if (profile.hasBattery) critical += sensorId
                HardwareSensorRole.THERMAL -> if (profile.hasThermalSensor) critical += sensorId
                HardwareSensorRole.FORCE, HardwareSensorRole.COLLISION ->
                    if (profile.hasPhysicalActuators) critical += sensorId
                else -> Unit
            }
        }
        if (profile.hasBattery && profile.sensorRoles.values.none { it == HardwareSensorRole.BATTERY }) {
            critical += REQUIRED_BATTERY_SENSOR_ID
        }
        if (profile.hasThermalSensor && profile.sensorRoles.values.none { it == HardwareSensorRole.THERMAL }) {
            critical += REQUIRED_THERMAL_SENSOR_ID
        }
        if (profile.hasPhysicalActuators) {
            val forceIds = profile.sensorRoles.filterValues { it == HardwareSensorRole.FORCE }.keys
            val collisionIds = profile.sensorRoles.filterValues { it == HardwareSensorRole.COLLISION }.keys
            if (forceIds.isEmpty()) critical += REQUIRED_FORCE_SENSOR_ID
            if (collisionIds.isEmpty()) critical += REQUIRED_COLLISION_SENSOR_ID
        }
        return SafetyPolicy(
            maximumBounds = maximumBounds,
            criticalSensorIds = critical,
            maximumEvidenceAge = maximumEvidenceAge,
            hardwareProfileId = profile.profileId,
            hasPhysicalActuators = profile.hasPhysicalActuators,
            availableSensorIds = profile.availableSensorIds,
            hasBattery = profile.hasBattery,
            hasThermalSensor = profile.hasThermalSensor,
            hasNetwork = profile.hasNetwork,
            hasHardwareKeystore = profile.hasHardwareKeystore,
            supportedAuthFamilies = profile.supportedAuthFamilies
        )
    }

    public fun supportsAuthentication(profile: HardwareCapabilityProfile, required: Set<HumanFactorFamily>): Boolean =
        required.isNotEmpty() && profile.supportedAuthFamilies.containsAll(required) && profile.hasHardwareKeystore

    private companion object {
        const val REQUIRED_BATTERY_SENSOR_ID: String = "required.battery"
        const val REQUIRED_THERMAL_SENSOR_ID: String = "required.thermal"
        const val REQUIRED_FORCE_SENSOR_ID: String = "required.force"
        const val REQUIRED_COLLISION_SENSOR_ID: String = "required.collision"
    }
}
