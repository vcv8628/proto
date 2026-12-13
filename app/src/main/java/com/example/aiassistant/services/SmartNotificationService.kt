package com.example.aiassistant.services

import android.app.Notification
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.aiassistant.actions.ActionDispatcher
import com.example.aiassistant.core.AssistantSettings
import com.example.aiassistant.core.ai.GeminiClient
import com.example.aiassistant.core.ai.PromptBuilder
import com.example.aiassistant.core.memory.MemoryManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/** Rule 1: aggressive local pre-filtering. The LLM is only called for real human messages. */
object NotificationFilter {
    private val ALLOWED_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.mms",
        "org.telegram.messenger",
        "org.thoughtcrime.securesms"
    )
    private val NOISE_TEXT = Regex(
        "^(\\d+ (new )?messages?( from \\d+ chats?)?|checking for new messages|you have new messages|whatsapp web.*)$",
        RegexOption.IGNORE_CASE
    )
    private val PROMO_OR_OTP = Regex(
        "\\b(otp|one[- ]time password|verification code|% off|discount|coupon|cashback|promo|unsubscribe|sale ends)\\b",
        RegexOption.IGNORE_CASE
    )

    class Parsed(val key: String, val sender: String, val text: String, val action: Notification.Action)

    fun parse(sbn: StatusBarNotification, allowedGroups: List<String>): Parsed? {
        if (sbn.packageName !in ALLOWED_PACKAGES) return null
        val n = sbn.notification ?: return null
        if ((n.flags and Notification.FLAG_ONGOING_EVENT) != 0) return null
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return null
        if (n.category in setOf(
                Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS,
                Notification.CATEGORY_SYSTEM, Notification.CATEGORY_SERVICE,
                Notification.CATEGORY_PROMO, Notification.CATEGORY_STATUS
            )
        ) return null

        val extras: Bundle = n.extras ?: return null
        val conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
        val isGroup = extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) ||
            !conversationTitle.isNullOrBlank()
        val title = (if (isGroup) conversationTitle else null)
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        if (title.isNullOrBlank()) return null
        if (isGroup && allowedGroups.none { title.contains(it, ignoreCase = true) }) return null

        @Suppress("DEPRECATION")
        val latest = (extras.getParcelableArray(Notification.EXTRA_MESSAGES)?.lastOrNull() as? Bundle)
            ?.getCharSequence("text")
        val text = (latest ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim()
        if (text.isNullOrBlank()) return null
        if (NOISE_TEXT.matches(text) || PROMO_OR_OTP.containsMatchIn(text)) return null

        val replyActions = n.actions.orEmpty().filter { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val action = replyActions.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY }
            ?: replyActions.firstOrNull()
            ?: return null

        return Parsed("${sbn.packageName}|$title", title, text, action)
    }
}

class SmartNotificationService : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lastSeen = ConcurrentHashMap<String, String>()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        scope.launch {
            val settings = AssistantSettings(applicationContext)
            val parsed = NotificationFilter.parse(sbn, settings.allowedGroups.first()) ?: return@launch

            // WhatsApp re-posts identical notifications; de-duplicate on text + message time.
            @Suppress("DEPRECATION")
            val signature = parsed.text + "|" + sbn.notification.`when`
            if (lastSeen.put(parsed.key, signature) == signature) return@launch
            // Ignore the notification update caused by our own reply.
            if (ReplyCache.sentWithin(parsed.key, 15_000)) return@launch

            val msg = CachedMessage(
                key = parsed.key,
                sender = parsed.sender,
                text = parsed.text,
                packageName = sbn.packageName,
                action = parsed.action,
                receivedAt = System.currentTimeMillis()
            )
            ReplyCache.put(msg)
            val memory = MemoryManager.get(applicationContext)
            memory.addTurn(msg.sender, fromUser = false, text = msg.text)
            memory.logEpisode(msg.appLabel.lowercase(), "Message from ${msg.sender} on ${msg.appLabel}")

            if (settings.autoReplyNow()) autoReply(settings, msg)
        }
    }

    private suspend fun autoReply(settings: AssistantSettings, msg: CachedMessage) {
        // 60 s per-sender cooldown stops reply loops and flooding.
        if (!ReplyCache.tryStartAutoReply(msg.key, 60_000)) return
        val apiKey = settings.apiKeyNow().trim()
        if (apiKey.isBlank()) return
        val memory = MemoryManager.get(applicationContext)
        val prompts = PromptBuilder(memory)
        val isVip = settings.vips.first().any { it.matchesName(msg.sender) || it.matchesNumber(msg.sender) }
        val system = prompts.replySystemPrompt(
            sender = msg.sender,
            incoming = msg.text,
            isVip = isVip,
            mode = settings.responderModeNow(),
            auto = true
        )
        GeminiClient(apiKey).generateText(
            prompt = prompts.replyUserPrompt(msg.sender, msg.text),
            system = system,
            maxOutputTokens = 300
        ).onSuccess { reply ->
            ActionDispatcher.sendReply(applicationContext, msg, reply)
        }
    }

    override fun onListenerDisconnected() {
        lastSeen.clear()
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
