package com.example.aiassistant.core.ai

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random

/**
 * Thin wrapper around the Gemini REST API (generateContent) supporting text and
 * image+text requests. Uses exponential backoff for transient errors and strict
 * per-request timeouts (15 s for text; longer only for vision/Pro, see below).
 */
class GeminiClient(private val apiKey: String) {

    enum class Model(val id: String) {
        FLASH("gemini-2.5-flash"),
        PRO("gemini-2.5-pro")
    }

    class GeminiException(
        message: String,
        val code: Int = -1,
        val retryable: Boolean = false
    ) : IOException(message)

    suspend fun generateText(
        prompt: String,
        system: String? = null,
        model: Model = Model.FLASH,
        maxOutputTokens: Int = 1024,
        temperature: Double = 0.7,
        thinking: Boolean = false,
        json: Boolean = false,
        timeoutMs: Int = TEXT_TIMEOUT_MS
    ): Result<String> = generate(
        system = system, prompt = prompt, image = null, mime = null, model = model,
        maxOutputTokens = maxOutputTokens, temperature = temperature,
        thinking = thinking, json = json, timeoutMs = timeoutMs
    )

    suspend fun generateWithImage(
        prompt: String,
        imageBytes: ByteArray,
        mimeType: String,
        system: String? = null,
        model: Model = Model.FLASH,
        maxOutputTokens: Int = 4096,
        timeoutMs: Int = VISION_TIMEOUT_MS
    ): Result<String> = generate(
        system = system, prompt = prompt, image = imageBytes, mime = mimeType, model = model,
        maxOutputTokens = maxOutputTokens, temperature = 0.4,
        thinking = true, json = false, timeoutMs = timeoutMs
    )

    private suspend fun generate(
        system: String?,
        prompt: String,
        image: ByteArray?,
        mime: String?,
        model: Model,
        maxOutputTokens: Int,
        temperature: Double,
        thinking: Boolean,
        json: Boolean,
        timeoutMs: Int
    ): Result<String> = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            return@withContext Result.failure(GeminiException("Gemini API key is not set"))
        }
        val body = buildBody(system, prompt, image, mime, model, maxOutputTokens, temperature, thinking, json)
        var lastError: Throwable? = null
        var attempt = 0
        while (attempt < MAX_ATTEMPTS) {
            try {
                return@withContext Result.success(post(model, body, timeoutMs))
            } catch (e: CancellationException) {
                throw e
            } catch (e: GeminiException) {
                lastError = e
                if (!e.retryable) break
            } catch (e: IOException) {
                lastError = e // timeouts, dropped connections
            }
            attempt++
            if (attempt < MAX_ATTEMPTS) {
                delay((1000L shl (attempt - 1)) + Random.nextLong(0, 250))
            }
        }
        Result.failure(lastError ?: GeminiException("Unknown Gemini error"))
    }

    private fun buildBody(
        system: String?,
        prompt: String,
        image: ByteArray?,
        mime: String?,
        model: Model,
        maxOutputTokens: Int,
        temperature: Double,
        thinking: Boolean,
        json: Boolean
    ): String {
        val parts = JSONArray()
        if (image != null && mime != null) {
            parts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", mime)
                        .put("data", Base64.encodeToString(image, Base64.NO_WRAP))
                )
            )
        }
        parts.put(JSONObject().put("text", prompt))

        val gen = JSONObject()
            .put("maxOutputTokens", maxOutputTokens)
            .put("temperature", temperature)
        if (json) gen.put("responseMimeType", "application/json")
        // Flash can skip "thinking" for fast, cheap replies; Pro always thinks.
        if (model == Model.FLASH && !thinking) {
            gen.put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
        }

        val root = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", gen)
        if (!system.isNullOrBlank()) {
            root.put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system)))
            )
        }
        return root.toString()
    }

    private fun post(model: Model, body: String, timeoutMs: Int): String {
        val url = URL("https://generativelanguage.googleapis.com/v1beta/models/${model.id}:generateContent")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code !in 200..299) {
                throw GeminiException(
                    "Gemini error $code: ${extractError(text)}",
                    code = code,
                    retryable = code == 429 || code >= 500
                )
            }
            return parseResponse(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun extractError(raw: String): String = try {
        JSONObject(raw).optJSONObject("error")?.optString("message").orEmpty().ifBlank { raw.take(160) }
    } catch (e: JSONException) {
        raw.take(160)
    }

    private fun parseResponse(raw: String): String {
        val json = try {
            JSONObject(raw)
        } catch (e: JSONException) {
            throw GeminiException("Unreadable response from Gemini")
        }
        val block = json.optJSONObject("promptFeedback")?.optString("blockReason").orEmpty()
        if (block.isNotBlank()) throw GeminiException("Request blocked by Gemini safety filters ($block)")

        val candidate = json.optJSONArray("candidates")?.optJSONObject(0)
            ?: throw GeminiException("Gemini returned no candidates")
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                if (!p.optBoolean("thought", false)) sb.append(p.optString("text", ""))
            }
        }
        val text = sb.toString().trim()
        if (text.isEmpty()) {
            throw GeminiException("Gemini returned an empty answer (${candidate.optString("finishReason", "unknown")})")
        }
        return text
    }

    companion object {
        const val TEXT_TIMEOUT_MS = 15_000
        const val VISION_TIMEOUT_MS = 45_000
        private const val MAX_ATTEMPTS = 3
    }
}
