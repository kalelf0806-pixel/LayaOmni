package com.bennoura.laya.cognition

import java.net.URI
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** Semantic role of a preserved SKOS literal. */
public enum class LoterreLiteralKind {
    PREFERRED_LABEL,
    ALTERNATIVE_LABEL,
    HIDDEN_LABEL,
    GENERIC_LABEL,
    DEFINITION
}

/** A language-tagged literal retained exactly as supplied by the terminology source. */
public data class LoterreLiteral(
    public val language: String,
    public val value: String,
    public val kind: LoterreLiteralKind
) {
    init {
        require(language.isNotBlank()) { "Loterre literal language must not be blank" }
        require(value.isNotBlank()) { "Loterre literal value must not be blank" }
    }
}

/** A typed Loterre metadata value: either an absolute URI, language-tagged labels, or both. */
public data class LoterreMetadataEntry(
    public val uri: String? = null,
    public val labels: List<LoterreLiteral> = emptyList()
) {
    init {
        require(uri == null || runCatching {
            val parsed = URI.create(uri)
            parsed.isAbsolute && !parsed.scheme.isNullOrBlank()
        }.getOrDefault(false)) {
            "Loterre metadata URI must be absolute when present"
        }
        require(labels.none { it.kind != LoterreLiteralKind.GENERIC_LABEL }) {
            "Metadata labels must use the generic-label kind"
        }
        require(uri != null || labels.isNotEmpty()) {
            "Loterre metadata entry must retain a URI or at least one label"
        }
    }
}

/** Explicit provenance sidecar: terminology is reference knowledge, never a personal episode. */
public data class TerminologicalConceptProvenance(
    public val conceptId: CognitiveId,
    public val sourceUri: String,
    public val canonicalUri: String,
    public val labels: List<LoterreLiteral>,
    public val definitions: List<LoterreLiteral>,
    public val isDeprecated: Boolean = false,
    public val domain: List<LoterreMetadataEntry> = emptyList(),
    public val semCategory: List<LoterreMetadataEntry> = emptyList(),
    public val inScheme: List<LoterreMetadataEntry> = emptyList()
) {
    init {
        require(sourceUri.isNotBlank() && canonicalUri.isNotBlank())
        require(labels.isNotEmpty())
    }
}

/** Imported concepts, typed graph edges and explicit URI mappings for external edge targets. */
public data class LoterreThesaurusImportResult(
    public val concepts: List<CognitiveConcept>,
    public val relations: List<CognitiveRelation>,
    public val provenance: List<TerminologicalConceptProvenance>,
    public val externalTargets: Map<CognitiveId, String>,
    public val sourceId: CognitiveId,
    public val sourceNodeCount: Int,
    public val ignoredNonConceptNodeCount: Int
)

/** Raised when the supplied SKOS/Loterre graph cannot be represented without ambiguity or loss. */
public class LoterreImportException(
    message: String,
    cause: Throwable? = null
) : IllegalArgumentException(message, cause)

/**
 * Pure deterministic importer for JSON-LD/SKOS-like Loterre graph exports.
 *
 * Supported graph roots are an array, @graph, graph, concepts, or a single concept object.
 * Concept identity is derived from its unchanged absolute canonical URI. No wall clock,
 * network, persistence, random ID generation, personal claim or episode is involved.
 */
public class LoterreThesaurusImporter(
    private val sourceUri: String = DEFAULT_SOURCE_URI
) {
    init {
        requireAbsoluteUri(sourceUri, "Thesaurus source URI")
    }

    public fun importGraph(
        json: String,
        recordedAt: Instant
    ): LoterreThesaurusImportResult {
        val root = try {
            Json.parseToJsonElement(json)
        } catch (failure: RuntimeException) {
            throw LoterreImportException("Invalid Loterre JSON", failure)
        }
        val nodes = extractNodes(root)
        if (nodes.isEmpty()) throw LoterreImportException("The terminology graph contains no nodes")
        val conceptNodes = nodes.filter(::isTerminologicalConceptNode)
        if (conceptNodes.isEmpty()) throw LoterreImportException("The terminology graph contains no Concept nodes")

        val parsed = conceptNodes.mapIndexed { index, node -> parseNode(node, index) }
        val duplicateUris = parsed.groupBy { it.uri }.filterValues { it.size > 1 }.keys
        if (duplicateUris.isNotEmpty()) {
            throw LoterreImportException("Duplicate canonical concept URI: ${duplicateUris.sorted().first()}")
        }

        val concepts = parsed.map { node ->
            val displayLabels = node.preferredLabels.ifEmpty {
                node.genericLabels.ifEmpty { node.labels }
            }
            CognitiveConcept(
                id = idForUri(node.uri),
                labels = displayLabels.groupBy { it.language }.toSortedMap()
                    .mapValues { (_, values) -> values.map { it.value }.distinct().sorted().first() },
                definitions = node.definitions.groupBy { it.language }.toSortedMap()
                    .mapValues { (_, values) -> values.map { it.value }.distinct().sorted().first() },
                externalUris = mapOf("loterre" to node.uri)
            )
        }.sortedBy { it.id.value }

        val provenance = parsed.map { node ->
            TerminologicalConceptProvenance(
                conceptId = idForUri(node.uri),
                sourceUri = sourceUri,
                canonicalUri = node.uri,
                labels = node.labels.distinct().sortedWith(
                    compareBy<LoterreLiteral> { it.language }.thenBy { it.kind.name }.thenBy { it.value }
                ),
                definitions = node.definitions.distinct().sortedWith(
                    compareBy<LoterreLiteral> { it.language }.thenBy { it.value }
                ),
                isDeprecated = node.isDeprecated,
                domain = node.domain,
                semCategory = node.semCategory,
                inScheme = node.inScheme
            )
        }.sortedBy { it.conceptId.value }

        val knownUris = parsed.map { it.uri }.toSet()
        val externalTargets = linkedMapOf<CognitiveId, String>()
        val relationTuples = linkedSetOf<Triple<String, CognitiveRelationPredicate, String>>()
        parsed.forEach { node ->
            node.edges.forEach { edge ->
                val fromId = idForUri(node.uri)
                val toId = idForUri(edge.targetUri)
                if (fromId == toId) {
                    throw LoterreImportException("Self-relation is forbidden for ${node.uri}")
                }
                relationTuples += Triple(node.uri, edge.predicate, edge.targetUri)
                if (edge.targetUri !in knownUris) externalTargets[toId] = edge.targetUri
            }
        }

        val sourceId = idForUri(sourceUri)
        val relations = relationTuples.map { (fromUri, predicate, toUri) ->
            CognitiveRelation(
                id = idForRelation(fromUri, predicate, toUri),
                fromId = idForUri(fromUri),
                toId = idForUri(toUri),
                predicate = predicate,
                provenance = RelationProvenance(
                    sourceId = sourceId,
                    rationale = "Imported SKOS relation from $sourceUri",
                    recordedAt = recordedAt
                )
            )
        }.sortedWith(
            compareBy<CognitiveRelation> { it.fromId.value }
                .thenBy { it.predicate.name }
                .thenBy { it.toId.value }
        )

        return LoterreThesaurusImportResult(
            concepts = concepts,
            relations = relations,
            provenance = provenance,
            externalTargets = externalTargets.toSortedMap(compareBy<CognitiveId> { it.value }),
            sourceId = sourceId,
            sourceNodeCount = nodes.size,
            ignoredNonConceptNodeCount = nodes.size - conceptNodes.size
        )
    }

    private fun extractNodes(root: JsonElement): List<JsonObject> {
        val candidate = when (root) {
            is JsonArray -> root
            is JsonObject -> root["@graph"] ?: root["graph"] ?: root["concepts"] ?: root["noeuds"] ?: root
            else -> throw LoterreImportException("The terminology graph root must be an object or array")
        }
        val values = when (candidate) {
            is JsonArray -> candidate
            is JsonObject -> {
                when {
                    hasAny(candidate, URI_KEYS) -> JsonArray(listOf(candidate))
                    candidate.isNotEmpty() && candidate.values.all { it is JsonObject } ->
                        JsonArray(candidate.values.toList())
                    else -> throw LoterreImportException(
                        "Graph object has no @graph, graph, concepts, noeuds, or concept URI"
                    )
                }
            }
            else -> throw LoterreImportException("Graph node collection must be an array")
        }
        return values.mapIndexed { index, value ->
            value as? JsonObject
                ?: throw LoterreImportException("Concept node $index must be a JSON object")
        }
    }

    private fun isTerminologicalConceptNode(node: JsonObject): Boolean {
        val type = node["type"] ?: return true
        return type is JsonPrimitive && type.isString && type.content == "Concept"
    }

    private fun parseNode(node: JsonObject, index: Int): ParsedNode {
        val uri = firstString(node, URI_KEYS)
            ?: throw LoterreImportException("Concept node $index has no canonical URI")
        requireAbsoluteUri(uri, "Concept node $index URI")

        val preferred = literals(node, PREFERRED_LABEL_KEYS, LoterreLiteralKind.PREFERRED_LABEL)
        val alternative = literals(node, ALTERNATIVE_LABEL_KEYS, LoterreLiteralKind.ALTERNATIVE_LABEL)
        val hidden = literals(node, HIDDEN_LABEL_KEYS, LoterreLiteralKind.HIDDEN_LABEL)
        val generic = literals(node, GENERIC_LABEL_KEYS, LoterreLiteralKind.GENERIC_LABEL)
        val labels = (preferred + alternative + hidden + generic).distinct()
        if (labels.isEmpty()) throw LoterreImportException("Concept node $uri has no label")

        val definitions = literals(node, DEFINITION_KEYS, LoterreLiteralKind.DEFINITION)
        val deprecatedElement = node["deprecated"]
        val isDeprecated = when (deprecatedElement) {
            null -> false
            is JsonPrimitive -> deprecatedElement.booleanOrNull
                ?: throw LoterreImportException("Concept $uri has a non-boolean deprecated flag")
            is JsonObject -> {
                val declaredType = firstString(deprecatedElement, listOf("type"))
                if (declaredType != null && declaredType != XSD_BOOLEAN_URI) {
                    throw LoterreImportException("Concept $uri declares a non-boolean deprecated datatype")
                }
                val value = deprecatedElement["value"]
                val raw = value as? JsonPrimitive
                    ?: throw LoterreImportException("Concept $uri has a malformed typed deprecated value")
                raw.content.toBooleanStrictOrNull()
                    ?: throw LoterreImportException("Concept $uri has a non-boolean deprecated value")
            }
            else -> throw LoterreImportException("Concept $uri has a non-boolean deprecated flag")
        }
        val domain = metadataEntries(node["domain"])
        val semCategory = metadataEntries(node["semCategory"])
        val inScheme = metadataEntries(node["inScheme"])
        val edges = mutableListOf<ParsedEdge>()
        RELATION_KEYS.forEach { (key, predicate) ->
            node[key]?.let { value ->
                relationTargets(value).forEach { target ->
                    requireAbsoluteUri(target, "Relation target from $uri")
                    edges += ParsedEdge(predicate, target)
                }
            }
        }
        return ParsedNode(
            uri = uri,
            labels = labels.sortedWith(
                compareBy<LoterreLiteral> { it.language }.thenBy { it.kind.name }.thenBy { it.value }
            ),
            preferredLabels = preferred.distinct().sortedWith(
                compareBy<LoterreLiteral> { it.language }.thenBy { it.value }
            ),
            genericLabels = generic.distinct().sortedWith(
                compareBy<LoterreLiteral> { it.language }.thenBy { it.value }
            ),
            definitions = definitions.distinct().sortedWith(
                compareBy<LoterreLiteral> { it.language }.thenBy { it.value }
            ),
            isDeprecated = isDeprecated,
            domain = domain,
            semCategory = semCategory,
            inScheme = inScheme,
            edges = edges.distinct().sortedWith(
                compareBy<ParsedEdge> { it.predicate.name }.thenBy { it.targetUri }
            )
        )
    }

    private fun literals(
        node: JsonObject,
        keys: List<String>,
        kind: LoterreLiteralKind
    ): List<LoterreLiteral> =
        keys.flatMap { key -> node[key]?.let { flattenLiterals(it, kind) }.orEmpty() }
            .distinct()
            .sortedWith(compareBy<LoterreLiteral> { it.language }.thenBy { it.value })

    private fun flattenLiterals(
        element: JsonElement,
        kind: LoterreLiteralKind
    ): List<LoterreLiteral> = when (element) {
        is JsonArray -> element.flatMap { flattenLiterals(it, kind) }
        is JsonPrimitive -> if (element.isString && element.content.isNotBlank()) {
            listOf(LoterreLiteral("und", element.content, kind))
        } else emptyList()
        is JsonObject -> {
            val value = element["@value"] ?: element["value"]
            if (value is JsonPrimitive && value.isString && value.content.isNotBlank()) {
                val language = firstString(element, LANGUAGE_KEYS) ?: "und"
                listOf(LoterreLiteral(language, value.content, kind))
            } else {
                element.entries.flatMap { (language, child) ->
                    if (language.startsWith("@")) emptyList()
                    else flattenLanguageValue(language, child, kind)
                }
            }
        }
        else -> emptyList()
    }

    private fun flattenLanguageValue(
        language: String,
        element: JsonElement,
        kind: LoterreLiteralKind
    ): List<LoterreLiteral> = when (element) {
        is JsonArray -> element.flatMap { flattenLanguageValue(language, it, kind) }
        is JsonPrimitive -> if (element.isString && element.content.isNotBlank()) {
            listOf(LoterreLiteral(language, element.content, kind))
        } else emptyList()
        is JsonObject -> {
            val value = element["@value"] ?: element["value"]
            if (value is JsonPrimitive && value.isString && value.content.isNotBlank()) {
                listOf(LoterreLiteral(firstString(element, LANGUAGE_KEYS) ?: language, value.content, kind))
            } else emptyList()
        }
        else -> emptyList()
    }

    /**
     * Retains Loterre metadata as typed URI/label values. Unknown object shapes are rejected
     * rather than flattened into opaque JSON strings or silently discarded.
     */
    private fun metadataEntries(element: JsonElement?): List<LoterreMetadataEntry> {
        if (element == null) return emptyList()
        val entries = when (element) {
            is JsonArray -> element.flatMap { metadataEntries(it) }
            is JsonPrimitive -> {
                if (!element.isString || element.content.isBlank()) {
                    throw LoterreImportException("Loterre metadata literal must be a non-blank string")
                }
                listOf(LoterreMetadataEntry(labels = listOf(
                    LoterreLiteral("und", element.content, LoterreLiteralKind.GENERIC_LABEL)
                )))
            }
            is JsonObject -> {
                val uri = firstString(element, URI_KEYS)
                // Prefer explicit label predicates when present. Falling back to direct
                // language-tagged literals avoids traversing nested prefLabel values twice.
                val labels = if (METADATA_LABEL_KEYS.any { it in element }) {
                    literals(element, METADATA_LABEL_KEYS, LoterreLiteralKind.GENERIC_LABEL)
                } else {
                    flattenLiterals(element, LoterreLiteralKind.GENERIC_LABEL)
                }.distinct().sortedWith(
                    compareBy<LoterreLiteral> { it.language }.thenBy { it.value }
                )
                if (uri == null && labels.isEmpty()) {
                    throw LoterreImportException("Unsupported Loterre metadata object; expected URI or language-tagged label")
                }
                listOf(LoterreMetadataEntry(uri = uri, labels = labels))
            }
            else -> throw LoterreImportException("Unsupported Loterre metadata value")
        }
        return entries.distinct().sortedWith(
            compareBy<LoterreMetadataEntry> { it.uri.orEmpty() }
                .thenBy { it.labels.joinToString("|") { label -> "${label.language}:${label.value}" } }
        )
    }

    private fun relationTargets(element: JsonElement): List<String> = when (element) {
        is JsonArray -> element.flatMap(::relationTargets)
        is JsonPrimitive -> if (element.isString && element.content.isNotBlank()) {
            listOf(element.content)
        } else emptyList()
        is JsonObject -> {
            val uriKey = URI_KEYS.firstOrNull { it in element }
            if (uriKey == null) {
                // Relation objects can carry labels, provenance and other descriptive metadata.
                // Never reinterpret those free-text values as relation targets.
                emptyList()
            } else {
                val uriValue = element[uriKey]
                if (uriValue !is JsonPrimitive || !uriValue.isString || uriValue.content.isBlank()) {
                    throw LoterreImportException("Relation object contains a malformed URI field '$uriKey'")
                }
                listOf(uriValue.content)
            }
        }
        else -> emptyList()
    }

    private fun firstString(node: JsonObject, keys: List<String>): String? =
        keys.firstNotNullOfOrNull { key ->
            val value = node[key]
            if (value is JsonPrimitive && value.isString) value.content.takeIf { it.isNotBlank() }
            else null
        }

    private fun hasAny(node: JsonObject, keys: List<String>): Boolean =
        keys.any { node[it] is JsonPrimitive && (node[it] as JsonPrimitive).isString }

    private fun idForUri(uri: String): CognitiveId =
        CognitiveId.parse(
            UUID.nameUUIDFromBytes(("loterre:$uri").toByteArray(StandardCharsets.UTF_8)).toString()
        )

    private fun idForRelation(
        fromUri: String,
        predicate: CognitiveRelationPredicate,
        toUri: String
    ): CognitiveId = CognitiveId.parse(
        UUID.nameUUIDFromBytes(
            "loterre-edge:$fromUri|${predicate.name}|$toUri".toByteArray(StandardCharsets.UTF_8)
        ).toString()
    )

    private data class ParsedNode(
        val uri: String,
        val labels: List<LoterreLiteral>,
        val preferredLabels: List<LoterreLiteral>,
        val genericLabels: List<LoterreLiteral>,
        val definitions: List<LoterreLiteral>,
        val isDeprecated: Boolean,
        val domain: List<LoterreMetadataEntry>,
        val semCategory: List<LoterreMetadataEntry>,
        val inScheme: List<LoterreMetadataEntry>,
        val edges: List<ParsedEdge>
    )

    private data class ParsedEdge(val predicate: CognitiveRelationPredicate, val targetUri: String)

    private companion object {
        const val DEFAULT_SOURCE_URI: String = "https://loterre.fr/"
        const val XSD_BOOLEAN_URI: String = "http://www.w3.org/2001/XMLSchema#boolean"
        val URI_KEYS: List<String> = listOf("@id", "uri", "id", "uriCanonicale")
        val LANGUAGE_KEYS: List<String> = listOf("@language", "language", "lang")
        val PREFERRED_LABEL_KEYS: List<String> = listOf(
            "skos:prefLabel", "prefLabel", "http://www.w3.org/2004/02/skos/core#prefLabel"
        )
        val ALTERNATIVE_LABEL_KEYS: List<String> = listOf(
            "skos:altLabel", "altLabel", "http://www.w3.org/2004/02/skos/core#altLabel"
        )
        val HIDDEN_LABEL_KEYS: List<String> = listOf(
            "skos:hiddenLabel", "hiddenLabel", "http://www.w3.org/2004/02/skos/core#hiddenLabel"
        )
        val GENERIC_LABEL_KEYS: List<String> = listOf("labels", "label", "rdfs:label")
        val METADATA_LABEL_KEYS: List<String> = listOf(
            "skos:prefLabel", "prefLabel", "label", "rdfs:label",
            "http://www.w3.org/2004/02/skos/core#prefLabel"
        )
        val DEFINITION_KEYS: List<String> = listOf(
            "skos:definition", "definition", "definitions",
            "http://www.w3.org/2004/02/skos/core#definition"
        )
        val RELATION_KEYS: Map<String, CognitiveRelationPredicate> = linkedMapOf(
            "skos:broader" to CognitiveRelationPredicate.BROADER_THAN,
            "http://www.w3.org/2004/02/skos/core#broader" to CognitiveRelationPredicate.BROADER_THAN,
            "broader" to CognitiveRelationPredicate.BROADER_THAN,
            "skos:narrower" to CognitiveRelationPredicate.NARROWER_THAN,
            "http://www.w3.org/2004/02/skos/core#narrower" to CognitiveRelationPredicate.NARROWER_THAN,
            "narrower" to CognitiveRelationPredicate.NARROWER_THAN,
            "skos:related" to CognitiveRelationPredicate.RELATED_TO,
            "http://www.w3.org/2004/02/skos/core#related" to CognitiveRelationPredicate.RELATED_TO,
            "related" to CognitiveRelationPredicate.RELATED_TO,
            "skos:exactMatch" to CognitiveRelationPredicate.EQUIVALENT_TO,
            "http://www.w3.org/2004/02/skos/core#exactMatch" to CognitiveRelationPredicate.EQUIVALENT_TO,
            "exactMatch" to CognitiveRelationPredicate.EQUIVALENT_TO
        )

        fun requireAbsoluteUri(value: String, description: String) {
            val valid = runCatching {
                val uri = URI.create(value)
                uri.isAbsolute && !uri.scheme.isNullOrBlank()
            }.getOrDefault(false)
            if (!valid) throw LoterreImportException("$description must be a valid absolute URI: $value")
        }
    }
}
