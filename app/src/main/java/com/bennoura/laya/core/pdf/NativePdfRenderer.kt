package com.bennoura.laya.core.pdf

import android.content.Context
import android.graphics.pdf.PdfDocument
import android.os.Handler
import android.os.Looper
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class NativePdfRenderer(context: Context) {
    private val appContext = context.applicationContext

    suspend fun renderHtmlToA4Pdf(html: String, outputFile: File): File = withContext(Dispatchers.Main) {
        outputFile.parentFile?.mkdirs()
        WebView.enableSlowWholeDocumentDraw()
        val webView = WebView(appContext).apply {
            settings.javaScriptEnabled = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            settings.loadsImagesAutomatically = false
        }

        try {
            val widthPx = 794
            val pageHeightPx = 1123
            webView.measure(
                android.view.View.MeasureSpec.makeMeasureSpec(widthPx, android.view.View.MeasureSpec.EXACTLY),
                android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
            )

            suspendCancellableCoroutine { cont ->
                webView.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, url: String) {
                        Handler(Looper.getMainLooper()).postDelayed({
                            runCatching {
                                view.measure(
                                    android.view.View.MeasureSpec.makeMeasureSpec(widthPx, android.view.View.MeasureSpec.EXACTLY),
                                    android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED)
                                )
                                val contentH = view.measuredHeight.coerceAtLeast(pageHeightPx)
                                view.layout(0, 0, widthPx, contentH)

                                val pdf = PdfDocument()
                                val scale = 595f / widthPx.toFloat()
                                val totalPages = ((contentH - 1) / pageHeightPx) + 1
                                try {
                                    for (pageIdx in 0 until totalPages) {
                                        val info = PdfDocument.PageInfo.Builder(595, 842, pageIdx + 1).create()
                                        val page = pdf.startPage(info)
                                        page.canvas.save()
                                        page.canvas.scale(scale, scale)
                                        page.canvas.translate(0f, -(pageIdx * pageHeightPx).toFloat())
                                        view.draw(page.canvas)
                                        page.canvas.restore()
                                        pdf.finishPage(page)
                                    }
                                    FileOutputStream(outputFile).use { out -> pdf.writeTo(out) }
                                } finally {
                                    pdf.close()
                                }
                                outputFile
                            }.onSuccess {
                                if (cont.isActive) cont.resume(it)
                            }.onFailure {
                                if (cont.isActive) cont.resumeWithException(it)
                            }
                        }, 140L)
                    }
                }
                webView.loadDataWithBaseURL(null, html, "text/html", "UTF-8", null)
            }
        } finally {
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.clearHistory()
            webView.removeAllViews()
            webView.destroy()
        }
    }

    suspend fun extractTextFromPdfStream(stream: InputStream): String = withContext(Dispatchers.IO) {
        PDDocument.load(stream).use { doc ->
            PDFTextStripper().getText(doc)
        }.replace(Regex("\n{3,}"), "\n\n").trim()
    }
}
