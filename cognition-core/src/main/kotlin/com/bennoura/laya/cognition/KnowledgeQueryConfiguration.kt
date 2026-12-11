package com.bennoura.laya.cognition

import java.text.Normalizer
import java.util.Locale

/** Shared, closed French lexical policy used by import, prefilter and iterative retrieval. */
public object LexicalTokenPolicy {
    private val whitespace: Regex = Regex("\\s+")

    public val stopWords: Set<String> = setOf(
        "a", "ai", "as", "au", "aux", "avec", "ce", "ces", "dans", "de", "des", "du",
        "elle", "en", "et", "eux", "il", "ils", "je", "la", "le", "les", "leur", "lui",
        "ma", "mais", "me", "mes", "mon", "ne", "nos", "notre", "nous", "on", "ou",
        "par", "pas", "pour", "qu", "que", "qui", "sa", "se", "ses", "son", "ta", "te",
        "tes", "ton", "tu", "un", "une", "vos", "votre", "vous", "y"
    )
    public val intentionWords: Set<String> = setOf(
        "vouloir", "veux", "veut", "voulons", "voulez", "veulent", "voudrais", "voudrait",
        "pouvoir", "peux", "peut", "pouvons", "pouvez", "peuvent", "pourrais", "pourrait",
        "devoir", "dois", "doit", "devons", "devez", "doivent", "devrais", "devrait",
        "faire", "fais", "fait", "faisons", "faites", "font", "faisais", "fera",
        "comment", "quoi", "pourquoi", "quand", "ou", "combien", "puis",
        "chercher", "cherche", "cherches", "cherchons", "cherchez", "cherchent",
        "rechercher", "recherche", "recherches", "trouver", "trouve", "trouves",
        "trouvons", "trouvez", "trouvent", "expliquer", "explique", "expliques",
        "montrer", "montre", "indiquer", "indiques", "aider", "aide", "aides",
        "permettre", "permet", "falloir", "faut", "etre", "suis", "es", "sommes",
        "etes", "sont", "avoir", "ai", "as", "avons", "avez", "ont",
        "aller", "vais", "vas", "va", "allons", "allez", "vont"
    )
    public fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT).replace('’', '\''), Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            .replace('-', ' ').replace('_', ' ').replace("'", " ")
            .replace(whitespace, " ").trim()

    public fun shouldRetain(
        token: String,
        excludedWords: Set<String> = stopWords,
        intentionWords: Set<String> = this.intentionWords
    ): Boolean {
        val normalized = normalize(token)
        return normalized.isNotBlank() &&
            (normalized !in excludedWords && normalized !in intentionWords ||
                LexicalPrimitiveVocabulary.project(normalized) != null)
    }
}

/** One canonical projection vocabulary; phrases are matched longest-first and accent-insensitively. */
public object LexicalPrimitiveVocabulary {
    private val projections: Map<String, LexicalPrimitiveProjection> = buildMap {
        fun spatial(id: String, vararg phrases: String) {
            phrases.forEach { put(LexicalTokenPolicy.normalize(it), LexicalPrimitiveProjection(LexicalPrimitiveKind.SPATIAL, id)) }
        }
        fun math(id: String, vararg phrases: String) {
            phrases.forEach { put(LexicalTokenPolicy.normalize(it), LexicalPrimitiveProjection(LexicalPrimitiveKind.MATHEMATICAL, id)) }
        }
        spatial("ABOVE", "sur", "au-dessus", "au-dessus de", "supérieur", "supérieure")
        spatial("BELOW", "sous", "en dessous", "en dessous de", "inférieur", "inférieure")
        spatial("LEFT_OF", "à gauche", "à gauche de", "gauche")
        spatial("RIGHT_OF", "à droite", "à droite de", "droite")
        spatial("IN_FRONT_OF", "devant", "en avant")
        spatial("BEHIND", "derrière", "à l'arrière")
        spatial("INSIDE", "dans", "à l'intérieur", "intérieur")
        spatial("NEXT_TO", "à côté", "à côté de")
        spatial("BOUNDARY_OF", "limite", "bord", "frontière")
        spatial("EXTREMITY_OF", "extrémité", "bout")
        math("MAX", "maximum", "maximal", "maximale", "max")
        math("MIN", "minimum", "minimal", "minimale", "min")
    }
    private val phraseMatchers: List<Pair<Regex, LexicalPrimitiveProjection>> =
        projections.entries.sortedByDescending { it.key.length }.map { (phrase, projection) ->
            Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(phrase) + "(?![\\p{L}\\p{N}])") to projection
        }

    public fun project(term: String): LexicalPrimitiveProjection? =
        projections[LexicalTokenPolicy.normalize(term)]

    public fun projectAllInText(text: String): List<LexicalPrimitiveProjection> {
        val normalized = LexicalTokenPolicy.normalize(text)
        return phraseMatchers.filter { (matcher, _) -> matcher.containsMatchIn(normalized) }
            .map { it.second }.distinct().sortedWith(
                compareBy<LexicalPrimitiveProjection> { it.kind.name }.thenBy { it.primitiveId }
            )
    }
}

public object RomeCodePolicy {
    public val defaultPattern: Regex = Regex("[A-Z][0-9]{4,5}")
}

public object RomeKnowledgeMetadata {
    public const val ASSOCIATED_KNOWLEDGE_PREFIX: String = "Savoirs associés :"
}

public data class PrefilterConfig(
    public val morphologyLimit: Int = 50,
    public val maximumInputCharacters: Int = 16_384,
    public val maximumAnalyzedTokens: Int = 256,
    public val stopWords: Set<String> = LexicalTokenPolicy.stopWords,
    public val intentionWords: Set<String> = LexicalTokenPolicy.intentionWords,
    public val phaticPhrases: Set<String> = setOf(
        "ok", "okay", "merci", "bonjour", "bonsoir", "salut", "coucou", "d accord",
        "parfait", "super", "oui", "non", "bien", "compris", "entendu", "au revoir"
    ),
    public val emotionalMarkers: Set<String> = setOf(
        "peur", "angoisse", "anxieux", "anxieuse", "stress", "stresse", "triste",
        "colere", "furieux", "furieuse", "urgence", "panique", "fatigue", "heureux",
        "heureuse", "inquiet", "inquiete", "douleur"
    ),
    public val hypothesisMarkers: Set<String> = setOf(
        "hypothese", "supposons", "supposition", "peut etre", "je pense que",
        "il semblerait", "imaginons", "probablement", "eventuellement"
    )
) {
    init {
        require(morphologyLimit > 0)
        require(maximumInputCharacters > 0)
        require(maximumAnalyzedTokens in 1 until Int.MAX_VALUE)
    }
    public fun shouldRetain(token: String): Boolean =
        LexicalTokenPolicy.shouldRetain(token, stopWords, intentionWords)
}

public data class ResolverConfig(
    public val maxIterations: Int = 5,
    public val romeSearchLimit: Int = 100,
    public val semanticAssociationLimit: Int = 50,
    public val maximumDiscoveredTerms: Int = 2_000,
    public val languageTag: String = "fr",
    public val knowledgeMetadataPrefix: String = RomeKnowledgeMetadata.ASSOCIATED_KNOWLEDGE_PREFIX
) {
    init {
        require(maxIterations > 0)
        require(romeSearchLimit > 0)
        require(semanticAssociationLimit > 0)
        require(maximumDiscoveredTerms > 0)
        require(languageTag.isNotBlank())
        require(knowledgeMetadataPrefix.isNotBlank())
    }
}

public data class CognitiveHybridRetrieverConfig(
    public val defaultLimit: Int = 20,
    public val maximumLimit: Int = 1_000
) {
    init {
        require(defaultLimit > 0)
        require(maximumLimit >= defaultLimit)
    }
}

public data class LexiconRepositoryConfig(
    public val defaultMorphologyLimit: Int = 50,
    public val maximumQueryLimit: Int = 1_000,
    public val maximumFtsTerms: Int = 32,
    public val languageTag: String = "fr"
) {
    init {
        require(defaultMorphologyLimit > 0)
        require(maximumQueryLimit >= defaultMorphologyLimit)
        require(maximumFtsTerms > 0)
        require(languageTag.isNotBlank())
    }
}

public data class RomeRepositoryConfig(
    public val defaultSearchLimit: Int = 50,
    public val maximumSearchLimit: Int = 1_000,
    public val inClauseChunkSize: Int = 500,
    public val maximumFtsTerms: Int = 32,
    public val languageTag: String = "fr",
    public val occupationCodePattern: Regex = RomeCodePolicy.defaultPattern,
    public val taxonomyVersion: String = "v463",
    public val knowledgeMetadataPrefix: String = RomeKnowledgeMetadata.ASSOCIATED_KNOWLEDGE_PREFIX,
    public val maximumJsonCharacters: Int = 67_108_864
) {
    init {
        require(defaultSearchLimit > 0)
        require(maximumSearchLimit >= defaultSearchLimit)
        require(inClauseChunkSize in 1..900)
        require(maximumFtsTerms > 0)
        require(languageTag.isNotBlank())
        require(taxonomyVersion.isNotBlank())
        require(knowledgeMetadataPrefix.isNotBlank())
        require(maximumJsonCharacters > 0)
    }
}


/** Hard cap for materialized SQLite result sets at platform boundaries. */
public data class SqliteQueryPortConfig(public val maximumRows: Int = 10_000) {
    init { require(maximumRows > 0) }
}

public data class LegacyVaultReadOnlyBridgeConfig(public val maximumRows: Int = 10_000) {
    init { require(maximumRows > 0) }
}


/** Explicit default source URI for the standalone ROME export importer. */
public data class LexiqueImportConfig(
    public val defaultLanguageTag: String = "fr",
    public val maximumLineLength: Int = 1_048_576
) {
    init {
        require(defaultLanguageTag.isNotBlank())
        require(maximumLineLength > 0)
    }
}

public data class RomeImportConfig(
    public val occupationBaseUri: String = "https://candidat.francetravail.fr/metierscope/fiche-metier/",
    public val occupationCodePattern: Regex = RomeCodePolicy.defaultPattern,
    public val maximumLineLength: Int = 1_048_576,
    public val maximumJsonCharacters: Int = 67_108_864,
    public val languageTag: String = "fr",
    public val taxonomyVersion: String = "v463",
    public val knowledgeMetadataPrefix: String = RomeKnowledgeMetadata.ASSOCIATED_KNOWLEDGE_PREFIX
) {
    init {
        val uri = runCatching { java.net.URI.create(occupationBaseUri) }.getOrNull()
        require(uri != null && uri.isAbsolute && uri.scheme != null) {
            "ROME occupation base URI must be absolute"
        }
        require(maximumLineLength > 0)
        require(maximumJsonCharacters > 0)
        require(languageTag.isNotBlank())
        require(taxonomyVersion.isNotBlank())
        require(knowledgeMetadataPrefix.isNotBlank())
    }
}
