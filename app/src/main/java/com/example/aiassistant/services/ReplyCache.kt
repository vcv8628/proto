package com.example.aiassistant.services

import android.app.Notification
import com.example.aiassistant.core.VipContact
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class CachedMessage(
    val key: String,
    val sender: String,
    val text: String,
    val packageName: String,
    val action: Notification.Action,
    val receivedAt: Long
) {
    val appLabel: String
        get() = when (packageName) {
            "com.whatsapp", "com.whatsapp.w4b" -> "WhatsApp"
            "org.telegram.messenger" -> "Telegram"
            "org.thoughtcrime.securesms" -> "Signal"
            else -> "Messages"
        }
}

/** Short-lived (10 min TTL) cache of reply actions taken from notifications. */
object ReplyCache {
    const val TTL_MS = 10 * 60 * 1000L

    private val map = LinkedHashMap<String, CachedMessage>()
    private val sentAt = HashMap<String, Long>()
    private val autoAt = HashMap<String, Long>()
    private val _messages = MutableStateFlow<List<CachedMessage>>(emptyList())
    val messages: StateFlow<List<CachedMessage>> = _messages

    @Synchronized
    fun put(m: CachedMessage) {
        purgeLocked()
        map.remove(m.key)
        map[m.key] = m
        publish()
    }

    @Synchronized
    fun get(key: String): CachedMessage? {
        purgeLocked()
        return map[key]
    }

    @Synchronized
    fun remove(key: String) {
        map.remove(key)
        publish()
    }

    @Synchronized
    fun purge() {
        purgeLocked()
        publish()
    }

    @Synchronized
    fun findByNumber(number: String): CachedMessage? {
        purgeLocked()
        val d = VipContact.digits(number)
        if (d.length < 6) return null
        return map.values.lastOrNull { VipContact.digits(it.sender).takeLast(10) == d.takeLast(10) }
    }

    @Synchronized
    fun markSent(key: String) {
        sentAt[key] = System.currentTimeMillis()
    }

    @Synchronized
    fun sentWithin(key: String, ms: Long): Boolean =
        System.currentTimeMillis() - (sentAt[key] ?: 0L) < ms

    /** Returns true (and records it) when an auto-reply to [key] is allowed now. */
    @Synchronized
    fun tryStartAutoReply(key: String, cooldownMs: Long): Boolean {
        val now = System.currentTimeMillis()
        if (now - (autoAt[key] ?: 0L) < cooldownMs) return false
        autoAt[key] = now
        return true
    }

    private fun purgeLocked() {
        val cutoff = System.currentTimeMillis() - TTL_MS
        map.entries.removeAll { it.value.receivedAt < cutoff }
    }

    private fun publish() {
        _messages.value = map.values.sortedByDescending { it.receivedAt }
    }
}
