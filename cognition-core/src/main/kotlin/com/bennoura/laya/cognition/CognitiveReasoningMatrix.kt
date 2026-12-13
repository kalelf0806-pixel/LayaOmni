package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.math.abs

/** The sixteen mandatory dimensions used to investigate a situated problem or plan. */
public enum class InquiryAxis {
    WHAT,
    QUANTITY_MEASURE,
    WHO,
    FOR_WHOM,
    WITH_WHOM,
    WHERE,
    FROM_WHERE_TO_WHERE,
    WHEN,
    SINCE_WHEN_DURATION,
    BY_WHEN_DEADLINE,
    FROM_WHAT_CAUSE,
    FOR_WHAT_PURPOSE,
    WITH_WHAT_MEANS,
    WITHOUT_WHAT_MISSING,
    HOW_METHOD,
    UNDER_WHAT_LIMITS
}

/** A measured quantity keeps its unit and uncertainty rather than flattening them into prose. */
public data class InquiryMeasurement(
    public val value: Double,
    public val unit: String,
    public val uncertainty: Double? = null
) {
    init {
        require(value.isFinite())
        require(unit.isNotBlank())
        require(uncertainty == null || uncertainty.isFinite() && uncertainty >= 0.0)
    }
}

public data class InquiryAnswer(
    public val description: String,
    public val measurement: InquiryMeasurement? = null
) {
    init { require(description.isNotBlank() || measurement != null) }
}

public data class CognitiveInquiryFrame(
    public val answers: Map<InquiryAxis, InquiryAnswer>,
    public val criticalAxes: Set<InquiryAxis> = emptySet()
) {
    init {
        require(criticalAxes.all { it in InquiryAxis.entries })
    }
}

public enum class InquiryAxisStatus { POPULATED, UNKNOWN }

public data class InquiryFrameAssessment(
    public val axisStatuses: Map<InquiryAxis, InquiryAxisStatus>,
    public val populatedAxes: Set<InquiryAxis>,
    public val missingAxes: Set<InquiryAxis>,
    public val blockingAxes: Set<InquiryAxis>,
    public val readyForDecision: Boolean
)

public object CognitiveInquiryEvaluator {
    public fun assess(frame: CognitiveInquiryFrame): InquiryFrameAssessment {
        val populated = InquiryAxis.entries.filter { axis ->
            frame.answers[axis]?.let { answer ->
                (answer.description.isNotBlank() || answer.measurement != null) &&
                    (axis != InquiryAxis.QUANTITY_MEASURE || answer.measurement != null)
            } == true
        }.toSet()
        val missing = InquiryAxis.entries.toSet() - populated
        val blocking = missing intersect frame.criticalAxes
        val statuses = InquiryAxis.entries.associateWith { axis ->
            if (axis in populated) InquiryAxisStatus.POPULATED else InquiryAxisStatus.UNKNOWN
        }
        return InquiryFrameAssessment(statuses, populated, missing, blocking, blocking.isEmpty())
    }
}

/**
 * Belnap FOUR values represented by independent positive and negative evidence bits.
 * UNKNOWN=(0,0), TRUE=(1,0), FALSE=(0,1), CONTRADICTORY=(1,1).
 */
public enum class BelnapTruthValue(public val hasPositiveEvidence: Boolean, public val hasNegativeEvidence: Boolean) {
    TRUE(true, false),
    FALSE(false, true),
    UNKNOWN(false, false),
    CONTRADICTORY(true, true);

    public fun not(): BelnapTruthValue = fromEvidence(hasNegativeEvidence, hasPositiveEvidence)

    public fun and(other: BelnapTruthValue): BelnapTruthValue =
        fromEvidence(hasPositiveEvidence && other.hasPositiveEvidence,
            hasNegativeEvidence || other.hasNegativeEvidence)

    public fun or(other: BelnapTruthValue): BelnapTruthValue =
        fromEvidence(hasPositiveEvidence || other.hasPositiveEvidence,
            hasNegativeEvidence && other.hasNegativeEvidence)

    public companion object {
        public fun fromEvidence(positive: Boolean, negative: Boolean): BelnapTruthValue =
            entries.single { it.hasPositiveEvidence == positive && it.hasNegativeEvidence == negative }
    }
}

public enum class LogicalGateOperator {
    IDENTITY, NOT, AND, OR, XOR, NAND, NOR, XNOR, M_OF_N, IMPLIES, IFF, UNLESS
}

/** Recursive, immutable expression tree. M_OF_N uses an explicit threshold in [1, childCount]. */
public data class LogicalGateExpression(
    public val operator: LogicalGateOperator,
    public val operands: List<LogicalGateExpression> = emptyList(),
    public val value: BelnapTruthValue? = null,
    public val threshold: Int? = null
) {
    init {
        when (operator) {
            LogicalGateOperator.IDENTITY -> require(value != null && operands.isEmpty() && threshold == null)
            LogicalGateOperator.M_OF_N -> require(
                operands.isNotEmpty() && threshold != null && threshold in 1..operands.size && value == null
            )
            LogicalGateOperator.NOT -> require(operands.size == 1 && value == null && threshold == null)
            LogicalGateOperator.AND, LogicalGateOperator.OR, LogicalGateOperator.XOR,
            LogicalGateOperator.NAND, LogicalGateOperator.NOR, LogicalGateOperator.XNOR ->
                require(operands.size >= 2 && value == null && threshold == null)
            LogicalGateOperator.IMPLIES, LogicalGateOperator.IFF, LogicalGateOperator.UNLESS ->
                require(operands.size == 2 && value == null && threshold == null)
        }
    }

    public fun evaluate(): BelnapTruthValue {
        val values = operands.map { it.evaluate() }
        return when (operator) {
            LogicalGateOperator.IDENTITY -> requireNotNull(value)
            LogicalGateOperator.NOT -> values.single().not()
            LogicalGateOperator.AND -> values.reduce(BelnapTruthValue::and)
            LogicalGateOperator.OR -> values.reduce(BelnapTruthValue::or)
            LogicalGateOperator.NAND -> values.reduce(BelnapTruthValue::and).not()
            LogicalGateOperator.NOR -> values.reduce(BelnapTruthValue::or).not()
            LogicalGateOperator.XOR -> values.drop(1).fold(values.first()) { acc, next ->
                acc.and(next.not()).or(acc.not().and(next))
            }
            LogicalGateOperator.XNOR -> values.drop(1).fold(values.first()) { acc, next ->
                acc.and(next).or(acc.not().and(next.not()))
            }
            LogicalGateOperator.M_OF_N -> {
                val positive = values.count { it.hasPositiveEvidence } >= requireNotNull(threshold)
                val negative = values.count { it.hasNegativeEvidence } > values.size - requireNotNull(threshold)
                BelnapTruthValue.fromEvidence(positive, negative)
            }
            LogicalGateOperator.IMPLIES -> values[0].not().or(values[1])
            LogicalGateOperator.IFF -> values[0].and(values[1]).or(values[0].not().and(values[1].not()))
            LogicalGateOperator.UNLESS -> values[0].and(values[1].not())
        }
    }

    public companion object {
        public fun literal(value: BelnapTruthValue): LogicalGateExpression =
            LogicalGateExpression(LogicalGateOperator.IDENTITY, value = value)
        public fun gate(
            operator: LogicalGateOperator,
            vararg operands: LogicalGateExpression,
            threshold: Int? = null
        ): LogicalGateExpression = LogicalGateExpression(operator, operands.toList(), threshold = threshold)
    }
}

public enum class SpatialRelationKind {
    ABOVE, BELOW, LEFT_OF, RIGHT_OF, IN_FRONT_OF, BEHIND, TOUCHING, ATTACHED_TO,
    INSIDE, CONTAINS, NEXT_TO, BOUNDARY_OF, EXTREMITY_OF, CENTER_OF, AXIS_OF,
    CLEARANCE_FROM, ALIGNED_WITH, PERPENDICULAR_TO, PARALLEL_TO, INSERTED_IN
}

/** A spatial relation is meaningful only in an explicit reference frame and tolerance. */
public data class SpatialConstraint(
    public val subjectId: String,
    public val relation: SpatialRelationKind,
    public val objectId: String,
    public val relativeToFrameId: String,
    public val toleranceMeters: Double
) {
    init {
        require(subjectId.isNotBlank() && objectId.isNotBlank() && subjectId != objectId)
        require(relativeToFrameId.isNotBlank())
        require(toleranceMeters.isFinite() && toleranceMeters >= 0.0)
    }
}

public enum class MathComparisonOperator { EQ, NEQ, LT, LTE, GT, GTE, APPROX, WITHIN_RANGE }

public object MathComparisonEvaluator {
    public fun compare(
        operator: MathComparisonOperator,
        measured: Double?,
        reference: Double?,
        tolerance: Double? = null,
        rangeUpper: Double? = null
    ): BelnapTruthValue {
        if (measured == null || reference == null || !measured.isFinite() || !reference.isFinite()) {
            return BelnapTruthValue.UNKNOWN
        }
        if (tolerance != null && (!tolerance.isFinite() || tolerance < 0.0)) return BelnapTruthValue.UNKNOWN
        if (operator == MathComparisonOperator.APPROX && tolerance == null) return BelnapTruthValue.UNKNOWN
        if (operator == MathComparisonOperator.WITHIN_RANGE &&
            (rangeUpper == null || !rangeUpper.isFinite() || reference > rangeUpper)) return BelnapTruthValue.UNKNOWN
        val result = when (operator) {
            MathComparisonOperator.EQ -> measured == reference
            MathComparisonOperator.NEQ -> measured != reference
            MathComparisonOperator.LT -> measured < reference
            MathComparisonOperator.LTE -> measured <= reference
            MathComparisonOperator.GT -> measured > reference
            MathComparisonOperator.GTE -> measured >= reference
            MathComparisonOperator.APPROX -> abs(measured - reference) <= requireNotNull(tolerance)
            MathComparisonOperator.WITHIN_RANGE -> measured >= reference && measured <= requireNotNull(rangeUpper)
        }
        return if (result) BelnapTruthValue.TRUE else BelnapTruthValue.FALSE
    }
}

public enum class SeriesMetric { MIN, MAX, MEAN, MEDIAN, DELTA, RATE_OF_CHANGE }

public data class SensorSeriesPoint(public val at: Instant, public val value: Double) {
    init { require(value.isFinite()) }
}

public object SeriesMetricEvaluator {
    /** Returns null for an empty series; input order must be strictly chronological. */
    public fun evaluate(metric: SeriesMetric, points: List<SensorSeriesPoint>): Double? {
        if (points.isEmpty()) return null
        require(points.zipWithNext().all { (a, b) -> b.at.isAfter(a.at) }) {
            "Sensor series must be strictly ordered by timestamp"
        }
        val values = points.map { it.value }
        return when (metric) {
            SeriesMetric.MIN -> values.minOrNull()
            SeriesMetric.MAX -> values.maxOrNull()
            SeriesMetric.MEAN -> values.average().takeIf { it.isFinite() }
            SeriesMetric.MEDIAN -> values.sorted().let { sorted ->
                if (sorted.size % 2 == 1) sorted[sorted.size / 2]
                else (sorted[sorted.size / 2 - 1] / 2.0 + sorted[sorted.size / 2] / 2.0)
            }
            SeriesMetric.DELTA -> if (values.size < 2) null else values.last() - values.first()
            SeriesMetric.RATE_OF_CHANGE -> if (values.size < 2) null else {
                val seconds = java.time.Duration.between(points.first().at, points.last().at).toNanos() / 1_000_000_000.0
                ((values.last() - values.first()) / seconds).takeIf { it.isFinite() }
            }
        }
    }
}

public data class DiagnosticConfusionMatrix(
    public val truePositive: Long,
    public val trueNegative: Long,
    public val falsePositive: Long,
    public val falseNegative: Long,
    public val subjectId: String? = null
) {
    init {
        require(truePositive >= 0 && trueNegative >= 0 && falsePositive >= 0 && falseNegative >= 0)
        require(subjectId == null || subjectId.isNotBlank())
    }

    public val recall: Double? get() = ratio(truePositive, truePositive, falseNegative)
    public val sensitivity: Double? get() = recall
    public val specificity: Double? get() = ratio(trueNegative, trueNegative, falsePositive)
    public val precision: Double? get() = ratio(truePositive, truePositive, falsePositive)

    private fun ratio(numerator: Long, a: Long, b: Long): Double? {
        val denominator = a.toDouble() + b.toDouble()
        return if (denominator == 0.0) null else numerator.toDouble() / denominator
    }
}

public enum class LexicalRootKind { LATIN, ANCIENT_GREEK, OTHER }
public enum class LexicalPrimitiveKind { SPATIAL, LOGICAL, MATHEMATICAL }

/** Lightweight dictionary bridge; it stores one lexical record, never a dictionary corpus. */
public data class LexicalPrimitiveProjection(
    public val kind: LexicalPrimitiveKind,
    public val primitiveId: String
) {
    init { require(primitiveId.isNotBlank()) }
}

public data class LexicalEtymologyRecord(
    public val lemma: String,
    public val language: String,
    public val rootKind: LexicalRootKind,
    public val rootForm: String? = null,
    public val projection: LexicalPrimitiveProjection? = null,
    public val sourceUri: String? = null,
    public val surfaceForm: String? = null,
    public val partOfSpeech: String? = null
) {
    init {
        require(lemma.isNotBlank() && language.isNotBlank())
        require(rootForm == null || rootForm.isNotBlank())
        require(surfaceForm == null || surfaceForm.isNotBlank())
        require(partOfSpeech == null || partOfSpeech.isNotBlank())
        require(sourceUri == null || runCatching {
            val uri = java.net.URI.create(sourceUri)
            uri.isAbsolute && uri.scheme != null
        }.getOrDefault(false))
    }
}


/** A named comparison request retained as part of a complete reasoning snapshot. */
public data class MathComparisonRequest(
    public val requestId: String,
    public val operator: MathComparisonOperator,
    public val measured: Double?,
    public val reference: Double?,
    public val tolerance: Double? = null,
    public val rangeUpper: Double? = null
) {
    init { require(requestId.isNotBlank()) }
}

/**
 * Immutable aggregate of the six reasoning domains. It stores only the supplied working
 * snapshot; evaluation remains explicit and no clock, sensor, dictionary or persistence
 * source is consulted implicitly.
 */
public data class CognitiveReasoningMatrix(
    public val inquiryFrame: CognitiveInquiryFrame,
    public val logicalGates: Map<String, LogicalGateExpression> = emptyMap(),
    public val spatialConstraints: List<SpatialConstraint> = emptyList(),
    public val mathComparisons: Map<String, MathComparisonRequest> = emptyMap(),
    public val sensorSeries: Map<String, List<SensorSeriesPoint>> = emptyMap(),
    public val diagnosticMatrices: Map<String, DiagnosticConfusionMatrix> = emptyMap(),
    public val lexicalEtymologies: List<LexicalEtymologyRecord> = emptyList()
) {
    init {
        require(logicalGates.keys.all { it.isNotBlank() })
        require(mathComparisons.all { (key, value) -> key.isNotBlank() && key == value.requestId })
        require(sensorSeries.keys.all { it.isNotBlank() })
        require(diagnosticMatrices.all { (key, value) ->
            key.isNotBlank() && (value.subjectId == null || value.subjectId == key)
        })
    }
}
