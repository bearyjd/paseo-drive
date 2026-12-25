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
    val provider: String = "", val summary: String = "", val updatedAt: Long = 0,
    val generation: Long = 0, val canQueue: Boolean = false, val project: String = "",
    val workspace: String = "", val queued: Int = -1, val workspaceId: String = ""
)

enum class DeliveryState { SUBMITTED, ACCEPTED, QUEUED, REJECTED, UNKNOWN, OFFLINE, UNSUPPORTED, STALE, BUSY }

data class Delivery(
    val generation: Long, val agentId: String, val requestId: String, val messageId: String,
    val state: DeliveryState
)

/** One instance per host. Callbacks run on the client's worker thread. */
class PaseoClient(private val listener: Listener, private val receiptTimeoutMs: Long = 15000) : AutoCloseable {
    interface Listener {
        fun onStatus(message: String, connected: Boolean)
        fun onAgents(agents: List<Agent>)
        fun onError(message: String)
        fun onDelivery(delivery: Delivery) {}
        fun onAttention(agentId: String, kind: String) {}
        fun onProjects(projects: List<String>) {}
        fun onReply(agentId: String, text: String) {}
    }

    companion object {
        private val generations = java.util.concurrent.atomic.AtomicLong()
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

    private var lifecycle = 0L
    private var generation = 0L
    private var canQueue = false
    private var inspectQueue = false
    private var online = false
    private var workspaceRequest = ""
    private val workspaces = mutableMapOf<String, Pair<String, String>>()
    private val projects = mutableSetOf<String>()
    private val queueRequests = mutableMapOf<String, String>()
    private val sends = mutableMapOf<String, Delivery>()
    private val replies = mutableSetOf<String>()
    private val alerts = mutableMapOf<String, String>()

    // Check the same snapshot the caller confirmed, under the socket callback lock.
    @Synchronized fun send(agent: Agent, text: String, allowBusy: Boolean = false): Delivery {
        val requestId = id()
        val messageId = id()
        fun result(state: DeliveryState) = Delivery(generation, agent.id, requestId, messageId, state)
        val ws = socket ?: return result(DeliveryState.OFFLINE)
        if (!online) return result(DeliveryState.OFFLINE)
        if (!canQueue) return result(DeliveryState.UNSUPPORTED)
        val current = agents[agent.id] ?: return result(DeliveryState.STALE)
        if (current.status != "idle" && !(allowBusy && current.status == "running"))
            return result(DeliveryState.BUSY)
        if (text.isBlank() || current.copy(summary = "", queued = -1) != agent.copy(summary = "", queued = -1))
            return result(DeliveryState.STALE)
        val message = JSONObject().put("type", "send_agent_message_request")
            .put("agentId", agent.id).put("text", text).put("requestId", requestId)
            .put("messageId", messageId).put("activeTurnBehavior", "queue")
        if (!ws.send(JSONObject().put("type", "session").put("message", message).toString()))
            return result(DeliveryState.OFFLINE)
        val submitted = result(DeliveryState.SUBMITTED)
        sends[requestId] = submitted
        worker.schedule({
            synchronized(this) { settle(requestId, DeliveryState.UNKNOWN) }
        }, receiptTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        return submitted
    }

    private fun settle(requestId: String, state: DeliveryState) {
        val record = sends.remove(requestId) ?: return
        listener.onDelivery(record.copy(state = state))
    }

    private fun receipt(requestId: String, payload: JSONObject) {
        val record = sends[requestId] ?: return
        if (payload.opt("agentId") != record.agentId ||
            (payload.has("messageId") && payload.opt("messageId") != record.messageId)) return
        val state = when {
            payload.opt("accepted") == false -> DeliveryState.REJECTED
            payload.opt("accepted") != true || !payload.isNull("error") -> return
            payload.opt("deliveryStatus") == "queued" -> DeliveryState.QUEUED
            payload.has("deliveryStatus") -> return
            else -> DeliveryState.ACCEPTED
        }
        settle(requestId, state)
        if (state == DeliveryState.QUEUED) inspect(record.agentId)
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

    // Revoke callbacks synchronously, before the worker can drain an older socket.
    @Synchronized fun connect(url: String, password: String = "") {
        online = false
        val epoch = ++lifecycle
        worker.execute {
            synchronized(this) {
                if (epoch != lifecycle) return@synchronized
                reset()
                delay = 1
                val endpoint = normalizeUrl(url)
                if (endpoint == null) {
                    listener.onStatus("Invalid server address", false)
                    listener.onError("Use a secure wss:// server address")
                } else open(endpoint, password)
            }
        }
    }

    @Synchronized override fun close() {
        online = false
        val epoch = ++lifecycle
        worker.execute { synchronized(this) { if (epoch == lifecycle) reset() } }
    }

    private fun reset() {
        online = false
        sends.keys.toList().forEach { settle(it, DeliveryState.UNKNOWN) }
        alerts.clear()
        queueRequests.clear()
        workspaces.clear()
        projects.clear()
        workspaceRequest = ""
        canQueue = false
        inspectQueue = false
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
        val epoch = lifecycle
        generation = generations.incrementAndGet()
        listener.onStatus("Connecting", false)
        val events = object : WebSocketListener() {
            private fun current(ws: WebSocket, block: () -> Unit) {
                worker.execute {
                    synchronized(this@PaseoClient) {
                        if (epoch == lifecycle && ws === socket) block()
                    }
                }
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
                retry = worker.schedule({
                    synchronized(this@PaseoClient) { if (epoch == lifecycle) open(url, password) }
                }, delay, SECONDS)
                delay = (delay * 2).coerceAtMost(60)
            }
        }
        socket = http.newWebSocket(Request.Builder().url(url).build(), events)
        timeout = worker.schedule({ synchronized(this) { if (epoch == lifecycle) events.reconnect() } }, 30, SECONDS)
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
                val features = payload.optJSONObject("features")
                canQueue = features?.opt("nonAgentMessageQueue") == true
                inspectQueue = features?.opt("agentMessageQueue") == true
                directory()
                if (canQueue || features?.opt("stableProjectIdentity") == true) workspacePage()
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
                online = true
                publish()
                agents.values.filter { it.status == "running" }.take(20).forEach { inspect(it.id) }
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
            "send_agent_message_response" -> receipt(requestId, payload)
            "fetch_workspaces_response" -> if (workspaceRequest.isNotEmpty() && requestId == workspaceRequest)
                workspaceResult(payload)
            "agent.queue.sync.response" -> {
                val key = queueRequests.remove(requestId) ?: return
                val agent = agents[key] ?: return
                val count = payload.optJSONObject("snapshot")?.optJSONArray("items")?.length() ?: return
                agents[key] = agent.copy(queued = count)
                publish()
            }
            "agent_attention_required" -> {
                val key = payload.optString("agentId")
                val reason = payload.optString("reason")
                if (key in agents && reason in listOf("finished", "permission", "error"))
                    attention(key, reason, payload.opt("shouldNotify") == true)
            }
            "fetch_agent_timeline_response" -> {
                val live = replies.remove(requestId)
                val agent = pending.remove(requestId) ?: return
                val current = agents[agent.id] ?: return
                if (agent.id != payload.optString("agentId") || current.status != "idle" ||
                    current.updatedAt != agent.updatedAt) return
                val entries = payload.optJSONArray("entries") ?: return
                for (i in entries.length() - 1 downTo 0) {
                    val item = entries.getJSONObject(i).getJSONObject("item")
                    when (item.optString("type")) {
                        "user_message" -> break
                        "assistant_message" -> {
                            val text = item.optString("text").trim()
                            if (text.isEmpty()) continue
                            agents[agent.id] = current.copy(summary = text.take(1200))
                            publish()
                            if (live) listener.onReply(agent.id, text.take(1200))
                            break
                        }
                    }
                }
            }
            "rpc_error" -> if (requestId == directoryRequest && requestId.isNotEmpty()) {
                stop("Cannot read agent directory")
            } else if (requestId in sends) {
                if (!payload.has("requestType") || payload.opt("requestType") == "send_agent_message_request")
                    settle(requestId, DeliveryState.REJECTED)
            } else {
                queueRequests.remove(requestId)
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
        val workspaceId = row.opt("workspaceId") as? String ?: ""
        val names = workspaces[workspaceId]
        val agent = Agent(key, (row.opt("title") as? String)?.takeIf { it.isNotBlank() } ?: key.take(8),
            state, row.optString("cwd"), row.optString("provider"), updatedAt = updated,
            generation = generation, canQueue = canQueue, workspaceId = workspaceId,
            workspace = names?.second.orEmpty(), project = names?.first.orEmpty(),
            queued = if (previous?.status == state) previous.queued else -1)
        agents[key] = if (previous?.copy(summary = "") == agent) previous else agent
        if (directoryRequest.isEmpty() && previous != null && state != previous.status) {
            if (state == "running") {
                alerts.remove(key)
                inspect(key)
            } else {
                val reason = when (state) {
                    "idle" -> if (previous.status == "running") "finished" else null
                    "error", "permission" -> state
                    else -> null
                }
                if (reason != null) {
                    val currentGeneration = generation
                    worker.schedule({
                        synchronized(this) {
                            if (online && generation == currentGeneration && agents[key]?.status == state)
                                attention(key, reason, true)
                        }
                    }, 600, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
            }
        }
        if (directoryRequest.isEmpty() && state == "idle" && previous?.copy(summary = "") != agent) {
            timeline(agent, previous != null && previous.status != "idle")
        }
        return key
    }

    fun requestReport(selected: Agent) {
        worker.execute {
            synchronized(this) {
                val current = agents[selected.id] ?: return@synchronized
                if (online && generation == selected.generation && current.summary.isBlank() &&
                    current.status == "idle" && pending.values.none { it.id == current.id })
                    timeline(current)
            }
        }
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

    private fun attention(key: String, reason: String, notify: Boolean) {
        if (alerts.put(key, reason) != reason && notify) listener.onAttention(key, reason)
    }

    private fun inspect(key: String) {
        if (!inspectQueue || key !in agents) return
        queueRequests.entries.removeAll { it.value == key }
        val requestId = request(JSONObject().put("type", "agent.queue.sync.request")
            .put("args", JSONObject().put("agentId", key)))
        queueRequests[requestId] = key
    }

    private fun workspacePage(cursor: String? = null) {
        workspaceRequest = request(JSONObject().put("type", "fetch_workspaces_request")
            .put("page", JSONObject().put("limit", 200).put("cursor", cursor)))
    }

    private fun workspaceResult(payload: JSONObject) {
        val entries = payload.optJSONArray("entries") ?: return
        for (i in 0 until entries.length()) {
            val row = entries.getJSONObject(i)
            val project = row.opt("projectDisplayName") as? String ?: ""
            if (project.isNotBlank()) projects.add(project)
            workspaces[row.getString("id")] = project to row.optString("name")
        }
        val empty = payload.optJSONArray("emptyProjects")
        if (empty != null) for (i in 0 until empty.length()) {
            val name = empty.getJSONObject(i).optString("projectDisplayName")
            if (name.isNotBlank()) projects.add(name)
        }
        val page = payload.optJSONObject("pageInfo")
        val cursor = page?.opt("nextCursor") as? String
        if (page?.optBoolean("hasMore") == true && !cursor.isNullOrBlank()) {
            workspacePage(cursor)
            return
        }
        workspaceRequest = ""
        listener.onProjects(projects.sorted())
        agents.entries.forEach { entry ->
            val names = workspaces[entry.value.workspaceId] ?: return@forEach
            entry.setValue(entry.value.copy(project = names.first, workspace = names.second))
        }
        if (online) publish()
    }

    private fun publish() {
        listener.onAgents(agents.values.sortedByDescending { it.updatedAt })
    }
}
