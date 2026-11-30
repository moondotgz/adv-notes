package com.advnotes.app.ai

import kotlinx.serialization.json.JsonObject

/**
 * A tool the model may call (function calling). Comes from an MCP server: the built-in Python one or a
 * remote server. [name] is unique within a request and safe for every provider ([A-Za-z0-9_-], ≤ 64).
 */
class AiTool(
    val name: String,
    val description: String,
    /** JSON Schema of the arguments (an "object" schema). */
    val inputSchema: JsonObject,
    /** Shown to the user, e.g. "Python" or "DeepWiki". */
    val source: String,
    val run: suspend (JsonObject) -> ToolResult,
)

/** What a tool returned: text for the model, optional PNG/JPEG images, and whether it failed. */
data class ToolResult(val text: String, val images: List<ByteArray> = emptyList(), val isError: Boolean = false)

/** Progress of tool use during a request, for showing in the UI. */
sealed interface ToolEvent {
    val tool: AiTool
    data class Started(override val tool: AiTool, val arguments: JsonObject) : ToolEvent
    data class Finished(override val tool: AiTool, val arguments: JsonObject, val result: ToolResult, val millis: Long) : ToolEvent
}

/** How many model → tools → model rounds one request may take before we stop and answer. */
const val MAX_TOOL_ROUNDS = 10

/** Runs a tool call, turning exceptions into an error result the model can read. */
internal suspend fun VisionRequest.runTool(tool: AiTool?, name: String, args: JsonObject): ToolResult {
    if (tool == null) return ToolResult("Unknown tool: $name", isError = true)
    onTool(ToolEvent.Started(tool, args))
    val t0 = System.currentTimeMillis()
    val r = try { tool.run(args) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
        ToolResult("Tool failed: ${e.message ?: e}", isError = true)
    }
    DevLog.add("tool", "${tool.source}/${tool.name} ${if (r.isError) "ERROR" else "ok"} in ${System.currentTimeMillis() - t0} ms")
    onTool(ToolEvent.Finished(tool, args, r, System.currentTimeMillis() - t0))
    return r
}

/** Tool results can be long (big outputs); keep what we send to the model reasonable. */
internal fun ToolResult.textForModel(max: Int = 30_000): String =
    (if (text.length > max) text.take(max) + "\n…[output truncated: ${text.length} characters]" else text)
        .ifEmpty { if (images.isNotEmpty()) "(returned ${images.size} image(s))" else "(no output)" }

/** Developer log: AI requests, tool calls, MCP traffic and Python, kept in memory (shown in developer mode). */
object DevLog {
    data class Entry(val time: Long, val tag: String, val text: String)
    private val entries = ArrayDeque<Entry>()
    private val _version = kotlinx.coroutines.flow.MutableStateFlow(0)
    val version: kotlinx.coroutines.flow.StateFlow<Int> = _version

    @Synchronized fun add(tag: String, text: String) {
        entries.addLast(Entry(System.currentTimeMillis(), tag, text))
        while (entries.size > 800) entries.removeFirst()
        _version.value++
    }
    @Synchronized fun all(): List<Entry> = entries.toList()
    @Synchronized fun clear() { entries.clear(); _version.value++ }
}
