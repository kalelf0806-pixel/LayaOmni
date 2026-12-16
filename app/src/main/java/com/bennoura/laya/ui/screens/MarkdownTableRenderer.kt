package com.bennoura.laya.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import com.bennoura.laya.R
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private sealed interface MarkdownBlock {
    data class Paragraph(val text: String) : MarkdownBlock
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class Bullet(val depth: Int, val text: String) : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data class Code(val language: String, val source: String) : MarkdownBlock
    data class Math(val source: String) : MarkdownBlock
    data class Mermaid(val source: String) : MarkdownBlock
    data class Checklist(val items: List<Pair<String, Boolean>>) : MarkdownBlock
}


@Composable
fun MarkdownMessageContent(
    markdown: String,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = MaterialTheme.typography.bodyMedium
) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val sources = remember(markdown) { extractMarkdownSources(markdown) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val headingStyle = if (block.level == 1) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall
                    Text(
                        text = chatMdStyled(renderInlineMath(block.text)),
                        style = headingStyle.copy(fontWeight = FontWeight.Bold),
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp)
                    )
                }
                is MarkdownBlock.Bullet -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = (block.depth * 14).dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Text("•", style = textStyle, color = MaterialTheme.colorScheme.primary)
                        Text(chatMdStyled(renderInlineMath(block.text)), style = textStyle, modifier = Modifier.weight(1f))
                    }
                }
                is MarkdownBlock.Paragraph -> {
                    val rendered = renderInlineMath(block.text)
                    if (rendered.isNotBlank()) {
                        SelectionContainer {
                            Text(chatMdStyled(rendered), style = textStyle, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                is MarkdownBlock.Table -> MarkdownTable(block.headers, block.rows, textStyle)
                is MarkdownBlock.Code -> MarkdownCodeCard(block.language, block.source)
                is MarkdownBlock.Math -> MathBlock(block.source)
                is MarkdownBlock.Mermaid -> MarkdownMermaidDiagram(block.source)
                is MarkdownBlock.Checklist -> MarkdownChecklist(block.items, textStyle)
            }
        }
        if (sources.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                val uriHandler = LocalUriHandler.current
                val clipboard = LocalClipboardManager.current
                sources.forEach { source ->
                    AssistChip(
                        onClick = {
                            val url = source.url
                            if (url != null) runCatching { uriHandler.openUri(url) }
                            else clipboard.setText(AnnotatedString(source.label.removePrefix("DOC: ").trim()))
                        },
                        label = { Text(source.label, maxLines = 1) },
                        enabled = source.label.isNotBlank()
                    )
                }
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
fun MarkdownCodeCard(
    language: String,
    source: String,
    modifier: Modifier = Modifier,
    onDownload: () -> Unit = {}
) {
    val clipboard = LocalClipboardManager.current
    var copied by rememberSaveable(source) { mutableStateOf(false) }
    var collapsed by rememberSaveable(source) { mutableStateOf(false) }
    val dark = Color(0xFF0D1117)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = dark,
        tonalElevation = 2.dp
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(language.ifBlank { "TEXT" }.uppercase(), color = Color(0xFF9DA7B3), style = MaterialTheme.typography.labelSmall)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(source))
                        copied = true
                    }) {
                        Icon(Icons.Default.ContentCopy, null, Modifier.size(14.dp), tint = Color(0xFF9DA7B3))
                        Spacer(Modifier.width(4.dp))
                        Text(if (copied) "Copié" else stringResource(R.string.assistant_code_copy), color = if (copied) Color(0xFF7EE787) else Color(0xFF9DA7B3))
                    }
                    TextButton(onClick = onDownload) {
                        Icon(Icons.Default.Download, null, Modifier.size(14.dp), tint = Color(0xFF9DA7B3))
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.assistant_code_save), color = Color(0xFF9DA7B3))
                    }
                    TextButton(onClick = { collapsed = !collapsed }) {
                        Icon(
                            if (collapsed) Icons.Default.KeyboardArrowDown else Icons.Default.KeyboardArrowUp,
                            null,
                            Modifier.size(16.dp),
                            tint = Color(0xFF9DA7B3)
                        )
                        Text(if (collapsed) "Déplier" else "Replier", color = Color(0xFF9DA7B3))
                    }
                }
            }
            if (!collapsed) {
                HorizontalDivider(color = Color(0xFF30363D))
                SelectionContainer {
                    Text(
                        text = highlightCode(source),
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 3.dp),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = Color(0xFFE6EDF3)
                    )
                }
            }
        }
    }
}

@Composable
private fun MathBlock(source: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        SelectionContainer {
            Text(
                text = latexToUnicode(source),
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                fontFamily = FontFamily.Monospace,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun MarkdownMermaidDiagram(source: String) {
    var showSource by rememberSaveable(source) { mutableStateOf(false) }
    val nodes = remember(source) { parseMermaidNodes(source) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Diagramme", style = MaterialTheme.typography.labelLarge)
                TextButton(onClick = { showSource = !showSource }) { Text(if (showSource) "Schéma" else "Code source") }
            }
            if (showSource) {
                SelectionContainer {
                    Text(source, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            } else if (nodes.isEmpty()) {
                Text("Diagramme Mermaid non reconnu.", style = MaterialTheme.typography.bodySmall)
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    nodes.forEachIndexed { index, node ->
                        Surface(
                            shape = RoundedCornerShape(9.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                node,
                                modifier = Modifier.widthIn(min = 88.dp, max = 180.dp).padding(horizontal = 10.dp, vertical = 9.dp),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        if (index < nodes.lastIndex) {
                            Text("→", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownChecklist(items: List<Pair<String, Boolean>>, textStyle: TextStyle) {
    var checkedValues by rememberSaveable(items.joinToString("|") { "${it.first}:${it.second}" }) {
        mutableStateOf(items.map { it.second })
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEachIndexed { index, (label, _) ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = checkedValues.getOrElse(index) { false },
                    onCheckedChange = { checked ->
                        checkedValues = checkedValues.toMutableList().also { it[index] = checked }
                    }
                )
                Text(label, style = textStyle, modifier = Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MarkdownTable(headers: List<String>, rows: List<List<String>>, textStyle: TextStyle) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 1.dp
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                TableCells(headers, MaterialTheme.colorScheme.primaryContainer, MaterialTheme.colorScheme.onPrimaryContainer, textStyle)
                rows.forEachIndexed { index, cells ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TableCells(
                        cells,
                        if (index % 2 == 0) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant,
                        MaterialTheme.colorScheme.onSurface,
                        textStyle
                    )
                }
            }
        }
    }
}

@Composable
private fun TableCells(
    cells: List<String>,
    backgroundColor: Color,
    textColor: Color,
    textStyle: TextStyle
) {
    Row(Modifier.background(backgroundColor)) {
        cells.forEach { cell ->
            Text(
                cell,
                modifier = Modifier.widthIn(min = 112.dp).padding(horizontal = 10.dp, vertical = 8.dp),
                color = textColor,
                style = textStyle
            )
        }
    }
}

internal data class MarkdownSource(val label: String, val url: String?)

internal fun extractMarkdownSources(markdown: String): List<MarkdownSource> {
    val found = linkedMapOf<String, MarkdownSource>()
    val linkedUrls = mutableSetOf<String>()
    Regex("""\[([^\]]+)\]\((https?://[^)]+)\)""").findAll(markdown).forEach { match ->
        val label = match.groupValues[1].trim().ifBlank { match.groupValues[2] }
        val url = match.groupValues[2]
        linkedUrls += url
        found.putIfAbsent("url:$url", MarkdownSource(label, url))
    }
    Regex("""https?://[^\s<>()\]]+""", RegexOption.IGNORE_CASE).findAll(markdown).forEach { match ->
        val url = match.value.trimEnd('.', ',', ';', ':')
        if (url.isNotBlank() && url !in linkedUrls) {
            val label = runCatching { java.net.URI(url).host?.removePrefix("www.") }.getOrNull()
                ?.takeIf { it.isNotBlank() } ?: url
            found.putIfAbsent("url:$url", MarkdownSource(label, url))
        }
    }
    Regex("""\[DOC:([^\]]+)]""", RegexOption.IGNORE_CASE).findAll(markdown).forEach { match ->
        val id = match.groupValues[1].trim()
        val label = "DOC: $id"
        found.putIfAbsent("doc:$id", MarkdownSource(label, null))
    }
    return found.values.toList()
}

private fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val lines = markdown.lines()
    val blocks = mutableListOf<MarkdownBlock>()
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        when {
            line.trim().startsWith("```") -> {
                val language = line.trim().removePrefix("```").trim().substringBefore(' ')
                index++
                val code = mutableListOf<String>()
                while (index < lines.size && !lines[index].trim().startsWith("```")) {
                    code += lines[index++]
                }
                if (index < lines.size) index++
                val source = code.joinToString("\n")
                if (language.equals("mermaid", true)) blocks += MarkdownBlock.Mermaid(source)
                else blocks += MarkdownBlock.Code(language, source)
            }
            line.trim() == "$$" -> {
                index++
                val math = mutableListOf<String>()
                while (index < lines.size && lines[index].trim() != "$$") math += lines[index++]
                if (index < lines.size) index++
                blocks += MarkdownBlock.Math(math.joinToString("\n"))
            }
            isMarkdownTableStart(lines, index) -> {
                val headers = parseMarkdownCells(lines[index])
                index += 2
                val rows = mutableListOf<List<String>>()
                while (index < lines.size && lines[index].contains('|')) rows += parseMarkdownCells(lines[index++])
                blocks += MarkdownBlock.Table(headers, rows)
            }
            isChecklistLine(line) -> {
                val items = mutableListOf<Pair<String, Boolean>>()
                while (index < lines.size && isChecklistLine(lines[index])) {
                    val checklistLine = lines[index++].trim()
                    val isChecked = checklistLine.startsWith("- [x]", true)
                    val label = checklistLine.removePrefix("- [ ]").removePrefix("- [x]").removePrefix("- [X]").trim()
                    items.add(label to isChecked)
                }
                blocks += MarkdownBlock.Checklist(items)
            }
            Regex("""^#{1,3}\s+.+""").matches(line.trim()) -> {
                val trimmed = line.trim()
                val level = trimmed.takeWhile { it == '#' }.length
                blocks += MarkdownBlock.Heading(level, trimmed.drop(level).trim())
                index++
            }
            Regex("""^\s*[-*]\s+.+""").matches(line) -> {
                while (index < lines.size && Regex("""^\s*[-*]\s+.+""").matches(lines[index])) {
                    val bullet = lines[index++]
                    val depth = bullet.takeWhile { it == ' ' }.length / 2
                    blocks += MarkdownBlock.Bullet(depth, bullet.trim().drop(2).trim())
                }
            }
            else -> {
                val paragraph = mutableListOf<String>()
                while (index < lines.size &&
                    !lines[index].trim().startsWith("```") &&
                    lines[index].trim() != "$$" &&
                    !isMarkdownTableStart(lines, index) &&
                    !Regex("""^#{1,3}\s+.+""").matches(lines[index].trim()) &&
                    !Regex("""^\s*[-*]\s+.+""").matches(lines[index]) &&
                    !isChecklistLine(lines[index])
                ) {
                    paragraph += lines[index++]
                }
                if (paragraph.isEmpty()) index++ else blocks += MarkdownBlock.Paragraph(paragraph.joinToString("\n").trim())
            }
        }
    }
    return blocks
}

private fun isChecklistLine(line: String): Boolean =
    line.trimStart().startsWith("- [ ]") || line.trimStart().startsWith("- [x]", true)

private fun isMarkdownTableStart(lines: List<String>, index: Int): Boolean =
    index + 1 < lines.size &&
        lines[index].contains('|') &&
        lines[index + 1].contains('|') &&
        parseMarkdownCells(lines[index + 1]).isNotEmpty() &&
        parseMarkdownCells(lines[index + 1]).all { it.matches(Regex(":?-{3,}:?")) }

private fun parseMarkdownCells(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split('|').map(String::trim)

private fun parseMermaidNodes(source: String): List<String> {
    val nodePattern = Regex("""([A-Za-z0-9_]+)\s*(?:\[([^]]+)]|\(([^)]+)\)|\{([^}]+)\})?""")
    val nodes = linkedMapOf<String, String>()
    source.lines().filterNot {
        it.trim().startsWith("flowchart") || it.trim().startsWith("graph") ||
            it.trim().startsWith("%%") || it.trim().startsWith("direction")
    }
        .forEach { line ->
            nodePattern.findAll(line).forEach { match ->
                val id = match.groupValues[1]
                val label = (2..4).firstNotNullOfOrNull { match.groupValues[it].takeIf(String::isNotBlank) } ?: id
                if (id !in setOf("subgraph", "end", "classDef", "style", "click", "direction")) nodes.putIfAbsent(id, label)
            }
        }
    return nodes.values.take(16)
}

private fun renderInlineMath(text: String): String =
    Regex("""\$([^$\n]+)\$""").replace(text) { latexToUnicode(it.groupValues[1]) }

private fun latexToUnicode(raw: String): String {
    val greek = mapOf(
        "\\alpha" to "α", "\\beta" to "β", "\\gamma" to "γ", "\\Delta" to "Δ",
        "\\lambda" to "λ", "\\pi" to "π", "\\Sigma" to "Σ", "\\Omega" to "Ω",
        "\\theta" to "θ", "\\mu" to "μ", "\\rho" to "ρ", "\\phi" to "φ"
    )
    var result = raw.trim()
    greek.forEach { (latex, symbol) -> result = result.replace(latex, symbol) }
    result = result
        .replace("\\times", "×").replace("\\cdot", "·")
        .replace("\\pm", "±").replace("\\approx", "≈")
        .replace("\\leq", "≤").replace("\\geq", "≥")
        .replace("\\rightarrow", "→").replace("\\to", "→")
        .replace("\\infty", "∞").replace("\\int", "∫")
        .replace("\\sum", "∑").replace("\\sqrt", "√")
        .replace("\\cdots", "…").replace("\\neq", "≠")
    result = Regex("""\\frac\{([^{}]+)\}\{([^{}]+)\}""").replace(result) { "(${it.groupValues[1]})/(${it.groupValues[2]})" }
    result = Regex("""\\sqrt\{([^{}]+)\}""").replace(result) { "√(${it.groupValues[1]})" }
    val superscripts = mapOf('0' to '⁰', '1' to '¹', '2' to '²', '3' to '³', '4' to '⁴', '5' to '⁵', '6' to '⁶', '7' to '⁷', '8' to '⁸', '9' to '⁹', 'n' to 'ⁿ', '+' to '⁺', '-' to '⁻')
    val subscripts = mapOf('0' to '₀', '1' to '₁', '2' to '₂', '3' to '₃', '4' to '₄', '5' to '₅', '6' to '₆', '7' to '₇', '8' to '₈', '9' to '₉', '+' to '₊', '-' to '₋')
    result = Regex("""\^\{?([0-9n+\-]+)\}?""").replace(result) { m -> m.groupValues[1].map { superscripts[it] ?: it }.joinToString("") }
    result = Regex("""_\{?([0-9+\-]+)\}?""").replace(result) { m -> m.groupValues[1].map { subscripts[it] ?: it }.joinToString("") }
    return result.replace(Regex("""\\[a-zA-Z]+"""), "").replace("{", "").replace("}", "")
}

private fun highlightCode(source: String): AnnotatedString {
    val tokenPattern = Regex("""(#.*$|//.*$|--.*$)|("(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*')|\b(fun|val|var|class|object|if|else|when|for|while|return|import|package|suspend|public|private|SELECT|FROM|WHERE|JOIN|CREATE|TABLE|INSERT|UPDATE|DELETE|def|async|await|const|let|function|true|false|null|None|self)\b""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE))
    return buildAnnotatedString {
        var cursor = 0
        tokenPattern.findAll(source).forEach { match ->
            append(source.substring(cursor, match.range.first))
            val token = match.value
            val color = when {
                match.groups[1] != null -> Color(0xFF8B949E)
                match.groups[2] != null -> Color(0xFFA5D6FF)
                else -> Color(0xFFFF7B72)
            }
            withStyle(SpanStyle(color = color)) { append(token) }
            cursor = match.range.last + 1
        }
        append(source.substring(cursor))
    }
}
