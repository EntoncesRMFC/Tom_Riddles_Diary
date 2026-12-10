package com.notebook.parchmentai.network

import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test

class DeepSeekApiClientTest {
    @get:Rule val server = MockWebServer()

    private fun client() = DeepSeekApiClient(
        baseUrl = server.url("/chat/completions").toString(),
        modelsUrl = server.url("/models").toString()
    )

    @Test
    fun concurrentRepliesKeepTheirOwnQuestionAndCredentials() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val body = JSONObject(request.body.readUtf8())
                val question = body.getJSONArray("messages").getJSONObject(1).getString("content")
                if (body.getString("model") != "deepseek-flash" ||
                    body.getJSONObject("thinking").getString("type") != "disabled" ||
                    request.getHeader("Authorization") != "Bearer key-$question"
                ) return MockResponse().setResponseCode(400)
                return stream("reply-", question, done = true)
            }
        }
        val client = client()
        withTimeout(5_000) {
            val first = async { client.streamChat("key-first", "first", false).toList().joinToString("") }
            val second = async { client.streamChat("key-second", "second", true).toList().joinToString("") }
            assertEquals("reply-first", first.await())
            assertEquals("reply-second", second.await())
        }
    }

    @Test
    fun distinguishesAuthenticationFromBalanceLimitTimeoutAndServiceErrors() = runBlocking {
        val client = client()
        for ((status, failure) in listOf(
            401 to ReplyFailure.AUTHENTICATION,
            402 to ReplyFailure.BALANCE,
            429 to ReplyFailure.RATE_LIMIT,
            504 to ReplyFailure.TIMEOUT,
            503 to ReplyFailure.SERVICE
        )) {
            server.enqueue(MockResponse().setResponseCode(status))
            assertEquals(failure, client.verifyApiKey("key"))
            server.enqueue(MockResponse().setResponseCode(status))
            assertStreamFailure(failure, client)
        }
        server.enqueue(MockResponse())
        assertNull(client.verifyApiKey("key"))
    }

    @Test
    fun aTruncatedReplyKeepsItsTextAndReportsFailure() = runBlocking {
        server.enqueue(stream("partial", done = false))
        val received = mutableListOf<String>()
        try {
            client().streamChat("key", "question", false).toList(received)
            fail("Expected an incomplete reply")
        } catch (error: DeepSeekException) {
            assertEquals(ReplyFailure.INCOMPLETE, error.failure)
        }
        assertEquals(listOf("partial"), received)
    }

    private suspend fun assertStreamFailure(failure: ReplyFailure, client: DeepSeekApiClient) {
        try {
            client.streamChat("key", "question", false).toList()
            fail("Expected $failure")
        } catch (error: DeepSeekException) {
            assertEquals(failure, error.failure)
        }
    }

    private fun stream(vararg chunks: String, done: Boolean): MockResponse {
        val events = buildString {
            append("data: {\"choices\":[{\"delta\":{\"content\":null}}]}\n\n")
            for (chunk in chunks) {
                append("data: {\"choices\":[{\"delta\":{\"content\":${JSONObject.quote(chunk)}}}]}\n\n")
            }
            if (done) append("data: [DONE]\n\n")
        }
        return MockResponse().setHeader("Content-Type", "text/event-stream").setBody(events)
    }
}
