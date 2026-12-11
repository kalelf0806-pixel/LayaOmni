package com.bennoura.laya.cognition

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LexiqueV4StreamingImporterTest {
    private val importer = LexiqueV4StreamingImporter()

    @Test
    fun sharedPrimitiveVocabularyFindsCompoundPhrasesAndAccents() {
        val projections = LexicalPrimitiveVocabulary.projectAllInText(
            "Placer la pièce au-dessus du support, à gauche du maximum."
        )
        assertEquals(
            setOf("ABOVE", "LEFT_OF", "MAX"),
            projections.map { it.primitiveId }.toSet()
        )
        assertEquals("BELOW", LexicalPrimitiveVocabulary.project("en dessous de")?.primitiveId)
    }

    @Test
    fun lazilyImportsSpatialAndMathematicalProjectionsAndLatinGreekRoots() {
        val lines = sequenceOf(
            "forme\tlemme\tcgram\ttype_racine\tracine\tetymologie",
            "sur\tsur\tPREP\t\t\t",
            "sous\tsous\tPREP\t\t\t",
            "à gauche\tà gauche\tLOCUTION\t\t\t",
            "maximum\tmaximum\tADJ\t\t\t",
            "géométrie\tgéométrie\tNOM\tgrec\tgeōmetría\tDu grec ancien : geōmetría",
            "agricole\tagricole\tADJ\tlatin\tagricola\tDu latin : agricola",
            "",
            "ligne-malformee"
        )
        val stream = importer.importLines(lines)
        assertEquals(0L, stream.report().dataLinesSeen)
        val records = stream.records.toList()

        assertEquals(6, records.size)
        assertEquals("sur", records[0].surfaceForm)
        assertEquals(LexicalPrimitiveProjection(LexicalPrimitiveKind.SPATIAL, "ABOVE"), records[0].projection)
        assertEquals("BELOW", records[1].projection?.primitiveId)
        assertEquals("LEFT_OF", records[2].projection?.primitiveId)
        assertEquals(LexicalPrimitiveKind.MATHEMATICAL, records[3].projection?.kind)
        assertEquals("MAX", records[3].projection?.primitiveId)
        assertEquals(LexicalRootKind.ANCIENT_GREEK, records[4].rootKind)
        assertEquals("geōmetría", records[4].rootForm)
        assertEquals(LexicalRootKind.LATIN, records[5].rootKind)
        assertEquals("agricola", records[5].rootForm)

        assertEquals(
            LexiqueV4ImportReport(
                dataLinesSeen = 7,
                importedRecords = 6,
                emptyLinesIgnored = 1,
                malformedLinesIgnored = 1
            ),
            stream.report()
        )
    }

    @Test
    fun projectionDictionaryCoversRequestedSpatialAndExtremityVocabulary() {
        val lines = sequenceOf(
            "forme,lemme,cgram",
            "au-dessus,au-dessus,PREP",
            "en dessous,en dessous,PREP",
            "à droite,à droite,LOCUTION",
            "devant,devant,ADV",
            "derrière,derrière,ADV",
            "dans,dans,PREP",
            "à côté,à côté,LOCUTION",
            "bord,bord,NOM",
            "extrémité,extrémité,NOM",
            "minimum,minimum,ADJ",
            "à l'intérieur,à l'intérieur,PREP"
        )
        val firstImport = importer.importLines(lines).records.toList()
        val secondImport = importer.importLines(lines).records.toList()
        assertEquals(firstImport, secondImport)
        val values = firstImport
        assertEquals(
            listOf("ABOVE", "BELOW", "RIGHT_OF", "IN_FRONT_OF", "BEHIND", "INSIDE",
                "NEXT_TO", "BOUNDARY_OF", "EXTREMITY_OF", "MIN", "INSIDE"),
            values.mapNotNull { it.projection?.primitiveId }
        )
    }

    @Test
    fun reportAdvancesOnlyAsLazySequenceIsConsumedAndStreamIsSinglePass() {
        val stream = importer.importLines(sequenceOf(
            "forme\tlemme\tcgram",
            "outil\toutil\tNOM",
            "objet\tobjet\tNOM"
        ))
        val iterator = stream.records.iterator()
        assertEquals(0L, stream.report().importedRecords)
        assertNotNull(iterator.next())
        assertEquals(1L, stream.report().importedRecords)
        iterator.asSequence().toList()
        assertEquals(2L, stream.report().importedRecords)
        assertFailsWith<IllegalStateException> { stream.records.toList() }
    }

    @Test
    fun overlongRowsAreCountedAsMalformedWithoutMaterializingThem() {
        val boundedImporter = LexiqueV4StreamingImporter(
            LexiqueImportConfig(maximumLineLength = 24)
        )
        val stream = boundedImporter.importLines(sequenceOf(
            "forme\tlemme\tcgram",
            "une_forme_beaucoup_trop_longue\tune_forme_beaucoup_trop_longue\tNOM"
        ))
        assertEquals(emptyList(), stream.records.toList())
        assertEquals(1L, stream.report().dataLinesSeen)
        assertEquals(1L, stream.report().malformedLinesIgnored)
    }

    @Test
    fun headerBomIsIgnoredAndDuplicateNormalizedColumnsAreRejected() {
        val records = importer.importLines(sequenceOf(
            "\uFEFFforme\tlemme\tcgram",
            "outil\toutil\tNOM"
        )).records.toList()
        assertEquals("outil", records.single().lemma)

        assertFailsWith<IllegalArgumentException> {
            importer.importLines(sequenceOf(
                "forme\tforme\tcgram",
                "outil\toutil\tNOM"
            )).records.toList()
        }
    }

    @Test
    fun malformedHeaderIsRejectedAndEmptyStreamProducesAnEmptyReport() {
        assertFailsWith<IllegalArgumentException> {
            importer.importLines(sequenceOf("forme\tlemme", "mot\tmot")).records.toList()
        }
        val empty = importer.importLines(emptySequence())
        assertNull(empty.records.firstOrNull())
        assertEquals(LexiqueV4ImportReport(0, 0, 0, 0), empty.report())
    }
}
