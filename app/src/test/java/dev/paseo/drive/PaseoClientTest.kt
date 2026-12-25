package dev.paseo.drive

import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS

class PaseoClientTest {
    @Test fun addresses() {
        assertEquals("wss://host:6767/ws", PaseoClient.normalizeUrl("https://host:6767"))
        assertEquals("ws://127.0.0.1/ws", PaseoClient.normalizeUrl("ws://127.0.0.1/"))
        listOf("ws://host", "wss://user@host", "wss://host?a", "wss://host#b",
            "https://host:70000", "ftp://host", "host").forEach { assertNull(PaseoClient.normalizeUrl(it)) }
    }

    @Test fun promptAndReply() {
        val server = MockWebServer()
        val events = LinkedBlockingQueue<Pair<WebSocket, JSONObject>>()
        val snapshots = LinkedBlockingQueue<List<Agent>>()
        val replies = LinkedBlockingQueue<String>()
        val receipts = LinkedBlockingQueue<Delivery>()
        val projectResults = LinkedBlockingQueue<List<String>>()
        val alerts = LinkedBlockingQueue<String>()
        val errors = LinkedBlockingQueue<String>()
        val client = PaseoClient(object : PaseoClient.Listener {
            override fun onStatus(message: String, connected: Boolean) {}
            override fun onAgents(agents: List<Agent>) { snapshots.add(agents) }
            override fun onReply(agentId: String, text: String) { replies.add("$agentId:$text") }
            override fun onDelivery(delivery: Delivery) { receipts.add(delivery) }
            override fun onAttention(agentId: String, kind: String) { alerts.add(kind) }
            override fun onProjects(projects: List<String>) { projectResults.add(projects) }
            override fun onError(message: String) { errors.add(message) }
        }, receiptTimeoutMs = 800, reportTimeoutMs = 500)
        val peer = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                events.add(webSocket to JSONObject(text))
            }
        }
        repeat(2) { server.enqueue(MockResponse().withWebSocketUpgrade(peer)) }
        server.start()
        try {
            assertEquals(DeliveryState.OFFLINE, client.send(Agent("a", "Fix", "idle", "/app"), "offline").state)
            client.connect(server.url("/ws").toString(), "test only")
            val (ws, hello) = requireNotNull(events.poll(5, SECONDS))
            assertEquals("hello", hello.getString("type"))
            assertEquals("test only", hello.getJSONObject("auth").getString("password"))
            fun emit(type: String, data: JSONObject) {
                assertTrue(ws.send(JSONObject().put("type", "session").put("message",
                    JSONObject().put("type", type).put("payload", data)).toString()))
            }
            fun next() = requireNotNull(events.poll(5, SECONDS)).second.getJSONObject("message")
            emit("status", JSONObject().put("status", "server_info").put("features",
                JSONObject().put("nonAgentMessageQueue", true).put("agentMessageQueue", true)))
            val fetch = next()
            assertEquals("fetch_agents_request", fetch.getString("type"))
            assertTrue(fetch.has("subscribe"))
            val workspace = next()
            assertEquals("fetch_workspaces_request", workspace.getString("type"))
            emit("fetch_workspaces_response", JSONObject().put("requestId", workspace.getString("requestId"))
                .put("entries", JSONArray("""[{"id":"w","projectDisplayName":"Lens","name":"main"}]"""))
                .put("emptyProjects", JSONArray("""[{"projectDisplayName":"Empty"}]""")))
            assertEquals(listOf("Empty", "Lens"), projectResults.poll(5, SECONDS))
            val row = JSONObject().put("workspaceId", "w").put("id", "a").put("title", "Fix").put("cwd", "/app")
                .put("provider", "claude").put("status", "idle").put("updatedAt", "2026-01-01T00:00:00Z")
            val entry = JSONObject().put("agent", row)
            emit("fetch_agents_response", JSONObject().put("requestId", fetch.getString("requestId"))
                .put("entries", JSONArray().put(entry)))
            val idle = requireNotNull(snapshots.poll(5, SECONDS)).single()
            assertEquals("Lens", idle.project)
            assertEquals("main", idle.workspace)
            assertEquals(DeliveryState.STALE, client.send(idle.copy(id = "unknown"), "wrong host").state)
            assertEquals(DeliveryState.STALE, client.send(idle.copy(title = "old"), "renamed").state)
            val submitted = client.send(idle, "How are tests?")
            assertEquals(DeliveryState.SUBMITTED, submitted.state)
            val sent = next()
            assertEquals("send_agent_message_request", sent.getString("type"))
            assertEquals("a", sent.getString("agentId"))
            assertEquals("How are tests?", sent.getString("text"))
            assertEquals("queue", sent.getString("activeTurnBehavior"))
            emit("send_agent_message_response", JSONObject().put("requestId", sent.getString("requestId"))
                .put("agentId", "a").put("accepted", false))
            assertEquals(submitted.copy(state = DeliveryState.REJECTED), receipts.poll(5, SECONDS))
            client.requestReport(idle)
            val droppedReport = next().getString("requestId")
            val lost = client.send(idle, "no receipt")
            assertEquals(lost.requestId, next().getString("requestId"))
            val ack = JSONObject().put("requestId", lost.requestId).put("accepted", true)
            emit("send_agent_message_response", ack.put("agentId", "wrong"))
            emit("send_agent_message_response", ack.put("agentId", "a").put("messageId", "wrong"))
            assertEquals(lost.copy(state = DeliveryState.UNKNOWN), receipts.poll(5, SECONDS))
            emit("send_agent_message_response", ack.put("messageId", lost.messageId))
            client.requestReport(idle)
            assertNotEquals(droppedReport, next().getString("requestId"))
            row.put("status", "running")
            emit("agent_update", entry.put("kind", "upsert"))
            val busy = requireNotNull(snapshots.poll(5, SECONDS)).single()
            assertEquals("running", busy.status)
            assertEquals(DeliveryState.BUSY, client.send(idle, "agent became busy").state)
            val inspection = next()
            assertEquals("agent.queue.sync.request", inspection.getString("type"))
            emit("agent.queue.sync.response", JSONObject().put("requestId", inspection.getString("requestId"))
                .put("snapshot", JSONObject().put("items", JSONArray().put(JSONObject()))))
            assertEquals(1, snapshots.poll(5, SECONDS)?.single()?.queued)
            val queued = client.send(busy, "explicit queue", allowBusy = true)
            assertEquals(queued.requestId, next().getString("requestId"))
            emit("send_agent_message_response", ack.put("messageId", queued.messageId)
                .put("requestId", queued.requestId).put("deliveryStatus", "queued"))
            assertEquals(queued.copy(state = DeliveryState.QUEUED), receipts.poll(5, SECONDS))
            val staleQueue = next()
            assertEquals("agent.queue.sync.request", staleQueue.getString("type"))
            val alert = JSONObject().put("agentId", "a").put("reason", "finished").put("shouldNotify", true)
            repeat(2) { emit("agent_attention_required", alert) }
            assertEquals("finished", alerts.poll(5, SECONDS))
            row.put("status", "idle")
            emit("agent_update", entry.put("kind", "upsert"))
            assertEquals("idle", snapshots.poll(5, SECONDS)?.single()?.status)
            emit("agent.queue.sync.response", JSONObject().put("requestId", staleQueue.getString("requestId"))
                .put("snapshot", JSONObject().put("items", JSONArray().put(JSONObject()))))
            val tail = next()
            assertEquals("fetch_agent_timeline_request", tail.getString("type"))
            fun item(type: String) = JSONObject().put("item", JSONObject().put("type", type).put("text", type))
            emit("fetch_agent_timeline_response", JSONObject().put("requestId", tail.getString("requestId"))
                .put("agentId", "a").put("entries", JSONArray().put(item("assistant_message")).put(item("reasoning"))))
            assertEquals("a:assistant_message", replies.poll(5, SECONDS))
            val latest = requireNotNull(snapshots.poll(5, SECONDS)).single()
            assertEquals("assistant_message", latest.summary)
            assertNull(alerts.poll(750, java.util.concurrent.TimeUnit.MILLISECONDS))
            row.put("status", "permission")
            emit("agent_update", entry.put("kind", "upsert"))
            assertEquals("permission", snapshots.poll(5, SECONDS)?.single()?.status)
            assertNull(alerts.poll(750, java.util.concurrent.TimeUnit.MILLISECONDS))
            emit("agent_attention_required", alert.put("reason", "permission").put("shouldNotify", false))
            row.put("status", "idle")
            emit("agent_update", entry.put("kind", "upsert"))
            val againIdle = requireNotNull(snapshots.poll(5, SECONDS)).single()
            assertEquals("fetch_agent_timeline_request", next().getString("type"))
            assertTrue(alerts.isEmpty())
            val interrupted = client.send(againIdle, "disconnect")
            assertEquals(interrupted.requestId, next().getString("requestId"))
            ws.close(1000, "restart")
            val (replacement, again) = requireNotNull(events.poll(5, SECONDS))
            assertEquals("hello", again.getString("type"))
            assertEquals(interrupted.copy(state = DeliveryState.UNKNOWN), receipts.poll(5, SECONDS))
            assertEquals(DeliveryState.OFFLINE, client.send(idle, "stale").state)
            replacement.send("""{"type":"hello.rejected","reason":"incorrect_password"}""")
            assertNotNull(errors.poll(5, SECONDS))
            assertTrue(events.isEmpty())
        } finally {
            client.close()
            server.shutdown()
        }
    }
}
