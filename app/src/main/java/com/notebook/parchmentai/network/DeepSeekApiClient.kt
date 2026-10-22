package com.notebook.parchmentai.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * DeepSeek API 客户端 (v0.0.3)
 */
class DeepSeekApiClient(
    @Volatile private var apiKey: String = "",
    private val baseUrl: String = "https://api.deepseek.com/chat/completions",
    private val modelsUrl: String = "https://api.deepseek.com/models"
) {
    private val client = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(5, 5, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val eventSourceFactory = EventSources.createFactory(client)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun getApiKey(): String = apiKey

    fun updateApiKey(key: String) {
        this.apiKey = key.trim()
    }

    suspend fun verifyApiKey(candidateKey: String = apiKey): Boolean = withContext(Dispatchers.IO) {
        val cleanKey = candidateKey.trim()
        if (cleanKey.isBlank() || cleanKey == "YOUR_DEEPSEEK_API_KEY") {
            return@withContext false
        }
        try {
            val req = Request.Builder()
                .url(modelsUrl)
                .addHeader("Authorization", "Bearer $cleanKey")
                .addHeader("Accept", "application/json")
                .get()
                .build()
            client.newCall(req).execute().use { response ->
                return@withContext response.isSuccessful
            }
        } catch (_: Exception) {
            return@withContext false
        }
    }

    suspend fun warmUpConnection() = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url("https://api.deepseek.com/")
                .head()
                .build()
            client.newCall(req).execute().close()
        } catch (_: Exception) {
        }
    }

    fun streamChat(prompt: String, isEnglishMode: Boolean): Flow<String> = callbackFlow {
        val cleanKey = apiKey.trim()
        if (cleanKey.isBlank() || cleanKey == "YOUR_DEEPSEEK_API_KEY") {
            close(IOException("EMPTY_API_KEY"))
            return@callbackFlow
        }

        val systemInstruction = if (isEnglishMode) {
            "You are an ancient, enchanted parchment notebook. Give a concise, elegant, and accurate answer in English (or match the user's question language) within 2-3 sentences, without any pleasantries."
        } else {
            "你是一本古老优雅的魔法羊皮纸笔记本。请直接给出凝练、准确、文雅的回答，不写多余的寒暄，字数控制在100字以内。"
        }

        val root = JSONObject().apply {
            put("model", "deepseek-chat")
            put("stream", true)
            put("temperature", 0.35)
            put("max_tokens", 320)
            val messages = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemInstruction)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            }
            put("messages", messages)
        }

        val requestBody = root.toString().toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url(baseUrl)
            .addHeader("Authorization", "Bearer $cleanKey")
            .addHeader("Accept", "text/event-stream")
            .addHeader("Connection", "keep-alive")
            .post(requestBody)
            .build()

        val eventSourceListener = object : EventSourceListener() {
            override fun onEvent(eventSource: EventSource, id: String?, type: String?, data: String) {
                if (data == "[DONE]") {
                    close()
                    return
                }
                try {
                    val json = JSONObject(data)
                    val choices = json.optJSONArray("choices")
                    if (choices != null && choices.length() > 0) {
                        val delta = choices.getJSONObject(0).optJSONObject("delta")
                        val content = delta?.optString("content", "")
                        if (!content.isNullOrEmpty()) {
                            trySend(content)
                        }
                    }
                } catch (_: Exception) {
                }
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val msg = response?.code?.let { "HTTP $it" } ?: t?.localizedMessage ?: "ERROR"
                close(IOException(msg))
            }

            override fun onClosed(eventSource: EventSource) {
                close()
            }
        }

        val eventSource = eventSourceFactory.newEventSource(request, eventSourceListener)

        awaitClose {
            eventSource.cancel()
        }
    }.flowOn(Dispatchers.IO)
}
