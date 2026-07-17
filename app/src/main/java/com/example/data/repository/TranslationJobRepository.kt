package com.example.data.repository

import com.example.data.dao.TranslationDao
import com.example.data.model.TranslationJob
import com.example.data.model.TranslationJobPage
import kotlinx.coroutines.flow.Flow

class TranslationJobRepository(private val translationDao: TranslationDao) {
    val allJobsFlow: Flow<List<TranslationJob>> = translationDao.getAllJobsFlow()

    fun getJobFlow(id: Long): Flow<TranslationJob?> = translationDao.getJobFlow(id)

    suspend fun getJobById(id: Long): TranslationJob? = translationDao.getJobById(id)

    suspend fun insertJob(job: TranslationJob): Long = translationDao.insertJob(job)

    suspend fun updateJob(job: TranslationJob) = translationDao.updateJob(job)

    suspend fun deleteJob(job: TranslationJob) = translationDao.deleteJob(job)

    suspend fun deleteAllJobs() = translationDao.deleteAllJobs()

    // --- Pages ---
    fun getPagesFlow(jobId: Long): Flow<List<TranslationJobPage>> = translationDao.getPagesFlow(jobId)

    suspend fun getPagesForJob(jobId: Long): List<TranslationJobPage> = translationDao.getPagesForJob(jobId)

    suspend fun insertPage(page: TranslationJobPage): Long = translationDao.insertPage(page)

    suspend fun insertPages(pages: List<TranslationJobPage>) = translationDao.insertPages(pages)

    suspend fun updatePage(page: TranslationJobPage) = translationDao.updatePage(page)

    suspend fun deletePagesForJob(jobId: Long) = translationDao.deletePagesForJob(jobId)
}
