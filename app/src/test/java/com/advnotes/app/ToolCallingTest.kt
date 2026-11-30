package com.advnotes.app

import com.advnotes.app.ai.AiTool
import com.advnotes.app.ai.AnthropicClient
import com.advnotes.app.ai.ChatMessage
import com.advnotes.app.ai.OpenAiChatClient
import com.advnotes.app.ai.ToolEvent
import com.advnotes.app.ai.ToolResult
import com.advnotes.app.ai.VisionRequest
import com.advnotes.app.mcp.McpClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

/** Replies to POSTs with scripted responses in order and records what was sent. */
private class ScriptedServer(private val replies: List<Pair<String, String>>, private val headers: List<String> = emptyList()) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url get() = "http://127.0.0.1:${server.localPort}/"
    val bodies: MutableList<String> = Collections.synchronizedList(ArrayList())
    val requestHeaders: MutableList<Map<String, String>> = Collections.synchronizedList(ArrayList())
    private var n = 0

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                sock.use { c ->
                    val inp = c.getInputStream()
                    fun line(): String { val sb = StringBuilder(); while (true) { val b = inp.read(); if (b < 0 || b == '\n'.code) break; if (b != '\r'.code) sb.append(b.toChar()) }; return sb.toString() }
                    line()
                    val h = HashMap<String, String>()
                    while (true) { val l = line(); if (l.isEmpty()) break; val i = l.indexOf(':'); if (i > 0) h[l.substring(0, i).lowercase()] = l.substring(i + 1).trim() }
                    val len = h["content-length"]?.toInt() ?: 0
                    val body = String(inp.readNBytes(len))
                    bodies += body; requestHeaders += h
                    val (type, text) = replies.getOrElse(n) { "application/json" to "{}" }
                    val extra = headers.getOrNull(n)?.let { "$it\r\n" }.orEmpty()
                    n++
                    val bytes = text.toByteArray()
                    c.getOutputStream().apply {
                        write("HTTP/1.1 ${if (text.isEmpty()) "202 Accepted" else "200 OK"}\r\nContent-Type: $type\r\n${extra}Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray())
                        write(bytes); flush()
                    }
                }
            }
        }
    }
    override fun close() = server.close()
}

private fun sse(vararg events: String) = events.joinToString("") { "data: $it\n\n" }

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ToolCallingTest {
    private val events = ArrayList<ToolEvent>()
    private val python = AiTool("run_python", "Run Python", buildJsonObject { put("type", "object") }, "Python") { args ->
        assertEquals("print(2**10)", args["code"]!!.jsonPrimitive.content)
        ToolResult("1024")
    }
    private fun request() = VisionRequest("sys", listOf(ChatMessage(true, "What is 2^10?")), listOf(python), onTool = { events += it })

    @Test fun anthropicRunsToolAndAnswers() = runBlocking {
        ScriptedServer(listOf(
            "text/event-stream" to sse(
                """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Let me compute."}}""",
                """{"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"tu_1","name":"run_python","input":{}}}""",
                """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"code\": \"print(2"}}""",
                """{"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"**10)\"}"}}""",
                """{"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
            ),
            "text/event-stream" to sse(
                """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"2^10 = 1024."}}""",
                """{"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
            ),
        )).use { s ->
            var shown = ""
            val answer = AnthropicClient(s.url, "k", "claude-test", official = false).complete(request()) { shown = it }
            assertEquals("2^10 = 1024.", answer)
            assertTrue("earlier text stays on screen: $shown", shown.startsWith("Let me compute.") && shown.endsWith("2^10 = 1024."))
            val second = Json.parseToJsonElement(s.bodies[1]).jsonObject
            val msgs = second["messages"]!!.jsonArray
            val use = msgs[1].jsonObject["content"]!!.jsonArray.map { it.jsonObject }.first { it["type"]!!.jsonPrimitive.content == "tool_use" }
            assertEquals("print(2**10)", use["input"]!!.jsonObject["code"]!!.jsonPrimitive.content)
            val res = msgs[2].jsonObject["content"]!!.jsonArray[0].jsonObject
            assertEquals("tool_result", res["type"]!!.jsonPrimitive.content)
            assertEquals("tu_1", res["tool_use_id"]!!.jsonPrimitive.content)
            assertEquals("1024", res["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
            assertTrue(Json.parseToJsonElement(s.bodies[0]).jsonObject["tools"] is JsonArray)
            assertEquals(2, events.size)
        }
    }

    @Test fun openAiRunsToolAndAnswers() = runBlocking {
        ScriptedServer(listOf(
            "text/event-stream" to sse(
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_7","type":"function","function":{"name":"run_python","arguments":"{\"code\":"}}]}}]}""",
                """{"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"print(2**10)\"}"}}]}}]}""",
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""",
                "[DONE]",
            ),
            "text/event-stream" to sse("""{"choices":[{"delta":{"content":"It is 1024."}}]}""", "[DONE]"),
        )).use { s ->
            val answer = OpenAiChatClient(s.url, "k", "gpt-test", official = false).complete(request()) {}
            assertEquals("It is 1024.", answer)
            val msgs = Json.parseToJsonElement(s.bodies[1]).jsonObject["messages"]!!.jsonArray.map { it.jsonObject }
            val call = msgs.first { it["role"]!!.jsonPrimitive.content == "assistant" }["tool_calls"]!!.jsonArray[0].jsonObject
            assertEquals("call_7", call["id"]!!.jsonPrimitive.content)
            val tool = msgs.first { it["role"]!!.jsonPrimitive.content == "tool" }
            assertEquals("call_7", tool["tool_call_id"]!!.jsonPrimitive.content)
            assertEquals("1024", tool["content"]!!.jsonPrimitive.content)
        }
    }

    @Test fun mcpClientInitialisesListsAndCalls() = runBlocking {
        ScriptedServer(
            listOf(
                "text/event-stream" to sse("""{"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-06-18","capabilities":{"tools":{}},"serverInfo":{"name":"Fake"}}}"""),
                "application/json" to "",
                "application/json" to """{"jsonrpc":"2.0","id":2,"result":{"tools":[{"name":"ask_question","description":"Ask about a repo","inputSchema":{"type":"object","properties":{"q":{"type":"string"}}}}]}}""",
                "application/json" to """{"jsonrpc":"2.0","id":3,"result":{"content":[{"type":"text","text":"It's a notes app."},{"type":"image","data":"iVBORw0KGgo=","mimeType":"image/png"}]}}""",
            ),
            headers = listOf("Mcp-Session-Id: s-123"),
        ).use { s ->
            val c = McpClient(s.url, "tok")
            val tools = c.listTools()
            assertEquals("Fake", c.serverName)
            assertEquals(listOf("ask_question"), tools.map { it.name })
            val r = c.callTool("ask_question", buildJsonObject { put("q", "What is it?") })
            assertEquals("It's a notes app.", r.text)
            assertEquals(1, r.images.size)
            assertEquals("Bearer tok", s.requestHeaders[0]["authorization"])
            assertEquals("s-123", s.requestHeaders[2]["mcp-session-id"])
            assertEquals("tools/call", Json.parseToJsonElement(s.bodies[3]).jsonObject["method"]!!.jsonPrimitive.content)
        }
    }

    @Suppress("unused") private fun JsonObject.o(k: String) = this[k]!!.jsonObject
    @Suppress("unused") private val unused = buildJsonObject { putJsonObject("x") {} }
}
