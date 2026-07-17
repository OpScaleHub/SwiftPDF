package com.example.core.pdf

import com.example.core.common.DiagnosticLogger
import com.itextpdf.text.pdf.PdfReader
import com.itextpdf.text.pdf.parser.PdfTextExtractor as ITextExtractor
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

private const val TAG = "PdfTextExtractor"

/** Thin seam over the underlying PDF library so [PdfTextExtractor]'s resilience logic (per-page
 * failure isolation, guaranteed close) is testable without a real PDF library dependency. */
interface PdfPageSource {
    val totalPages: Int
    fun getPageText(pageNumber: Int): String?
    fun close()
}

private class ITextPdfPageSource(path: String) : PdfPageSource {
    private val reader = PdfReader(path)
    override val totalPages: Int get() = reader.numberOfPages
    override fun getPageText(pageNumber: Int): String? = ITextExtractor.getTextFromPage(reader, pageNumber)
    override fun close() = reader.close()
}

/**
 * Extracts text from a PDF file page-by-page, isolating failures to a single page so one
 * corrupt/unparseable page doesn't abort the whole document. Falls back to raw bytes
 * ([ExtractedDocument.ScannedFallback]) when almost no text is extractable (a scanned/image-only
 * PDF), matching the original heuristic: a strict ">" comparison against [SCANNED_FALLBACK_THRESHOLD_CHARS]
 * (100 exactly still counts as scanned).
 */
class PdfTextExtractor(
    private val openSource: (File) -> PdfPageSource = { file -> ITextPdfPageSource(file.absolutePath) }
) {

    fun extract(file: File): Flow<PdfExtractionProgress> = flow {
        val pages = mutableListOf<PdfPage>()
        try {
            val source = openSource(file)
            try {
                val totalPages = source.totalPages
                for (p in 1..totalPages) {
                    emit(PdfExtractionProgress.ExtractingPage(p, totalPages))
                    try {
                        val pageTxt = source.getPageText(p) ?: ""
                        if (pageTxt.trim().isNotEmpty()) {
                            pages.add(PdfPage(p, pageTxt))
                        }
                    } catch (pageEx: Exception) {
                        DiagnosticLogger.e(TAG, "Failed to extract page $p: ", pageEx)
                        // Per-page isolation: log and continue, do not abort the whole document.
                    }
                }
            } finally {
                // Guaranteed close even if something in the loop throws past the per-page catch,
                // fixing a leak in the original code where reader.close() could be skipped.
                source.close()
            }
        } catch (e: Exception) {
            // Total extraction failure (e.g. the source can't even report a page count on a
            // corrupt file) is swallowed, not propagated: falling through with zero pages routes
            // to the scanned-PDF fallback below, so a file the text layer can't parse still gets
            // a shot at Gemini's multimodal endpoint instead of failing the whole import outright.
            DiagnosticLogger.e(TAG, "PDF extraction failed: ", e)
        }

        val totalLength = pages.sumOf { it.text.length }
        val document = if (totalLength > SCANNED_FALLBACK_THRESHOLD_CHARS) {
            ExtractedDocument.TextPages(pages)
        } else {
            val bytes = file.readBytes()
            if (bytes.isEmpty()) {
                throw Exception("The selected PDF is empty or could not be read.")
            }
            ExtractedDocument.ScannedFallback(bytes, "application/pdf")
        }
        emit(PdfExtractionProgress.Done(document))
    }.flowOn(Dispatchers.IO)

    companion object {
        const val SCANNED_FALLBACK_THRESHOLD_CHARS = 100
    }
}
