package com.example.data

import android.content.Context
import kotlinx.coroutines.flow.Flow
import java.util.UUID

data class UiPreferences(
    val themeMode: String = "system",
    val autoScroll: Boolean = true,
    val streaming: Boolean = true,
    val fontScale: String = "normal",
)

class SaraRepository(
    context: Context,
    private val dao: SaraDao,
    val keyVault: KeyVault,
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    val conversations: Flow<List<ConversationEntity>> = dao.observeConversations()
    val profiles: Flow<List<ProviderProfileEntity>> = dao.observeProfiles()

    suspend fun ensureDefaultProfiles() {
        if (dao.getAllProfiles().isNotEmpty()) return
        val now = System.currentTimeMillis()
        val defaults = listOf(
            ProviderProfileEntity(
                id = "preset_opencode",
                label = "OpenCode",
                providerType = "opencode",
                baseUrl = "https://opencode.ai/inference/openai/v1",
                modelId = "",
                systemPrompt = DEFAULT_SYSTEM_PROMPT,
                temperature = 0.7f,
                isActive = false,
                updatedAt = now,
            ),
            ProviderProfileEntity(
                id = "preset_openrouter",
                label = "OpenRouter",
                providerType = "openrouter",
                baseUrl = "https://openrouter.ai/api/v1",
                modelId = "openrouter/auto",
                systemPrompt = DEFAULT_SYSTEM_PROMPT,
                temperature = 0.7f,
                isActive = true,
                updatedAt = now,
            ),
            ProviderProfileEntity(
                id = "preset_groq",
                label = "Groq",
                providerType = "groq",
                baseUrl = "https://api.groq.com/openai/v1",
                modelId = "llama-3.3-70b-versatile",
                systemPrompt = DEFAULT_SYSTEM_PROMPT,
                temperature = 0.7f,
                isActive = false,
                updatedAt = now,
            ),
            ProviderProfileEntity(
                id = "preset_custom",
                label = "Custom",
                providerType = "custom",
                baseUrl = "",
                modelId = "",
                systemPrompt = DEFAULT_SYSTEM_PROMPT,
                temperature = 0.7f,
                isActive = false,
                updatedAt = now,
            ),
        )
        defaults.forEach { dao.upsertProfile(it) }
    }

    suspend fun getAllProfiles(): List<ProviderProfileEntity> {
        ensureDefaultProfiles()
        return dao.getAllProfiles()
    }

    suspend fun getActiveProfile(): ProviderProfileEntity? {
        ensureDefaultProfiles()
        return dao.getActiveProfile() ?: dao.getAllProfiles().firstOrNull()
    }

    suspend fun getProfileById(id: String): ProviderProfileEntity? {
        ensureDefaultProfiles()
        return dao.getProfileById(id)
    }

    suspend fun saveProfile(profile: ProviderProfileEntity, newApiKey: String?, clearKey: Boolean, activate: Boolean) {
        if (activate) {
            dao.clearActiveProfiles()
        }
        val toSave = profile.copy(
            isActive = if (activate) true else profile.isActive,
            updatedAt = System.currentTimeMillis(),
        )
        dao.upsertProfile(toSave)
        if (clearKey) {
            keyVault.removeKey(toSave.id)
        } else if (!newApiKey.isNullOrBlank()) {
            keyVault.saveKey(toSave.id, newApiKey)
        }
    }

    suspend fun activateProfile(id: String) {
        dao.clearActiveProfiles()
        dao.setActiveProfile(id)
    }

    suspend fun deleteProfile(id: String) {
        dao.deleteProfile(id)
        keyVault.removeKey(id)
        if (dao.getActiveProfile() == null) {
            dao.getAllProfiles().firstOrNull()?.let { dao.setActiveProfile(it.id) }
        }
    }

    suspend fun updateCachedModels(id: String, modelsJson: String) {
        dao.updateCachedModels(id, modelsJson)
    }

    suspend fun getConversations(query: String): List<ConversationEntity> {
        val trimmed = query.trim()
        return if (trimmed.isEmpty()) dao.getAllConversations() else dao.searchConversations(trimmed)
    }

    suspend fun createOrGetConversation(
        id: String?,
        firstUserText: String,
        profileId: String,
        modelId: String,
    ): ConversationEntity {
        if (!id.isNullOrBlank()) {
            dao.getConversationById(id)?.let { existing ->
                dao.touchConversation(existing.id, profileId, modelId)
                return existing.copy(profileId = profileId, modelId = modelId, updatedAt = System.currentTimeMillis())
            }
        }
        val cleanTitle = firstUserText
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(48)
            .ifEmpty { "New chat" }
        val now = System.currentTimeMillis()
        val conv = ConversationEntity(
            id = if (id.isNullOrBlank()) UUID.randomUUID().toString() else id,
            title = cleanTitle,
            profileId = profileId,
            modelId = modelId,
            createdAt = now,
            updatedAt = now,
        )
        dao.upsertConversation(conv)
        return conv
    }

    suspend fun renameConversation(id: String, title: String) {
        val clean = title.trim().take(80).ifEmpty { "Untitled chat" }
        dao.renameConversation(id, clean)
    }

    suspend fun setConversationPinned(id: String, pinned: Boolean) {
        dao.setConversationPinned(id, pinned)
    }

    suspend fun deleteConversation(id: String) {
        dao.deleteConversation(id)
    }

    suspend fun clearAllConversations() {
        dao.clearAllConversations()
    }

    suspend fun getMessages(conversationId: String): List<MessageEntity> = dao.getMessages(conversationId)

    suspend fun upsertMessage(message: MessageEntity) {
        dao.upsertMessage(message)
        dao.getConversationById(message.conversationId)?.let { conv ->
            dao.touchConversation(conv.id, conv.profileId, conv.modelId, maxOf(conv.updatedAt, message.timestamp))
        }
    }

    suspend fun deleteMessagesFrom(conversationId: String, fromTimestamp: Long) {
        dao.deleteMessagesFrom(conversationId, fromTimestamp)
    }

    fun getPreferences(): UiPreferences = UiPreferences(
        themeMode = prefs.getString("theme_mode", "system") ?: "system",
        autoScroll = prefs.getBoolean("auto_scroll", true),
        streaming = prefs.getBoolean("streaming", true),
        fontScale = prefs.getString("font_scale", "normal") ?: "normal",
    )

    fun savePreferences(updated: UiPreferences) {
        prefs.edit()
            .putString("theme_mode", updated.themeMode)
            .putBoolean("auto_scroll", updated.autoScroll)
            .putBoolean("streaming", updated.streaming)
            .putString("font_scale", updated.fontScale)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "sara_ui_prefs"
        const val DEFAULT_SYSTEM_PROMPT =
            "You are Sara, a calm, clear, and thoughtful AI assistant. Give concise, well-structured answers."
    }
}
