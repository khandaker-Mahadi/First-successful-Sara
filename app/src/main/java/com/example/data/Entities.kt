package com.example.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val title: String,
    val profileId: String,
    val modelId: String,
    val pinned: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index(value = ["conversationId"])],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val conversationId: String,
    val role: String,
    val content: String,
    val reasoning: String = "",
    val attachmentsJson: String = "[]",
    val status: String = "done",
    val errorMessage: String = "",
    val timestamp: Long = System.currentTimeMillis(),
)

@Entity(tableName = "provider_profiles")
data class ProviderProfileEntity(
    @PrimaryKey val id: String,
    val label: String,
    val providerType: String,
    val baseUrl: String,
    val modelId: String,
    val cachedModelsJson: String = "[]",
    val systemPrompt: String = "",
    val temperature: Float = 0.7f,
    val isActive: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
)
