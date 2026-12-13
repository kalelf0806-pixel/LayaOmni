package com.bennoura.laya.skills.science

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScienceExpertDebateTest {
    @Test
    fun allSevenDeliverableTypesAreAvailableAndIndependent() {
        assertEquals(
            listOf(
                "Synthese_Scientifique",
                "Brevet_PCT",
                "Norme_ISO",
                "ASD_STE100",
                "Protocole_Experimental",
                "Revue_Litterature",
                "Solution_Monde_Reel"
            ),
            ScienceDeliverableType.values().map { it.id }
        )
        assertEquals(7, SciencePipelineEngine.ALL_DELIVERABLES.size)
        assertTrue(ScienceDeliverableType.values().all { it.instruction.isNotBlank() })
    }

    @Test
    fun detectorFindsDistinctDisciplinesFromCorpusOnly() {
        val corpus = """
            [DOC:PHYS-1] Résumé de physique quantique et de mécanique des particules.
            [DOC:THERM-2] Étude de thermodynamique, dissipation thermique et conduction.
            [DOC:ELEC-3] Architecture électronique, semi-conducteur et processeur.
            [DOC:MATH-4] Modèle mathématique, équations et optimisation numérique.
        """.trimIndent()

        val detected = ScienceDisciplineDetector.detect(corpus)

        assertEquals(4, detected.size)
        assertTrue(detected.contains("Physique / Astrophysique"))
        assertTrue(detected.contains("Thermodynamique"))
        assertTrue(detected.contains("Électronique / Informatique"))
        assertTrue(detected.contains("Mathématiques"))
        assertTrue(ScienceDisciplineDetector.detect("Résumé sans vocabulaire disciplinaire").isEmpty())
    }

    @Test
    fun expertCountIsBoundedByDisciplinesKeysAndFour() {
        val disciplines = listOf("Mathématiques", "Physique", "Thermodynamique", "Électronique", "Biologie")
        assertEquals(4, ScienceExpertDebatePlan.experts(disciplines, 8).size)
        assertEquals(2, ScienceExpertDebatePlan.experts(disciplines, 2).size)
        assertEquals(1, ScienceExpertDebatePlan.experts(disciplines, 1).size)
        assertTrue(ScienceExpertDebatePlan.experts(disciplines, 0).isEmpty())
    }

    @Test
    fun expertsUseDistinctPinnedKeyIndexesAndThreeNamedTurns() {
        val experts = ScienceExpertDebatePlan.experts(
            listOf("Mathématiques", "Physique / Astrophysique", "Thermodynamique"),
            availableGoogleApiKeys = 3
        )

        assertEquals(listOf(0, 1, 2), experts.map { it.pinnedKeyIndex })
        assertEquals(3, ScienceExpertDebatePlan.TURN_COUNT)
        assertTrue(ScienceExpertDebatePlan.turnLabel(1).contains("Analyse disciplinaire isolée"))
        assertTrue(ScienceExpertDebatePlan.turnLabel(2).contains("Confrontation croisée"))
        assertTrue(ScienceExpertDebatePlan.turnLabel(3).contains("Arbitrage"))
        assertFalse(ScienceExpertDebatePlan.turnLabel(3).contains("Tour 2"))
    }

    @Test
    fun singleKeyAndQuotaFailuresHaveExplicitGracefulFallback() {
        val singleKeyExperts = ScienceExpertDebatePlan.experts(
            listOf("Mathématiques", "Physique", "Thermodynamique"),
            availableGoogleApiKeys = 1
        )
        assertEquals(1, singleKeyExperts.size)
        assertEquals(0, singleKeyExperts.single().pinnedKeyIndex)

        val quotaFallback = ScienceExpertDebatePlan.gracefulUnavailable("quota Gemini épuisé")
        assertTrue(quotaFallback.contains("quota Gemini épuisé"))
        assertTrue(quotaFallback.contains("sans présenter d'avis d'experts fictifs"))
    }

    @Test
    fun allExpertsAreConfiguredToShareOneModelIdentity() {
        val sameModel = listOf("gemini-model-x", "gemini-model-x", "gemini-model-x")
        val mixedModels = listOf("gemini-model-x", "gemini-model-y")
        assertTrue(ScienceExpertDebatePlan.hasSymmetricModel(sameModel))
        assertFalse(ScienceExpertDebatePlan.hasSymmetricModel(mixedModels))
        assertFalse(ScienceExpertDebatePlan.hasSymmetricModel(emptyList()))
    }
}
