package com.example.core.pdf

import com.itextpdf.text.Document
import com.itextpdf.text.Paragraph
import com.itextpdf.text.pdf.PdfWriter
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private class FakePdfPageSource(
    private val pageTexts: Map<Int, String>,
    override val totalPages: Int,
    private val throwOnPage: Set<Int> = emptySet(),
    private val onClose: () -> Unit = {}
) : PdfPageSource {
    var closed = false
        private set

    override fun getPageText(pageNumber: Int): String? {
        if (pageNumber in throwOnPage) throw RuntimeException("corrupt page $pageNumber")
        return pageTexts[pageNumber]
    }

    override fun close() {
        closed = true
        onClose()
    }
}

private class ThrowingOnOpenSource : PdfPageSource {
    override val totalPages: Int get() = throw RuntimeException("cannot determine page count: corrupt file")
    override fun getPageText(pageNumber: Int): String? = null
    override fun close() {
        closeCalled = true
    }
    var closeCalled = false
}

// Plain JUnit (no Robolectric): DiagnosticLogger's android.util.Log calls no-op under
// testOptions.unitTests.returnDefaultValues, so no Android runtime/sandbox is needed here.
class PdfTextExtractorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun buildPdf(file: File, pageTexts: List<String>) {
        val document = Document()
        PdfWriter.getInstance(document, FileOutputStream(file))
        document.open()
        pageTexts.forEachIndexed { index, text ->
            if (index > 0) document.newPage()
            document.add(Paragraph(text))
        }
        document.close()
    }

    // --- real iText round-trip: ordering + multi-page content ---

    @Test
    fun `extracts pages in order from a real multi-page PDF`() = runTest {
        val file = tempFolder.newFile("multi-page.pdf")
        buildPdf(
            file,
            listOf(
                "This is the first page of a realistic test document with enough content.",
                "This is the second page, continuing the same realistic test document.",
                "This is the third and final page, wrapping up the test document nicely."
            )
        )

        val progress = PdfTextExtractor().extract(file).toList()
        val done = progress.last() as PdfExtractionProgress.Done
        val document = done.document as ExtractedDocument.TextPages

        assertEquals(3, document.pages.size)
        assertEquals(listOf(1, 2, 3), document.pages.map { it.pageNumber })
        assertTrue(document.pages[0].text.contains("first page"))
        assertTrue(document.pages[1].text.contains("second page"))
        assertTrue(document.pages[2].text.contains("third and final page"))
    }

    // --- per-page failure isolation: one corrupt page doesn't abort the document ---

    @Test
    fun `a single corrupt page is skipped while others still extract`() = runTest {
        val source = FakePdfPageSource(
            pageTexts = mapOf(
                1 to "Good page one text, with enough realistic prose to clear the scanned-PDF fallback threshold on its own.",
                3 to "Good page three text, likewise long enough that this document is unambiguously a real text-bearing PDF."
            ),
            totalPages = 3,
            throwOnPage = setOf(2)
        )
        val extractor = PdfTextExtractor(openSource = { source })
        val file = tempFolder.newFile("dummy.pdf").apply { writeBytes(ByteArray(200) { 1 }) }

        val progress = extractor.extract(file).toList()
        val done = progress.last() as PdfExtractionProgress.Done
        val document = done.document as ExtractedDocument.TextPages

        assertEquals(listOf(1, 3), document.pages.map { it.pageNumber })
        assertTrue(source.closed)
    }

    // --- reader/source is always closed, even on total extraction failure ---

    @Test
    fun `source is closed even when page count cannot be determined`() = runTest {
        val source = ThrowingOnOpenSource()
        val extractor = PdfTextExtractor(openSource = { source })
        val file = tempFolder.newFile("dummy2.pdf").apply { writeBytes(ByteArray(50) { 2 }) }

        val progress = extractor.extract(file).toList()
        val done = progress.last() as PdfExtractionProgress.Done

        assertTrue(source.closeCalled)
        // Zero pages extracted -> falls through to the scanned-PDF fallback rather than aborting.
        assertTrue(done.document is ExtractedDocument.ScannedFallback)
    }

    // --- scanned-fallback threshold: strict ">" means exactly 100 chars still falls to scanned ---

    private fun pagesOfTotalLength(totalLength: Int): FakePdfPageSource {
        val base = "The quarterly report highlights steady growth across every division. "
        val text = buildString {
            while (length < totalLength) append(base)
        }.substring(0, totalLength)
        return FakePdfPageSource(pageTexts = mapOf(1 to text), totalPages = 1)
    }

    @Test
    fun `exactly 100 characters still falls to scanned fallback (strict greater-than)`() = runTest {
        val extractor = PdfTextExtractor(openSource = { pagesOfTotalLength(100) })
        val file = tempFolder.newFile("boundary100.pdf").apply { writeBytes(ByteArray(10) { 3 }) }

        val done = extractor.extract(file).toList().last() as PdfExtractionProgress.Done
        assertTrue(done.document is ExtractedDocument.ScannedFallback)
    }

    @Test
    fun `99 characters falls to scanned fallback`() = runTest {
        val extractor = PdfTextExtractor(openSource = { pagesOfTotalLength(99) })
        val file = tempFolder.newFile("boundary99.pdf").apply { writeBytes(ByteArray(10) { 3 }) }

        val done = extractor.extract(file).toList().last() as PdfExtractionProgress.Done
        assertTrue(done.document is ExtractedDocument.ScannedFallback)
    }

    @Test
    fun `101 characters is treated as real text pages`() = runTest {
        val extractor = PdfTextExtractor(openSource = { pagesOfTotalLength(101) })
        val file = tempFolder.newFile("boundary101.pdf").apply { writeBytes(ByteArray(10) { 3 }) }

        val done = extractor.extract(file).toList().last() as PdfExtractionProgress.Done
        assertTrue(done.document is ExtractedDocument.TextPages)
    }
}
