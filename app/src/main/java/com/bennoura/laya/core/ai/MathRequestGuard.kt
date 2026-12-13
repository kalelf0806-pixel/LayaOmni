package com.bennoura.laya.core.ai

/**
 * Rejects accidental math-skill routing when a model copies a math example
 * into an otherwise ordinary text-chat decision.
 */
internal fun isExplicitMatlabRequest(query: String): Boolean {
    val normalized = query.lowercase()
    val explicitMathKeyword = Regex(
        """(?i)\b(calcul\w*|combien\s+(?:font|vaut)|racine|sqrt|sin|cos|tan|log|ln|pourcentage|équation|convertis)\b|%"""
    )
    if (explicitMathKeyword.containsMatchIn(normalized)) return true

    val matrixLiteral = Regex("""\[[^\]]*(?:;|,|\s)\s*[-+]?\d""")
    if (matrixLiteral.containsMatchIn(normalized)) return true
    val matrixFunction = Regex("""\b(inv|det|eig|fft|norm|mean|std)\s*\(""")
    if (matrixFunction.containsMatchIn(normalized)) return true
    val matrixOperator = Regex("""\b[a-z]\w*\s*(?:\*|/|\\|\^)\s*(?:[a-z]\w*|\[[^\]]+\])""")
    val matrixTranspose = Regex("""\b[a-z]\w*\x27\s*(?=$|[+*/\\^),;\]])""")
    if (matrixOperator.containsMatchIn(normalized) || matrixTranspose.containsMatchIn(normalized)) return true

    // A quantity alone such as 3 lignes or 5 étapes is not a math request.
    // Require two operands joined by an arithmetic operator, including
    // expressions inside parentheses, or an explicit square-root symbol.
    val operand = """(?:\d+(?:[.,]\d+)?|\b[a-z]\b)"""
    val binaryExpression = Regex(
        """$operand\s*[+*×/÷^=\-]\s*$operand""",
        RegexOption.IGNORE_CASE
    )
    if (binaryExpression.containsMatchIn(normalized)) return true

    return Regex("""√\s*\(?\s*\d+(?:[.,]\d+)?\s*\)?""").containsMatchIn(normalized)
}
