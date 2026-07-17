package com.example.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "translation_settings")

class SettingsRepository(private val context: Context) {
    private val dataStore = context.dataStore

    companion object {
        val API_KEY = stringPreferencesKey("gemini_api_key")
        val SOURCE_LANGUAGE = stringPreferencesKey("source_language")
        val TARGET_LANGUAGE = stringPreferencesKey("target_language")
        val NANO_DEMO_MODE = booleanPreferencesKey("nano_demo_mode")
    }

    val apiKeyFlow: Flow<String> = dataStore.data.map { preferences ->
        preferences[API_KEY] ?: ""
    }

    val sourceLanguageFlow: Flow<String> = dataStore.data.map { preferences ->
        preferences[SOURCE_LANGUAGE] ?: "English"
    }

    val targetLanguageFlow: Flow<String> = dataStore.data.map { preferences ->
        preferences[TARGET_LANGUAGE] ?: "Swedish"
    }

    val nanoDemoModeFlow: Flow<Boolean> = dataStore.data.map { preferences ->
        preferences[NANO_DEMO_MODE] ?: false
    }

    suspend fun getApiKey(): String = apiKeyFlow.first()
    suspend fun getSourceLanguage(): String = sourceLanguageFlow.first()
    suspend fun getTargetLanguage(): String = targetLanguageFlow.first()
    suspend fun getNanoDemoMode(): Boolean = nanoDemoModeFlow.first()

    suspend fun updateApiKey(key: String) {
        dataStore.edit { preferences ->
            preferences[API_KEY] = key.trim()
        }
    }

    suspend fun updateSourceLanguage(lang: String) {
        dataStore.edit { preferences ->
            preferences[SOURCE_LANGUAGE] = lang.trim()
        }
    }

    suspend fun updateTargetLanguage(lang: String) {
        dataStore.edit { preferences ->
            preferences[TARGET_LANGUAGE] = lang.trim()
        }
    }

    suspend fun updateNanoDemoMode(enabled: Boolean) {
        dataStore.edit { preferences ->
            preferences[NANO_DEMO_MODE] = enabled
        }
    }
}
