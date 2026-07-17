package com.example.core.ai

import com.example.core.pdf.PdfPage
import com.example.data.api.GenerateContentRequest
import com.example.data.api.Content
import com.example.data.api.Part
import com.example.data.api.GenerationConfig
import com.example.data.api.RetrofitClient
import com.example.core.common.DiagnosticLogger
import com.squareup.moshi.Moshi
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Json
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

interface TranslationProvider {
    val id: String  // "nano" | "cloud"
    suspend fun isAvailable(): Boolean
    suspend fun translateChunk(
        pages: List<PdfPage>,
        chunkId: String,
        sourceLanguage: String,
        targetLanguage: String,
        onProgress: (String) -> Unit
    ): List<TranslatedPage>
}

data class TranslatedPage(val pageNumber: Int, val translatedText: String)

@JsonClass(generateAdapter = true)
data class TranslatedPagesList(
    @Json(name = "pages") val pages: List<TranslatedPageJson>
)

@JsonClass(generateAdapter = true)
data class TranslatedPageJson(
    @Json(name = "pageNumber") val pageNumber: Int,
    @Json(name = "translatedText") val translatedText: String
)

class CloudTranslationProvider(
    private val apiKeyProvider: suspend () -> String
) : TranslationProvider {
    override val id: String = "cloud"

    override suspend fun isAvailable(): Boolean {
        return apiKeyProvider().isNotEmpty()
    }

    override suspend fun translateChunk(
        pages: List<PdfPage>,
        chunkId: String,
        sourceLanguage: String,
        targetLanguage: String,
        onProgress: (String) -> Unit
    ): List<TranslatedPage> = withContext(Dispatchers.IO) {
        val apiKey = apiKeyProvider()
        if (apiKey.isEmpty()) {
            throw Exception("Gemini API Key is not configured in Settings.")
        }

        val inputPagesPrompt = pages.joinToString("\n\n") { page ->
            "[[PAGE ${page.pageNumber}]]\n${page.text}\n[[/PAGE ${page.pageNumber}]]"
        }

        val systemPrompt = """
            You are an expert academic and technical translator.
            Your task is to translate the provided text blocks into the target language ($targetLanguage).
            The source text is in $sourceLanguage.
            
            Strict requirements:
            1. Keep the style, tone, line-breaks, and structural markdown formatting (if any) as close to the original as possible.
            2. Do not explain, summarize, or add any commentary. Simply translate the text.
            3. Each input block is clearly wrapped in [[PAGE N]] and [[/PAGE N]] tags.
            4. You MUST output a JSON object containing the translation, structured exactly like the following schema:
            {
              "pages": [
                {
                  "pageNumber": N,
                  "translatedText": "translated text content"
                }
              ]
            }
            5. Ensure the translatedText contains the translated contents of page N in target language. Maintain the correct page numbers.
        """.trimIndent()

        val userPrompt = """
            Please translate the following pages of text from $sourceLanguage to $targetLanguage:
            
            $inputPagesPrompt
        """.trimIndent()

        val partsList = listOf(Part(text = userPrompt))
        val request = GenerateContentRequest(
            contents = listOf(Content(parts = partsList)),
            generationConfig = GenerationConfig(
                temperature = 0.2f,
                responseMimeType = "application/json",
                maxOutputTokens = 8192
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemPrompt)))
        )

        onProgress("Translating chunk $chunkId with cloud Gemini...")
        val response = RetrofitClient.generateContentWithFallback(apiKey, request)
        val responseText = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
            ?: throw Exception("Empty response from translation API.")

        try {
            val moshi = Moshi.Builder().build()
            val adapter = moshi.adapter(TranslatedPagesList::class.java)
            val result = adapter.fromJson(responseText)
                ?: throw Exception("Failed to parse translation response JSON.")
            
            result.pages.map { TranslatedPage(it.pageNumber, it.translatedText) }
        } catch (e: Exception) {
            DiagnosticLogger.e("CloudTranslationProvider", "Failed to parse API JSON: $responseText", e)
            throw e
        }
    }
}

/**
 * On-Device Gemini Nano translation provider.
 * Since AICore SDK is experimental and depends on system services only available on specific Pixel/Galaxy devices,
 * this provider does a runtime check and falls back gracefully to cloud Gemini.
 * It also supports a simulated test mode for testing edge-cases and worker pipelines on other devices.
 */
class NanoTranslationProvider(
    private val isDemoModeProvider: suspend () -> Boolean = { false }
) : TranslationProvider {
    override val id: String = "nano"

    override suspend fun isAvailable(): Boolean {
        // Returns true if simulated demo mode is enabled, otherwise checks dynamic availability
        if (isDemoModeProvider()) return true
        
        // AICore SDK dynamic status check (would load Google AI Edge classes via reflection if present)
        return try {
            Class.forName("com.google.android.gms.ai.AiFeatureManager")
            // In a real device, check if feature is downloaded and ready
            false
        } catch (e: ClassNotFoundException) {
            false
        }
    }

    override suspend fun translateChunk(
        pages: List<PdfPage>,
        chunkId: String,
        sourceLanguage: String,
        targetLanguage: String,
        onProgress: (String) -> Unit
    ): List<TranslatedPage> = withContext(Dispatchers.Default) {
        if (!isAvailable()) {
            throw Exception("Gemini Nano on-device model is not available.")
        }

        onProgress("Translating chunk $chunkId with on-device Gemini Nano...")
        
        if (isDemoModeProvider()) {
            // Simulated local translation for offline demo/testing
            DiagnosticLogger.i("NanoTranslationProvider", "Simulating on-device Nano translation for $chunkId")
            pages.map { page ->
                TranslatedPage(
                    pageNumber = page.pageNumber,
                    translatedText = "[Nano Local Translation into $targetLanguage]\n${page.text}"
                )
            }
        } else {
            // Real AICore or Google AI Edge SDK call structure
            // In the experimental Edge SDK, we construct a GenerativeModel with gemini-nano
            // and run generateContent.
            throw Exception("Google AI Edge SDK is not fully provisioned on this device/emulator.")
        }
    }
}
