package com.example.core.ai

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response

private fun httpError(code: Int, body: String = "{}"): HttpException {
    val responseBody = body.toResponseBody("application/json".toMediaTypeOrNull())
    return HttpException(Response.error<Any>(code, responseBody))
}

class ApiErrorClassifierTest {

    // --- isFatalApiError ---

    @Test
    fun `401 is fatal`() {
        assertTrue(ApiErrorClassifier.isFatalApiError(httpError(401)))
    }

    @Test
    fun `403 is fatal`() {
        assertTrue(ApiErrorClassifier.isFatalApiError(httpError(403)))
    }

    @Test
    fun `plain 400 with no payload-size indication is fatal`() {
        assertTrue(ApiErrorClassifier.isFatalApiError(httpError(400, "{\"error\":\"malformed request\"}")))
    }

    @Test
    fun `400 that is also a payload-too-large error is not fatal`() {
        // Interaction between two classifiers: a 400 whose body indicates the payload was too
        // large must fall through to subdivision, not be treated as an unrecoverable client error.
        assertFalse(ApiErrorClassifier.isFatalApiError(httpError(400, "{\"error\":\"Request payload too large\"}")))
    }

    @Test
    fun `message mentioning invalid API key is fatal regardless of http code`() {
        assertTrue(ApiErrorClassifier.isFatalApiError(Exception("400 Bad Request: invalid API key supplied")))
    }

    @Test
    fun `unrelated 404 is not fatal`() {
        assertFalse(ApiErrorClassifier.isFatalApiError(httpError(404)))
    }

    // --- isPayloadTooLargeError ---

    @Test
    fun `413 is payload too large`() {
        assertTrue(ApiErrorClassifier.isPayloadTooLargeError(httpError(413)))
    }

    @Test
    fun `context_window_exceeded message is payload too large`() {
        assertTrue(ApiErrorClassifier.isPayloadTooLargeError(Exception("400: context_window_exceeded for this request")))
    }

    @Test
    fun `too large message is payload too large case-insensitively`() {
        assertTrue(ApiErrorClassifier.isPayloadTooLargeError(Exception("Request Body Too Large for this model")))
    }

    // --- isRateLimitError ---

    @Test
    fun `429 is rate limit`() {
        assertTrue(ApiErrorClassifier.isRateLimitError(httpError(429)))
    }

    @Test
    fun `quota exhausted message is rate limit`() {
        assertTrue(ApiErrorClassifier.isRateLimitError(Exception("Resource has been exhausted (e.g. check quota).")))
    }

    // --- isTransientServerError ---

    @Test
    fun `socket timeout is transient`() {
        assertTrue(ApiErrorClassifier.isTransientServerError(java.net.SocketTimeoutException("timeout")))
    }

    @Test
    fun `503 is transient`() {
        assertTrue(ApiErrorClassifier.isTransientServerError(httpError(503)))
    }

    @Test
    fun `500 502 504 are transient`() {
        assertTrue(ApiErrorClassifier.isTransientServerError(httpError(500)))
        assertTrue(ApiErrorClassifier.isTransientServerError(httpError(502)))
        assertTrue(ApiErrorClassifier.isTransientServerError(httpError(504)))
    }

    @Test
    fun `experiencing high demand message is transient`() {
        assertTrue(ApiErrorClassifier.isTransientServerError(Exception("The model is currently experiencing high demand.")))
    }

    // --- getRecommendedRetryDelayMs ---

    @Test
    fun `parses retryDelay field from a realistic Gemini error body`() {
        val body = """
            {
              "error": {
                "code": 429,
                "message": "Resource has been exhausted (e.g. check quota).",
                "status": "RESOURCE_EXHAUSTED",
                "details": [
                  {
                    "@type": "type.googleapis.com/google.rpc.RetryInfo",
                    "retryDelay": "5s"
                  }
                ]
              }
            }
        """.trimIndent()
        assertEquals(5000L, ApiErrorClassifier.getRecommendedRetryDelayMs(httpError(429, body)))
    }

    @Test
    fun `parses Please retry in Xs phrasing including fractional seconds`() {
        val body = "{\"error\":{\"message\":\"Please retry in 2.5s or contact support.\"}}"
        assertEquals(2500L, ApiErrorClassifier.getRecommendedRetryDelayMs(httpError(429, body)))
    }

    @Test
    fun `returns null when no retry hint is present`() {
        assertEquals(null, ApiErrorClassifier.getRecommendedRetryDelayMs(httpError(500, "{\"error\":\"internal\"}")))
    }
}
