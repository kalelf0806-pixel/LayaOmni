package com.bennoura.laya.core.ai

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MathRequestGuardTest {
    @Test
    fun textQuantitiesDoNotAuthorizeMathSkill() {
        assertFalse(isExplicitMatlabRequest("Explique en 3 lignes comment fonctionne un moteur électrique"))
        assertFalse(isExplicitMatlabRequest("Présente les 5 étapes de fabrication"))
        assertFalse(isExplicitMatlabRequest("Donne-moi 2 exemples de moteurs"))
        assertFalse(isExplicitMatlabRequest("Il existe 12 types de capteurs"))
        assertFalse(isExplicitMatlabRequest("Réponds en 3-lignes maximum"))
    }

    @Test
    fun arithmeticOperandsMustBeConnectedByAnOperator() {
        assertTrue(isExplicitMatlabRequest("42 * 18"))
        assertTrue(isExplicitMatlabRequest("Calcule 12 + 30"))
        assertTrue(isExplicitMatlabRequest("Résous (2 + 3) * 4"))
        assertTrue(isExplicitMatlabRequest("x = 25"))
        assertTrue(isExplicitMatlabRequest("√144"))
        assertTrue(isExplicitMatlabRequest("√(144)"))
    }

    @Test
    fun matrixLiteralsAndMatlabFunctionsAuthorizeMatlabSkill() {
        assertTrue(isExplicitMatlabRequest("[1 2; 3 4] * [5; 6]"))
        assertTrue(isExplicitMatlabRequest("A = [1 2; 3 4]; det(A)"))
        assertTrue(isExplicitMatlabRequest("inv(A)"))
        assertTrue(isExplicitMatlabRequest("eig(A)"))
        assertTrue(isExplicitMatlabRequest("fft(x)"))
        assertTrue(isExplicitMatlabRequest("norm(A)"))
        assertTrue(isExplicitMatlabRequest("mean(x)"))
        assertTrue(isExplicitMatlabRequest("std(x)"))
        assertFalse(isExplicitMatlabRequest("Explique en 3 lignes la résolution d'un système"))
    }

    @Test
    fun explicitMathKeywordsAndFunctionsAuthorizeMatlabSkill() {
        listOf(
            "Fais le calcul",
            "Calcule cette expression",
            "Combien font ces valeurs ?",
            "Combien vaut x ?",
            "Quelle est la racine carrée ?",
            "sqrt(144)",
            "sin(30)",
            "cos(60)",
            "tan(45)",
            "log(100)",
            "ln(2)",
            "Quel est le pourcentage ?",
            "Convertis 20 dBm",
            "Résous cette équation",
            "Quel est le taux en % ?"
        ).forEach { query ->
            assertTrue(isExplicitMatlabRequest(query), "Expected math intent for: $query")
        }
    }
}
