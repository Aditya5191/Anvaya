package com.androidmcp.companion.anvaya.agent

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@Serializable
data class ChatMessage(
    val role: String,
    val content: String? = null,
    @SerialName("tool_calls") val toolCalls: List<ToolCall>? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
    val name: String? = null,
)

@Serializable
data class ToolCall(
    val id: String,
    val type: String = "function",
    val function: FunctionCall,
)

@Serializable
data class FunctionCall(
    val name: String,
    val arguments: String,
)

@Serializable
data class ToolDef(
    val type: String = "function",
    val function: ToolFunctionDef,
)

@Serializable
data class ToolFunctionDef(
    val name: String,
    val description: String,
    val parameters: JsonElement,
)

@Serializable
data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    val tools: List<ToolDef>? = null,
    @SerialName("tool_choice") val toolChoice: String? = null,
    val temperature: Double = 0.1,
    @SerialName("max_tokens") val maxTokens: Int = 4096,
)

data class LlmResponse(
    val content: String?,
    val toolCalls: List<ToolCall>,
    val finishReason: String,
)

class LlmClient(
    private val baseUrl: String,
    private val apiKey: String = "",
    private val model: String = "claude-sonnet-4-20250514",
) {
    private val jsonCodec = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private val client = HttpClient(CIO) {
        install(ContentNegotiation) { json(jsonCodec) }
        install(HttpTimeout) {
            requestTimeoutMillis = 120_000
            connectTimeoutMillis = 10_000
        }
    }

    suspend fun chat(
        messages: List<ChatMessage>,
        tools: List<ToolDef>? = null,
    ): LlmResponse {
        val request = ChatRequest(
            model = model,
            messages = messages,
            tools = tools?.takeIf { it.isNotEmpty() },
            toolChoice = if (tools?.isNotEmpty() == true) "auto" else null,
        )
        val body = jsonCodec.encodeToString(ChatRequest.serializer(), request)
        val response = client.post("$baseUrl/v1/chat/completions") {
            contentType(ContentType.Application.Json)
            if (apiKey.isNotBlank()) {
                header("Authorization", "Bearer $apiKey")
            }
            setBody(body)
        }
        val raw = response.bodyAsText()
        return parseResponse(raw)
    }

    private fun parseResponse(raw: String): LlmResponse {
        val json = jsonCodec.parseToJsonElement(raw).jsonObject
        val choice = json["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: return LlmResponse(content = raw, toolCalls = emptyList(), finishReason = "error")

        val message = choice["message"]?.jsonObject
        val finishReason = choice["finish_reason"]?.jsonPrimitive?.content ?: "stop"
        val content = message?.get("content")?.jsonPrimitive?.content

        val toolCalls = message?.get("tool_calls")?.jsonArray?.map { tc ->
            val obj = tc.jsonObject
            val fn = obj["function"]!!.jsonObject
            ToolCall(
                id = obj["id"]?.jsonPrimitive?.content ?: "",
                type = obj["type"]?.jsonPrimitive?.content ?: "function",
                function = FunctionCall(
                    name = fn["name"]!!.jsonPrimitive.content,
                    arguments = fn["arguments"]!!.jsonPrimitive.content,
                ),
            )
        } ?: emptyList()

        return LlmResponse(
            content = content,
            toolCalls = toolCalls,
            finishReason = finishReason,
        )
    }

    fun close() {
        client.close()
    }
}
