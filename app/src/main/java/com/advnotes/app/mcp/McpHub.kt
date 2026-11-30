package com.advnotes.app.mcp

import android.content.Context
import com.advnotes.app.AdvNotesApp
import com.advnotes.app.ai.AiTool
import com.advnotes.app.ai.DevLog
import com.advnotes.app.ai.ToolResult
import com.advnotes.app.data.AppJson
import com.advnotes.app.model.newId
import com.advnotes.app.python.PythonRuntime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** A remote MCP server the user added. Its token (if any) lives in the encrypted settings store. */
@Serializable
data class McpServerConfig(
    val id: String = newId(),
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    /** Id in the MCP store when it was added from there. */
    val storeId: String? = null,
)

/**
 * The MCP side of the app: the built-in Python server and the user's remote servers, and the tools
 * they give the AI. Tools of each server are listed once and cached for the session.
 */
object McpHub {
    sealed interface State {
        data object Idle : State
        data object Connecting : State
        data class Ready(val serverName: String?, val tools: List<McpToolInfo>) : State
        data class Failed(val message: String) : State
    }

    private val app get() = AdvNotesApp.instance
    private val prefs get() = app.getSharedPreferences("mcp", Context.MODE_PRIVATE)
    private val ser = ListSerializer(McpServerConfig.serializer())

    private val _servers = MutableStateFlow(runCatching { AppJson.decodeFromString(ser, prefs.getString("servers", "[]")!!) }.getOrDefault(emptyList()))
    val servers: StateFlow<List<McpServerConfig>> = _servers
    private val _states = MutableStateFlow<Map<String, State>>(emptyMap())
    val states: StateFlow<Map<String, State>> = _states
    private val clients = HashMap<String, McpClient>()

    private fun save(list: List<McpServerConfig>) { _servers.value = list; prefs.edit().putString("servers", AppJson.encodeToString(ser, list)).apply() }
    fun token(id: String): String? = app.settings.secret("mcp_token_$id")?.takeIf { it.isNotBlank() }

    fun add(cfg: McpServerConfig, token: String?) {
        app.settings.setSecret("mcp_token_${cfg.id}", token?.trim()?.ifBlank { null })
        save(_servers.value.filter { it.id != cfg.id } + cfg)
        forget(cfg.id)
    }
    fun setEnabled(id: String, on: Boolean) = save(_servers.value.map { if (it.id == id) it.copy(enabled = on) else it })
    fun remove(id: String) { app.settings.setSecret("mcp_token_$id", null); save(_servers.value.filter { it.id != id }); forget(id) }
    private fun forget(id: String) { synchronized(clients) { clients.remove(id) }; _states.update { it - id } }

    /** Connects (if needed) and lists the server's tools. */
    suspend fun connect(cfg: McpServerConfig, force: Boolean = false): State {
        (_states.value[cfg.id] as? State.Ready)?.let { if (!force) return it }
        _states.update { it + (cfg.id to State.Connecting) }
        val st = try {
            val c = synchronized(clients) { if (force) clients.remove(cfg.id); clients.getOrPut(cfg.id) { McpClient(cfg.url, token(cfg.id)) } }
            val tools = c.listTools()
            State.Ready(c.serverName, tools)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
            synchronized(clients) { clients.remove(cfg.id) }
            DevLog.add("mcp", "${cfg.name}: ${e.message}")
            State.Failed(e.message ?: e.toString())
        }
        _states.update { it + (cfg.id to st) }
        return st
    }

    suspend fun call(cfg: McpServerConfig, tool: String, args: JsonObject): ToolResult {
        val c = synchronized(clients) { clients.getOrPut(cfg.id) { McpClient(cfg.url, token(cfg.id)) } }
        return c.callTool(tool, args)
    }

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_-]"), "_")

    /** Tools for an AI request: Python (if allowed) plus every enabled server's tools. Unreachable servers are skipped. */
    suspend fun aiTools(): List<AiTool> {
        val s = app.settings.state.value
        if (!s.aiEnabled) return emptyList()
        val out = ArrayList<AiTool>()
        if (s.pythonTool) out += pythonTools()
        for (cfg in _servers.value.filter { it.enabled }) {
            val st = connect(cfg) as? State.Ready ?: continue
            val prefix = safe(cfg.name.lowercase()).take(20).trim('_').ifEmpty { "mcp" }
            for (t in st.tools) out += AiTool(
                name = (prefix + "__" + safe(t.name)).take(64),
                description = t.description.ifBlank { t.name } + " (from ${cfg.name})",
                inputSchema = t.inputSchema,
                source = cfg.name,
            ) { args -> call(cfg, t.name, args) }
        }
        return out
    }

    /** The built-in "server": Python on this device. */
    fun pythonTools(): List<AiTool> = listOf(
        AiTool(
            name = "run_python",
            description = "Run Python 3.13 code on the user's device (Pyodide) and get what it printed, the value of the last " +
                "expression, and any matplotlib figures as images. numpy, sympy, scipy, pandas and matplotlib are available " +
                "(imported packages load automatically). Variables persist between calls. Use this for any non-trivial " +
                "arithmetic, algebra (sympy), calculus, statistics, unit conversions or plots instead of working them out by hand; " +
                "print or return the exact results you need.",
            inputSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") { putJsonObject("code") { put("type", "string"); put("description", "Python source to run") } }
                putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("code")) }
            },
            source = "Python",
        ) { args ->
            val code = args["code"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val r = PythonRuntime.run(code)
            ToolResult(r.text(), r.images, isError = !r.ok)
        },
        AiTool(
            name = "install_python_package",
            description = "Install a pure-Python package from PyPI into the device's Python (micropip) when an import fails.",
            inputSchema = buildJsonObject {
                put("type", "object")
                putJsonObject("properties") { putJsonObject("name") { put("type", "string"); put("description", "PyPI package name") } }
                putJsonArray("required") { add(kotlinx.serialization.json.JsonPrimitive("name")) }
            },
            source = "Python",
        ) { args ->
            val r = PythonRuntime.install(args["name"]?.jsonPrimitive?.contentOrNull.orEmpty())
            ToolResult(r.text(), isError = !r.ok)
        },
    )
}
