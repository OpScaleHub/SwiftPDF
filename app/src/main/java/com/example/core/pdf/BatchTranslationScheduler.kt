package com.example.core.pdf

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.*
import com.example.data.database.AppDatabase
import com.example.data.model.TranslationJob
import com.example.data.model.JobStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object BatchTranslationScheduler {
    suspend fun enqueueBatch(
        context: Context,
        uris: List<Uri>,
        sourceLanguage: String,
        targetLanguage: String
    ) = withContext(Dispatchers.IO) {
        val database = AppDatabase.getDatabase(context)
        val dao = database.translationDao()
        val workManager = WorkManager.getInstance(context)

        for (uri in uris) {
            val displayName = getFileName(context, uri) ?: "Document_${System.currentTimeMillis()}.pdf"

            val job = TranslationJob(
                sourceUri = uri.toString(),
                displayName = displayName,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                status = JobStatus.QUEUED
            )

            val jobId = dao.insertJob(job)

            val inputData = workDataOf("job_id" to jobId)

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val workRequest = OneTimeWorkRequestBuilder<TranslationWorker>()
                .setInputData(inputData)
                .setConstraints(constraints)
                .setBackoffCriteria(
                    BackoffPolicy.EXPONENTIAL,
                    WorkRequest.MIN_BACKOFF_MILLIS,
                    java.util.concurrent.TimeUnit.MILLISECONDS
                )
                .build()

            workManager.enqueueUniqueWork(
                "job_translation_$jobId",
                ExistingWorkPolicy.KEEP,
                workRequest
            )
        }
    }

    private fun getFileName(context: Context, uri: Uri): String? {
        var result: String? = null
        if (uri.scheme == "content") {
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            try {
                if (cursor != null && cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index != -1) {
                        result = cursor.getString(index)
                    }
                }
            } finally {
                cursor?.close()
            }
        }
        if (result == null) {
            result = uri.path
            val cut = result?.lastIndexOf('/')
            if (cut != null && cut != -1) {
                result = result.substring(cut + 1)
            }
        }
        return result
    }
}
