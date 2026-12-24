package com.example.bridge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.example.data.ConversationEntity
import com.example.data.MessageEntity
import com.example.data.ProviderProfileEntity
import com.example.data.SaraRepository
import com.example.data.UiPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class SaraBridge(
    private val context: Context,
    private val repository: SaraRepository,
    private val streamClient: OpenAiStreamClient,
    private val getWebView: () -> WebView?,
    private val onThemeChanged: (String) -> Unit,
    private val onRequestImagePicker: () -> Unit,
    private val onRequestDocumentPicker: () -> Unit,
    private val onModalStateChanged: (Boolean) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun dispose() {
        scope.cancel()
    }

    fun emitEvent(eventName: String, payload: JSONObject = JSONObject()) {
        val wv = getWebView() ?: return
        val envelope = JSONObject().apply {
            put("type", eventName)
            put("payload", payload)
        }.toString()
        val script = "window.__saraBridge && window.__saraBridge.onEvent($envelope);"
        wv.post { wv.evaluateJavascript(script, null) }
    }

    fun emitAttachment(attachment: JSONObject) {
        emitEvent("attachmentAdded", attachment)
    }

    fun emitBackPressed() {
        emitEvent("backPressed")
    }

    fun emitInsets(topDp: Float, bottomDp: Float, imeDp: Float, isDark: Boolean) {
        val payload = JSONObject().apply {
            put("top", topDp)
            put("bottom", bottomDp)
            put("ime", imeDp)
            put("systemDark", isDark)
        }
        emitEvent("insets", payload)
    }

    @JavascriptInterface
    fun bootstrap() {
        scope.launch {
            repository.ensureDefaultProfiles()
            val profiles = repository.getAllProfiles()
            val conversations = repository.getConversations("")
            val prefs = repository.getPreferences()
            emitEvent(
                "bootstrap",
                JSONObject().apply {
                    put("profiles", profilesToJson(profiles))
                    put("conversations", conversationsToJson(conversations))
                    put("preferences", prefsToJson(prefs))
                },
            )
        }
    }

    @JavascriptInterface
    fun listConversations(query: String) {
        scope.launch {
            val conversations = repository.getConversations(query)
            emitEvent(
                "conversations",
                JSONObject().apply {
                    put("query", query)
                    put("items", conversationsToJson(conversations))
                },
            )
        }
    }

    @JavascriptInterface
    fun loadConversation(conversationId: String) {
        scope.launch {
            val messages = repository.getMessages(conversationId)
            emitEvent(
                "messages",
                JSONObject().apply {
                    put("conversationId", conversationId)
                    put("items", messagesToJson(messages))
                },
            )
        }
    }

    @JavascriptInterface
    fun renameConversation(conversationId: String, title: String) {
        scope.launch {
            repository.renameConversation(conversationId, title)
            emitEvent(
                "conversations",
                JSONObject().apply {
                    put("query", "")
                    put("items", conversationsToJson(repository.getConversations("")))
                },
            )
        }
    }

    @JavascriptInterface
    fun togglePinConversation(conversationId: String, pinned: Boolean) {
        scope.launch {
            repository.setConversationPinned(conversationId, pinned)
            emitEvent(
                "conversations",
                JSONObject().apply {
                    put("query", "")
                    put("items", conversationsToJson(repository.getConversations("")))
                },
            )
        }
    }

    @JavascriptInterface
    fun deleteConversation(conversationId: String) {
        scope.launch {
            repository.deleteConversation(conversationId)
            emitEvent(
                "conversations",
                JSONObject().apply {
                    put("query", "")
                    put("items", conversationsToJson(repository.getConversations("")))
                },
            )
        }
    }

    @JavascriptInterface
    fun clearAllConversations() {
        scope.launch {
            repository.clearAllConversations()
            emitEvent(
                "conversations",
                JSONObject().apply {
                    put("query", "")
                    put("items", JSONArray())
                },
            )
        }
    }

    @JavascriptInterface
    fun saveProfile(jsonStr: String) {
        scope.launch {
            runCatching {
                val obj = JSONObject(jsonStr)
                val id = obj.optString("id").ifBlank { "custom_${UUID.randomUUID()}" }
                val existing = repository.getProfileById(id)
                val label = obj.optString("label").trim().ifEmpty { existing?.label ?: "Custom" }
                val providerType = obj.optString("providerType").ifEmpty { existing?.providerType ?: "custom" }
                val baseUrl = streamClient.normalizeBaseUrl(obj.optString("baseUrl"))
                val modelId = obj.optString("modelId").trim()
                val systemPrompt = obj.optString("systemPrompt", existing?.systemPrompt ?: SaraRepository.DEFAULT_SYSTEM_PROMPT)
                val temperature = obj.optDouble("temperature", existing?.temperature?.toDouble() ?: 0.7).toFloat().coerceIn(0f, 2f)
                val activate = obj.optBoolean("activate", true)
                val newApiKey = if (obj.has("apiKey")) obj.optString("apiKey") else null
                val clearKey = obj.optBoolean("clearKey", false)

                val profile = ProviderProfileEntity(
                    id = id,
                    label = label,
                    providerType = providerType,
                    baseUrl = baseUrl,
                    modelId = modelId,
                    cachedModelsJson = existing?.cachedModelsJson ?: "[]",
                    systemPrompt = systemPrompt,
                    temperature = temperature,
                    isActive = activate || (existing?.isActive == true),
                )
                repository.saveProfile(profile, newApiKey, clearKey, activate)
                emitEvent(
                    "profiles",
                    JSONObject().apply {
                        put("items", profilesToJson(repository.getAllProfiles()))
                        put("toast", "Settings saved securely")
                    },
                )
            }.onFailure { err ->
                emitEvent("toast", JSONObject().apply {
                    put("message", err.message ?: "Could not save provider")
                    put("kind", "error")
                })
            }
        }
    }

    @JavascriptInterface
    fun activateProfile(profileId: String) {
        scope.launch {
            repository.activateProfile(profileId)
            emitEvent(
                "profiles",
                JSONObject().apply {
                    put("items", profilesToJson(repository.getAllProfiles()))
                },
            )
        }
    }

    @JavascriptInterface
    fun deleteProfile(profileId: String) {
        scope.launch {
            repository.deleteProfile(profileId)
            emitEvent(
                "profiles",
                JSONObject().apply {
                    put("items", profilesToJson(repository.getAllProfiles()))
                },
            )
        }
    }

    @JavascriptInterface
    fun fetchModels(requestId: String, jsonStr: String) {
        scope.launch {
            val obj = runCatching { JSONObject(jsonStr) }.getOrElse { JSONObject() }
            val profileId = obj.optString("profileId")
            val rawBaseUrl = obj.optString("baseUrl")
            val providerType = obj.optString("providerType", "custom")
            val inlineKey = obj.optString("apiKey").trim()
            val apiKey = inlineKey.ifEmpty {
                if (profileId.isNotEmpty()) repository.keyVault.getKey(profileId) else null
            }

            val result = streamClient.fetchModels(rawBaseUrl, apiKey, providerType)
            result.onSuccess { models ->
                val arr = JSONArray()
                models.forEach { m ->
                    arr.put(JSONObject().apply {
                        put("id", m.id)
                        put("label", m.label)
                        put("isFree", m.isFree)
                    })
                }
                if (profileId.isNotEmpty() && repository.getProfileById(profileId) != null) {
                    repository.updateCachedModels(profileId, arr.toString())
                }
                emitEvent(
                    "modelsResult",
                    JSONObject().apply {
                        put("requestId", requestId)
                        put("ok", true)
                        put("profileId", profileId)
                        put("models", arr)
                    },
                )
            }.onFailure { err ->
                emitEvent(
                    "modelsResult",
                    JSONObject().apply {
                        put("requestId", requestId)
                        put("ok", false)
                        put("profileId", profileId)
                        put("error", err.message ?: "Failed to fetch models")
                    },
                )
            }
        }
    }

    @JavascriptInterface
    fun sendMessage(requestId: String, jsonStr: String) {
        scope.launch {
            val req = runCatching { JSONObject(jsonStr) }.getOrElse { return@launch }
            val rawConvId = req.optString("conversationId").takeIf { it.isNotBlank() }
            val text = req.optString("text")
            val attachments = req.optJSONArray("attachments") ?: JSONArray()
            val truncateFromTimestamp = req.optLong("truncateFromTimestamp", -1L)
            val isRegenerate = req.optBoolean("regenerate", false)
            val profileId = req.optString("profileId").ifEmpty {
                repository.getActiveProfile()?.id.orEmpty()
            }
            val profile = repository.getProfileById(profileId) ?: repository.getActiveProfile()
            if (profile == null) {
                emitEvent("streamError", JSONObject().apply {
                    put("requestId", requestId)
                    put("error", "No API provider configured yet. Open Settings to add one.")
                    put("needsSetup", true)
                })
                return@launch
            }

            val apiKey = repository.keyVault.getKey(profile.id)
            if (apiKey.isNullOrBlank() && profile.providerType != "custom") {
                emitEvent("streamError", JSONObject().apply {
                    put("requestId", requestId)
                    put("error", "Add your ${profile.label} API key in Settings to start chatting.")
                    put("needsSetup", true)
                })
                return@launch
            }

            val conversation = repository.createOrGetConversation(
                id = rawConvId,
                firstUserText = text.ifBlank {
                    if (attachments.length() > 0) attachments.optJSONObject(0)?.optString("name").orEmpty() else "New chat"
                },
                profileId = profile.id,
                modelId = profile.modelId,
            )

            if (truncateFromTimestamp > 0L) {
                repository.deleteMessagesFrom(conversation.id, truncateFromTimestamp)
            }

            val now = System.currentTimeMillis()
            val userMsgId = UUID.randomUUID().toString()
            if (!isRegenerate) {
                val userMsg = MessageEntity(
                    id = userMsgId,
                    conversationId = conversation.id,
                    role = "user",
                    content = text,
                    attachmentsJson = attachments.toString(),
                    status = "done",
                    timestamp = now,
                )
                repository.upsertMessage(userMsg)
                emitEvent("messageSaved", JSONObject().apply {
                    put("requestId", requestId)
                    put("conversation", conversationToJson(conversation))
                    put("message", messageToJson(userMsg))
                })
            }

            val history = repository.getMessages(conversation.id)
            val apiMessages = buildOpenAiMessages(profile.systemPrompt, history)

            val assistantMsgId = UUID.randomUUID().toString()
            val assistantTimestamp = System.currentTimeMillis() + 1
            emitEvent("streamStart", JSONObject().apply {
                put("requestId", requestId)
                put("conversationId", conversation.id)
                put("conversation", conversationToJson(conversation))
                put("messageId", assistantMsgId)
                put("timestamp", assistantTimestamp)
                put("modelId", profile.modelId)
            })

            val prefs = repository.getPreferences()
            val streamResult = streamClient.streamChatCompletion(
                requestId = requestId,
                rawBaseUrl = profile.baseUrl,
                apiKey = apiKey,
                providerType = profile.providerType,
                modelId = profile.modelId,
                messagesJson = apiMessages,
                temperature = profile.temperature,
                streamEnabled = prefs.streaming,
            ) { contentDelta, reasoningDelta ->
                emitEvent("streamDelta", JSONObject().apply {
                    put("requestId", requestId)
                    put("conversationId", conversation.id)
                    put("messageId", assistantMsgId)
                    put("content", contentDelta)
                    put("reasoning", reasoningDelta)
                })
            }

            streamResult.onSuccess { (finalContent, finalReasoning) ->
                val saved = MessageEntity(
                    id = assistantMsgId,
                    conversationId = conversation.id,
                    role = "assistant",
                    content = finalContent,
                    reasoning = finalReasoning,
                    status = "done",
                    timestamp = assistantTimestamp,
                )
                repository.upsertMessage(saved)
                emitEvent("streamDone", JSONObject().apply {
                    put("requestId", requestId)
                    put("conversationId", conversation.id)
                    put("message", messageToJson(saved))
                    put("conversations", conversationsToJson(repository.getConversations("")))
                })
            }.onFailure { err ->
                if (err is CancelledStreamException) {
                    val saved = MessageEntity(
                        id = assistantMsgId,
                        conversationId = conversation.id,
                        role = "assistant",
                        content = err.partialContent,
                        reasoning = err.partialReasoning,
                        status = "stopped",
                        timestamp = assistantTimestamp,
                    )
                    repository.upsertMessage(saved)
                    emitEvent("streamDone", JSONObject().apply {
                        put("requestId", requestId)
                        put("conversationId", conversation.id)
                        put("stopped", true)
                        put("message", messageToJson(saved))
                        put("conversations", conversationsToJson(repository.getConversations("")))
                    })
                } else {
                    val errText = err.message ?: "Request failed."
                    val saved = MessageEntity(
                        id = assistantMsgId,
                        conversationId = conversation.id,
                        role = "assistant",
                        content = "",
                        status = "error",
                        errorMessage = errText,
                        timestamp = assistantTimestamp,
                    )
                    repository.upsertMessage(saved)
                    emitEvent("streamError", JSONObject().apply {
                        put("requestId", requestId)
                        put("conversationId", conversation.id)
                        put("message", messageToJson(saved))
                        put("error", errText)
                        put("needsSetup", errText.contains("401") || errText.contains("403") || errText.contains("404") || errText.contains("model", ignoreCase = true) || errText.contains("base URL", ignoreCase = true))
                    })
                }
            }
        }
    }

    @JavascriptInterface
    fun cancelStream(requestId: String) {
        streamClient.cancel(requestId)
    }

    @JavascriptInterface
    fun savePreferences(jsonStr: String) {
        val obj = runCatching { JSONObject(jsonStr) }.getOrElse { return }
        val updated = UiPreferences(
            themeMode = obj.optString("themeMode", "system"),
            autoScroll = obj.optBoolean("autoScroll", true),
            streaming = obj.optBoolean("streaming", true),
            fontScale = obj.optString("fontScale", "normal"),
        )
        repository.savePreferences(updated)
        onThemeChanged(updated.themeMode)
        emitEvent("preferences", prefsToJson(updated))
    }

    @JavascriptInterface
    fun copyText(text: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Sara", text))
        triggerHaptic("light")
        emitEvent("toast", JSONObject().apply {
            put("message", "Copied")
            put("kind", "info")
        })
    }

    @JavascriptInterface
    fun haptic(style: String) {
        triggerHaptic(style)
    }

    @JavascriptInterface
    fun openImagePicker() {
        onRequestImagePicker()
    }

    @JavascriptInterface
    fun openDocumentPicker() {
        onRequestDocumentPicker()
    }

    @JavascriptInterface
    fun setModalOpen(isOpen: Boolean) {
        onModalStateChanged(isOpen)
    }

    @JavascriptInterface
    fun openExternalUrl(url: String) {
        if (!url.startsWith("https://")) return
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    private fun triggerHaptic(style: String) {
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator == null || !vibrator.hasVibrator()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val effect = when (style) {
                "medium" -> VibrationEffect.createOneShot(18, 120)
                "success" -> VibrationEffect.createOneShot(14, 90)
                else -> VibrationEffect.createOneShot(10, 60)
            }
            vibrator.vibrate(effect)
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(10)
        }
    }

    private fun buildOpenAiMessages(systemPrompt: String, history: List<MessageEntity>): JSONArray {
        val out = JSONArray()
        if (systemPrompt.isNotBlank()) {
            out.put(JSONObject().apply {
                put("role", "system")
                put("content", systemPrompt.trim())
            })
        }
        history.forEach { msg ->
            if (msg.status == "error" || (msg.role == "assistant" && msg.content.isBlank())) return@forEach
            val attachments = runCatching { JSONArray(msg.attachmentsJson) }.getOrElse { JSONArray() }
            if (msg.role == "user" && attachments.length() > 0) {
                val hasImage = (0 until attachments.length()).any {
                    attachments.optJSONObject(it)?.optString("kind") == "image"
                }
                if (hasImage) {
                    val parts = JSONArray()
                    val textBuilder = StringBuilder(msg.content)
                    for (i in 0 until attachments.length()) {
                        val att = attachments.optJSONObject(i) ?: continue
                        if (att.optString("kind") == "text") {
                            val fname = att.optString("name", "file.txt")
                            val content = att.optString("content")
                            if (content.isNotEmpty()) {
                                textBuilder.append("\n\n```").append(fname).append("\n").append(content).append("\n```")
                            }
                        }
                    }
                    if (textBuilder.isNotEmpty()) {
                        parts.put(JSONObject().apply {
                            put("type", "text")
                            put("text", textBuilder.toString())
                        })
                    }
                    for (i in 0 until attachments.length()) {
                        val att = attachments.optJSONObject(i) ?: continue
                        if (att.optString("kind") == "image") {
                            val dataUrl = att.optString("dataUrl")
                            if (dataUrl.isNotEmpty()) {
                                parts.put(JSONObject().apply {
                                    put("type", "image_url")
                                    put("image_url", JSONObject().apply { put("url", dataUrl) })
                                })
                            }
                        }
                    }
                    out.put(JSONObject().apply {
                        put("role", "user")
                        put("content", parts)
                    })
                } else {
                    val textBuilder = StringBuilder(msg.content)
                    for (i in 0 until attachments.length()) {
                        val att = attachments.optJSONObject(i) ?: continue
                        val fname = att.optString("name", "file.txt")
                        val content = att.optString("content")
                        if (content.isNotEmpty()) {
                            textBuilder.append("\n\n[File: ").append(fname).append("]\n```\n").append(content).append("\n```")
                        }
                    }
                    out.put(JSONObject().apply {
                        put("role", "user")
                        put("content", textBuilder.toString())
                    })
                }
            } else {
                out.put(JSONObject().apply {
                    put("role", msg.role)
                    put("content", msg.content)
                })
            }
        }
        return out
    }

    private fun conversationsToJson(items: List<ConversationEntity>): JSONArray {
        return JSONArray().apply { items.forEach { put(conversationToJson(it)) } }
    }

    private fun conversationToJson(c: ConversationEntity): JSONObject = JSONObject().apply {
        put("id", c.id)
        put("title", c.title)
        put("profileId", c.profileId)
        put("modelId", c.modelId)
        put("pinned", c.pinned)
        put("createdAt", c.createdAt)
        put("updatedAt", c.updatedAt)
    }

    private fun messagesToJson(items: List<MessageEntity>): JSONArray {
        return JSONArray().apply { items.forEach { put(messageToJson(it)) } }
    }

    private fun messageToJson(m: MessageEntity): JSONObject = JSONObject().apply {
        put("id", m.id)
        put("conversationId", m.conversationId)
        put("role", m.role)
        put("content", m.content)
        put("reasoning", m.reasoning)
        put("attachments", runCatching { JSONArray(m.attachmentsJson) }.getOrElse { JSONArray() })
        put("status", m.status)
        put("errorMessage", m.errorMessage)
        put("timestamp", m.timestamp)
    }

    private fun profilesToJson(items: List<ProviderProfileEntity>): JSONArray {
        return JSONArray().apply {
            items.forEach { p ->
                put(JSONObject().apply {
                    put("id", p.id)
                    put("label", p.label)
                    put("providerType", p.providerType)
                    put("baseUrl", p.baseUrl)
                    put("modelId", p.modelId)
                    put("cachedModels", runCatching { JSONArray(p.cachedModelsJson) }.getOrElse { JSONArray() })
                    put("systemPrompt", p.systemPrompt)
                    put("temperature", p.temperature.toDouble())
                    put("isActive", p.isActive)
                    put("hasKey", repository.keyVault.hasKey(p.id))
                    put("maskedKey", repository.keyVault.getMaskedKey(p.id))
                })
            }
        }
    }

    private fun prefsToJson(p: UiPreferences): JSONObject = JSONObject().apply {
        put("themeMode", p.themeMode)
        put("autoScroll", p.autoScroll)
        put("streaming", p.streaming)
        put("fontScale", p.fontScale)
    }
}
