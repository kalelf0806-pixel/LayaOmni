package com.bennoura.laya.cognition

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class RomeCompetencyImporterTest {
    private val importedAt = Instant.parse("2026-12-11T12:00:00Z")
    private val importer = RomeCompetencyImporter()

    @Test
    fun importsMultipleOccupationsAsStableConceptsAndUnapprovedCompetencyDrafts() {
        val json = """
            {
              "metiers": [
                {
                  "code_rome":"I1604",
                  "intitule":"Mécanique automobile",
                  "definition":"Réalise l'entretien et la réparation de véhicules.",
                  "savoir_faire":[
                    {"intitule":"Diagnostiquer une panne","description":"Identifier les causes possibles d'une défaillance."},
                    "Remplacer un organe mécanique"
                  ],
                  "savoirs":["Mécanique générale","Électricité automobile"],
                  "outils":["Pont élévateur","Clé dynamométrique"],
                  "contextes":["Atelier équipé","Véhicule immobilisé"],
                  "risques":["Écrasement","Énergie électrique","Brûlure"]
                },
                {
                  "code_rome":"A1414",
                  "intitule":"Horticulture et maraîchage",
                  "definition":"Conduit des cultures horticoles et maraîchères.",
                  "savoir_faire":["Préparer un sol","Conduire une culture"],
                  "savoirs":["Agronomie","Botanique"],
                  "outils":["Outils manuels","Système d'irrigation"],
                  "contextes":["Parcelle agricole"],
                  "risques":["Outils coupants","Exposition météorologique"]
                }
              ]
            }
        """.trimIndent()

        val result = importer.importJson(json, importedAt)
        assertEquals(2, result.report.occupationsImported)
        assertEquals(2, result.occupations.size)

        val mechanic = result.occupations.single { it.romeCode == "I1604" }
        assertEquals("Mécanique automobile", mechanic.concept.labels.getValue("fr"))
        assertTrue(mechanic.concept.externalUris.getValue("rome").endsWith("/I1604"))
        assertTrue(mechanic.concept.definitions.getValue("fr").contains("Électricité automobile"))
        assertEquals(2, mechanic.competencies.size)
        val diagnosis = mechanic.competencies.single { it.name == "Diagnostiquer une panne" }
        assertEquals("Identifier les causes possibles d'une défaillance.", diagnosis.description)
        assertEquals("Identifier les causes possibles d'une défaillance.", diagnosis.method)

        val conceptCodec = CanonicalCognitiveCodecs.forConcept()
        val encodedConcept = conceptCodec.encode(mechanic.concept)
        assertEquals(mechanic.concept, conceptCodec.decode(encodedConcept.json))

        mechanic.competencies.forEach { competency ->
            assertEquals(CompetencyApprovalStatus.DRAFT, competency.approvalStatus)
            assertEquals(CompetencyTestOutcome.NOT_RUN, competency.validationTests.single().outcome)
            assertEquals(listOf(mechanic.concept.id), competency.conceptIds)
            assertTrue(competency.requiredResources.contains("Pont élévateur"))
            assertTrue(competency.risks.contains("Écrasement"))
            val codec = CanonicalCognitiveCodecs.forCompetency()
            val encoded = codec.encode(competency)
            assertEquals(competency, codec.decode(encoded.json))
        }

        val agriculture = result.occupations.single { it.romeCode == "A1414" }
        assertTrue(agriculture.competencies.all { it.approvalStatus == CompetencyApprovalStatus.DRAFT })
        assertTrue(agriculture.competencies.all { "Outils manuels" in it.requiredResources })
        assertTrue(agriculture.competencies.all { "Outils coupants" in it.risks })
    }

    @Test
    fun resolverDefenseResetsAnyExternalApprovalAndPassedTestToDraftNotRun() {
        val competency = importer.importJson(
            """[{"code":"A1414","intitule":"Maraîchage","definition":"Culture de légumes.","savoir_faire":["Semer"]}]""",
            importedAt
        ).occupations.single().competencies.single()
        val externallyApproved = competency.copy(
            approvalStatus = CompetencyApprovalStatus.APPROVED,
            reviewedAt = importedAt,
            validationTests = competency.validationTests.map {
                it.copy(outcome = CompetencyTestOutcome.PASSED, lastRunAt = importedAt)
            }
        )

        val enforced = RomeDraftCompetencyFactory.enforceDraft(externallyApproved)
        assertEquals(CompetencyApprovalStatus.DRAFT, enforced.approvalStatus)
        assertEquals(null, enforced.reviewedAt)
        assertEquals(listOf(CompetencyTestOutcome.NOT_RUN), enforced.validationTests.map { it.outcome })
        assertEquals(listOf(null), enforced.validationTests.map { it.lastRunAt })
    }

    @Test
    fun importsHeaderDrivenTsvAndReportsMalformedRowsDeterministically() {
        val lines = sequenceOf(
            "code_rome\tintitule\tdefinition\tsavoir_faire\tsavoirs\toutils\tcontextes\trisques",
            "F1106\tIngénierie et études du BTP\tConçoit des ouvrages.\tAnalyser un terrain||Dimensionner une structure\tRésistance des matériaux\tLogiciel de calcul||Instruments de mesure\tBureau d'études\tChute de hauteur",
            "ligne invalide",
            "",
            "M1703\tManagement et gestion\tOrganise une activité.\tPlanifier||Coordonner\tGestion\tOutils numériques\tEntreprise\tRisque organisationnel"
        )
        val result = importer.importDelimited(lines, importedAt)
        assertEquals(2, result.report.occupationsImported)
        assertEquals(3, result.report.recordsSeen)
        assertEquals(1, result.report.malformedRecords)
        assertEquals(listOf("F1106", "M1703"), result.occupations.map { it.romeCode })
        assertEquals(2, result.occupations.first().competencies.size)
    }

    @Test
    fun importsSemicolonSeparatedFrenchCsv() {
        val result = importer.importDelimited(
            sequenceOf(
                "code_rome;intitulé;définition;savoir_faire;outils;risques",
                "A1414;Maraîchage;Culture de légumes.;Semer||Planter;Outils manuels;Outils coupants"
            ),
            importedAt
        )
        val occupation = result.occupations.single()
        assertEquals("Maraîchage", occupation.concept.labels.getValue("fr"))
        assertEquals(2, occupation.competencies.size)
        assertTrue(occupation.competencies.all { "Outils coupants" in it.risks })
    }

    @Test
    fun delimitedRomeStreamIsLazySinglePassAndReportsProgress() {
        val stream = importer.streamDelimited(
            sequenceOf(
                "code_rome\tintitule\tdefinition\tsavoir_faire",
                "A1414\tMaraîchage\tCulture de légumes.\tSemer",
                "I1604\tMécanique\tRépare des véhicules.\tDiagnostiquer"
            ),
            importedAt
        )
        assertEquals(0, stream.report().recordsSeen)
        val iterator = stream.records.iterator()
        assertEquals("A1414", iterator.next().romeCode)
        assertEquals(1, stream.report().occupationsImported)
        assertEquals("I1604", iterator.next().romeCode)
        assertEquals(2, stream.report().occupationsImported)
        assertFailsWith<IllegalStateException> { stream.records.toList() }
    }

    @Test
    fun repeatedImportsProduceStableIdsAndNeverApproveImportedMethods() {
        val json = """[{"code":"A1414","intitule":"Maraîchage","definition":"Culture de légumes.","savoir_faire":["Semer"]}]"""
        val first = importer.importJson(json, importedAt)
        val second = importer.importJson(json, importedAt)
        assertEquals(first, second)
        assertFalse(first.occupations.single().competencies.any {
            it.approvalStatus == CompetencyApprovalStatus.APPROVED
        })
        val reordered = importer.importJson(
            """[{"code":"A1414","intitule":"Maraîchage","definition":"Culture de légumes.","savoir_faire":["Planter","Semer"]}]""",
            importedAt
        )
        val originalWithTwoSkills = importer.importJson(
            """[{"code":"A1414","intitule":"Maraîchage","definition":"Culture de légumes.","savoir_faire":["Semer","Planter"]}]""",
            importedAt
        )
        assertEquals(
            originalWithTwoSkills.occupations.single().competencies.map { it.name to it.id }.toSet(),
            reordered.occupations.single().competencies.map { it.name to it.id }.toSet()
        )
    }
}
