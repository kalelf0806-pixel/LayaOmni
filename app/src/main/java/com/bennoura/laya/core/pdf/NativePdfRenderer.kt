package com.bennoura.laya.core.pdf

import android.content.Context
import android.graphics.Color
import androidx.core.graphics.withTranslation
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.StyleSpan
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.Writer

sealed interface PdfBlock {
    data class Header(val leftTitle: String, val leftHeadline: String, val leftSub: String, val rightBadge: String, val rightSub: String) : PdfBlock
    data class Section(val title: String) : PdfBlock
    data class HighlightBox(val text: String) : PdfBlock
    data class Paragraph(val text: String, val boldPrefix: String = "") : PdfBlock
    data class Bullet(val lead: String, val detail: String) : PdfBlock
    data class ExpHeader(val role: String, val company: String, val period: String) : PdfBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : PdfBlock
}

class NativePdfRenderer(context: Context) {
    private val pageW = 595
    private val pageH = 842
    private val marginX = 34f
    private val contentW = (pageW - marginX * 2).toInt()
    private val navy = Color.rgb(20, 52, 104)
    private val slate = Color.rgb(75, 85, 99)
    private val dark = Color.rgb(25, 32, 44)
    private val softBg = Color.rgb(241, 245, 251)

    suspend fun renderBlocksToPdf(blocks: List<PdfBlock>, outputFile: File): File = withContext(Dispatchers.IO) {
        outputFile.parentFile?.mkdirs()
        val doc = PdfDocument()
        var pageNum = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
        var y = 32f

        fun nextPageIfNeeded(neededH: Float) {
            if (y + neededH > pageH - 34f) {
                doc.finishPage(page); pageNum++
                page = doc.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                y = 32f
            }
        }

        val linePaint = Paint().apply { color = navy; strokeWidth = 1.1f }
        val boxPaint = Paint().apply { color = softBg; style = Paint.Style.FILL }

        try {
            for (blk in blocks) {
                when (blk) {
                    is PdfBlock.Header -> {
                        val titleP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.015f; color = navy; textSize = 18.5f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
                        val headP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.015f; color = dark; textSize = 11.5f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
                        val subP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.015f; color = slate; textSize = 8.8f }
                        val badgeP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.015f; color = navy; textSize = 8.8f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }

                        val leftW = (contentW * 0.66f).toInt()
                        val rightW = contentW - leftW - 8
                        val lTitle = staticLayout(markdownBoldToSpan(latexToUnicode(blk.leftTitle)), titleP, leftW)
                        val lHead = if (blk.leftHeadline.isNotBlank()) staticLayout(markdownBoldToSpan(latexToUnicode(blk.leftHeadline)), headP, leftW) else null
                        val lSub = staticLayout(markdownBoldToSpan(latexToUnicode(blk.leftSub)), subP, leftW)
                        val rBadge = staticLayout(blk.rightBadge, badgeP, rightW, Layout.Alignment.ALIGN_OPPOSITE)
                        val rSub = staticLayout(blk.rightSub, subP, rightW, Layout.Alignment.ALIGN_OPPOSITE)

                        val leftH = lTitle.height + (lHead?.let { it.height + 3f } ?: 0f) + lSub.height + 4f
                        val blockH = maxOf(leftH, rBadge.height + rSub.height + 4f)
                        nextPageIfNeeded(blockH + 10f)

                        var curY = y
                        drawLayout(page.canvas, lTitle, marginX, curY); curY += lTitle.height + 2f
                        lHead?.let { drawLayout(page.canvas, it, marginX, curY); curY += it.height + 3f }
                        drawLayout(page.canvas, lSub, marginX, curY)
                        drawLayout(page.canvas, rBadge, marginX + leftW + 8f, y)
                        drawLayout(page.canvas, rSub, marginX + leftW + 8f, y + rBadge.height + 2f)
                        y += blockH + 6f
                        page.canvas.drawLine(marginX, y, pageW - marginX, y, linePaint)
                        y += 8f
                    }
                    is PdfBlock.Section -> {
                        val secP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.02f; color = navy; textSize = 9.8f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
                        val l = staticLayout(markdownBoldToSpan(latexToUnicode(blk.title)), secP, contentW)
                        nextPageIfNeeded(l.height + 14f)
                        y += 5f; drawLayout(page.canvas, l, marginX, y); y += l.height + 2f
                        page.canvas.drawLine(marginX, y, pageW - marginX, y, linePaint); y += 5f
                    }
                    is PdfBlock.HighlightBox -> {
                        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.015f; color = navy; textSize = 10.2f; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
                        val l = staticLayout(markdownBoldToSpan(latexToUnicode(blk.text)), p, contentW - 14)
                        nextPageIfNeeded(l.height + 14f)
                        page.canvas.drawRect(marginX, y, pageW - marginX, y + l.height + 10f, boxPaint)
                        drawLayout(page.canvas, l, marginX + 7f, y + 5f); y += l.height + 16f
                    }
                    is PdfBlock.ExpHeader -> {
                        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.015f; color = dark; textSize = 9.3f }
                        val pRight = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.015f; color = slate; textSize = 8.6f }
                        val leftStr = SpannableStringBuilder().apply {
                            append(latexToUnicode(blk.role))
                            setSpan(StyleSpan(Typeface.BOLD), 0, blk.role.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            if (blk.company.isNotBlank()) append("  |  ${latexToUnicode(blk.company)}")
                        }
                        val lLeft = staticLayout(leftStr, p, (contentW * 0.72f).toInt())
                        val lRight = staticLayout(latexToUnicode(blk.period), pRight, (contentW * 0.27f).toInt(), Layout.Alignment.ALIGN_OPPOSITE)
                        val h = maxOf(lLeft.height, lRight.height)
                        nextPageIfNeeded(h + 8f)
                        drawLayout(page.canvas, lLeft, marginX, y)
                        drawLayout(page.canvas, lRight, marginX + contentW * 0.73f, y); y += h + 3f
                    }
                    is PdfBlock.Bullet -> {
                        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.015f; color = dark; textSize = 9.2f }
                        val span = SpannableStringBuilder("• ").apply {
                            if (blk.lead.isNotBlank()) {
                                val start = length; append(markdownBoldToSpan(latexToUnicode("${blk.lead.trimEnd(':', ' ')} : ")))
                                setSpan(StyleSpan(Typeface.BOLD), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            append(markdownBoldToSpan(latexToUnicode(blk.detail)))
                        }
                        val l = staticLayout(span, p, contentW - 10)
                        nextPageIfNeeded(l.height + 3f); drawLayout(page.canvas, l, marginX + 6f, y); y += l.height + 2.5f
                    }
                    is PdfBlock.Paragraph -> {
                        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { letterSpacing = 0.015f; color = dark; textSize = 9.5f }
                        val span = SpannableStringBuilder().apply {
                            if (blk.boldPrefix.isNotBlank()) {
                                append(blk.boldPrefix)
                                setSpan(StyleSpan(Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                            }
                            append(markdownBoldToSpan(latexToUnicode(blk.text)))
                        }
                        val l = staticLayout(span, p, contentW)
                        nextPageIfNeeded(l.height + 6f); drawLayout(page.canvas, l, marginX, y); y += l.height + 6f
                    }
                    is PdfBlock.Table -> {
                        val columnCount = maxOf(1, blk.headers.size, blk.rows.maxOfOrNull { it.size } ?: 0)
                        val columnWidth = contentW.toFloat() / columnCount
                        val cellTextWidth = (columnWidth - 10f).toInt().coerceAtLeast(32)
                        val bodyPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = dark; textSize = 8.1f }
                        val headerPaint = TextPaint(bodyPaint).apply {
                            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                            color = navy
                        }
                        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = slate
                            style = Paint.Style.STROKE
                            strokeWidth = 0.65f
                        }
                        val headerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.rgb(232, 238, 248)
                            style = Paint.Style.FILL
                        }
                        fun makeLayouts(cells: List<String>, paint: TextPaint): List<StaticLayout> =
                            (0 until columnCount).map { column ->
                                staticLayout(
                                    markdownBoldToSpan(latexToUnicode(cells.getOrNull(column).orEmpty())),
                                    paint,
                                    cellTextWidth
                                )
                            }
                        fun rowHeight(layouts: List<StaticLayout>): Float =
                            (layouts.maxOfOrNull { it.height } ?: 12).toFloat() + 8f
                        fun drawRow(layouts: List<StaticLayout>, isHeader: Boolean) {
                            val height = rowHeight(layouts)
                            for (column in 0 until columnCount) {
                                val left = marginX + column * columnWidth
                                val right = if (column == columnCount - 1) pageW - marginX else left + columnWidth
                                if (isHeader) page.canvas.drawRect(left, y, right, y + height, headerFill)
                                page.canvas.drawRect(left, y, right, y + height, borderPaint)
                                drawLayout(page.canvas, layouts[column], left + 5f, y + 4f)
                            }
                            y += height
                        }
                        val headerLayouts = makeLayouts(blk.headers, headerPaint)
                        val headerHeight = rowHeight(headerLayouts)
                        val firstRowHeight = blk.rows.firstOrNull()?.let { rowHeight(makeLayouts(it, bodyPaint)) } ?: 0f
                        nextPageIfNeeded(headerHeight + firstRowHeight)
                        drawRow(headerLayouts, true)
                        blk.rows.forEach { cells ->
                            val layouts = makeLayouts(cells, bodyPaint)
                            val neededHeight = rowHeight(layouts)
                            if (y + neededHeight > pageH - 34f) {
                                nextPageIfNeeded(neededHeight + headerHeight)
                                drawRow(headerLayouts, true)
                            }
                            drawRow(layouts, false)
                        }
                        y += 7f
                    }
                }
            }
            doc.finishPage(page)
            FileOutputStream(outputFile).use { doc.writeTo(it) }
        } finally { doc.close() }
        outputFile
    }

    suspend fun renderMarkdownToPdf(title: String, markdown: String, outputFile: File): File {
        val blocks = mutableListOf<PdfBlock>(
            PdfBlock.Header(title, "", "Document généré par LayaOmni", "EXPORT PDF", java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.FRENCH).format(java.util.Date()))
        )
        val lines = markdown.lines()
        var index = 0
        while (index < lines.size) {
            val line = lines[index].trim()
            if (line.isEmpty()) {
                index++
                continue
            }
            if (isMarkdownTableRow(line) && index + 1 < lines.size &&
                isMarkdownTableSeparator(lines[index + 1].trim())
            ) {
                val headers = parseMarkdownTableRow(line)
                index += 2
                val rows = mutableListOf<List<String>>()
                while (index < lines.size && isMarkdownTableRow(lines[index].trim()) &&
                    !isMarkdownTableSeparator(lines[index].trim())
                ) {
                    rows += parseMarkdownTableRow(lines[index].trim())
                    index++
                }
                blocks += PdfBlock.Table(headers, rows)
                continue
            }
            when {
                line.startsWith("# ") -> blocks += PdfBlock.Section(line.removePrefix("# ").trim())
                line.startsWith("## ") -> blocks += PdfBlock.Section(line.removePrefix("## ").trim())
                line.startsWith("### ") -> blocks += PdfBlock.Paragraph(line.removePrefix("### ").trim())
                line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") ->
                    blocks += PdfBlock.Bullet("", line.drop(2).trim())
                else -> blocks += PdfBlock.Paragraph(line)
            }
            index++
        }
        return renderBlocksToPdf(blocks, outputFile)
    }

    private fun isMarkdownTableRow(line: String): Boolean =
        line.startsWith("|") && line.endsWith("|") && line.count { it == '|' } >= 2

    private fun isMarkdownTableSeparator(line: String): Boolean =
        isMarkdownTableRow(line) && line.replace("|", "").replace(":", "").replace("-", "").isBlank()

    private fun parseMarkdownTableRow(line: String): List<String> =
        line.removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

    suspend fun extractTextFromPdfStream(
        stream: InputStream,
        maxChars: Int = Int.MAX_VALUE
    ): String = withContext(Dispatchers.IO) {
        require(maxChars >= 0) { "Budget PDF négatif." }
        val extracted = StringBuilder(minOf(maxChars, 16_384))
        val boundedWriter = object : Writer() {
            override fun write(buffer: CharArray, offset: Int, length: Int) {
                val remaining = (maxChars - extracted.length).coerceAtLeast(0)
                if (remaining > 0) extracted.append(buffer, offset, minOf(length, remaining))
            }
            override fun flush() = Unit
            override fun close() = Unit
        }
        PDDocument.load(stream).use { document ->
            PDFTextStripper().writeText(document, boundedWriter)
        }
        extracted.toString().replace(Regex("\n{3,}"), "\n\n").trim().take(maxChars)
    }

    private fun latexToUnicode(source: String): String {
        var result = source.replace("$", "")
        val replacements = linkedMapOf(
            "\\Delta" to "Δ", "\\delta" to "δ",
            "\\Nu" to "Ν", "\\nu" to "ν",
            "\\Alpha" to "Α", "\\alpha" to "α",
            "\\Beta" to "Β", "\\beta" to "β",
            "\\Gamma" to "Γ", "\\gamma" to "γ",
            "\\Theta" to "Θ", "\\theta" to "θ",
            "\\Lambda" to "Λ", "\\lambda" to "λ",
            "\\Pi" to "Π", "\\pi" to "π",
            "\\Sigma" to "Σ", "\\sigma" to "σ",
            "\\Omega" to "Ω", "\\omega" to "ω",
            "\\times" to "×", "\\cdot" to "·",
            "\\pm" to "±", "\\leq" to "≤",
            "\\geq" to "≥", "\\neq" to "≠",
            "\\approx" to "≈"
        )
        replacements.forEach { (latex, unicode) -> result = result.replace(latex, unicode) }
        result = Regex("\\\\(?:mathrm|text|mathbf)\\{([^}]*)\\}").replace(result, "$1")
        return result.replace(Regex("\\s+"), " ").trim()
    }

    private fun markdownBoldToSpan(s: String): CharSequence {
        val sb = SpannableStringBuilder(); var idx = 0
        for (m in Regex("""\*\*(.+?)\*\*""").findAll(s)) {
            sb.append(s.substring(idx, m.range.first))
            val start = sb.length; sb.append(m.groupValues[1])
            sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            idx = m.range.last + 1
        }
        if (idx < s.length) sb.append(s.substring(idx))
        return sb
    }

    private fun staticLayout(text: CharSequence, paint: TextPaint, width: Int, align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(40)).setAlignment(align).setLineSpacing(1.5f, 1.12f).build()

    private fun drawLayout(canvas: android.graphics.Canvas, layout: StaticLayout, x: Float, y: Float) {
        canvas.withTranslation(x, y) { layout.draw(this) }
    }
}
