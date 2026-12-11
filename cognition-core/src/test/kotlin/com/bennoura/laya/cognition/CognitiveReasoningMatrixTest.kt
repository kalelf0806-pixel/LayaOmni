package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CognitiveReasoningMatrixTest {
    @Test
    fun inquiryFrameReportsAllSixteenAxesAndBlocksOnlyExplicitCriticalUnknowns() {
        val frame = CognitiveInquiryFrame(
            answers = mapOf(
                InquiryAxis.WHAT to InquiryAnswer("Motor overheating"),
                InquiryAxis.QUANTITY_MEASURE to InquiryAnswer(
                    "Temperature", InquiryMeasurement(92.5, "°C", 0.5)
                ),
                InquiryAxis.WHERE to InquiryAnswer("Joint 3")
            ),
            criticalAxes = setOf(InquiryAxis.WHAT, InquiryAxis.WHERE, InquiryAxis.WITH_WHAT_MEANS)
        )
        val result = CognitiveInquiryEvaluator.assess(frame)

        assertEquals(3, result.populatedAxes.size)
        assertEquals(InquiryAxisStatus.UNKNOWN, result.axisStatuses[InquiryAxis.WHO])
        assertEquals(InquiryAxisStatus.POPULATED, result.axisStatuses[InquiryAxis.WHAT])
        assertEquals(13, result.missingAxes.size)
        assertEquals(setOf(InquiryAxis.WITH_WHAT_MEANS), result.blockingAxes)
        assertFalse(result.readyForDecision)
        assertEquals(16, InquiryAxis.entries.size)
    }


    @Test
    fun quantityAxisRequiresARealMeasurementWithUnit() {
        val frame = CognitiveInquiryFrame(
            answers = mapOf(InquiryAxis.QUANTITY_MEASURE to InquiryAnswer("Temperature is high")),
            criticalAxes = setOf(InquiryAxis.QUANTITY_MEASURE)
        )
        val result = CognitiveInquiryEvaluator.assess(frame)
        assertEquals(InquiryAxisStatus.UNKNOWN, result.axisStatuses[InquiryAxis.QUANTITY_MEASURE])
        assertEquals(setOf(InquiryAxis.QUANTITY_MEASURE), result.blockingAxes)
    }

    @Test
    fun aggregateMatrixKeepsAllSixTypedDomainsTogetherWithoutImplicitEvaluation() {
        val frame = CognitiveInquiryFrame(answers = mapOf(InquiryAxis.WHAT to InquiryAnswer("Inspect actuator")))
        val matrix = CognitiveReasoningMatrix(
            inquiryFrame = frame,
            logicalGates = mapOf("safe-to-inspect" to LogicalGateExpression.literal(BelnapTruthValue.TRUE)),
            spatialConstraints = listOf(SpatialConstraint("tool", SpatialRelationKind.NEXT_TO, "actuator", "world", 0.01)),
            mathComparisons = mapOf("temperature" to MathComparisonRequest(
                "temperature", MathComparisonOperator.LTE, 40.0, 50.0
            )),
            sensorSeries = mapOf("temperature" to listOf(
                SensorSeriesPoint(Instant.parse("2026-01-01T00:00:00Z"), 40.0)
            )),
            diagnosticMatrices = mapOf("thermistor" to DiagnosticConfusionMatrix(8, 9, 1, 2, "thermistor")),
            lexicalEtymologies = listOf(LexicalEtymologyRecord("mesure", "fr", LexicalRootKind.LATIN))
        )
        assertEquals(1, matrix.logicalGates.size)
        assertEquals(1, matrix.spatialConstraints.size)
        assertEquals("temperature", matrix.mathComparisons.getValue("temperature").requestId)
        assertEquals(1, matrix.sensorSeries.getValue("temperature").size)
        assertEquals(1, matrix.diagnosticMatrices.size)
        assertEquals("mesure", matrix.lexicalEtymologies.single().lemma)
    }

    @Test
    fun inquiryMeasurementRejectsNonFiniteValuesAndNegativeUncertainty() {
        assertFailsWith<IllegalArgumentException> { InquiryMeasurement(Double.NaN, "m") }
        assertFailsWith<IllegalArgumentException> { InquiryMeasurement(1.0, "m", -0.1) }
        assertFailsWith<IllegalArgumentException> { InquiryMeasurement(1.0, "") }
    }

    @Test
    fun belnapValuesPreserveUnknownAndContradictionAndNegation() {
        assertEquals(BelnapTruthValue.UNKNOWN, BelnapTruthValue.UNKNOWN.not())
        assertEquals(BelnapTruthValue.CONTRADICTORY, BelnapTruthValue.CONTRADICTORY.not())
        assertEquals(BelnapTruthValue.FALSE, BelnapTruthValue.TRUE.not())
        assertEquals(BelnapTruthValue.TRUE, BelnapTruthValue.FALSE.not())
        assertEquals(BelnapTruthValue.CONTRADICTORY,
            BelnapTruthValue.TRUE.and(BelnapTruthValue.CONTRADICTORY))
        assertEquals(BelnapTruthValue.UNKNOWN,
            BelnapTruthValue.TRUE.and(BelnapTruthValue.UNKNOWN))
    }

    @Test
    fun recursiveLogicalGatesEvaluateAllSupportedOperatorsDeterministically() {
        fun v(value: BelnapTruthValue) = LogicalGateExpression.literal(value)
        fun gate(op: LogicalGateOperator, vararg args: LogicalGateExpression) =
            LogicalGateExpression.gate(op, *args)

        assertEquals(BelnapTruthValue.UNKNOWN, v(BelnapTruthValue.UNKNOWN).evaluate())
        assertEquals(BelnapTruthValue.FALSE, gate(LogicalGateOperator.NOT, v(BelnapTruthValue.TRUE)).evaluate())
        assertEquals(BelnapTruthValue.TRUE, gate(LogicalGateOperator.AND, v(BelnapTruthValue.TRUE), v(BelnapTruthValue.TRUE)).evaluate())
        assertEquals(BelnapTruthValue.TRUE, gate(LogicalGateOperator.OR, v(BelnapTruthValue.FALSE), v(BelnapTruthValue.TRUE)).evaluate())
        assertEquals(BelnapTruthValue.TRUE, gate(LogicalGateOperator.XOR, v(BelnapTruthValue.TRUE), v(BelnapTruthValue.FALSE)).evaluate())
        assertEquals(BelnapTruthValue.FALSE, gate(LogicalGateOperator.NAND, v(BelnapTruthValue.TRUE), v(BelnapTruthValue.TRUE)).evaluate())
        assertEquals(BelnapTruthValue.FALSE, gate(LogicalGateOperator.NOR, v(BelnapTruthValue.FALSE), v(BelnapTruthValue.TRUE)).evaluate())
        assertEquals(BelnapTruthValue.TRUE, gate(LogicalGateOperator.XNOR, v(BelnapTruthValue.TRUE), v(BelnapTruthValue.TRUE)).evaluate())
        assertEquals(BelnapTruthValue.TRUE, gate(LogicalGateOperator.IMPLIES, v(BelnapTruthValue.FALSE), v(BelnapTruthValue.UNKNOWN)).evaluate())
        assertEquals(BelnapTruthValue.TRUE, gate(LogicalGateOperator.IFF, v(BelnapTruthValue.TRUE), v(BelnapTruthValue.TRUE)).evaluate())
        assertEquals(BelnapTruthValue.FALSE, gate(LogicalGateOperator.UNLESS, v(BelnapTruthValue.TRUE), v(BelnapTruthValue.TRUE)).evaluate())
        assertEquals(BelnapTruthValue.TRUE, LogicalGateExpression.gate(
            LogicalGateOperator.M_OF_N,
            v(BelnapTruthValue.TRUE), v(BelnapTruthValue.TRUE), v(BelnapTruthValue.FALSE),
            threshold = 2
        ).evaluate())
        assertEquals(BelnapTruthValue.CONTRADICTORY, LogicalGateExpression.gate(
            LogicalGateOperator.M_OF_N,
            v(BelnapTruthValue.CONTRADICTORY), v(BelnapTruthValue.FALSE),
            threshold = 1
        ).evaluate())
    }

    @Test
    fun logicalGateRejectsMalformedArityAndThreshold() {
        assertFailsWith<IllegalArgumentException> {
            LogicalGateExpression(LogicalGateOperator.NOT)
        }
        assertFailsWith<IllegalArgumentException> {
            LogicalGateExpression.gate(LogicalGateOperator.M_OF_N, LogicalGateExpression.literal(BelnapTruthValue.TRUE), threshold = 2)
        }
    }

    @Test
    fun spatialConstraintsRequireReferenceFrameAndFiniteNonNegativeTolerance() {
        val constraint = SpatialConstraint("arm", SpatialRelationKind.INSERTED_IN, "socket", "world", 0.001)
        assertEquals(SpatialRelationKind.INSERTED_IN, constraint.relation)
        assertEquals("world", constraint.relativeToFrameId)
        assertFailsWith<IllegalArgumentException> {
            SpatialConstraint("arm", SpatialRelationKind.ABOVE, "object", "", 0.0)
        }
        assertFailsWith<IllegalArgumentException> {
            SpatialConstraint("arm", SpatialRelationKind.ABOVE, "object", "world", Double.NaN)
        }
        assertFailsWith<IllegalArgumentException> {
            SpatialConstraint("arm", SpatialRelationKind.ABOVE, "object", "world", -0.01)
        }
    }

    @Test
    fun mathematicalComparatorsReturnUnknownForMissingOrInvalidInputs() {
        assertEquals(BelnapTruthValue.UNKNOWN, MathComparisonEvaluator.compare(MathComparisonOperator.GT, null, 2.0))
        assertEquals(BelnapTruthValue.UNKNOWN, MathComparisonEvaluator.compare(MathComparisonOperator.EQ, Double.NaN, 2.0))
        assertEquals(BelnapTruthValue.UNKNOWN, MathComparisonEvaluator.compare(MathComparisonOperator.APPROX, 1.0, 1.1))
        assertEquals(BelnapTruthValue.UNKNOWN, MathComparisonEvaluator.compare(MathComparisonOperator.APPROX, 1.0, 1.1, -1.0))
    }

    @Test
    fun mathematicalComparatorsCoverAllOperatorsAndInclusiveBoundaries() {
        fun result(op: MathComparisonOperator, a: Double, b: Double, tolerance: Double? = null, upper: Double? = null) =
            MathComparisonEvaluator.compare(op, a, b, tolerance, upper)
        assertEquals(BelnapTruthValue.TRUE, result(MathComparisonOperator.EQ, 2.0, 2.0))
        assertEquals(BelnapTruthValue.TRUE, result(MathComparisonOperator.NEQ, 2.0, 3.0))
        assertEquals(BelnapTruthValue.TRUE, result(MathComparisonOperator.LT, 1.0, 2.0))
        assertEquals(BelnapTruthValue.TRUE, result(MathComparisonOperator.LTE, 2.0, 2.0))
        assertEquals(BelnapTruthValue.TRUE, result(MathComparisonOperator.GT, 3.0, 2.0))
        assertEquals(BelnapTruthValue.TRUE, result(MathComparisonOperator.GTE, 2.0, 2.0))
        assertEquals(BelnapTruthValue.TRUE, result(MathComparisonOperator.APPROX, 1.05, 1.0, 0.051))
        assertEquals(BelnapTruthValue.TRUE, result(MathComparisonOperator.WITHIN_RANGE, 2.0, 1.0, upper = 2.0))
        assertEquals(BelnapTruthValue.FALSE, result(MathComparisonOperator.WITHIN_RANGE, 3.0, 1.0, upper = 2.0))
    }

    @Test
    fun seriesMetricsComputeExtremaMeanMedianDeltaAndRate() {
        val t0 = Instant.parse("2026-01-01T00:00:00Z")
        val points = listOf(
            SensorSeriesPoint(t0, 2.0),
            SensorSeriesPoint(t0.plusSeconds(2), 8.0),
            SensorSeriesPoint(t0.plusSeconds(4), 4.0)
        )
        assertEquals(2.0, SeriesMetricEvaluator.evaluate(SeriesMetric.MIN, points))
        assertEquals(8.0, SeriesMetricEvaluator.evaluate(SeriesMetric.MAX, points))
        assertEquals(14.0 / 3.0, SeriesMetricEvaluator.evaluate(SeriesMetric.MEAN, points))
        assertEquals(4.0, SeriesMetricEvaluator.evaluate(SeriesMetric.MEDIAN, points))
        assertEquals(2.0, SeriesMetricEvaluator.evaluate(SeriesMetric.DELTA, points))
        assertEquals(0.5, SeriesMetricEvaluator.evaluate(SeriesMetric.RATE_OF_CHANGE, points))
    }

    @Test
    fun seriesMetricsHandleEmptyAndSinglePointAndRejectUnorderedTime() {
        val t0 = Instant.parse("2026-01-01T00:00:00Z")
        assertNull(SeriesMetricEvaluator.evaluate(SeriesMetric.MIN, emptyList()))
        val single = listOf(SensorSeriesPoint(t0, 3.0))
        assertNull(SeriesMetricEvaluator.evaluate(SeriesMetric.DELTA, single))
        assertNull(SeriesMetricEvaluator.evaluate(SeriesMetric.RATE_OF_CHANGE, single))
        assertFailsWith<IllegalArgumentException> {
            SeriesMetricEvaluator.evaluate(
                SeriesMetric.MEAN,
                listOf(SensorSeriesPoint(t0, 1.0), SensorSeriesPoint(t0, 2.0))
            )
        }
    }

    @Test
    fun diagnosticConfusionMatrixComputesMetricsAndNullOnZeroDenominator() {
        val matrix = DiagnosticConfusionMatrix(80, 90, 10, 20, "temperature-sensor")
        assertEquals(0.8, matrix.recall)
        assertEquals(0.8, matrix.sensitivity)
        assertEquals(0.9, matrix.specificity)
        assertEquals(80.0 / 90.0, matrix.precision)
        val empty = DiagnosticConfusionMatrix(0, 0, 0, 0)
        assertNull(empty.recall)
        assertNull(empty.specificity)
        assertNull(empty.precision)
        assertFailsWith<IllegalArgumentException> { DiagnosticConfusionMatrix(-1, 0, 0, 0) }
    }

    @Test
    fun lexicalEtymologyRecordKeepsOneEntryAndOptionalPrimitiveProjection() {
        val record = LexicalEtymologyRecord(
            lemma = "géométrie",
            language = "fr",
            rootKind = LexicalRootKind.ANCIENT_GREEK,
            rootForm = "geōmetría",
            projection = LexicalPrimitiveProjection(LexicalPrimitiveKind.SPATIAL, "euclidean-distance"),
            sourceUri = "https://dictionary.example/geo"
        )
        assertEquals(LexicalRootKind.ANCIENT_GREEK, record.rootKind)
        assertEquals("euclidean-distance", record.projection?.primitiveId)
        assertNull(LexicalEtymologyRecord("unknown", "und", LexicalRootKind.OTHER).sourceUri)
        assertFailsWith<IllegalArgumentException> {
            LexicalEtymologyRecord("", "fr", LexicalRootKind.LATIN)
        }
        assertFailsWith<IllegalArgumentException> {
            LexicalEtymologyRecord("mot", "fr", LexicalRootKind.LATIN, sourceUri = "/relative")
        }
    }
}
