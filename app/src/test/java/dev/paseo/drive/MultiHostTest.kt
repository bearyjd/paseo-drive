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
        val targets = java.util.concurrent.ConcurrentHashMap<String, Agent>()
        val receipts = LinkedBlockingQueue<String>()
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
                            "hello" -> emit("status", """{"status":"server_info","features":{"nonAgentMessageQueue":${name != "DigitalOcean"}}}""")
                            "fetch_agents_request" -> emit("fetch_agents_response",
                                """{"requestId":"${msg.getString("requestId")}","entries":[{"agent":{"id":"a","title":"$name","cwd":"/netlens","provider":"claude","status":"idle"}}]}""")
                            "send_agent_message_request" -> {
                                sent.add(name)
                                emit("send_agent_message_response",
                                    """{"requestId":"${msg.getString("requestId")}","agentId":"a","accepted":true}""")
                            }
                        }
                    }
                }))
                server.start()
                val client = PaseoClient(object : PaseoClient.Listener {
                    override fun onStatus(message: String, connected: Boolean) {}
                    override fun onAgents(agents: List<Agent>) { targets[name] = agents.single(); seen.add("$name/${agents.single().title}") }
                    override fun onDelivery(delivery: Delivery) { receipts.add("$name/${delivery.state}") }
                    override fun onError(message: String) { seen.add("Error") }
                })
                clients.add(client)
                client.connect(server.url("/ws").toString())
            }
            assertEquals(setOf("Alto/Alto", "Tower/Tower", "DigitalOcean/DigitalOcean"),
                List(3) { seen.poll(5, SECONDS) }.toSet())
            assertEquals(DeliveryState.UNSUPPORTED,
                clients[2].send(targets.getValue("DigitalOcean"), "unsupported").state)
            assertEquals(DeliveryState.STALE, clients[1].send(targets.getValue("Alto"), "wrong").state)
            assertEquals(DeliveryState.SUBMITTED, clients[1].send(targets.getValue("Tower"), "hello").state)
            assertEquals("Tower/ACCEPTED", receipts.poll(5, SECONDS))
            assertEquals("Tower", sent.poll(5, SECONDS))
            assertTrue(sent.isEmpty())
        } finally {
            clients.forEach { it.close() }
            servers.forEach { it.shutdown() }
        }
    }
}
