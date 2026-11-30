package com.advnotes.app.mcp

import android.util.Base64
import com.advnotes.app.ai.AiException
import com.advnotes.app.ai.DevLog
import com.advnotes.app.ai.Http
import com.advnotes.app.ai.ToolResult
import com.advnotes.app.ai.await
import com.advnotes.app.ai.errorMessage
import com.advnotes.app.ai.obj
import com.advnotes.app.ai.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.atomic.AtomicInteger

/** A tool a server offers (from tools/list). */
data class McpToolInfo(val name: String, val description: String, val inputSchema: JsonObject)

/**
 * Minimal MCP client for remote servers over Streamable HTTP (JSON-RPC 2.0 POSTs; replies come as JSON
 * or as a short SSE stream). Phones can't launch stdio servers, so only remote (URL) servers are supported.
 */
class McpClient(private val url: String, private val token: String?) {
    private val ids = AtomicInteger()
    private var session: String? = null
    private var initialized = false
    var serverName: String? = null; private set

    private suspend fun post(body: JsonObject, expectReply: Boolean): JsonObject? {
        val rb = Request.Builder().url(url)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("Accept", "application/json, text/event-stream")
            .header("MCP-Protocol-Version", PROTOCOL)
        if (!token.isNullOrBlank()) rb.header("Authorization", "Bearer $token")
        session?.let { rb.header("Mcp-Session-Id", it) }
        val method = body["method"].str()
        DevLog.add("mcp", "→ $url $method")
        return Http.client.newCall(rb.build()).await().use { r ->
            r.header("Mcp-Session-Id")?.let { session = it }
            if (r.code == 401 || r.code == 403) throw AiException("The server needs a valid token (HTTP ${r.code}).")
            if (!r.isSuccessful) throw AiException(errorMessage(r.code, r.body?.string().orEmpty()))
            if (!expectReply) return@use null
            val type = r.header("Content-Type").orEmpty()
            val text = withContext(Dispatchers.IO) {
                if (type.contains("text/event-stream")) {
                    // read events until the one answering our id
                    val src = r.body!!.source(); var found: String? = null; val data = StringBuilder()
                    while (found == null) {
                        val line = src.readUtf8Line() ?: break
                        if (line.startsWith("data:")) data.append(line.removePrefix("data:").trim())
                        else if (line.isEmpty() && data.isNotEmpty()) {
                            val d = data.toString(); data.clear()
                            val o = runCatching { Http.json.parseToJsonElement(d).jsonObject }.getOrNull()
                            if (o != null && o["id"] != null && o["id"].str() == body["id"].str()) found = d
                        }
                    }
                    found ?: data.toString()
                } else r.body?.string().orEmpty()
            }
            val o = runCatching { Http.json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: throw AiException("The server sent something that isn't MCP.")
            o["error"].obj()?.let { e -> throw AiException(e["message"].str() ?: e.toString()) }
            DevLog.add("mcp", "← $method ok")
            o["result"].obj() ?: JsonObject(emptyMap())
        }
    }

    private suspend fun request(method: String, params: JsonObject = JsonObject(emptyMap())): JsonObject {
        if (!initialized && method != "initialize") initialize()
        return post(buildJsonObject {
            put("jsonrpc", "2.0"); put("id", ids.incrementAndGet()); put("method", method); put("params", params)
        }, expectReply = true)!!
    }

    suspend fun initialize() {
        val r = post(buildJsonObject {
            put("jsonrpc", "2.0"); put("id", ids.incrementAndGet()); put("method", "initialize")
            putJsonObject("params") {
                put("protocolVersion", PROTOCOL)
                putJsonObject("capabilities") { }
                putJsonObject("clientInfo") { put("name", "adv-notes"); put("version", com.advnotes.app.BuildConfig.VERSION_NAME) }
            }
        }, expectReply = true)!!
        serverName = r["serverInfo"].obj()?.get("name").str()
        initialized = true
        runCatching { post(buildJsonObject { put("jsonrpc", "2.0"); put("method", "notifications/initialized") }, expectReply = false) }
    }

    suspend fun listTools(): List<McpToolInfo> {
        val out = ArrayList<McpToolInfo>()
        var cursor: String? = null
        do {
            val r = request("tools/list", buildJsonObject { cursor?.let { put("cursor", it) } })
            (r["tools"] as? JsonArray)?.forEach { t ->
                val o = t.obj() ?: return@forEach
                out += McpToolInfo(o["name"].str() ?: return@forEach, o["description"].str().orEmpty(),
                    o["inputSchema"].obj() ?: buildJsonObject { put("type", "object") })
            }
            cursor = r["nextCursor"].str()
        } while (cursor != null && out.size < 500)
        return out
    }

    suspend fun callTool(name: String, args: JsonObject): ToolResult {
        val r = request("tools/call", buildJsonObject { put("name", name); put("arguments", args) })
        return contentToResult(r)
    }

    companion object {
        const val PROTOCOL = "2025-06-18"

        /** MCP content blocks → text + images. */
        fun contentToResult(r: JsonObject): ToolResult {
            val text = StringBuilder(); val images = ArrayList<ByteArray>()
            (r["content"] as? JsonArray)?.forEach { c ->
                val o = c.obj() ?: return@forEach
                when (o["type"].str()) {
                    "text" -> { if (text.isNotEmpty()) text.append('\n'); text.append(o["text"].str().orEmpty()) }
                    "image" -> o["data"].str()?.let { runCatching { images += Base64.decode(it, Base64.DEFAULT) } }
                    "resource" -> o["resource"].obj()?.get("text").str()?.let { if (text.isNotEmpty()) text.append('\n'); text.append(it) }
                    else -> { if (text.isNotEmpty()) text.append('\n'); text.append(o.toString()) }
                }
            }
            if (text.isEmpty()) r["structuredContent"]?.let { text.append(it.toString()) }
            return ToolResult(text.toString(), images, isError = (r["isError"] as? kotlinx.serialization.json.JsonPrimitive)?.content == "true")
        }

        @Suppress("unused") private fun JsonElement?.asObj() = this as? JsonObject
    }
}
