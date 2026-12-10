package com.notebook.parchmentai.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class ReplyFailure {
    MISSING_KEY, AUTHENTICATION, BALANCE, RATE_LIMIT, TIMEOUT, NETWORK, SERVICE, INCOMPLETE;

    companion object {
        fun fromHttp(status: Int): ReplyFailure = when (status) {
            401 -> AUTHENTICATION
            402 -> BALANCE
            408, 504 -> TIMEOUT
            429 -> RATE_LIMIT
            else -> SERVICE
        }
    }
}

class DeepSeekException(val failure: ReplyFailure, cause: Throwable? = null) :
    IOException(failure.name, cause)

class DeepSeekApiClient(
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

    suspend fun verifyApiKey(key: String): ReplyFailure? {
        if (!isValidHeaderValue(key)) return ReplyFailure.AUTHENTICATION
        val request = Request.Builder()
            .url(modelsUrl)
            .header("Authorization", "Bearer $key")
            .get()
            .build()
        return try {
            val status = responseCode(request)
            if (status in 200..299) null else ReplyFailure.fromHttp(status)
        } catch (error: IOException) {
            transportFailure(error)
        }
    }

    suspend fun warmUpConnection() {
        try {
            responseCode(Request.Builder().url(baseUrl).head().build())
        } catch (_: IOException) {
            // A subsequent reply request can still establish its own connection.
        }
    }

    private suspend fun responseCode(request: Request): Int = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                response.use { continuation.resume(it.code) }
            }
        })
    }

    fun streamChat(key: String, prompt: String, isEnglishMode: Boolean): Flow<String> = callbackFlow {
        if (!isValidHeaderValue(key)) {
            close(DeepSeekException(ReplyFailure.AUTHENTICATION))
            return@callbackFlow
        }

        val systemInstruction = if (isEnglishMode) {
            "You are a smart, natural, and helpful peer. Answer questions directly in a casual, clear, everyday tone—avoid archaic, overly poetic, or pretentious phrasing, skip pleasantries, and keep it concise within 2-3 sentences."
        } else {
            "你是一个聪明、自然、靠谱的同辈朋友。请用日常、简洁、直接的现代口吻回答问题，不端架子、不用古风或矫揉造作的文艺腔，不写多余寒暄，字数控制在100字以内。"
        }

        val root = JSONObject().apply {
            put("model", "deepseek-flash")
            put("thinking", JSONObject().put("type", "disabled"))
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
            .addHeader("Authorization", "Bearer $key")
            .addHeader("Accept", "text/event-stream")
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
                    val delta = choices?.optJSONObject(0)?.optJSONObject("delta")
                    val content = delta?.opt("content") as? String
                    if (!content.isNullOrEmpty() && trySend(content).isFailure) {
                        close(DeepSeekException(ReplyFailure.INCOMPLETE))
                    }
                } catch (error: JSONException) {
                    close(DeepSeekException(ReplyFailure.INCOMPLETE, error))
                }
            }

            override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                val failure = when {
                    response != null && !response.isSuccessful -> ReplyFailure.fromHttp(response.code)
                    t is IOException -> transportFailure(t)
                    else -> ReplyFailure.INCOMPLETE
                }
                close(DeepSeekException(failure, t))
            }

            override fun onClosed(eventSource: EventSource) {
                close(DeepSeekException(ReplyFailure.INCOMPLETE))
            }
        }

        val eventSource = eventSourceFactory.newEventSource(request, eventSourceListener)

        awaitClose {
            eventSource.cancel()
        }
    }.flowOn(Dispatchers.IO)
}

private fun transportFailure(error: IOException): ReplyFailure =
    if (error is SocketTimeoutException) ReplyFailure.TIMEOUT else ReplyFailure.NETWORK

private fun isValidHeaderValue(key: String) =
    key.isNotEmpty() && key != "YOUR_DEEPSEEK_API_KEY" && key.all { it in '!'..'~' }
