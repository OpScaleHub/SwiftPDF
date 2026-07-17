package com.example.data.model

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.ForeignKey
import androidx.room.Index

@Entity(tableName = "decks")
data class Deck(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val name: String,
    val sourceLanguage: String? = null,
    val targetLanguage: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "flashcards",
    foreignKeys = [
        ForeignKey(
            entity = Deck::class,
            parentColumns = ["id"],
            childColumns = ["deckId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["deckId"])]
)
data class Flashcard(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val deckId: Int,
    val front: String,  // Word to learn
    val back: String,   // Definition / translation
    val notes: String? = null,
    val easeFactor: Float = 2.5f,
    val interval: Int = 1, // Days interval
    val repetitions: Int = 0,
    val nextReview: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "chat_logs",
    foreignKeys = [
        ForeignKey(
            entity = Deck::class,
            parentColumns = ["id"],
            childColumns = ["deckId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["deckId"])]
)
data class ChatLog(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val deckId: Int,
    val flashcardId: Int? = null,
    val sender: String, // "user" or "ai"
    val message: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class DeckWithCards(
    @androidx.room.Embedded val deck: Deck,
    @androidx.room.Relation(
        parentColumn = "id",
        entityColumn = "deckId"
    )
    val flashcards: List<Flashcard>
)

enum class JobStatus { QUEUED, EXTRACTING, TRANSLATING, WRITING, DONE, FAILED, CANCELLED }
enum class PageStatus { QUEUED, TRANSLATING, DONE, FAILED }

@Entity(tableName = "translation_jobs")
data class TranslationJob(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sourceUri: String,
    val displayName: String,
    val sourceLanguage: String,
    val targetLanguage: String,
    val status: JobStatus,
    val totalPages: Int = 0,
    val completedPages: Int = 0,
    val outputFilePath: String? = null,
    val errorMessage: String? = null,
    val retryCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "translation_job_pages",
    foreignKeys = [
        ForeignKey(
            entity = TranslationJob::class,
            parentColumns = ["id"],
            childColumns = ["jobId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["jobId"])]
)
data class TranslationJobPage(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val jobId: Long,
    val pageNumber: Int,
    val sourceText: String,
    val translatedText: String? = null,
    val status: PageStatus
)

