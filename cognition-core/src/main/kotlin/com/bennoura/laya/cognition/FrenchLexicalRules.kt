package com.bennoura.laya.cognition

import java.text.Normalizer
import java.util.Locale

/**
 * One closed, deterministic French lexical vocabulary shared by import, prefilter and resolution.
 * Projection terms are never discarded as stop words, even when they are common prepositions.
 */
public object FrenchLexicalRules {
    public val stopWords: Set<String> = setOf(
        "a", "ai", "as", "au", "aux", "avec", "ce", "ces", "chez", "dans", "de", "des", "du",
        "elle", "elles", "en", "et", "eux", "il", "ils", "je", "la", "le", "les", "leur",
        "leurs", "lui", "ma", "mais", "me", "mes", "mon", "ne", "nos", "notre", "nous",
        "on", "ou", "par", "pas", "pour", "qu", "que", "quel", "quelle", "quels", "quelles",
        "qui", "quoi", "sa", "se", "ses", "son", "ta", "te", "tes", "ton", "tu", "un", "une",
        "vos", "votre", "vous", "y"
    )

    public val intentWords: Set<String> = setOf(
        "vouloir", "veux", "veut", "voulons", "voulez", "veulent", "pouvoir", "peux", "peut",
        "pouvons", "pouvez", "peuvent", "devoir", "dois", "doit", "devons", "devez", "doivent",
        "faire", "fais", "fait", "faisons", "faites", "font", "comment", "chercher", "cherche",
        "cherches", "cherchons", "cherchez", "cherchent", "rechercher", "recherche", "expliquer",
        "explique", "expliquer", "aider", "aide", "aider", "trouver", "trouve", "trouves",
        "donner", "donne", "montre", "montrer", "savoir", "connaître", "connaitre"
    )

    public val phaticPhrases: Set<String> = setOf(
        "ok", "okay", "merci", "bonjour", "bonsoir", "salut", "coucou", "d accord",
        "parfait", "super", "oui", "non", "bien", "compris", "entendu", "au revoir"
    )

    public val emotionalMarkers: Set<String> = setOf(
        "peur", "angoisse", "anxieux", "anxieuse", "stress", "stresse", "triste", "colere",
        "furieux", "furieuse", "urgence", "panique", "fatigue", "heureux", "heureuse",
        "inquiet", "inquiete", "douleur"
    )

    public val hypothesisMarkers: Set<String> = setOf(
        "hypothese", "supposons", "supposition", "peut etre", "je pense que",
        "il semblerait", "imaginons", "probablement", "eventuellement"
    )

    private val projections: Map<String, Pair<LexicalPrimitiveKind, String>> = buildMap {
        fun spatial(vararg words: String, id: String) {
            words.forEach { put(it, LexicalPrimitiveKind.SPATIAL to id) }
        }
        fun math(vararg words: String, id: String) {
            words.forEach { put(it, LexicalPrimitiveKind.MATHEMATICAL to id) }
        }
        spatial("sur", "au dessus", "au dessus de", "superieur", "superieure", id = "ABOVE")
        spatial("sous", "en dessous", "en dessous de", "inferieur", "inferieure", id = "BELOW")
        spatial("a gauche", "a gauche de", "gauche", id = "LEFT_OF")
        spatial("a droite", "a droite de", "droite", id = "RIGHT_OF")
        spatial("devant", "en avant", id = "IN_FRONT_OF")
        spatial("derriere", "a l arriere", id = "BEHIND")
        spatial("dans", "a l interieur", "interieur", id = "INSIDE")
        spatial("a cote", "a cote de", id = "NEXT_TO")
        spatial("limite", "bord", "frontiere", id = "BOUNDARY_OF")
        spatial("extremite", "bout", id = "EXTREMITY_OF")
        math("maximum", "maximal", "maximale", "max", id = "MAX")
        math("minimum", "minimal", "minimale", "min", id = "MIN")
    }

    public fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT).replace('’', '\''), Normalizer.Form.NFD)
            .filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
            .replace('-', ' ').replace('_', ' ').replace('\'', ' ')
            .replace(Regex("\\s+"), " ").trim()

    public fun projectPrimitive(term: String): LexicalPrimitiveProjection? {
        val key = normalize(term)
        val mapping = projections[key] ?: return null
        return LexicalPrimitiveProjection(mapping.first, mapping.second)
    }

    public fun isStopWord(term: String): Boolean {
        val normalized = normalize(term)
        return normalized in stopWords || normalized in intentWords
    }

    /** Retains spatial/math tokens even when their surface form is a common function word. */
    public fun isQueryNoise(term: String): Boolean =
        isStopWord(term) && projectPrimitive(term) == null
}
