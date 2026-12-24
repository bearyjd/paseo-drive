package dev.paseo.drive

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit.SECONDS

data class Agent(
    val id: String, val title: String, val status: String, val cwd: String,
    val provider: String = "", val summary: String = "", val updatedAt: Long = 0
)

/** One instance per host. Callbacks run on the client's worker thread. */
class PaseoClient(private val listener: Listener) : AutoCloseable {
    interface Listener {
        fun onStatus(message: String, connected: Boolean)
        fun onAgents(agents: List<Agent>)
        fun onError(message: String)
        fun onReply(agentId: String, text: String) {}
    }

    companion object {
        private val http = OkHttpClient.Builder().pingInterval(25, SECONDS)
            .followRedirects(false).followSslRedirects(false).build()
        private val worker = Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "Paseo directory").apply { isDaemon = true }
        }

        fun normalizeUrl(raw: String): String? {
            val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (uri.rawUserInfo != null || uri.rawFragment != null || uri.rawQuery != null ||
                uri.port == 0 || uri.port > 65535 || uri.rawAuthority.endsWith(":")) return null
            val scheme = when (uri.scheme?.lowercase()) {
                "https", "wss" -> "wss"
                "http", "ws" -> if (host in setOf("localhost", "127.0.0.1", "[::1]")) "ws" else return null
                else -> return null
            }
            val path = uri.rawPath.takeUnless { it.isEmpty() || it == "/" } ?: "/ws"
            val url = "$scheme://${uri.rawAuthority}$path"
            return url.takeIf { runCatching { Request.Builder().url(it) }.isSuccess }
        }

        private fun id() = UUID.randomUUID().toString()
    }

    private data class Destination(val socket: WebSocket, val ids: Set<String>)
    @Volatile private var destination: Destination? = null
    private val sends = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val replies = mutableSetOf<String>()

    /** True means enqueued on this live socket. Never replay prompts on reconnect. */
    fun send(agentId: String, text: String): Boolean {
        val target = destination ?: return false
        if (agentId !in target.ids || text.isBlank()) return false
        val requestId = id()
        val message = JSONObject().put("type", "send_agent_message_request")
            .put("agentId", agentId).put("text", text).put("requestId", requestId)
            .put("messageId", id()).put("activeTurnBehavior", "queue")
        sends.add(requestId)
        val sent = target.socket.send(JSONObject().put("type", "session").put("message", message).toString())
        if (!sent) sends.remove(requestId)
        return sent
    }

    private val clientId = id()
    private var socket: WebSocket? = null
    private var timeout: ScheduledFuture<*>? = null
    private var retry: ScheduledFuture<*>? = null
    private var delay = 1L
    private var ready = false
    private val agents = mutableMapOf<String, Agent>()
    private val pending = mutableMapOf<String, Agent>()
    private var directoryRequest = ""
    private val liveChanges = mutableSetOf<String>()

    fun connect(url: String, password: String = "") {
        destination = null
        worker.execute {
            reset()
            delay = 1
            val endpoint = normalizeUrl(url)
            if (endpoint == null) {
                listener.onStatus("Invalid server address", false)
                listener.onError("Use a secure wss:// server address")
            } else open(endpoint, password)
        }
    }

    override fun close() { destination = null; worker.execute { reset() } }

    private fun reset() {
        destination = null
        sends.clear()
        replies.clear()
        retry?.cancel(false)
        timeout?.cancel(false)
        socket?.cancel()
        socket = null
        agents.clear()
        pending.clear()
        liveChanges.clear()
        ready = false
    }

    private fun open(url: String, password: String) {
        listener.onStatus("Connecting", false)
        val events = object : WebSocketListener() {
            private fun current(ws: WebSocket, block: () -> Unit) {
                worker.execute { if (ws === socket) block() }
            }

            override fun onOpen(webSocket: WebSocket, response: Response) = current(webSocket) {
                val hello = JSONObject().put("type", "hello").put("clientId", clientId)
                    .put("clientType", "mobile").put("protocolVersion", 1)
                    .put("sessionPermissions", org.json.JSONArray().put("workspace.read").put("workspace.write"))
                    .put("capabilities", JSONObject().put("hello_rejection", true)
                        .put("all_providers", true).put("selective_agent_timeline", true))
                if (password.isNotEmpty()) hello.put("auth",
                    JSONObject().put("kind", "password").put("password", password))
                webSocket.send(hello.toString())
            }

            override fun onMessage(webSocket: WebSocket, text: String) = current(webSocket) {
                try {
                    receive(JSONObject(text))
                } catch (_: JSONException) {
                    stop("Invalid Paseo response")
                }
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) = current(webSocket) {
                if (code == 4401 || code == 1008) stop("Access denied") else reconnect()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = current(webSocket) {
                when {
                    response?.code in listOf(401, 403) -> stop("Access denied")
                    t is javax.net.ssl.SSLException -> stop("Secure connection failed")
                    else -> reconnect()
                }
            }

            fun reconnect() {
                reset()
                listener.onStatus("Retrying in ${delay}s", false)
                retry = worker.schedule({ open(url, password) }, delay, SECONDS)
                delay = (delay * 2).coerceAtMost(60)
            }
        }
        socket = http.newWebSocket(Request.Builder().url(url).build(), events)
        timeout = worker.schedule({ events.reconnect() }, 30, SECONDS)
    }

    private fun stop(reason: String) {
        reset()
        listener.onStatus(reason, false)
        listener.onError(reason)
    }

    private fun request(message: JSONObject): String {
        val requestId = id()
        message.put("requestId", requestId)
        socket?.send(JSONObject().put("type", "session").put("message", message).toString())
        return requestId
    }

    private fun directory(cursor: String? = null) {
        val message = JSONObject().put("type", "fetch_agents_request")
            .put("page", JSONObject().put("limit", 200).put("cursor", cursor))
            .put("filter", JSONObject().put("includeArchived", false))
        if (cursor == null) message.put("subscribe", JSONObject().put("subscriptionId", clientId))
        directoryRequest = request(message)
    }

    private fun receive(frame: JSONObject) {
        when (frame.optString("type")) {
            "hello.rejected", "hello.challenge" -> return stop("Check password or server authentication")
            "session" -> Unit
            else -> return
        }
        val message = frame.getJSONObject("message")
        val type = message.getString("type")
        val payload = message.optJSONObject("payload") ?: return
        if (!ready) {
            if (type == "status" && payload.optString("status") == "server_info") {
                ready = true
                directory()
            }
            return
        }
        val requestId = payload.optString("requestId")
        when (type) {
            "fetch_agents_response" -> {
                if (requestId != directoryRequest || requestId.isEmpty()) return
                val entries = payload.getJSONArray("entries")
                for (i in 0 until entries.length()) {
                    val row = entries.getJSONObject(i).getJSONObject("agent")
                    if (row.getString("id") !in liveChanges) update(row)
                }
                val page = payload.optJSONObject("pageInfo")
                val cursor = page?.opt("nextCursor") as? String
                if (page?.optBoolean("hasMore") == true && !cursor.isNullOrBlank()) {
                    directory(cursor)
                    return
                }
                directoryRequest = ""
                liveChanges.clear()
                timeout?.cancel(false)
                delay = 1
                publish()
                listener.onStatus("Connected", true)
                agents.values.sortedByDescending { it.updatedAt }
                    .filter { it.provider.equals("codex", true) && it.status == "idle" }
                    .take(20).forEach(::timeline)
            }
            "agent_update" -> {
                val agentId = when (payload.optString("kind")) {
                    "upsert" -> update(payload.getJSONObject("agent"))
                    "remove" -> payload.getString("agentId").also { agents.remove(it) }
                    else -> return
                }
                if (directoryRequest.isNotEmpty()) liveChanges.add(agentId) else publish()
            }
            "send_agent_message_response" -> {
                if (sends.remove(requestId) && !payload.optBoolean("accepted"))
                    listener.onError("Paseo declined the message")
            }
            "fetch_agent_timeline_response" -> {
                val live = replies.remove(requestId)
                val agent = pending.remove(requestId) ?: return
                if (agent.id != payload.optString("agentId") || agents[agent.id] != agent) return
                val entries = payload.optJSONArray("entries") ?: return
                for (i in entries.length() - 1 downTo 0) {
                    val item = entries.getJSONObject(i).getJSONObject("item")
                    when (item.optString("type")) {
                        "user_message" -> break
                        "assistant_message" -> {
                            val text = item.optString("text").trim()
                            if (text.isEmpty()) continue
                            agents[agent.id] = agent.copy(summary = text.take(1200))
                            publish()
                            if (live) listener.onReply(agent.id, text.take(1200))
                            break
                        }
                    }
                }
            }
            "rpc_error" -> if (requestId == directoryRequest && requestId.isNotEmpty()) {
                stop("Cannot read agent directory")
            } else if (sends.remove(requestId)) {
                listener.onError("Cannot send message to Paseo")
            } else {
                replies.remove(requestId)
                pending.remove(requestId)
            }
        }
    }

    private fun update(row: JSONObject): String {
        val key = row.getString("id")
        if (!row.isNull("archivedAt") || row.optBoolean("internal") || row.optBoolean("background")) {
            agents.remove(key)
            return key
        }
        val previous = agents[key]
        val updated = runCatching { Instant.parse(row.optString("updatedAt")).toEpochMilli() }.getOrDefault(0)
        val state = when {
            (row.optJSONArray("pendingPermissions")?.length() ?: 0) > 0 -> "permission"
            row.optBoolean("nextTurnPending") -> "running"
            else -> row.getString("status")
        }
        val agent = Agent(key, (row.opt("title") as? String)?.takeIf { it.isNotBlank() } ?: key.take(8),
            state, row.optString("cwd"), row.optString("provider"), updatedAt = updated)
        agents[key] = if (previous?.copy(summary = "") == agent) previous else agent
        if (directoryRequest.isEmpty() && state == "idle" && previous?.copy(summary = "") != agent) {
            timeline(agent, previous != null && previous.status != "idle")
        }
        return key
    }

    private fun timeline(agent: Agent, live: Boolean = false) {
        val obsolete = pending.filterValues { it.id == agent.id }.keys
        val needsReply = obsolete.any { it in replies } || live
        replies.removeAll(obsolete)
        pending.keys.removeAll(obsolete)
        val requestId = request(JSONObject().put("type", "fetch_agent_timeline_request")
            .put("agentId", agent.id).put("direction", "tail").put("projection", "projected").put("limit", 12))
        pending[requestId] = agent
        if (needsReply) replies.add(requestId)
    }

    private fun publish() {
        destination = socket?.let { Destination(it, agents.filterValues { row -> row.status == "idle" }.keys.toSet()) }
        listener.onAgents(agents.values.sortedByDescending { it.updatedAt })
    }
}
