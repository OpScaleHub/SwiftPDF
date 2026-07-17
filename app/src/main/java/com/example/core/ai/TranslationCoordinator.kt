package com.example.core.ai

import com.example.core.pdf.PdfPage
import com.example.core.common.DiagnosticLogger

class TranslationCoordinator(
    private val nanoProvider: NanoTranslationProvider,
    private val cloudProvider: CloudTranslationProvider
) {
    suspend fun translateDocument(
        pages: List<PdfPage>,
        sourceLanguage: String,
        targetLanguage: String,
        onStatus: suspend (String) -> Unit
    ): List<TranslatedPage> {
        val totalPages = pages.size
        val results = arrayOfNulls<TranslatedPage>(totalPages)

        // Group pages into chunks
        val chunkSize = dynamicChunkSize(totalPages)
        val chunks = pages.chunked(chunkSize)

        for ((index, chunk) in chunks.withIndex()) {
            val chunkId = "chunk-${index + 1}"
            val chunkPageNumbers = chunk.map { it.pageNumber }
            
            var chunkResult: List<TranslatedPage>? = null
            
            // Try Gemini Nano first if available
            if (nanoProvider.isAvailable()) {
                try {
                    onStatus("Translating pages $chunkPageNumbers with on-device Gemini Nano...")
                    chunkResult = nanoProvider.translateChunk(
                        pages = chunk,
                        chunkId = chunkId,
                        sourceLanguage = sourceLanguage,
                        targetLanguage = targetLanguage,
                        onProgress = { msg ->
                            // Local progress update
                        }
                    )
                } catch (e: Exception) {
                    DiagnosticLogger.w("TranslationCoordinator", "Gemini Nano failed for chunk $chunkId: ${e.message}. Falling back to Cloud Gemini...")
                }
            }

            // Fall back to Cloud if Nano is not available or failed
            if (chunkResult == null) {
                onStatus("Translating pages $chunkPageNumbers with Cloud Gemini...")
                val pageTexts = chunk.map { "[[PAGE ${it.pageNumber}]]\n${it.text}\n[[/PAGE ${it.pageNumber}]]" }
                
                chunkResult = processChunkRecursive(
                    pages = pageTexts,
                    chunkIdStr = chunkId,
                    onStatus = { msg -> onStatus(msg) },
                    callApi = { subChunkPageTexts, subChunkId ->
                        val subChunkPages = subChunkPageTexts.map { textBlock ->
                            val pgNum = extractPageNumberFromBlock(textBlock)
                            val cleanText = textBlock
                                .substringAfter("]]\n")
                                .substringBefore("\n[[/PAGE")
                            PdfPage(pgNum, cleanText)
                        }
                        cloudProvider.translateChunk(
                            pages = subChunkPages,
                            chunkId = subChunkId,
                            sourceLanguage = sourceLanguage,
                            targetLanguage = targetLanguage,
                            onProgress = {}
                        )
                    },
                    mergeResults = { left, right -> left + right }
                )
            }

            // Put into correct index
            for (translatedPage in chunkResult) {
                val arrayIndex = translatedPage.pageNumber - 1
                if (arrayIndex in 0 until totalPages) {
                    results[arrayIndex] = translatedPage
                }
            }
        }

        return results.filterNotNull()
    }

    private fun extractPageNumberFromBlock(block: String): Int {
        val startTag = "[[PAGE "
        if (block.contains(startTag)) {
            val startIdx = block.indexOf(startTag) + startTag.length
            val endIdx = block.indexOf("]]", startIdx)
            if (endIdx != -1) {
                return block.substring(startIdx, endIdx).toIntOrNull() ?: 1
            }
        }
        return 1
    }
}
