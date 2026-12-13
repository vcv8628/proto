package com.example.aiassistant.core

import android.content.Context
import com.example.aiassistant.BuildConfig
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsStore by preferencesDataStore(name = "assistant_settings")

enum class ResponderMode(val label: String, val phrase: String) {
    OFF("Off", ""),
    DRIVING("Driving", "driving"),
    MEETING("Meeting", "in a meeting"),
    SLEEPING("Sleeping", "asleep")
}

data class VipContact(val name: String, val number: String) {
    fun encode() = "$name|$number"

    fun matchesNumber(other: String): Boolean {
        val a = digits(number)
        val b = digits(other)
        return a.length >= 6 && b.length >= 6 && a.takeLast(10) == b.takeLast(10)
    }

    fun matchesName(other: String): Boolean =
        name.isNotBlank() && other.contains(name, ignoreCase = true)

    companion object {
        fun decode(s: String): VipContact {
            val i = s.indexOf('|')
            return if (i < 0) VipContact(s, "") else VipContact(s.substring(0, i), s.substring(i + 1))
        }

        fun digits(s: String): String = s.filter { it.isDigit() }
    }
}

class AssistantSettings(context: Context) {
    private val store = context.applicationContext.settingsStore

    private object Keys {
        val API_KEY = stringPreferencesKey("gemini_api_key")
        val AUTO_REPLY = booleanPreferencesKey("auto_reply")
        val MODE = stringPreferencesKey("responder_mode")
        val VIPS = stringSetPreferencesKey("vip_contacts")
        val GROUPS = stringSetPreferencesKey("allowed_groups")
        val PRO_SCREEN = booleanPreferencesKey("pro_for_screen")
    }

    val apiKey: Flow<String> = store.data.map { p ->
        p[Keys.API_KEY]?.takeIf { it.isNotBlank() } ?: BuildConfig.DEFAULT_GEMINI_KEY
    }
    val autoReply: Flow<Boolean> = store.data.map { it[Keys.AUTO_REPLY] ?: false }
    val proScreen: Flow<Boolean> = store.data.map { it[Keys.PRO_SCREEN] ?: false }
    val responderMode: Flow<ResponderMode> = store.data.map { p ->
        runCatching { ResponderMode.valueOf(p[Keys.MODE] ?: "OFF") }.getOrDefault(ResponderMode.OFF)
    }
    val vips: Flow<List<VipContact>> = store.data.map { p ->
        (p[Keys.VIPS] ?: emptySet()).map { VipContact.decode(it) }.sortedBy { it.name.lowercase() }
    }
    val allowedGroups: Flow<List<String>> = store.data.map { p ->
        (p[Keys.GROUPS] ?: emptySet()).sortedBy { it.lowercase() }
    }

    suspend fun apiKeyNow(): String = apiKey.first()
    suspend fun autoReplyNow(): Boolean = autoReply.first()
    suspend fun responderModeNow(): ResponderMode = responderMode.first()
    suspend fun proScreenNow(): Boolean = proScreen.first()

    suspend fun setApiKey(key: String) = store.edit { it[Keys.API_KEY] = key.trim() }
    suspend fun setAutoReply(on: Boolean) = store.edit { it[Keys.AUTO_REPLY] = on }
    suspend fun setProScreen(on: Boolean) = store.edit { it[Keys.PRO_SCREEN] = on }
    suspend fun setResponderMode(mode: ResponderMode) = store.edit { it[Keys.MODE] = mode.name }

    suspend fun addVip(vip: VipContact) = store.edit {
        val clean = VipContact(vip.name.replace("|", " ").trim(), vip.number.trim())
        if (clean.name.isNotBlank() || clean.number.isNotBlank()) {
            it[Keys.VIPS] = (it[Keys.VIPS] ?: emptySet()) + clean.encode()
        }
    }

    suspend fun removeVip(vip: VipContact) = store.edit {
        it[Keys.VIPS] = (it[Keys.VIPS] ?: emptySet()) - vip.encode()
    }

    suspend fun addGroup(name: String) = store.edit {
        val n = name.trim()
        if (n.isNotBlank()) it[Keys.GROUPS] = (it[Keys.GROUPS] ?: emptySet()) + n
    }

    suspend fun removeGroup(name: String) = store.edit {
        it[Keys.GROUPS] = (it[Keys.GROUPS] ?: emptySet()) - name
    }
}
