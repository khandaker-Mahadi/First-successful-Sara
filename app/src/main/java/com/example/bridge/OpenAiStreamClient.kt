package com.example.bridge

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class ModelInfo(
    val id: String,
    val label: String,
    val isFree: Boolean,
)

class OpenAiStreamClient {
    private val client = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    private val activeCalls = ConcurrentHashMap<String, Call>()

    fun normalizeBaseUrl(raw: String): String {
        var cleaned = raw.trim().trimEnd('/')
        if (cleaned.endsWith("/chat/completions")) {
            cleaned = cleaned.removeSuffix("/chat/completions").trimEnd('/')
        }
        if (cleaned.endsWith("/models")) {
            cleaned = cleaned.removeSuffix("/models").trimEnd('/')
        }
        return cleaned
    }

    fun validateBaseUrl(raw: String): Result<String> {
        val normalized = normalizeBaseUrl(raw)
        if (normalized.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter an API base URL first."))
        }
        if (!normalized.startsWith("https://")) {
            return Result.failure(
                IllegalArgumentException("API base URL must start with https:// for secure connections.")
            )
        }
        return Result.success(normalized)
    }

    suspend fun fetchModels(
        rawBaseUrl: String,
        apiKey: String?,
        providerType: String,
    ): Result<List<ModelInfo>> = withContext(Dispatchers.IO) {
        val baseUrl = validateBaseUrl(rawBaseUrl).getOrElse { return@withContext Result.failure(it) }
        val requestBuilder = Request.Builder()
            .url("$baseUrl/models")
            .get()
            .header("Accept", "application/json")
        if (!apiKey.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        if (providerType == "openrouter" || baseUrl.contains("openrouter.ai")) {
            requestBuilder.header("HTTP-Referer", "https://sara.local")
            requestBuilder.header("X-Title", "Sara")
        }

        return@withContext runCatching {
            client.newCall(requestBuilder.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    throw IllegalStateException(formatHttpError(response.code, body, providerType))
                }
                val root = JSONObject(body)
                val data = root.optJSONArray("data") ?: JSONArray()
                val models = mutableListOf<ModelInfo>()
                for (i in 0 until data.length()) {
                    val item = data.optJSONObject(i) ?: continue
                    val id = item.optString("id").trim()
                    if (id.isEmpty()) continue
                    val name = item.optString("name").trim().ifEmpty { id }
                    val pricing = item.optJSONObject("pricing")
                    val promptPrice = pricing?.optString("prompt")?.toDoubleOrNull()
                    val completionPrice = pricing?.optString("completion")?.toDoubleOrNull()
                    val isFree = id.endsWith(":free") ||
                        (promptPrice == 0.0 && completionPrice == 0.0) ||
                        name.contains("(free)", ignoreCase = true)
                    models.add(ModelInfo(id = id, label = name, isFree = isFree))
                }
                models.sortedWith(
                    compareByDescending<ModelInfo> { it.isFree }
                        .thenBy { it.label.lowercase() }
                )
            }
        }.recoverCatching { err ->
            throw IllegalStateException(friendlyNetworkMessage(err))
        }
    }

    fun cancel(requestId: String) {
        activeCalls.remove(requestId)?.cancel()
    }

    suspend fun streamChatCompletion(
        requestId: String,
        rawBaseUrl: String,
        apiKey: String?,
        providerType: String,
        modelId: String,
        messagesJson: JSONArray,
        temperature: Float,
        streamEnabled: Boolean,
        onDelta: (content: String, reasoning: String) -> Unit,
    ): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        val baseUrl = validateBaseUrl(rawBaseUrl).getOrElse { return@withContext Result.failure(it) }
        if (modelId.isBlank()) {
            return@withContext Result.failure(
                IllegalArgumentException("Select or enter a model ID in API Settings.")
            )
        }
        val payload = JSONObject().apply {
            put("model", modelId.trim())
            put("messages", messagesJson)
            put("temperature", temperature.toDouble().coerceIn(0.0, 2.0))
            put("stream", streamEnabled)
        }
        val requestBuilder = Request.Builder()
            .url("$baseUrl/chat/completions")
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Accept", if (streamEnabled) "text/event-stream" else "application/json")
        if (!apiKey.isNullOrBlank()) {
            requestBuilder.header("Authorization", "Bearer ${apiKey.trim()}")
        }
        if (providerType == "openrouter" || baseUrl.contains("openrouter.ai")) {
            requestBuilder.header("HTTP-Referer", "https://sara.local")
            requestBuilder.header("X-Title", "Sara")
        }

        val call = client.newCall(requestBuilder.build())
        activeCalls[requestId] = call

        val contentBuf = StringBuilder()
        val reasoningBuf = StringBuilder()

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errBody = response.body?.string().orEmpty()
                    return@withContext Result.failure(
                        IllegalStateException(formatHttpError(response.code, errBody, providerType))
                    )
                }

                val contentType = response.header("Content-Type").orEmpty().lowercase()
                val body = response.body ?: return@withContext Result.success("" to "")

                if (!streamEnabled || !contentType.contains("event-stream")) {
                    val rawText = body.string()
                    val parsed = parseNonStreamingResponse(rawText)
                    if (parsed.first.isNotEmpty() || parsed.second.isNotEmpty()) {
                        contentBuf.append(parsed.first)
                        reasoningBuf.append(parsed.second)
                        onDelta(parsed.first, parsed.second)
                    } else if (rawText.contains("data:")) {
                        parseSseStream(rawText.byteInputStream().bufferedReader(), contentBuf, reasoningBuf, onDelta)
                    }
                    return@withContext Result.success(contentBuf.toString() to reasoningBuf.toString())
                }

                BufferedReader(InputStreamReader(body.byteStream(), Charsets.UTF_8)).use { reader ->
                    parseSseStream(reader, contentBuf, reasoningBuf, onDelta)
                }
                return@withContext Result.success(contentBuf.toString() to reasoningBuf.toString())
            }
        } catch (err: Exception) {
            if (call.isCanceled()) {
                return@withContext Result.failure(CancelledStreamException(contentBuf.toString(), reasoningBuf.toString()))
            }
            return@withContext Result.failure(IllegalStateException(friendlyNetworkMessage(err)))
        } finally {
            activeCalls.remove(requestId)
        }
    }

    private fun parseSseStream(
        reader: BufferedReader,
        contentBuf: StringBuilder,
        reasoningBuf: StringBuilder,
        onDelta: (String, String) -> Unit,
    ) {
        while (true) {
            val line = reader.readLine() ?: break
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
            if (!trimmed.startsWith("data:")) continue
            val data = trimmed.removePrefix("data:").trim()
            if (data == "[DONE]") break

            val chunk = runCatching { JSONObject(data) }.getOrNull() ?: continue
            val errorObj = chunk.optJSONObject("error")
            if (errorObj != null) {
                val msg = errorObj.optString("message").ifEmpty { "Provider returned a streaming error." }
                throw IllegalStateException(msg)
            }
            val choices = chunk.optJSONArray("choices") ?: continue
            if (choices.length() == 0) continue
            val first = choices.optJSONObject(0) ?: continue
            val delta = first.optJSONObject("delta") ?: first.optJSONObject("message") ?: continue

            val textDelta = extractContentString(delta.opt("content"))
            val reasoningDelta = extractContentString(
                delta.opt("reasoning_content") ?: delta.opt("reasoning")
            )
            if (textDelta.isNotEmpty() || reasoningDelta.isNotEmpty()) {
                contentBuf.append(textDelta)
                reasoningBuf.append(reasoningDelta)
                onDelta(textDelta, reasoningDelta)
            }
        }
    }

    private fun parseNonStreamingResponse(rawText: String): Pair<String, String> {
        val root = runCatching { JSONObject(rawText) }.getOrNull() ?: return "" to ""
        val choices = root.optJSONArray("choices") ?: return "" to ""
        if (choices.length() == 0) return "" to ""
        val message = choices.optJSONObject(0)?.optJSONObject("message") ?: return "" to ""
        val content = extractContentString(message.opt("content"))
        val reasoning = extractContentString(
            message.opt("reasoning_content") ?: message.opt("reasoning")
        )
        return content to reasoning
    }

    private fun extractContentString(value: Any?): String {
        if (value == null || value === JSONObject.NULL) return ""
        if (value is String) return value
        if (value is JSONArray) {
            val out = StringBuilder()
            for (i in 0 until value.length()) {
                val part = value.optJSONObject(i) ?: continue
                if (part.optString("type") == "text" || part.has("text")) {
                    out.append(part.optString("text"))
                }
            }
            return out.toString()
        }
        return ""
    }

    private fun formatHttpError(code: Int, rawBody: String, providerType: String): String {
        val serverMsg = runCatching {
            val obj = JSONObject(rawBody)
            obj.optJSONObject("error")?.optString("message")
                ?.ifEmpty { obj.optString("message") }
                .orEmpty()
        }.getOrDefault("").trim()

        return when (code) {
            401 -> "Unauthorized (401). Check your API key in Settings."
            403 -> if (providerType == "opencode") {
                "Access denied (403). Some OpenCode free-tier models restrict external clients; try an OpenRouter free model or Groq key."
            } else {
                "Access denied (403). ${serverMsg.ifEmpty { "Verify your API key permissions." }}"
            }
            404 -> "Endpoint or model not found (404). ${serverMsg.ifEmpty { "Double-check the base URL and model ID." }}"
            429 -> "Rate limit reached (429). ${serverMsg.ifEmpty { "Wait a moment or switch to another free model." }}"
            else -> if (serverMsg.isNotEmpty()) "Error $code: $serverMsg" else "Provider returned HTTP $code."
        }
    }

    private fun friendlyNetworkMessage(err: Throwable): String = when (err) {
        is UnknownHostException -> "Unable to reach the API server. Check your internet connection and base URL."
        is SocketTimeoutException -> "The provider took too long to respond. Please retry."
        else -> err.message?.takeIf { it.isNotBlank() } ?: "Connection failed. Please check your settings."
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

class CancelledStreamException(
    val partialContent: String,
    val partialReasoning: String,
) : Exception("Stream cancelled")
