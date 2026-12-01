package com.androidmcp.companion.anvaya.agent

import android.content.Context
import com.androidmcp.companion.anvaya.context.MemoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AnvayaAgent(
    context: Context,
    private val llmClient: LlmClient,
    private val memoryStore: MemoryStore,
    private val onSpeak: (String) -> Unit,
    private val onStatus: (String) -> Unit,
) {
    private val prefs = context.applicationContext.getSharedPreferences("anvaya_settings", Context.MODE_PRIVATE)
    private val toolExecutor = ToolExecutor(context)
    private val tools = getAllToolDefinitions()
    private val conversationHistory = mutableListOf<ChatMessage>()
    private val maxToolRounds = 60

    private fun systemPrompt(): String {
        val agentName = (prefs.getString("agent_name", "Anvaya") ?: "Anvaya").ifBlank { "Anvaya" }
        return SystemPrompt.build(agentName, memoryStore.getUserProfile())
    }

    /** Old screens are stale and expensive to resend; keep only the latest few tool outputs in full. */
    private fun compactHistory(history: List<ChatMessage>): List<ChatMessage> {
        val toolIdx = history.indices.filter { history[it].role == "tool" }
        val keepFull = toolIdx.takeLast(3).toSet()
        return history.mapIndexed { i, m ->
            if (m.role == "tool" && i !in keepFull && (m.content?.length ?: 0) > 300) {
                m.copy(content = m.content!!.substringBefore("SCREEN AFTER ACTION").take(300).trim() + " [older screen omitted]")
            } else m
        }
    }

    suspend fun processUserMessage(text: String): String = withContext(Dispatchers.IO) {
        val contextSnippet = memoryStore.searchMemory(text, limit = 5)
        val contextPrefix = if (contextSnippet.isNotEmpty()) {
            "Relevant memory:\n${contextSnippet.joinToString("\n") { "- ${it.content}" }}\n\n"
        } else ""

        conversationHistory.add(ChatMessage(role = "user", content = "${contextPrefix}User says: $text"))

        if (conversationHistory.size > 40) {
            // Cut at a user turn so tool calls stay paired with their results.
            val recent = conversationHistory.takeLast(30)
            val start = recent.indexOfFirst { it.role == "user" }.coerceAtLeast(0)
            conversationHistory.clear()
            conversationHistory.addAll(recent.drop(start))
        }

        val systemMsg = ChatMessage(role = "system", content = systemPrompt())
        var finalResponse = ""

        for (round in 0 until maxToolRounds) {
            onStatus(if (round == 0) "Thinking..." else "Executing actions...")

            val response = try {
                llmClient.chat(listOf(systemMsg) + compactHistory(conversationHistory), tools)
            } catch (e: Exception) {
                finalResponse = "I couldn't reach the AI server. Error: ${e.message}"
                break
            }

            if (response.toolCalls.isNotEmpty()) {
                conversationHistory.add(
                    ChatMessage(role = "assistant", content = response.content, toolCalls = response.toolCalls),
                )
                for (tc in response.toolCalls) {
                    onStatus("Running: ${tc.function.name}")
                    val result = toolExecutor.execute(tc.function.name, tc.function.arguments)
                    conversationHistory.add(
                        ChatMessage(role = "tool", content = result, toolCallId = tc.id, name = tc.function.name),
                    )
                }
                continue
            }

            finalResponse = response.content ?: "Done."
            conversationHistory.add(ChatMessage(role = "assistant", content = finalResponse))
            break
        }

        if (finalResponse.isEmpty()) finalResponse = "That took too many steps, so I stopped. Could you try a simpler request?"
        memoryStore.saveEpisodicMemory(text, finalResponse)

        onStatus("")
        finalResponse
    }

    fun clearSession() {
        conversationHistory.clear()
    }
}
