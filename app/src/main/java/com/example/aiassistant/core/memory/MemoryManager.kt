package com.example.aiassistant.core.memory

import android.content.Context
import com.example.aiassistant.core.ai.GeminiClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONException
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Three-tier memory:
 *  Tier 1  working memory  - in-memory LRU, last 5 turns / 1,500 tokens per thread
 *  Tier 2  episodic logs   - Room, 7-day rolling window
 *  Tier 3  core facts      - Room, max 100 distilled facts, ~400 tokens injected per prompt
 */
class MemoryManager private constructor(context: Context) {

    private val dao = AppDatabase.get(context).memoryDao()
    private val mutex = Mutex()

    val facts: Flow<List<CoreFact>> = dao.observeFacts()
    val episodes: Flow<List<EpisodicLog>> = dao.observeLogs(60)

    // ------------------------------------------------------------------ Tier 1
    private data class Turn(val fromUser: Boolean, val text: String)

    private val working = object : LinkedHashMap<String, ArrayDeque<Turn>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ArrayDeque<Turn>>?): Boolean =
            size > MAX_THREADS
    }

    fun addTurn(thread: String, fromUser: Boolean, text: String) {
        synchronized(working) {
            val dq = working.getOrPut(thread) { ArrayDeque() }
            dq.addLast(Turn(fromUser, text.take(400)))
            while (dq.size > MAX_TURNS) dq.removeFirst()
            while (dq.size > 1 && dq.sumOf { estimateTokens(it.text) } > MAX_WORKING_TOKENS) dq.removeFirst()
        }
    }

    fun workingContext(thread: String, skipLast: Boolean = false): String = synchronized(working) {
        val all = working[thread]?.toList().orEmpty()
        val turns = if (skipLast && all.isNotEmpty()) all.dropLast(1) else all
        turns.joinToString("\n") { (if (it.fromUser) "Me: " else "Them: ") + it.text }
    }

    fun clearWorking() = synchronized(working) { working.clear() }

    // ------------------------------------------------------------------ Tier 2
    suspend fun logEpisode(channel: String, summary: String) {
        dao.insertLog(
            EpisodicLog(timestamp = System.currentTimeMillis(), channel = channel, summary = summary.take(200))
        )
    }

    suspend fun recentEpisodesText(maxTokens: Int = 300): String {
        val fmt = SimpleDateFormat("EEE h:mm a", Locale.getDefault())
        val sb = StringBuilder()
        var used = 0
        for (l in dao.recentLogs(12)) {
            val line = "- ${fmt.format(Date(l.timestamp))}: ${l.summary}"
            val t = estimateTokens(line)
            if (used + t > maxTokens) break
            sb.appendLine(line)
            used += t
        }
        return sb.toString().trim()
    }

    // ------------------------------------------------------------------ Tier 3
    suspend fun upsertFact(
        category: String,
        entity: String,
        rule: String,
        confidence: Double,
        importance: Double = 0.6
    ) {
        val cat = category.trim().lowercase(Locale.ROOT).take(32).ifBlank { "preference" }
        val ent = entity.trim().take(64).ifBlank { "user" }
        val r = rule.trim().take(300)
        if (r.isBlank()) return
        mutex.withLock {
            val now = System.currentTimeMillis()
            val existing = dao.findFact(cat, ent)
            if (existing == null) {
                dao.insertFact(
                    CoreFact(
                        category = cat, entity = ent, rule = r,
                        confidence = confidence.coerceIn(0.0, 1.0),
                        importanceScore = importance.coerceIn(0.0, 1.0),
                        createdAt = now, updatedAt = now, lastAccessed = now
                    )
                )
                val n = dao.factCount()
                if (n > MAX_FACTS) dao.evictLowest(n - MAX_FACTS)
            } else {
                // Conflict resolution: newer rule overwrites, counter is reinforced.
                val same = existing.rule.equals(r, ignoreCase = true)
                dao.updateFact(
                    existing.copy(
                        rule = if (same) existing.rule else r,
                        confidence = if (same) max(existing.confidence, confidence) else confidence.coerceIn(0.0, 1.0),
                        importanceScore = min(1.0, existing.importanceScore + 0.1),
                        reinforcement = existing.reinforcement + 1,
                        updatedAt = now,
                        lastAccessed = now
                    )
                )
            }
        }
    }

    suspend fun deleteFact(id: Long) = dao.deleteFact(id)

    suspend fun editFact(id: Long, rule: String) {
        val r = rule.trim().take(300)
        if (r.isNotBlank()) dao.editRule(id, r, System.currentTimeMillis())
    }

    /** Keyword/tag retrieval bounded to [budgetTokens]. */
    suspend fun retrieveRelevantFacts(
        queryText: String,
        entityHints: List<String> = emptyList(),
        budgetTokens: Int = 400
    ): String {
        val all = dao.allFacts()
        if (all.isEmpty()) return ""
        val query = tokenize(queryText + " " + entityHints.joinToString(" "))
        val hints = entityHints.filter { it.isNotBlank() }

        data class Scored(val fact: CoreFact, val score: Double, val relevant: Boolean)

        val scored = all.map { f ->
            val overlap = tokenize("${f.category} ${f.entity} ${f.rule}").intersect(query).size
            val entityMatch = hints.any { h ->
                f.entity.contains(h, ignoreCase = true) || h.contains(f.entity, ignoreCase = true)
            }
            val always = f.category in ALWAYS_CATEGORIES || f.entity.equals("user", ignoreCase = true)
            val score = overlap + (if (entityMatch) 3.0 else 0.0) + (if (always) 1.0 else 0.0) +
                f.importanceScore + f.confidence * 0.5
            Scored(f, score, overlap > 0 || entityMatch || always)
        }.sortedByDescending { it.score }

        val pool = scored.filter { it.relevant }.ifEmpty { scored.take(3) }
        val chosen = mutableListOf<CoreFact>()
        val sb = StringBuilder()
        var used = 0
        for (s in pool) {
            val line = "- [${s.fact.category}] ${s.fact.entity}: ${s.fact.rule}"
            val t = estimateTokens(line)
            if (used + t > budgetTokens) break
            sb.appendLine(line)
            used += t
            chosen += s.fact
        }
        if (chosen.isNotEmpty()) dao.touchFacts(chosen.map { it.id }, System.currentTimeMillis())
        return sb.toString().trim()
    }

    // ------------------------------------------------------- Evolution loop
    suspend fun learnFromEdit(client: GeminiClient, sender: String, aiDraft: String, finalText: String): Int {
        if (aiDraft.trim() == finalText.trim() || finalText.isBlank()) return 0
        val prompt = """
            The assistant drafted this reply to "$sender":
            DRAFT: ${aiDraft.take(500)}
            The user edited it to:
            FINAL: ${finalText.take(500)}

            What durable preference (tone, length, wording, or how to treat this contact) does the edit reveal?
            Use "$sender" as entity if it is specific to this contact, otherwise use "user".
        """.trimIndent()
        return extractAndStore(client, prompt).getOrDefault(0)
    }

    suspend fun learnFromStatement(client: GeminiClient, statement: String): Result<Int> =
        extractAndStore(client, "The user told the assistant: \"${statement.take(500)}\"\nExtract the durable preference(s).")

    suspend fun distillRecentLogs(client: GeminiClient) {
        val since = System.currentTimeMillis() - 7 * DAY_MS
        val logs = dao.undistilledLogs(since)
        if (logs.isEmpty()) return
        val fmt = SimpleDateFormat("EEE h:mm a", Locale.getDefault())
        val text = logs.joinToString("\n") { "- ${fmt.format(Date(it.timestamp))} [${it.channel}] ${it.summary}" }
            .takeLast(6000)
        val prompt = """
            These are the assistant's recent activity logs for the phone's owner:
            $text

            Identify at most 5 durable patterns (frequent contacts and how the user treats them, usual
            schedules, repeated preferences). Ignore one-off events.
        """.trimIndent()
        val result = extractAndStore(client, prompt)
        if (result.isSuccess) dao.markDistilled(logs.map { it.id })
    }

    suspend fun runDecayAndPrune() {
        val now = System.currentTimeMillis()
        mutex.withLock {
            for (f in dao.allFacts()) {
                if (now - f.lastAccessed > DAY_MS) {
                    dao.updateFact(f.copy(importanceScore = f.importanceScore * 0.98))
                }
            }
            dao.deleteBelowImportance(0.05)
            val n = dao.factCount()
            if (n > MAX_FACTS) dao.evictLowest(n - MAX_FACTS)
        }
        dao.purgeDistilledBefore(now - 7 * DAY_MS)
        dao.purgeAllBefore(now - 14 * DAY_MS)
    }

    // ------------------------------------------------------------- internals
    private data class ParsedFact(val category: String, val entity: String, val rule: String, val confidence: Double)

    private suspend fun extractAndStore(client: GeminiClient, prompt: String): Result<Int> {
        val res = client.generateText(
            prompt = prompt,
            system = EXTRACT_SYSTEM,
            maxOutputTokens = 500,
            temperature = 0.1,
            json = true
        )
        return res.map { raw ->
            var stored = 0
            for (f in parseFacts(raw)) {
                if (f.confidence >= MIN_CONFIDENCE && f.rule.isNotBlank()) {
                    upsertFact(f.category, f.entity, f.rule, f.confidence)
                    stored++
                }
            }
            stored
        }
    }

    private fun parseFacts(raw: String): List<ParsedFact> {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyList()
        return try {
            val arr = JSONObject(raw.substring(start, end + 1)).optJSONArray("facts") ?: return emptyList()
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                ParsedFact(
                    category = o.optString("category", "preference"),
                    entity = o.optString("entity", "user"),
                    rule = o.optString("rule", ""),
                    confidence = o.optDouble("confidence", 0.0)
                )
            }
        } catch (e: JSONException) {
            emptyList()
        }
    }

    private fun tokenize(s: String): Set<String> =
        s.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 }.toSet()

    companion object {
        const val MAX_FACTS = 100
        private const val MAX_TURNS = 5
        private const val MAX_WORKING_TOKENS = 1500
        private const val MAX_THREADS = 8
        private const val MIN_CONFIDENCE = 0.6
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private val ALWAYS_CATEGORIES = setOf("preference", "tone")

        private const val EXTRACT_SYSTEM =
            "You extract durable user-preference facts for a personal assistant. " +
                "Respond ONLY with JSON: {\"facts\":[{\"category\":\"contact_rule|tone|schedule|preference|other\"," +
                "\"entity\":\"person or topic, or user\",\"rule\":\"short imperative rule\",\"confidence\":0.0-1.0}]}. " +
                "At most 3 facts. Return {\"facts\":[]} if nothing durable is revealed."

        fun estimateTokens(s: String): Int = (s.length + 3) / 4

        @Volatile
        private var instance: MemoryManager? = null

        fun get(context: Context): MemoryManager = instance ?: synchronized(this) {
            instance ?: MemoryManager(context.applicationContext).also { instance = it }
        }
    }
}
