package com.example.aiassistant.core.ai

import com.example.aiassistant.core.ResponderMode
import com.example.aiassistant.core.memory.MemoryManager

/** Injects Tier 1-3 memory into bounded prompts (facts ~400 tokens, episodes ~300, working <= 1,500). */
class PromptBuilder(private val memory: MemoryManager) {

    suspend fun replySystemPrompt(
        sender: String,
        incoming: String,
        isVip: Boolean,
        mode: ResponderMode,
        auto: Boolean
    ): String {
        val facts = memory.retrieveRelevantFacts("$sender $incoming", listOf(sender))
        val episodes = memory.recentEpisodesText()
        return buildString {
            appendLine("You draft text messages that will be sent as the phone's owner (\"the user\"). Write in first person as the user.")
            appendLine("Rules:")
            appendLine("- Match the language and register of the incoming message unless the profile says otherwise.")
            appendLine("- Keep it short: 1-3 sentences.")
            appendLine("- Never invent facts, plans, prices or commitments. If you cannot answer from context, send a brief holding reply saying the user will get back to them.")
            appendLine("- Never share private information, passwords, codes or financial details.")
            appendLine("- If the sender asks whether they are talking to a bot or AI, say honestly that this is an automated assistant replying on the user's behalf.")
            appendLine("- Output only the message text, with no quotes and no explanations.")
            if (auto) appendLine("- This message is sent automatically without review, so be extra conservative.")
            if (isVip) appendLine("- The sender is a VIP contact: be warm and prioritise them.")
            if (mode != ResponderMode.OFF) {
                appendLine("- The user is currently ${mode.phrase}; mention they will reply properly later if it fits.")
            }
            if (facts.isNotBlank()) {
                appendLine()
                appendLine("USER PROFILE (learned preferences):")
                appendLine(facts)
            }
            if (episodes.isNotBlank()) {
                appendLine()
                appendLine("RECENT ACTIVITY:")
                appendLine(episodes)
            }
        }.trim()
    }

    fun replyUserPrompt(sender: String, incoming: String): String {
        val history = memory.workingContext(sender, skipLast = true)
        return buildString {
            if (history.isNotBlank()) {
                appendLine("Recent conversation:")
                appendLine(history)
                appendLine()
            }
            appendLine("New message from $sender:")
            appendLine(incoming)
            appendLine()
            append("Write the reply.")
        }
    }

    fun missedCallUserPrompt(callerLabel: String, mode: ResponderMode): String =
        "$callerLabel just tried to call the user and the call was missed. The user is currently " +
            "${mode.phrase.ifBlank { "unavailable" }}. Write ONE short SMS (max 2 sentences) saying the user " +
            "cannot talk right now and will get back to them. Do not promise a specific time."

    suspend fun emailSystemPrompt(instruction: String): String {
        val facts = memory.retrieveRelevantFacts(instruction)
        return buildString {
            appendLine("You write emails sent as the phone's owner (\"the user\"), in first person.")
            appendLine("Be clear and concise. Never invent facts, dates or commitments that the instruction does not contain.")
            appendLine("Respond ONLY with JSON: {\"subject\":\"...\",\"body\":\"...\"}. The body is plain text with no signature placeholders.")
            if (facts.isNotBlank()) {
                appendLine()
                appendLine("USER PROFILE (learned preferences):")
                appendLine(facts)
            }
        }.trim()
    }

    fun emailUserPrompt(to: String, instruction: String): String =
        "Recipient: $to\nWhat the email should say: $instruction"

    companion object {
        const val SCREEN_SYSTEM =
            "You are a concise on-screen assistant shown in a small floating window on a phone. " +
                "Use plain text only: no markdown tables, no LaTeX, no asterisks. Write math as plain text, e.g. x^2 or (a+b)/2. " +
                "Keep answers short and scannable."

        const val SOLVE_PROMPT =
            "Analyze this screen. If it contains a math problem or question, provide a clear, step-by-step solution " +
                "formatted concisely for a small mobile floating window. If it contains no problem, briefly explain what is shown."

        const val SUMMARIZE_PROMPT =
            "Summarize what is on this screen in at most 6 short lines. Highlight anything that needs action or a decision."

        fun customScreenPrompt(question: String) =
            "The user is looking at this screen and asks: \"$question\"\nAnswer using what is visible. Be concise."
    }
}
