package com.example.aiassistant.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.aiassistant.actions.ActionDispatcher
import com.example.aiassistant.core.AssistantSettings
import com.example.aiassistant.core.ResponderMode
import com.example.aiassistant.core.VipContact
import com.example.aiassistant.core.ai.GeminiClient
import com.example.aiassistant.core.ai.PromptBuilder
import com.example.aiassistant.core.friendly
import com.example.aiassistant.core.memory.MemoryConsolidatorWorker
import com.example.aiassistant.core.memory.MemoryManager
import com.example.aiassistant.services.CachedMessage
import com.example.aiassistant.services.ReplyCache
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

class AssistantViewModel(app: Application) : AndroidViewModel(app) {

    private val ctx: Context = app.applicationContext
    private val settings = AssistantSettings(ctx)
    val memory: MemoryManager = MemoryManager.get(ctx)

    private fun <T> Flow<T>.eager(initial: T): StateFlow<T> =
        stateIn(viewModelScope, SharingStarted.Eagerly, initial)

    val apiKey = settings.apiKey.eager("")
    val autoReply = settings.autoReply.eager(false)
    val mode = settings.responderMode.eager(ResponderMode.OFF)
    val vips = settings.vips.eager(emptyList())
    val groups = settings.allowedGroups.eager(emptyList())
    val proScreen = settings.proScreen.eager(false)
    val facts = memory.facts.eager(emptyList())
    val episodes = memory.episodes.eager(emptyList())
    val messages: StateFlow<List<CachedMessage>> = ReplyCache.messages

    private val _notice = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notice: SharedFlow<String> = _notice
    fun say(message: String) {
        _notice.tryEmit(message)
    }

    // ---------------------------------------------------------------- settings
    fun saveApiKey(key: String) = viewModelScope.launch {
        settings.setApiKey(key)
        say(if (key.isBlank()) "API key cleared" else "API key saved")
    }

    fun setAutoReply(on: Boolean) = viewModelScope.launch { settings.setAutoReply(on) }
    fun setProScreen(on: Boolean) = viewModelScope.launch { settings.setProScreen(on) }
    fun setMode(m: ResponderMode) = viewModelScope.launch { settings.setResponderMode(m) }
    fun addVip(name: String, number: String) = viewModelScope.launch { settings.addVip(VipContact(name, number)) }
    fun removeVip(v: VipContact) = viewModelScope.launch { settings.removeVip(v) }
    fun addGroup(name: String) = viewModelScope.launch { settings.addGroup(name) }
    fun removeGroup(name: String) = viewModelScope.launch { settings.removeGroup(name) }

    private suspend fun client(): GeminiClient? {
        val key = settings.apiKeyNow().trim()
        return if (key.isBlank()) null else GeminiClient(key)
    }

    // ----------------------------------------------------------- reply drafts
    data class DraftState(
        val text: String = "",
        val original: String = "",
        val loading: Boolean = false,
        val error: String? = null
    )

    private val _drafts = MutableStateFlow<Map<String, DraftState>>(emptyMap())
    val drafts: StateFlow<Map<String, DraftState>> = _drafts.asStateFlow()

    private fun updateDraft(key: String, f: (DraftState) -> DraftState) {
        _drafts.update { it + (key to f(it[key] ?: DraftState())) }
    }

    fun draftReply(msg: CachedMessage) = viewModelScope.launch {
        updateDraft(msg.key) { it.copy(loading = true, error = null) }
        val client = client()
        if (client == null) {
            updateDraft(msg.key) { it.copy(loading = false, error = "Add your Gemini API key in Setup first.") }
            return@launch
        }
        val prompts = PromptBuilder(memory)
        val isVip = vips.value.any { it.matchesName(msg.sender) || it.matchesNumber(msg.sender) }
        val system = prompts.replySystemPrompt(msg.sender, msg.text, isVip, mode.value, auto = false)
        client.generateText(
            prompt = prompts.replyUserPrompt(msg.sender, msg.text),
            system = system,
            maxOutputTokens = 300
        ).onSuccess { reply ->
            val t = reply.trim()
            updateDraft(msg.key) { DraftState(text = t, original = t) }
        }.onFailure { e ->
            updateDraft(msg.key) { it.copy(loading = false, error = e.friendly()) }
        }
    }

    fun editDraft(key: String, text: String) = updateDraft(key) { it.copy(text = text) }

    fun discardDraft(key: String) {
        _drafts.update { it - key }
    }

    fun sendDraft(msg: CachedMessage) = viewModelScope.launch {
        val draft = _drafts.value[msg.key] ?: return@launch
        ActionDispatcher.sendReply(ctx, msg, draft.text)
            .onSuccess {
                say("Reply sent to ${msg.sender}")
                discardDraft(msg.key)
                ReplyCache.remove(msg.key)
                // Memory evolution: learn from the user's edits to the AI draft.
                if (draft.original.isNotBlank() && draft.original.trim() != draft.text.trim()) {
                    client()?.let { memory.learnFromEdit(it, msg.sender, draft.original, draft.text) }
                }
            }
            .onFailure { say(it.message ?: "Couldn't send the reply.") }
    }

    // ------------------------------------------------------------------ email
    data class EmailState(
        val to: String = "",
        val instruction: String = "",
        val subject: String = "",
        val body: String = "",
        val loading: Boolean = false
    )

    private val _email = MutableStateFlow(EmailState())
    val email: StateFlow<EmailState> = _email.asStateFlow()
    fun updateEmail(f: (EmailState) -> EmailState) = _email.update(f)

    fun draftEmail() = viewModelScope.launch {
        val s = _email.value
        if (s.to.isBlank() || s.instruction.isBlank()) {
            say("Enter a recipient and what the email should say.")
            return@launch
        }
        val client = client() ?: run { say("Add your Gemini API key in Setup first."); return@launch }
        _email.update { it.copy(loading = true) }
        val prompts = PromptBuilder(memory)
        client.generateText(
            prompt = prompts.emailUserPrompt(s.to, s.instruction),
            system = prompts.emailSystemPrompt(s.instruction),
            maxOutputTokens = 800,
            json = true
        ).onSuccess { raw ->
            try {
                val json = JSONObject(raw.substring(raw.indexOf('{'), raw.lastIndexOf('}') + 1))
                _email.update {
                    it.copy(subject = json.optString("subject"), body = json.optString("body"), loading = false)
                }
            } catch (e: Exception) {
                _email.update { it.copy(loading = false) }
                say("The AI reply wasn't in the expected format. Try again.")
            }
        }.onFailure { e ->
            _email.update { it.copy(loading = false) }
            say(e.friendly())
        }
    }

    fun sendEmail() = viewModelScope.launch {
        val s = _email.value
        if (s.to.isBlank() || s.subject.isBlank() || s.body.isBlank()) {
            say("Draft the email first.")
            return@launch
        }
        _email.update { it.copy(loading = true) }
        ActionDispatcher.sendEmail(ctx, s.to.trim(), s.subject.trim(), s.body)
            .onSuccess {
                _email.value = EmailState()
                say("Email sent")
            }
            .onFailure {
                _email.update { st -> st.copy(loading = false) }
                say(it.message ?: "Couldn't send the email.")
            }
    }

    // ----------------------------------------------------------------- memory
    fun deleteFact(id: Long) = viewModelScope.launch { memory.deleteFact(id) }
    fun editFact(id: Long, rule: String) = viewModelScope.launch { memory.editFact(id, rule) }

    fun teach(statement: String) = viewModelScope.launch {
        val client = client() ?: run { say("Add your Gemini API key in Setup first."); return@launch }
        memory.learnFromStatement(client, statement)
            .onSuccess { n ->
                say(if (n > 0) "Learned $n new fact(s)" else "Nothing durable to remember in that.")
            }
            .onFailure { say(it.friendly()) }
    }

    fun consolidateNow() {
        WorkManager.getInstance(ctx).enqueue(OneTimeWorkRequestBuilder<MemoryConsolidatorWorker>().build())
        say("Memory consolidation started")
    }
}
