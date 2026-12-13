package com.example.aiassistant.core

import com.example.aiassistant.core.ai.GeminiClient
import java.net.SocketTimeoutException
import java.net.UnknownHostException

fun Throwable.friendly(): String = when {
    this is GeminiClient.GeminiException && code == 429 ->
        "Gemini is rate-limiting requests. Try again in a minute."
    this is GeminiClient.GeminiException && (code == 400 || code == 401 || code == 403) ->
        "Gemini rejected the request. Check that your API key is valid. ($message)"
    this is SocketTimeoutException -> "Gemini took too long to respond. Try again."
    this is UnknownHostException -> "No internet connection."
    else -> message ?: "Something went wrong."
}
