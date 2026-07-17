package com.example.core.pdf

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.data.database.AppDatabase
import com.example.data.model.TranslationJob
import com.example.data.model.TranslationJobPage
import com.example.data.model.JobStatus
import com.example.data.model.PageStatus
import com.example.data.repository.SettingsRepository
import com.example.core.ai.*
import com.example.core.common.DiagnosticLogger
import com.example.data.api.GenerateContentRequest
import com.example.data.api.Content
import com.example.data.api.Part
import com.example.data.api.GenerationConfig
import com.example.data.api.RetrofitClient
import java.io.File

class TranslationWorker(
    context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {

    private val NOTIFICATION_ID = 8888
    private val CHANNEL_ID = "translation_jobs_channel"

    override suspend fun doWork(): Result {
        val jobId = inputData.getLong("job_id", -1L)
        if (jobId == -1L) {
            DiagnosticLogger.e("TranslationWorker", "Worker started with invalid job ID.")
            return Result.failure()
        }

        val database = AppDatabase.getDatabase(applicationContext)
        val dao = database.translationDao()
        var job = dao.getJobById(jobId) ?: return Result.failure()

        try {
            // Update status to EXTRACTING
            job = job.copy(status = JobStatus.EXTRACTING, updatedAt = System.currentTimeMillis())
            dao.updateJob(job)
            updateNotification(job, "Extracting text from PDF...")

            val sourceUri = Uri.parse(job.sourceUri)
            var existingPages = dao.getPagesForJob(jobId)

            if (existingPages.isEmpty()) {
                val pdfRepo = PdfRepository()
                var extractedDoc: ExtractedDocument? = null

                pdfRepo.extractText(applicationContext, sourceUri).collect { progress ->
                    when (progress) {
                        is PdfExtractionProgress.ExtractingPage -> {
                            updateNotification(job, "Extracting page ${progress.page} of ${progress.totalPages}...")
                        }
                        is PdfExtractionProgress.Done -> {
                            extractedDoc = progress.document
                        }
                    }
                }

                val doc = extractedDoc ?: throw Exception("PDF text extraction returned no result.")

                when (doc) {
                    is ExtractedDocument.TextPages -> {
                        val pagesToInsert = doc.pages.map { pdfPage ->
                            TranslationJobPage(
                                jobId = jobId,
                                pageNumber = pdfPage.pageNumber,
                                sourceText = pdfPage.text,
                                status = PageStatus.QUEUED
                            )
                        }
                        dao.insertPages(pagesToInsert)
                        job = job.copy(
                            totalPages = pagesToInsert.size,
                            status = JobStatus.TRANSLATING,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.updateJob(job)
                    }
                    is ExtractedDocument.ScannedFallback -> {
                        val base64Data = android.util.Base64.encodeToString(doc.rawBytes, android.util.Base64.NO_WRAP)
                        val scannedPage = TranslationJobPage(
                            jobId = jobId,
                            pageNumber = 1,
                            sourceText = "scanned_pdf_base64_marker:$base64Data",
                            status = PageStatus.QUEUED
                        )
                        dao.insertPages(listOf(scannedPage))
                        job = job.copy(
                            totalPages = 1,
                            status = JobStatus.TRANSLATING,
                            updatedAt = System.currentTimeMillis()
                        )
                        dao.updateJob(job)
                    }
                }
                existingPages = dao.getPagesForJob(jobId)
            }

            val settingsRepo = SettingsRepository(applicationContext)
            val apiKey = settingsRepo.getApiKey()
            val isDemoMode = settingsRepo.getNanoDemoMode()

            val cloudProvider = CloudTranslationProvider { apiKey }
            val nanoProvider = NanoTranslationProvider { isDemoMode }
            val coordinator = TranslationCoordinator(nanoProvider, cloudProvider)

            val pagesToTranslate = existingPages.filter { it.status != PageStatus.DONE }

            if (pagesToTranslate.isNotEmpty()) {
                updateNotification(job, "Translating document pages...")

                if (pagesToTranslate.size == 1 && pagesToTranslate.first().sourceText.startsWith("scanned_pdf_base64_marker:")) {
                    val base64 = pagesToTranslate.first().sourceText.removePrefix("scanned_pdf_base64_marker:")
                    onScannedPdfTranslation(job, base64, apiKey, dao)
                    
                    job = job.copy(
                        completedPages = 1,
                        updatedAt = System.currentTimeMillis()
                    )
                    dao.updateJob(job)
                } else {
                    val pdfPages = pagesToTranslate.map { PdfPage(it.pageNumber, it.sourceText) }
                    val translatedList = coordinator.translateDocument(
                        pages = pdfPages,
                        sourceLanguage = job.sourceLanguage,
                        targetLanguage = job.targetLanguage,
                        onStatus = { statusMessage ->
                            updateNotification(job, statusMessage)
                        }
                    )

                    var completedCount = existingPages.size - pagesToTranslate.size
                    for (translated in translatedList) {
                        val pageRow = existingPages.find { it.pageNumber == translated.pageNumber }
                        if (pageRow != null) {
                            dao.updatePage(
                                pageRow.copy(
                                    translatedText = translated.translatedText,
                                    status = PageStatus.DONE
                                )
                            )
                            completedCount++
                            job = job.copy(
                                completedPages = completedCount,
                                updatedAt = System.currentTimeMillis()
                            )
                            dao.updateJob(job)
                            updateNotification(job, "Translated $completedCount of ${job.totalPages} pages...")
                        }
                    }
                }
            }

            job = job.copy(status = JobStatus.WRITING, updatedAt = System.currentTimeMillis())
            dao.updateJob(job)
            updateNotification(job, "Re-creating PDF document...")

            val allPages = dao.getPagesForJob(jobId)
            val translatedPages = allPages.map {
                TranslatedPage(it.pageNumber, it.translatedText ?: "")
            }

            val outputDir = File(applicationContext.getExternalFilesDir(null), "translated_pdfs")
            if (!outputDir.exists()) {
                outputDir.mkdirs()
            }
            val cleanName = job.displayName.substringBeforeLast(".").trim()
            val outputFile = File(outputDir, "Translated_${cleanName}.pdf")

            PdfRecreationWriter.write(outputFile, translatedPages)

            job = job.copy(
                status = JobStatus.DONE,
                outputFilePath = outputFile.absolutePath,
                updatedAt = System.currentTimeMillis()
            )
            dao.updateJob(job)
            updateNotification(job, "Translation completed successfully!")

            return Result.success()

        } catch (e: Exception) {
            DiagnosticLogger.e("TranslationWorker", "Error translating job $jobId: ", e)

            val updatedRetry = job.retryCount + 1
            val isFatal = ApiErrorClassifier.isFatalApiError(e) || updatedRetry >= 3

            if (isFatal) {
                job = job.copy(
                    status = JobStatus.FAILED,
                    errorMessage = e.message ?: "An unexpected error occurred during translation.",
                    updatedAt = System.currentTimeMillis()
                )
                dao.updateJob(job)
                updateNotification(job, "Translation failed: ${e.message}")
                return Result.failure()
            } else {
                job = job.copy(
                    retryCount = updatedRetry,
                    status = JobStatus.QUEUED,
                    updatedAt = System.currentTimeMillis()
                )
                dao.updateJob(job)
                updateNotification(job, "Translation failed. Retrying (${updatedRetry}/3)...")
                return Result.retry()
            }
        }
    }

    private suspend fun onScannedPdfTranslation(
        job: TranslationJob,
        base64Data: String,
        apiKey: String,
        dao: com.example.data.dao.TranslationDao
    ) {
        val systemPrompt = """
            You are an expert document translator.
            You will be provided a scanned/multimodal PDF document.
            Translate its contents into ${job.targetLanguage} from ${job.sourceLanguage}.
            Maintain the page flow and keep the style clean and professional.
            Do not explain or add commentary. Just translate.
        """.trimIndent()

        val userPrompt = "Translate this scanned document from ${job.sourceLanguage} to ${job.targetLanguage}."

        val partsList = mutableListOf<Part>()
        partsList.add(Part(text = userPrompt))
        partsList.add(
            Part(
                inlineData = com.example.data.api.Blob(
                    mimeType = "application/pdf",
                    data = base64Data
                )
            )
        )

        val request = GenerateContentRequest(
            contents = listOf(Content(parts = partsList)),
            generationConfig = GenerationConfig(
                temperature = 0.3f,
                maxOutputTokens = 8192
            ),
            systemInstruction = Content(parts = listOf(Part(text = systemPrompt)))
        )

        val response = RetrofitClient.generateContentWithFallback(apiKey, request)
        val responseText = response.candidates?.firstOrNull()?.content?.parts?.firstOrNull()?.text
            ?: throw Exception("Scanned PDF translation model returned empty output.")

        val page = dao.getPagesForJob(job.id).firstOrNull()
        if (page != null) {
            dao.updatePage(
                page.copy(
                    translatedText = responseText,
                    status = PageStatus.DONE
                )
            )
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val name = "PDF Translation Queue"
            val descriptionText = "Shows progress of active and pending document translations."
            val importance = NotificationManager.IMPORTANCE_LOW
            val channel = NotificationChannel(CHANNEL_ID, name, importance).apply {
                description = descriptionText
            }
            val notificationManager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createForegroundInfo(job: TranslationJob, text: String): ForegroundInfo {
        createNotificationChannel()
        val percent = if (job.totalPages > 0) (job.completedPages * 100 / job.totalPages) else 0
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setContentTitle("Translating: ${job.displayName}")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setOngoing(true)
            .setProgress(100, percent, job.totalPages == 0)
            .build()
        return ForegroundInfo(NOTIFICATION_ID, notification)
    }

    private suspend fun updateNotification(job: TranslationJob, text: String) {
        try {
            setForeground(createForegroundInfo(job, text))
        } catch (e: Exception) {
            // Ignored if called at invalid worker state
        }
    }
}
