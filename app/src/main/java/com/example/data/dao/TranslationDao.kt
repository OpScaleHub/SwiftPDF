package com.example.data.dao

import androidx.room.*
import com.example.data.model.TranslationJob
import com.example.data.model.TranslationJobPage
import kotlinx.coroutines.flow.Flow

@Dao
interface TranslationDao {
    @Query("SELECT * FROM translation_jobs ORDER BY createdAt DESC")
    fun getAllJobsFlow(): Flow<List<TranslationJob>>

    @Query("SELECT * FROM translation_jobs WHERE id = :id")
    fun getJobFlow(id: Long): Flow<TranslationJob?>

    @Query("SELECT * FROM translation_jobs WHERE id = :id")
    suspend fun getJobById(id: Long): TranslationJob?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertJob(job: TranslationJob): Long

    @Update
    suspend fun updateJob(job: TranslationJob)

    @Delete
    suspend fun deleteJob(job: TranslationJob)

    @Query("DELETE FROM translation_jobs")
    suspend fun deleteAllJobs()

    // --- Pages ---
    @Query("SELECT * FROM translation_job_pages WHERE jobId = :jobId ORDER BY pageNumber ASC")
    fun getPagesFlow(jobId: Long): Flow<List<TranslationJobPage>>

    @Query("SELECT * FROM translation_job_pages WHERE jobId = :jobId ORDER BY pageNumber ASC")
    suspend fun getPagesForJob(jobId: Long): List<TranslationJobPage>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPage(page: TranslationJobPage): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPages(pages: List<TranslationJobPage>)

    @Update
    suspend fun updatePage(page: TranslationJobPage)

    @Query("DELETE FROM translation_job_pages WHERE jobId = :jobId")
    suspend fun deletePagesForJob(jobId: Long)
}
