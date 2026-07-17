package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.database.AppDatabase
import com.example.data.model.TranslationJob
import com.example.data.model.TranslationJobPage
import com.example.data.repository.SettingsRepository
import com.example.data.repository.TranslationJobRepository
import com.example.core.pdf.BatchTranslationScheduler
import com.example.core.ai.NanoTranslationProvider
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class TranslationViewModel(application: Application) : AndroidViewModel(application) {
    private val database = AppDatabase.getDatabase(application)
    private val repository = TranslationJobRepository(database.translationDao())
    private val settingsRepository = SettingsRepository(application)
    private val nanoProvider = NanoTranslationProvider { settingsRepository.getNanoDemoMode() }

    val allJobs: StateFlow<List<TranslationJob>> = repository.allJobsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val apiKey: StateFlow<String> = settingsRepository.apiKeyFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    val sourceLanguage: StateFlow<String> = settingsRepository.sourceLanguageFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "English")

    val targetLanguage: StateFlow<String> = settingsRepository.targetLanguageFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "Swedish")

    val nanoDemoMode: StateFlow<Boolean> = settingsRepository.nanoDemoModeFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    private val _nanoAvailable = MutableStateFlow(false)
    val nanoAvailable: StateFlow<Boolean> = _nanoAvailable.asStateFlow()

    init {
        checkNanoAvailability()
    }

    fun checkNanoAvailability() {
        viewModelScope.launch {
            _nanoAvailable.value = nanoProvider.isAvailable()
        }
    }

    fun updateApiKey(key: String) {
        viewModelScope.launch {
            settingsRepository.updateApiKey(key)
        }
    }

    fun updateLanguages(source: String, target: String) {
        viewModelScope.launch {
            settingsRepository.updateSourceLanguage(source)
            settingsRepository.updateTargetLanguage(target)
        }
    }

    fun updateNanoDemoMode(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.updateNanoDemoMode(enabled)
            checkNanoAvailability()
        }
    }

    fun startTranslation(uris: List<Uri>) {
        viewModelScope.launch {
            val src = sourceLanguage.value
            val tgt = targetLanguage.value
            BatchTranslationScheduler.enqueueBatch(
                context = getApplication(),
                uris = uris,
                sourceLanguage = src,
                targetLanguage = tgt
            )
        }
    }

    fun getJobFlow(id: Long): Flow<TranslationJob?> = repository.getJobFlow(id)

    fun getPagesFlow(jobId: Long): Flow<List<TranslationJobPage>> = repository.getPagesFlow(jobId)

    fun deleteJob(job: TranslationJob) {
        viewModelScope.launch {
            repository.deleteJob(job)
        }
    }

    fun clearAllJobs() {
        viewModelScope.launch {
            repository.deleteAllJobs()
        }
    }
}
