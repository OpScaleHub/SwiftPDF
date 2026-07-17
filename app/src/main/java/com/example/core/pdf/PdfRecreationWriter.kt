package com.example.core.pdf

import com.example.core.ai.TranslatedPage
import com.example.core.common.DiagnosticLogger
import com.itextpdf.text.Document
import com.itextpdf.text.Paragraph
import com.itextpdf.text.pdf.BaseFont
import com.itextpdf.text.pdf.PdfWriter
import com.itextpdf.text.Font
import java.io.File
import java.io.FileOutputStream

object PdfRecreationWriter {
    private const val TAG = "PdfRecreationWriter"

    fun write(destFile: File, translatedPages: List<TranslatedPage>) {
        val document = Document()
        try {
            PdfWriter.getInstance(document, FileOutputStream(destFile))
            document.open()

            // Try to load a unicode font from system fonts to support non-Latin scripts, falling back to Helvetica
            val baseFont = try {
                val fontPaths = listOf(
                    "/system/fonts/NotoSans-Regular.ttf",
                    "/system/fonts/DroidSansFallback.ttf",
                    "/system/fonts/Roboto-Regular.ttf",
                    "/system/fonts/DroidSans.ttf"
                )
                var loadedFont: BaseFont? = null
                for (path in fontPaths) {
                    if (File(path).exists()) {
                        try {
                            loadedFont = BaseFont.createFont(path, BaseFont.IDENTITY_H, BaseFont.EMBEDDED)
                            DiagnosticLogger.i(TAG, "Successfully loaded system unicode font: $path")
                            break
                        } catch (e: Exception) {
                            // Try next path
                        }
                    }
                }
                loadedFont ?: BaseFont.createFont(BaseFont.HELVETICA, BaseFont.CP1252, BaseFont.NOT_EMBEDDED)
            } catch (e: Exception) {
                DiagnosticLogger.w(TAG, "Failed to load unicode fonts. Falling back to Helvetica: ${e.message}")
                BaseFont.createFont(BaseFont.HELVETICA, BaseFont.CP1252, BaseFont.NOT_EMBEDDED)
            }

            val font = Font(baseFont, 11f)

            for ((index, page) in translatedPages.sortedBy { it.pageNumber }.withIndex()) {
                if (index > 0) {
                    document.newPage()
                }
                
                // Add a small decorative page marker
                val headerFont = Font(baseFont, 8f, Font.ITALIC, com.itextpdf.text.BaseColor.LIGHT_GRAY)
                val header = Paragraph("Translated Page ${page.pageNumber}\n\n", headerFont)
                document.add(header)

                val paragraph = Paragraph(page.translatedText, font)
                document.add(paragraph)
            }
        } finally {
            try {
                document.close()
            } catch (e: Exception) {
                DiagnosticLogger.e(TAG, "Error closing document: ", e)
            }
        }
    }
}
