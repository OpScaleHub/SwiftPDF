package com.example.core.pdf

import android.content.Context
import android.net.Uri
import com.example.core.common.DiagnosticLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

private const val TAG = "PdfRepository"

/**
 * Facade over [UriCacheFileHelper] + [PdfTextExtractor]: copies a picked Uri to a stable cache
 * file, extracts its text page-by-page, and always deletes the temp file afterward regardless of
 * success/failure (mirroring the original import flow's cleanup guarantee).
 */
class PdfRepository(
    private val extractor: PdfTextExtractor = PdfTextExtractor()
) {
    fun extractText(context: Context, uri: Uri): Flow<PdfExtractionProgress> = flow {
        val tempFile = UriCacheFileHelper.copyUriToCacheFile(context, uri)
            ?: throw Exception("Could not clone file to local cache for background processing.")
        try {
            extractor.extract(tempFile).collect { progress -> emit(progress) }
        } finally {
            try {
                if (tempFile.exists()) {
                    val deleted = tempFile.delete()
                    DiagnosticLogger.d(TAG, "Cleaned up temporary import file: ${tempFile.name} (success: $deleted)")
                }
            } catch (ex: Exception) {
                DiagnosticLogger.e(TAG, "Failed to delete temporary import file: ", ex)
            }
        }
    }
}
