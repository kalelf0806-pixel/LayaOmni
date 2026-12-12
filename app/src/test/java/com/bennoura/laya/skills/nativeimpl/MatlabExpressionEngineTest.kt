package com.bennoura.laya.skills.nativeimpl

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MatlabExpressionEngineTest {
    private fun matrix(source: String) = assertIs<MatlabExpressionEngine.Matrix>(MatlabExpressionEngine.evaluate(source))
    private fun scalar(source: String) = assertIs<MatlabExpressionEngine.Scalar>(MatlabExpressionEngine.evaluate(source)).value

    @Test
    fun evaluatesMatrixProductAndScalarBroadcast() {
        val result = matrix("[1 2; 3 4] * [5; 6]")
        assertEquals(listOf(listOf(17.0), listOf(39.0)), result.rows)
        assertEquals(listOf(listOf(2.0, 3.0), listOf(4.0, 5.0)), matrix("[1 2; 3 4] + 1").rows)
        assertEquals(listOf(listOf(1.0, 4.0), listOf(9.0, 16.0)), matrix("[1 2; 3 4] .^ 2").rows)
    }

    @Test
    fun evaluatesInverseAndDeterminantWithPivoting() {
        assertEquals(-2.0, scalar("det([1 2; 3 4])"), 1e-10)
        val inverse = matrix("inv([1 2; 3 4])")
        assertEquals(listOf(listOf(-2.0, 1.0), listOf(1.5, -0.5)), inverse.rows.map { it.map { n -> kotlin.math.round(n * 10) / 10 } })
    }

    @Test
    fun solvesLinearSystemAndSupportsAssignments() {
        val result = matrix("A = [3 1; 1 2]; b = [9; 8]; A \\ b")
        assertEquals(2.0, result[0, 0], 1e-10)
        assertEquals(3.0, result[1, 0], 1e-10)
    }

    @Test
    fun evaluatesEigenvaluesAndDft() {
        val eigen = matrix("eig([2 0; 0 3])")
        assertEquals(setOf(2.0, 3.0), eigen.rows.flatten().toSet())
        assertEquals(setOf(1.0, 3.0), matrix("eig([2 1; 1 2])").rows.flatten().toSet())
        assertFailsWith<IllegalArgumentException> { MatlabExpressionEngine.evaluate("eig([0 -1; 1 0])") }
        val spectrum = matrix("fft([1 0 0 0])")
        assertEquals(4, spectrum.rowCount)
        spectrum.rows.forEach { row ->
            assertEquals(1.0, row[0], 1e-9)
            assertEquals(0.0, row[1], 1e-9)
        }
    }

    @Test
    fun supportsConstructorsTransposeTraceNormAndStatistics() {
        assertEquals(listOf(listOf(1.0, 0.0), listOf(0.0, 1.0)), matrix("eye(2)").rows)
        assertEquals(0.0, scalar("sum(zeros(2,3))"), 1e-10)
        assertEquals(4.0, scalar("sum(ones(2,2))"), 1e-10)
        assertEquals(5.0, scalar("trace([2 1; 7 3])"), 1e-10)
        assertEquals(5.0, scalar("norm([3; 4])"), 1e-10)
        assertEquals(4.0, scalar("norm([2 0; 0 4])"), 1e-8)
        assertEquals(listOf(listOf(0.5, 0.5)), matrix("[1 2] / [2 0; 0 4]").rows)
        assertEquals(2.5, scalar("mean([1 2 3 4])"), 1e-10)
        assertEquals(1.2909944487, scalar("std([1 2 3 4])"), 1e-8)
        assertEquals(listOf(listOf(1.0, 3.0), listOf(2.0, 4.0)), matrix("[1 2; 3 4]'").rows)
    }

    @Test
    fun supportsElementwiseAndScientificFunctions() {
        assertEquals(listOf(listOf(5.0, 12.0)), matrix("[1 2] .* [5 6]").rows)
        assertEquals(3.0, scalar("sqrt(9)"), 1e-10)
        assertEquals(1.0, scalar("sin(pi/2)"), 1e-10)
        assertEquals(2.0, scalar("log10(100)"), 1e-10)
        assertEquals(kotlin.math.E, scalar("exp(1)"), 1e-10)
    }

    @Test
    fun rejectsSingularAndIncompatibleMatricesExplicitly() {
        assertTrue(assertFailsWith<IllegalArgumentException> { MatlabExpressionEngine.evaluate("inv([1 2; 2 4])") }.message!!.contains("singulière"))
        assertTrue(assertFailsWith<IllegalArgumentException> { MatlabExpressionEngine.evaluate("[1 2] * [1 2]") }.message!!.contains("Dimensions incompatibles"))
        assertFailsWith<IllegalArgumentException> { MatlabExpressionEngine.evaluate("[1 2; 3]") }
    }

    @Test
    fun rendersMatrixAsMarkdownTable() {
        val markdown = MatlabExpressionEngine.toMarkdown(MatlabExpressionEngine.evaluate("[1 2; 3 4]"))
        assertTrue(markdown.contains("| C1 | C2 |"))
        assertTrue(markdown.contains("| 1 | 2 |"))
    }
}
