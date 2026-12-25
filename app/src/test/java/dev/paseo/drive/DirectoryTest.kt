package dev.paseo.drive

import org.junit.Assert.*
import org.junit.Test

class DirectoryTest {
    private val directory = Directory()
    private val atlas = Agent("same", "Atlas", "idle", "/app", provider = "codex", summary = "Fixed tests",
        generation = 1, project = "NetLens", workspace = "Feature work", canQueue = true)
    private val rows = mapOf("Alto" to listOf(atlas), "Tower" to listOf(atlas.copy(generation = 2, provider = "claude")))
    private fun ask(text: String) = directory.resolve(text, rows, rows.keys + "DigitalOcean",
        mapOf("Tower" to listOf("No agents yet")), 100).orEmpty()

    @Test fun clarifyBeforeChoosing() {
        assertTrue(ask("Talk to Atlas").contains("Which one"))
        assertNull(directory.target)
        assertTrue(ask("Tower").contains("Selected Atlas on Tower"))
        assertEquals(2L, directory.target!!.agent.generation)
        assertTrue(ask("What changed?").contains("Fixed tests"))
        assertTrue(ask("Switch to the Net Lens agent on Alto").contains("Selected Atlas on Alto"))
        assertTrue(ask("Talk to Atlas on Digital Ocean").contains("offline"))
        assertNull(directory.target)
    }

    @Test fun noGuessingOrCrossHostReuse() {
        ask("Talk to Atlas on Alto")
        assertTrue(ask("Talk to Atla").contains("No exact match"))
        assertNull(directory.target)
        ask("Talk to NetLens")
        assertTrue(ask("codex").contains("Selected Atlas on Alto"))
        assertTrue(ask("List projects on Tower").contains("No agents yet"))
        assertTrue(ask("List hosts").contains("DigitalOcean offline"))
    }

    @Test fun staleAgentAndRetainedUpdate() {
        ask("Talk to Feature Work on Alto")
        assertTrue(directory.refresh("Alto", listOf(atlas.copy(summary = "", status = "running"))))
        assertTrue(ask("repeat that").contains("Fixed tests"))
        assertTrue(directory.refresh("Alto", listOf(atlas.copy(generation = 99))))
        assertNull(directory.target)
        assertEquals("", directory.latest)
        ask("Talk to Atlas on Alto")
        assertTrue(directory.refresh("Alto", listOf(atlas.copy(title = "Renamed"))))
        assertNull(directory.target)
    }

    @Test fun explicitBusyQueueAndPreservedPunctuation() {
        val convo = Conversation { 0 }
        val target = Target("Alto", atlas.copy(status = "running")).destination
        val messages = mutableListOf<String>()
        fun say(input: String) = convo.respond(input, target, { _, body -> messages.add(body) }, { false }, { "" })
        assertFalse(say("Tell agent what changed?").prompt)
        assertTrue(say("Queue task What changed?").prompt)
        assertTrue(messages.isEmpty())
        say("Confirm send")
        say("Confirm send")
        assertEquals(listOf("What changed?"), messages)
    }

    @Test fun distinguishTargetsWithSameSpokenName() {
        val other = atlas.copy(id = "other", workspace = "Bug fixes")
        val sameHost = mapOf("Tower" to listOf(atlas, other))
        directory.resolve("Talk to Bug fixes on Tower", sameHost, sameHost.keys, emptyMap(), 100)
        assertEquals("Atlas, Bug fixes", directory.target!!.destination.title)
        assertTrue(directory.refresh("Tower", listOf(other)))
        val colliding = listOf(atlas, other.copy(workspace = atlas.workspace)).targets("Tower")
        assertNotEquals(colliding.first().destination.title, colliding.last().destination.title)
    }
}
