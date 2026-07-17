package com.example.core.ai

import com.example.core.common.DiagnosticLogger
import kotlinx.coroutines.delay

private const val TAG = "ChunkProcessor"

/**
 * Generic, resilient chunk-by-chunk API caller. Extracted from the flashcard-import pipeline's
 * `processPagesChunkRecursive`, decoupled from its flashcard-specific output type: callers supply
 * [callApi] (how to turn a list of page/paragraph texts into a result [T]) and [mergeResults] (how
 * to combine two partial results produced by subdividing a chunk).
 *
 * Behavior preserved verbatim from the original:
 * - Retries up to [maxAttempts] times with classified backoff (rate-limit: 10s*2^(attempt-1),
 *   transient: 5s*attempt, other: 2s*attempt; server-recommended delay honored when present).
 * - Fatal errors (401/403/invalid key) abort immediately, no retry.
 * - Payload-too-large errors trigger recursive subdivision instead of retrying: a multi-page chunk
 *   is split in half; a single page with multiple paragraphs is split by paragraph; a single page
 *   with a single paragraph that's still too large throws, terminating the recursion.
 */
suspend fun <T> processChunkRecursive(
    pages: List<String>,
    chunkIdStr: String,
    maxAttempts: Int = 3,
    onStatus: suspend (String) -> Unit = {},
    callApi: suspend (pages: List<String>, chunkIdStr: String) -> T,
    mergeResults: (left: T, right: T) -> T
): T {
    var attempts = 0
    var lastException: Exception? = null
    var shouldSubdivide = false

    while (attempts < maxAttempts) {
        attempts++

        val progressMessage = if (attempts > 1) {
            "Processing chunk $chunkIdStr (${pages.size} pgs)... Attempt $attempts/$maxAttempts..."
        } else {
            "Processing chunk $chunkIdStr (${pages.size} pgs)..."
        }
        onStatus(progressMessage)

        try {
            return callApi(pages, chunkIdStr)
        } catch (chunkEx: Exception) {
            lastException = chunkEx
            val errorDetails = ApiErrorClassifier.getHttpErrorBody(chunkEx)
            if (errorDetails != null) {
                DiagnosticLogger.e(TAG, "HTTP error on chunk $chunkIdStr (Attempt $attempts/$maxAttempts): $errorDetails")
            } else {
                DiagnosticLogger.e(TAG, "Error processing chunk $chunkIdStr (Attempt $attempts/$maxAttempts): ", chunkEx)
            }

            if (ApiErrorClassifier.isFatalApiError(chunkEx)) {
                throw Exception(errorDetails ?: chunkEx.message)
            }

            // If the error indicates payload too large, set shouldSubdivide to true and break
            if (ApiErrorClassifier.isPayloadTooLargeError(chunkEx)) {
                if (pages.size > 1 || (pages.size == 1 && pages.first().split("\n\n").filter { it.isNotBlank() }.size > 1)) {
                    DiagnosticLogger.i(TAG, "Payload too large error detected on chunk $chunkIdStr. Breaking to subdivide chunk.")
                    shouldSubdivide = true
                    break
                } else {
                    throw Exception("Content on single page is too large for model limits.")
                }
            }

            if (attempts < maxAttempts) {
                val isRateLimit = ApiErrorClassifier.isRateLimitError(chunkEx)
                val isTransient = ApiErrorClassifier.isTransientServerError(chunkEx)

                val backoffDelay = when {
                    isRateLimit -> {
                        val recommended = ApiErrorClassifier.getRecommendedRetryDelayMs(chunkEx)
                        (recommended ?: (10000L * (1 shl (attempts - 1)))) + 1000L
                    }
                    isTransient -> {
                        val recommended = ApiErrorClassifier.getRecommendedRetryDelayMs(chunkEx)
                        (recommended ?: (5000L * attempts)) + 1000L
                    }
                    else -> 2000L * attempts
                }

                val statusMessage = when {
                    isRateLimit -> "Rate limit hit on chunk $chunkIdStr. Backing off ${backoffDelay / 1000}s (Attempt $attempts/$maxAttempts)..."
                    isTransient -> "Server busy on chunk $chunkIdStr. Retrying in ${backoffDelay / 1000}s (Attempt $attempts/$maxAttempts)..."
                    else -> {
                        val errMsg = if (errorDetails != null && errorDetails.length < 150) errorDetails else chunkEx.localizedMessage
                        "Error on chunk $chunkIdStr: $errMsg. Retrying in ${backoffDelay / 1000}s (Attempt $attempts/$maxAttempts)..."
                    }
                }
                onStatus(statusMessage)
                delay(backoffDelay)
            }
        }
    }

    // If we reached here, processing failed or payload was too large.
    // We ONLY subdivide if shouldSubdivide was set to true (signifying payload size issues)
    if (shouldSubdivide) {
        if (pages.size > 1) {
            DiagnosticLogger.i(TAG, "Chunk $chunkIdStr payload too large. Subdividing list of ${pages.size} pages.")
            val mid = pages.size / 2
            val left = pages.subList(0, mid)
            val right = pages.subList(mid, pages.size)

            onStatus("Payload too complex. Splitting into smaller sections...")
            delay(1000)

            val leftResult = processChunkRecursive(left, "$chunkIdStr-A", maxAttempts, onStatus, callApi, mergeResults)
            val rightResult = processChunkRecursive(right, "$chunkIdStr-B", maxAttempts, onStatus, callApi, mergeResults)
            return mergeResults(leftResult, rightResult)
        } else {
            // It's a single page. If we have multiple paragraphs, we can try splitting the text in half.
            val singlePageText = pages.first()
            val paragraphs = singlePageText.split("\n\n").filter { it.isNotBlank() }
            if (paragraphs.size > 1) {
                DiagnosticLogger.i(TAG, "Single page chunk $chunkIdStr payload too large. Splitting text into two blocks.")
                val mid = paragraphs.size / 2
                val leftText = paragraphs.subList(0, mid).joinToString("\n\n")
                val rightText = paragraphs.subList(mid, paragraphs.size).joinToString("\n\n")

                onStatus("Page density too high. Splitting text blocks...")
                delay(1000)

                val leftResult = processChunkRecursive(listOf(leftText), "$chunkIdStr-Pt1", maxAttempts, onStatus, callApi, mergeResults)
                val rightResult = processChunkRecursive(listOf(rightText), "$chunkIdStr-Pt2", maxAttempts, onStatus, callApi, mergeResults)
                return mergeResults(leftResult, rightResult)
            }
        }
    }

    // If it can't be split further or shouldn't be split (e.g. rate limit / transient errors), we propagate the last exception
    val errorDetails = lastException?.let { ApiErrorClassifier.getHttpErrorBody(it) }
    val displayMsg = if (errorDetails != null) {
        "API Error: $errorDetails"
    } else {
        lastException?.localizedMessage ?: "Chunk $chunkIdStr failed all attempts."
    }
    throw Exception(displayMsg)
}

/** Page counts scale the LLM request chunk size to keep the number of requests optimal and avoid rate-limits. */
fun dynamicChunkSize(pageCount: Int): Int = when {
    pageCount <= 5 -> 1
    pageCount <= 15 -> 3
    pageCount <= 30 -> 5
    pageCount <= 60 -> 8
    else -> 12
}
