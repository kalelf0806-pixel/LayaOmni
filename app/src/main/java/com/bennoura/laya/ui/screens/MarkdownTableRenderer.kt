package com.bennoura.laya.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * Renders ordinary Markdown paragraphs as before and promotes pipe tables to a
 * horizontally scrollable, selectable Compose table.
 */
@Composable
fun MarkdownMessageContent(
    markdown: String,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = MaterialTheme.typography.bodyMedium
) {
    val lines = remember(markdown) { markdown.lines() }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        var index = 0
        while (index < lines.size) {
            if (isMarkdownTableStart(lines, index)) {
                val headers = parseMarkdownCells(lines[index])
                index += 2
                val rows = buildList {
                    while (index < lines.size && lines[index].contains('|')) {
                        add(parseMarkdownCells(lines[index]))
                        index++
                    }
                }
                MarkdownTable(headers = headers, rows = rows, textStyle = textStyle)
            } else {
                val paragraph = buildList {
                    while (index < lines.size && !isMarkdownTableStart(lines, index)) {
                        add(lines[index])
                        index++
                    }
                }.joinToString("\n").trim()
                if (paragraph.isNotEmpty()) {
                    SelectionContainer {
                        Text(
                            text = chatMdStyled(paragraph),
                            style = textStyle,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MarkdownTable(
    headers: List<String>,
    rows: List<List<String>>,
    textStyle: TextStyle
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = 1.dp
    ) {
        SelectionContainer {
            Column(
                modifier = Modifier.horizontalScroll(rememberScrollState()).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                TableCells(
                    cells = headers,
                    backgroundColor = MaterialTheme.colorScheme.primaryContainer,
                    textColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    textStyle = textStyle
                )
                rows.forEachIndexed { index, cells ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    TableCells(
                        cells = cells,
                        backgroundColor = if (index % 2 == 0) {
                            MaterialTheme.colorScheme.surface
                        } else {
                            MaterialTheme.colorScheme.surfaceVariant
                        },
                        textColor = MaterialTheme.colorScheme.onSurface,
                        textStyle = textStyle
                    )
                }
            }
        }
    }
}

@Composable
private fun TableCells(
    cells: List<String>,
    backgroundColor: androidx.compose.ui.graphics.Color,
    textColor: androidx.compose.ui.graphics.Color,
    textStyle: TextStyle
) {
    Row(modifier = Modifier.background(backgroundColor)) {
        cells.forEach { cell ->
            Text(
                text = cell,
                modifier = Modifier.widthIn(min = 112.dp).padding(horizontal = 10.dp, vertical = 8.dp),
                color = textColor,
                style = textStyle
            )
        }
    }
}

private fun isMarkdownTableStart(lines: List<String>, index: Int): Boolean =
    index + 1 < lines.size &&
        lines[index].contains('|') &&
        lines[index + 1].contains('|') &&
        parseMarkdownCells(lines[index + 1]).isNotEmpty() &&
        parseMarkdownCells(lines[index + 1]).all { cell ->
            cell.matches(Regex(":?-{3,}:?"))
        }

private fun parseMarkdownCells(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split('|').map(String::trim)
