package com.bennoura.laya.core.ai

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MathRequestGuardTest {
    @Test
    fun textQuantitiesDoNotAuthorizeMathSkill() {
        assertFalse(isExplicitMathRequest("Explique en 3 lignes comment fonctionne un moteur électrique"))
        assertFalse(isExplicitMathRequest("Présente les 5 étapes de fabrication"))
        assertFalse(isExplicitMathRequest("Donne-moi 2 exemples de moteurs"))
        assertFalse(isExplicitMathRequest("Il existe 12 types de capteurs"))
        assertFalse(isExplicitMathRequest("Réponds en 3-lignes maximum"))
    }

    @Test
    fun arithmeticOperandsMustBeConnectedByAnOperator() {
        assertTrue(isExplicitMathRequest("42 * 18"))
        assertTrue(isExplicitMathRequest("Calcule 12 + 30"))
        assertTrue(isExplicitMathRequest("Résous (2 + 3) * 4"))
        assertTrue(isExplicitMathRequest("x = 25"))
        assertTrue(isExplicitMathRequest("√144"))
        assertTrue(isExplicitMathRequest("√(144)"))
    }

    @Test
    fun explicitMathKeywordsAndFunctionsAuthorizeMathSkill() {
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
            assertTrue(isExplicitMathRequest(query), "Expected math intent for: $query")
        }
    }
}
