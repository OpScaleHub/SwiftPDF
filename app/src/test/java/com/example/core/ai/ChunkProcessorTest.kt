package com.example.core.ai

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// Plain JUnit (no Robolectric): DiagnosticLogger's android.util.Log calls no-op under
// testOptions.unitTests.returnDefaultValues, so no Android runtime/sandbox is needed here.
class ChunkProcessorTest {

    // --- dynamicChunkSize boundary table ---
    // Table (StudyViewModel.kt originally): <=5->1, <=15->3, <=30->5, <=60->8, else->12.
    // The meaningful boundaries are on both sides of each "<=" cutoff.

    @Test
    fun `chunk size table boundaries`() {
        assertEquals(1, dynamicChunkSize(5))
        assertEquals(3, dynamicChunkSize(6))
        assertEquals(3, dynamicChunkSize(15))
        assertEquals(5, dynamicChunkSize(16))
        assertEquals(5, dynamicChunkSize(30))
        assertEquals(8, dynamicChunkSize(31))
        assertEquals(8, dynamicChunkSize(60))
        assertEquals(12, dynamicChunkSize(61))
    }

    // --- happy path ---

    @Test
    fun `first attempt success returns without retry`() = runTest {
        var callCount = 0
        val result = processChunkRecursive(
            pages = listOf("Page one text."),
            chunkIdStr = "1 of 1",
            callApi = { pages, _ -> callCount++; pages.joinToString("|") },
            mergeResults = { left, right -> "$left+$right" }
        )
        assertEquals("Page one text.", result)
        assertEquals(1, callCount)
    }

    // --- fatal errors abort immediately, no retry ---

    @Test
    fun `fatal error aborts without retrying`() = runTest {
        var callCount = 0
        try {
            processChunkRecursive<String>(
                pages = listOf("some text"),
                chunkIdStr = "1 of 1",
                callApi = { _, _ -> callCount++; throw Exception("401: invalid API key") },
                mergeResults = { left, right -> "$left$right" }
            )
            org.junit.Assert.fail("expected an exception")
        } catch (e: Exception) {
            // expected
        }
        assertEquals("fatal error must not be retried", 1, callCount)
    }

    // --- transient/rate-limit errors retry up to maxAttempts with backoff, then propagate ---

    @Test
    fun `transient error retries up to maxAttempts then throws`() = runTest {
        var callCount = 0
        try {
            processChunkRecursive<String>(
                pages = listOf("some text"),
                chunkIdStr = "1 of 1",
                maxAttempts = 3,
                callApi = { _, _ -> callCount++; throw Exception("503 Service Unavailable") },
                mergeResults = { left, right -> "$left$right" }
            )
            org.junit.Assert.fail("expected an exception")
        } catch (e: Exception) {
            // expected after exhausting retries
        }
        assertEquals(3, callCount)
    }

    @Test
    fun `succeeds after a transient failure on a later attempt`() = runTest {
        var callCount = 0
        val result = processChunkRecursive(
            pages = listOf("some text"),
            chunkIdStr = "1 of 1",
            maxAttempts = 3,
            callApi = { pages, _ ->
                callCount++
                if (callCount < 2) throw Exception("503 Service Unavailable") else pages.joinToString()
            },
            mergeResults = { left, right -> "$left$right" }
        )
        assertEquals("some text", result)
        assertEquals(2, callCount)
    }

    // --- payload-too-large subdivision: multi-page chunk splits into halves ---

    @Test
    fun `payload too large subdivides a multi-page chunk into halves and merges in order`() = runTest {
        val seenChunkIds = mutableListOf<String>()
        val result = processChunkRecursive(
            pages = listOf("PAGE-A", "PAGE-B", "PAGE-C", "PAGE-D"),
            chunkIdStr = "1 of 1",
            callApi = { pages, chunkIdStr ->
                seenChunkIds.add(chunkIdStr)
                if (pages.size > 1) throw Exception("413 payload too large") else pages.first()
            },
            mergeResults = { left, right -> "$left,$right" }
        )
        // Order must be preserved: left half's pages before right half's pages.
        assertEquals("PAGE-A,PAGE-B,PAGE-C,PAGE-D", result)
        assertTrue(seenChunkIds.contains("1 of 1-A"))
        assertTrue(seenChunkIds.contains("1 of 1-B"))
    }

    // --- payload-too-large on a single page with multiple paragraphs subdivides by paragraph ---

    @Test
    fun `payload too large on a single multi-paragraph page subdivides by paragraph`() = runTest {
        val seenChunkIds = mutableListOf<String>()
        val singlePage = "First paragraph of the page.\n\nSecond paragraph of the page."
        val result = processChunkRecursive(
            pages = listOf(singlePage),
            chunkIdStr = "2 of 2",
            callApi = { pages, chunkIdStr ->
                seenChunkIds.add(chunkIdStr)
                val text = pages.first()
                if (text.split("\n\n").filter { it.isNotBlank() }.size > 1) throw Exception("too large") else text
            },
            mergeResults = { left, right -> "$left|$right" }
        )
        assertEquals("First paragraph of the page.|Second paragraph of the page.", result)
        assertTrue(seenChunkIds.contains("2 of 2-Pt1"))
        assertTrue(seenChunkIds.contains("2 of 2-Pt2"))
    }

    // --- termination: a single paragraph that's still too large throws rather than recursing forever ---

    @Test
    fun `single paragraph still too large throws instead of infinitely recursing`() = runTest {
        var callCount = 0
        try {
            processChunkRecursive<String>(
                pages = listOf("One single dense paragraph with no double-newline to split on."),
                chunkIdStr = "1 of 1",
                callApi = { _, _ -> callCount++; throw Exception("413 payload too large") },
                mergeResults = { left, right -> "$left$right" }
            )
            org.junit.Assert.fail("expected a terminal exception")
        } catch (e: Exception) {
            assertTrue(e.message.orEmpty().contains("too large for model limits"))
        }
        // Must not retry a payload-too-large error (it triggers subdivision, not retry) and must
        // not recurse further once there's nothing left to subdivide.
        assertEquals(1, callCount)
    }

    // --- out-of-arrival-order chunk completion still merges into original page order ---

    @Test
    fun `merge order matches source order even when the right half resolves faster`() = runTest {
        val result = processChunkRecursive(
            pages = listOf("SLOW", "FAST"),
            chunkIdStr = "1 of 1",
            callApi = { pages, _ ->
                if (pages.size > 1) throw Exception("too large")
                val page = pages.first()
                if (page == "SLOW") kotlinx.coroutines.delay(100) else kotlinx.coroutines.delay(1)
                page
            },
            mergeResults = { left, right -> "$left-$right" }
        )
        assertEquals("SLOW-FAST", result)
    }
}
