package dev.paseo.drive

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Opt-in only. Requires a disposable, empty, password-protected test daemon. */
class DaemonSmokeTest {
    @Test fun passwordAndDirectory() {
        val url = System.getenv("DRIVE_TEST_DAEMON").orEmpty()
        assumeTrue(url.startsWith("wss://127.0.0.1:"))
        val password = requireNotNull(System.getenv("DRIVE_TEST_PASSWORD"))
        fun probe(credential: String): String? {
            val outcomes = LinkedBlockingQueue<String>()
            val client = PaseoClient(object : PaseoClient.Listener {
                override fun onAgents(agents: List<Agent>) {}
                override fun onStatus(message: String, connected: Boolean) {
                    if (connected) outcomes.offer("connected")
                    if (message.startsWith("Retrying")) outcomes.offer("transport")
                }
                override fun onError(message: String) { outcomes.offer(message) }
            })
            return try {
                client.connect(url, credential)
                outcomes.poll(12, TimeUnit.SECONDS)
            } finally { client.close() }
        }
        assertEquals("Check password or server authentication", probe("wrong-$password"))
        assertEquals("connected", probe(password))
    }
}
