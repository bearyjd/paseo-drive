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
        val errors = LinkedBlockingQueue<String>()
        val client = PaseoClient(object : PaseoClient.Listener {
            override fun onStatus(message: String, connected: Boolean) {}
            override fun onAgents(agents: List<Agent>) { snapshots.add(agents) }
            override fun onReply(agentId: String, text: String) { replies.add("$agentId:$text") }
            override fun onError(message: String) { errors.add(message) }
        })
        val peer = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                events.add(webSocket to JSONObject(text))
            }
        }
        repeat(2) { server.enqueue(MockResponse().withWebSocketUpgrade(peer)) }
        server.start()
        try {
            assertFalse(client.send("a", "offline"))
            client.connect(server.url("/ws").toString(), "test only")
            val (ws, hello) = requireNotNull(events.poll(5, SECONDS))
            assertEquals("hello", hello.getString("type"))
            assertEquals("test only", hello.getJSONObject("auth").getString("password"))
            fun emit(type: String, data: JSONObject) {
                assertTrue(ws.send(JSONObject().put("type", "session").put("message",
                    JSONObject().put("type", type).put("payload", data)).toString()))
            }
            fun next() = requireNotNull(events.poll(5, SECONDS)).second.getJSONObject("message")
            emit("status", JSONObject().put("status", "server_info"))
            val fetch = next()
            assertEquals("fetch_agents_request", fetch.getString("type"))
            assertTrue(fetch.has("subscribe"))
            val row = JSONObject().put("id", "a").put("title", "Fix").put("cwd", "/app")
                .put("provider", "claude").put("status", "idle").put("updatedAt", "2026-01-01T00:00:00Z")
            val entry = JSONObject().put("agent", row)
            emit("fetch_agents_response", JSONObject().put("requestId", fetch.getString("requestId"))
                .put("entries", JSONArray().put(entry)))
            assertEquals("idle", snapshots.poll(5, SECONDS)?.single()?.status)
            assertFalse(client.send("unknown", "wrong host"))
            assertTrue(client.send("a", "How are tests?"))
            val sent = next()
            assertEquals("send_agent_message_request", sent.getString("type"))
            assertEquals("a", sent.getString("agentId"))
            assertEquals("How are tests?", sent.getString("text"))
            assertEquals("queue", sent.getString("activeTurnBehavior"))
            emit("send_agent_message_response", JSONObject().put("requestId", sent.getString("requestId"))
                .put("accepted", false))
            assertNotNull(errors.poll(5, SECONDS))
            row.put("status", "running")
            emit("agent_update", entry.put("kind", "upsert"))
            assertEquals("running", snapshots.poll(5, SECONDS)?.single()?.status)
            assertFalse(client.send("a", "agent became busy"))
            row.put("status", "idle")
            emit("agent_update", entry.put("kind", "upsert"))
            assertEquals("idle", snapshots.poll(5, SECONDS)?.single()?.status)
            val tail = next()
            assertEquals("fetch_agent_timeline_request", tail.getString("type"))
            fun item(type: String) = JSONObject().put("item", JSONObject().put("type", type).put("text", type))
            emit("fetch_agent_timeline_response", JSONObject().put("requestId", tail.getString("requestId"))
                .put("agentId", "a").put("entries", JSONArray().put(item("assistant_message")).put(item("reasoning"))))
            assertEquals("a:assistant_message", replies.poll(5, SECONDS))
            assertEquals("assistant_message", snapshots.poll(5, SECONDS)?.single()?.summary)
            ws.close(1000, "restart")
            val (replacement, again) = requireNotNull(events.poll(5, SECONDS))
            assertEquals("hello", again.getString("type"))
            assertFalse(client.send("a", "stale"))
            replacement.send("""{"type":"hello.rejected","reason":"incorrect_password"}""")
            assertNotNull(errors.poll(5, SECONDS))
            assertTrue(events.isEmpty())
        } finally {
            client.close()
            server.shutdown()
        }
    }
}
