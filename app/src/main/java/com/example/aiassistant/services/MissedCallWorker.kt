package com.example.aiassistant.services

import android.content.Context
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.example.aiassistant.Channels
import com.example.aiassistant.R
import com.example.aiassistant.actions.ActionDispatcher
import com.example.aiassistant.core.AssistantSettings
import com.example.aiassistant.core.ResponderMode
import com.example.aiassistant.core.VipContact
import com.example.aiassistant.core.ai.GeminiClient
import com.example.aiassistant.core.ai.PromptBuilder
import com.example.aiassistant.core.memory.MemoryManager
import kotlinx.coroutines.flow.first

/** Automated missed-call responder (Driving / Meeting / Sleeping). */
class MissedCallWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val number = inputData.getString(KEY_NUMBER).orEmpty()
        val settings = AssistantSettings(ctx)

        val mode = settings.responderModeNow()
        if (mode == ResponderMode.OFF) return Result.success()
        if (VipContact.digits(number).length < 5) return Result.success() // hidden / unknown caller

        // Cooldown: never auto-reply to the same caller twice within 2 hours.
        val digits = VipContact.digits(number).takeLast(10)
        val prefs = ctx.getSharedPreferences("responder_cooldown", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(digits, 0L) < COOLDOWN_MS) return Result.success()

        val memory = MemoryManager.get(ctx)
        val vip = settings.vips.first().firstOrNull { it.matchesNumber(number) }
        // The phone number is never sent to the LLM, only a label.
        val label = vip?.name?.ifBlank { null } ?: "An unknown caller"

        val fallback = "Hi, I can't talk right now (I'm ${mode.phrase}). I'll get back to you as soon as I can."
        var text = fallback
        val apiKey = settings.apiKeyNow().trim()
        if (apiKey.isNotBlank()) {
            val prompts = PromptBuilder(memory)
            val system = prompts.replySystemPrompt(
                sender = label, incoming = "missed call", isVip = vip != null, mode = mode, auto = true
            )
            GeminiClient(apiKey).generateText(
                prompt = prompts.missedCallUserPrompt(label, mode),
                system = system,
                maxOutputTokens = 200
            ).onSuccess { text = it.trim().ifBlank { fallback } }
        }

        // Prefer replying inside the caller's recent WhatsApp/Messages thread, else SMS.
        val cached = ReplyCache.findByNumber(number)
        val sent = if (cached != null) ActionDispatcher.sendReply(ctx, cached, text)
        else ActionDispatcher.sendSms(ctx, number, text)

        if (sent.isSuccess) {
            prefs.edit().putLong(digits, now).apply()
            val via = if (cached != null) cached.appLabel else "SMS"
            memory.logEpisode("call", "Missed call from $label (${mode.label}); auto-replied via $via")
        } else {
            memory.logEpisode("call", "Missed call from $label; auto-reply failed")
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        Channels.ensure(applicationContext)
        val notification = NotificationCompat.Builder(applicationContext, Channels.WORK)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Replying to a missed call…")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .build()
        return ForegroundInfo(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    companion object {
        const val KEY_NUMBER = "number"
        private const val NOTIF_ID = 1003
        private const val COOLDOWN_MS = 2 * 60 * 60 * 1000L
    }
}
