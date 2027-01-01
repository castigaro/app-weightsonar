package com.appsonar.weightsonar.api

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.appsonar.common.llm.ProviderSettings
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.TimeUnit

/** Aufruf-Parameter je Modell und Fehlertexte, gegen einen lokalen Server. */
@RunWith(RobolectricTestRunner::class)
class LlmClientTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val echterClient = LlmClient.client
    private lateinit var server: MockWebServer

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        LlmClient.anthropicUrl = server.url("/anthropic").toString()
        LlmClient.openAiUrl = server.url("/openai").toString()
        LlmClient.client = OkHttpClient.Builder()
            .readTimeout(500, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()
    }

    @After
    fun teardown() {
        LlmClient.client = echterClient
        server.shutdown()
    }

    private fun nutze(provider: String, model: String) = ProviderSettings.save(
        context,
        primaryProvider = provider,
        anthropicKey = "k", anthropicModel = model, anthropicEnabled = true,
        openaiKey = "k", openaiModel = model, openaiEnabled = true,
    )

    private fun anthropic(text: String, stopReason: String = "end_turn") = MockResponse().setBody(
        JSONObject()
            .put("stop_reason", stopReason)
            .put("content", JSONArray()
                .put(JSONObject().put("type", "thinking").put("thinking", ""))
                .put(JSONObject().put("type", "text").put("text", text)))
            .toString(),
    )

    private fun openAi(text: String) = MockResponse().setBody(
        JSONObject()
            .put("choices", JSONArray().put(JSONObject()
                .put("finish_reason", "stop")
                .put("message", JSONObject().put("role", "assistant").put("content", text))))
            .toString(),
    )

    private fun anfrage(): String = LlmClient.request(context, "System", "Frage")

    private fun errorMessage(): String {
        val e = runCatching { anfrage() }.exceptionOrNull()
        assertTrue("war: $e", e is LlmClient.ApiException)
        return e!!.message!!
    }

    private fun sentBody() = JSONObject(server.takeRequest().body.readUtf8())

    @Test
    fun `Sonnet 5 fragt ohne Denkphase an`() {
        nutze(ProviderSettings.PROVIDER_ANTHROPIC, "claude-sonnet-5")
        server.enqueue(anthropic("Antwort"))

        assertEquals("Antwort", anfrage())

        val body = sentBody()
        assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        assertEquals(2048, body.getInt("max_tokens"))
    }

    @Test
    fun `Sonnet 5_6 denkt sparsam und bekommt eine Token-Reserve`() {
        nutze(ProviderSettings.PROVIDER_ANTHROPIC, "claude-sonnet-5-6")
        server.enqueue(anthropic("Antwort"))

        anfrage()

        val body = sentBody()
        assertEquals("low", body.getJSONObject("output_config").getString("effort"))
        assertTrue(body.getInt("max_tokens") > 2048)
    }

    @Test
    fun `gespeichertes GPT-4o-mini wechselt auf den Nachfolger`() {
        nutze(ProviderSettings.PROVIDER_OPENAI, "gpt-4o-mini")
        server.enqueue(openAi("Antwort"))

        assertEquals("Antwort", anfrage())

        val body = sentBody()
        assertEquals("gpt-6-luna", body.getString("model"))
        assertEquals(2048, body.getInt("max_completion_tokens"))
        assertFalse(body.has("max_tokens"))
    }

    @Test
    fun `Zeitueberschreitung meldet sich im Klartext`() {
        nutze(ProviderSettings.PROVIDER_ANTHROPIC, "claude-sonnet-5")
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        assertTrue(errorMessage().contains("Zeitüberschreitung"))
    }

    @Test
    fun `abgeschnittene Antwort wird erkannt`() {
        nutze(ProviderSettings.PROVIDER_ANTHROPIC, "claude-sonnet-5")
        server.enqueue(anthropic("{\"halb\":", stopReason = "max_tokens"))

        assertTrue(errorMessage().contains("abgeschnitten"))
    }
}
