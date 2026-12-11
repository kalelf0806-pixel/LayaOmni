package com.bennoura.laya.cognition

import java.text.Normalizer
import java.util.Locale

/** Shared, closed French lexical rules used by import, prefilter and retrieval. */
public object FrenchLexicalRules {
    public val stopWords: Set<String> = setOf(
        "a", "ai", "as", "au", "aux", "avec", "ce", "ces", "dans", "de", "des", "du",
        "elle", "elles", "en", "et", "eux", "il", "ils", "je", "la", "le", "les", "leur",
        "leurs", "lui", "ma", "mais", "me", "mes", "mon", "ne", "nos", "notre", "nous",
        "on", "ou", "par", "pas", "pour", "qu", "que", "quel", "quelle", "quels", "quelles",
        "qui", "sa", "se", "ses", "son", "ta", "te", "tes", "ton", "tu", "un", "une",
        "vos", "votre", "vous", "y"
    )

    public val intentWords: Set<String> = setOf(
        "vouloir", "veux", "veut", "voulons", "voulez", "veulent", "voudrais", "voudrait",
        "pouvoir", "peux", "peut", "pouvons", "pouvez", "peuvent", "pourrais", "pourrait",
        "devoir", "dois", "doit", "devons", "devez", "doivent", "devrais", "devrait",
        "faire", "fais", "fait", "faisons", "faites", "font", "faisais", "fera", "faire",
        "comment", "quoi", "pourquoi", "quand", "combien", "chercher", "cherche", "cherches",
        "cherchons", "cherchez", "cherchent", "trouver", "trouve", "trouves", "trouvons",
        "trouvez", "trouvent", "expliquer", "explique", "montrer", "montre", "indiquer",
        "indiques", "aider", "aide", "aides", "permettre", "permet", "permettre", "est",
        "etre", "suis", "es", "sommes", "etes", "sont", "avoir", "ai", "as", "avons",
        "avez", "ont", "aller", "vais", "vas", "va", "allons", "allez", "vont"
    )

    public val phaticSingleWords: Set<String> = setOf(
        "ok", "okay", "merci", "bonjour", "bonsoir", "salut", "coucou", "parfait",
        "super", "oui", "non", "bien", "compris", "entendu"
    )

    public val phaticPhrases: Set<String> = setOf("d accord", "au revoir", "a bientot")

    public val emotionalMarkers: Set<String> = setOf(
        "peur", "angoisse", "anxieux", "anxieuse", "stress", "stresse", "triste",
        "colere", "furieux", "furieuse", "urgence", "panique", "fatigue", "heureux",
        "heureuse", "inquiet", "inquiete", "douleur"
    )

    public val hypothesisMarkers: Set<String> = setOf(
        "hypothese", "supposons", "supposition", "peut etre", "je pense que",
        "il semblerait", "imaginons", "probablement", "eventuellement"
    )

    /** Normalizes accents, apostrophes and whitespace identically across all consumers. */
    public fun normalize(value: String): String = Normalizer.normalize(
        value.lowercase(Locale.ROOT).replace('’', '\'').trim(), Normalizer.Form.NFD
    ).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
        .replace(Regex("\\s+"), " ").trim()

    public fun isSearchNoise(token: String): Boolean {
        val normalized = normalize(token)
        return normalized in stopWords || normalized in intentWords
    }
}

/** Explicit lexical prefilter policy; callers may provide a stricter domain-specific profile. */
public data class PrefilterConfig(
    public val stopWords: Set<String> = FrenchLexicalRules.stopWords,
    public val intentWords: Set<String> = FrenchLexicalRules.intentWords,
    public val phaticSingleWords: Set<String> = FrenchLexicalRules.phaticSingleWords,
    public val phaticPhrases: Set<String> = FrenchLexicalRules.phaticPhrases,
    public val emotionalMarkers: Set<String> = FrenchLexicalRules.emotionalMarkers,
    public val hypothesisMarkers: Set<String> = FrenchLexicalRules.hypothesisMarkers
) {
    init {
        require((stopWords + intentWords + phaticSingleWords + phaticPhrases +
            emotionalMarkers + hypothesisMarkers).all { it.isNotBlank() })
    }

    public fun isSearchNoise(token: String): Boolean {
        val normalized = FrenchLexicalRules.normalize(token)
        return normalized in stopWords || normalized in intentWords
    }
}

/** Bounded iteration and query-expansion policy for contextual resolution. */
public data class ResolverConfig(
    public val maxIterations: Int = 5,
    public val romeSearchLimit: Int = 100,
    public val semanticAssociationLimit: Int = 50
) {
    init {
        require(maxIterations > 0)
        require(romeSearchLimit > 0)
        require(semanticAssociationLimit > 0)
    }
}

/** Resource and query policy for the ROME SQLite adapter. */
public data class RomeRepositoryConfig(
    public val defaultSearchLimit: Int = 50,
    public val maximumSearchLimit: Int = 1_000,
    public val maxIdsPerQuery: Int = 500,
    public val maxFtsVariants: Int = 5
) {
    init {
        require(defaultSearchLimit > 0)
        require(maximumSearchLimit >= defaultSearchLimit)
        require(maxIdsPerQuery in 1..900)
        require(maxFtsVariants > 0)
    }
}

/** Resource and query policy for the Lexique SQLite adapter. */
public data class LexiconRepositoryConfig(
    public val defaultSearchLimit: Int = 50,
    public val maximumSearchLimit: Int = 1_000,
    public val maxFtsVariants: Int = 5
) {
    init {
        require(defaultSearchLimit > 0)
        require(maximumSearchLimit >= defaultSearchLimit)
        require(maxFtsVariants > 0)
    }
}

/** Shared closed dictionary of recognized spatial and mathematical lexical primitives. */
public object LexicalPrimitiveVocabulary {
    private val projections: Map<String, LexicalPrimitiveProjection> = buildMap {
        fun spatial(id: String, vararg terms: String) {
            terms.forEach { put(it, LexicalPrimitiveProjection(LexicalPrimitiveKind.SPATIAL, id)) }
        }
        fun mathematical(id: String, vararg terms: String) {
            terms.forEach { put(it, LexicalPrimitiveProjection(LexicalPrimitiveKind.MATHEMATICAL, id)) }
        }
        spatial("ABOVE", "sur", "au dessus", "au dessus de", "superieur", "superieure")
        spatial("BELOW", "sous", "en dessous", "en dessous de", "inferieur", "inferieure")
        spatial("LEFT_OF", "a gauche", "a gauche de", "gauche")
        spatial("RIGHT_OF", "a droite", "a droite de", "droite")
        spatial("IN_FRONT_OF", "devant", "en avant")
        spatial("BEHIND", "derriere", "a l arriere")
        spatial("INSIDE", "dans", "a l interieur", "interieur")
        spatial("NEXT_TO", "a cote", "a cote de")
        spatial("BOUNDARY_OF", "limite", "bord", "frontiere")
        spatial("EXTREMITY_OF", "extremite", "bout")
        mathematical("MAX", "maximum", "maximal", "maximale", "max")
        mathematical("MIN", "minimum", "minimal", "minimale", "min")
    }

    public fun project(term: String): LexicalPrimitiveProjection? {
        val key = FrenchLexicalRules.normalize(term).replace('-', ' ').replace('_', ' ')
            .replace("'", " ").replace(Regex("\\s+"), " ").trim()
        return projections[key]
    }
}
