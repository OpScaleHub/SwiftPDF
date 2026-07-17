package com.example.core.pdf

data class PdfPage(val pageNumber: Int, val text: String)

sealed interface ExtractedDocument {
    data class TextPages(val pages: List<PdfPage>) : ExtractedDocument
    data class ScannedFallback(val rawBytes: ByteArray, val mimeType: String) : ExtractedDocument
}

sealed interface PdfExtractionProgress {
    data class ExtractingPage(val page: Int, val totalPages: Int) : PdfExtractionProgress
    data class Done(val document: ExtractedDocument) : PdfExtractionProgress
}
