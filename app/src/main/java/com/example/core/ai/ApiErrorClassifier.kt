package com.example.core.ai

import retrofit2.HttpException

/**
 * Classifies Gemini API call failures so callers can decide whether to abort, retry with
 * backoff, or subdivide the request payload. Extracted from StudyViewModel's inline flashcard
 * import logic, where these five functions previously had no test coverage despite encoding
 * all of the app's retry/backoff/subdivision behavior.
 */
object ApiErrorClassifier {

    fun getHttpErrorBody(throwable: Throwable): String? {
        if (throwable is HttpException) {
            return try {
                throwable.response()?.errorBody()?.string()
            } catch (ex: Exception) {
                null
            }
        }
        return null
    }

    fun isFatalApiError(throwable: Throwable): Boolean {
        if (throwable is HttpException) {
            val code = throwable.code()
            if (code == 401 || code == 403) {
                return true
            }
            if (code == 400) {
                // If it is NOT a payload/size issue, HTTP 400 is fatal (e.g., malformed request structure)
                if (!isPayloadTooLargeError(throwable)) {
                    return true
                }
            }
        }
        val msg = throwable.message.orEmpty()
        if (msg.contains("API key", ignoreCase = true) ||
            msg.contains("API_KEY", ignoreCase = true) ||
            msg.contains("invalid key", ignoreCase = true) ||
            msg.contains("unauthorized", ignoreCase = true)) {
            return true
        }
        return false
    }

    fun isPayloadTooLargeError(throwable: Throwable): Boolean {
        if (throwable is HttpException) {
            if (throwable.code() == 413) {
                return true
            }
        }
        val errorBodyText = getHttpErrorBody(throwable).orEmpty()
        val msg = throwable.message.orEmpty() + " " + errorBodyText
        return msg.contains("413") ||
               msg.contains("too large", ignoreCase = true) ||
               msg.contains("limit exceeded", ignoreCase = true) ||
               msg.contains("payload", ignoreCase = true) ||
               msg.contains("context_window_exceeded", ignoreCase = true)
    }

    fun isRateLimitError(throwable: Throwable): Boolean {
        if (throwable is HttpException) {
            if (throwable.code() == 429) {
                return true
            }
        }
        val errorBodyText = getHttpErrorBody(throwable).orEmpty()
        val msg = throwable.message.orEmpty() + " " + errorBodyText
        return msg.contains("429") ||
               msg.contains("quota", ignoreCase = true) ||
               msg.contains("rate limit", ignoreCase = true) ||
               msg.contains("exhausted", ignoreCase = true)
    }

    fun isTransientServerError(throwable: Throwable): Boolean {
        if (throwable is java.net.SocketTimeoutException || throwable is java.io.InterruptedIOException || throwable.message?.contains("timeout", ignoreCase = true) == true) {
            return true
        }
        if (throwable is HttpException) {
            val code = throwable.code()
            if (code == 503 || code == 504 || code == 502 || code == 500) {
                return true
            }
        }
        val errorBodyText = getHttpErrorBody(throwable).orEmpty()
        val msg = throwable.message.orEmpty() + " " + errorBodyText
        return msg.contains("503") ||
               msg.contains("unavailable", ignoreCase = true) ||
               msg.contains("experiencing high demand", ignoreCase = true) ||
               msg.contains("temporary", ignoreCase = true)
    }

    fun getRecommendedRetryDelayMs(throwable: Throwable): Long? {
        val errorBodyText = getHttpErrorBody(throwable).orEmpty()

        // 1. Try to find "retryDelay": "Xs"
        val retryDelayRegex = """\"retryDelay\"\s*:\s*\"(\d+)\s*s\"""".toRegex()
        val matchDelay = retryDelayRegex.find(errorBodyText)
        if (matchDelay != null) {
            val seconds = matchDelay.groupValues[1].toLongOrNull()
            if (seconds != null) {
                return seconds * 1000L
            }
        }

        // 2. Try to find "Please retry in Xs"
        val retryInRegex = """Please retry in\s+([0-9.]+)\s*s""".toRegex()
        val matchRetry = retryInRegex.find(errorBodyText)
        if (matchRetry != null) {
            val seconds = matchRetry.groupValues[1].toDoubleOrNull()
            if (seconds != null) {
                return (seconds * 1000L).toLong()
            }
        }

        return null
    }
}
