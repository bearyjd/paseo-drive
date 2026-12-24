package dev.paseo.drive

import okhttp3.*
import okhttp3.mockwebserver.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit.SECONDS

class MultiHostTest {
    @Test fun isolatesIdenticalAgentIds() {
        val sent = LinkedBlockingQueue<String>()
        val clients = mutableListOf<PaseoClient>()
        val servers = mutableListOf<MockWebServer>()
        val seen = LinkedBlockingQueue<String>()
        try {
            for (name in listOf("Alto", "Tower", "DigitalOcean")) {
                val server = MockWebServer()
                servers.add(server)
                server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        val frame = JSONObject(text)
                        val msg = frame.optJSONObject("message") ?: frame
                        fun emit(kind: String, payload: String) {
                            webSocket.send("""{"type":"session","message":{"type":"$kind","payload":$payload}}""")
                        }
                        when (msg.getString("type")) {
                            "hello" -> emit("status", """{"status":"server_info"}""")
                            "fetch_agents_request" -> emit("fetch_agents_response",
                                """{"requestId":"${msg.getString("requestId")}","entries":[{"agent":{"id":"a","title":"$name","cwd":"/netlens","provider":"claude","status":"idle"}}]}""")
                            "send_agent_message_request" -> sent.add(name)
                        }
                    }
                }))
                server.start()
                val client = PaseoClient(object : PaseoClient.Listener {
                    override fun onStatus(message: String, connected: Boolean) {}
                    override fun onAgents(agents: List<Agent>) { seen.add("$name/${agents.single().title}") }
                    override fun onError(message: String) { seen.add("Error") }
                })
                clients.add(client)
                client.connect(server.url("/ws").toString())
            }
            assertEquals(setOf("Alto/Alto", "Tower/Tower", "DigitalOcean/DigitalOcean"),
                List(3) { seen.poll(5, SECONDS) }.toSet())
            assertTrue(clients[1].send("a", "hello"))
            assertEquals("Tower", sent.poll(5, SECONDS))
            assertTrue(sent.isEmpty())
        } finally {
            clients.forEach { it.close() }
            servers.forEach { it.shutdown() }
        }
    }
}
