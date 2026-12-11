package com.bennoura.laya.cognition

import java.net.URI

/** Explicit FTS query policy. User text is always reduced to quoted literal terms. */
public data class Fts5QueryConfig(
    public val maximumTerms: Int = 32,
    public val useOrFallback: Boolean = true
) {
    init { require(maximumTerms > 0) }
}

/** Limits and lexical policies for one conversational prefilter. */
public data class PrefilterConfig(
    public val morphologyLimit: Int = 50,
    public val maximumAnalyzedTokens: Int = 256,
    public val stopWords: Set<String> = FrenchLexicalRules.stopWords,
    public val intentWords: Set<String> = FrenchLexicalRules.intentWords,
    public val phaticPhrases: Set<String> = FrenchLexicalRules.phaticPhrases,
    public val emotionalMarkers: Set<String> = FrenchLexicalRules.emotionalMarkers,
    public val hypothesisMarkers: Set<String> = FrenchLexicalRules.hypothesisMarkers
) {
    init {
        require(morphologyLimit > 0)
        require(maximumAnalyzedTokens > 0)
    }

    public fun isQueryNoise(term: String): Boolean =
        (FrenchLexicalRules.normalize(term) in stopWords ||
            FrenchLexicalRules.normalize(term) in intentWords) &&
            FrenchLexicalRules.projectPrimitive(term) == null
}

/** Deterministic work bounds for iterative lexical/ROME expansion. */
public data class ResolverConfig(
    public val maxIterations: Int = 5,
    public val romeHitsPerTerm: Int = 100,
    public val associationHitsPerTerm: Int = 50,
    public val maximumDiscoveredTerms: Int = 2_000
) {
    init {
        require(maxIterations > 0)
        require(romeHitsPerTerm > 0)
        require(associationHitsPerTerm > 0)
        require(maximumDiscoveredTerms > 0)
    }
}

/** Schema, query and parameter limits for the read-only ROME/Lexique repositories. */
public data class RomeRepositoryConfig(
    public val defaultSearchLimit: Int = 50,
    public val maximumSearchLimit: Int = 1_000,
    public val maximumInClauseParameters: Int = 900,
    public val fts5: Fts5QueryConfig = Fts5QueryConfig(),
    public val occupationCodePattern: Regex = Regex("[A-Z][0-9]{4,5}")
) {
    init {
        require(defaultSearchLimit > 0)
        require(maximumSearchLimit >= defaultSearchLimit)
        require(maximumInClauseParameters > 0)
    }
}

/** Validates the configured URI used by the standalone ROME export importer. */
public data class RomeImportConfig(
    public val occupationBaseUri: String = "https://candidat.francetravail.fr/metierscope/fiche-metier/"
) {
    init {
        val uri = runCatching { URI.create(occupationBaseUri) }.getOrNull()
        require(uri != null && uri.isAbsolute && uri.scheme != null) {
            "ROME occupation base URI must be absolute"
        }
    }
}
