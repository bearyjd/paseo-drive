package dev.paseo.drive

import org.junit.Assert.*
import org.junit.Test

class BriefingTest {
    private val now = 100_000_000L
    private val agents = mapOf(
        "Alto" to listOf(
            Agent("a", "Index", "running", "/repo/Atlas"),
            Agent("b", "Lint", "permission", "/repo/NetLens")
        ),
        "Tower" to listOf(
            Agent("c", "Build", "idle", "/repo/Mobile", "codex", "Fixed tests", now - 1000),
            Agent("d", "Docs", "idle", "/repo/Desktop", "codex", "Old tests", 1)
        )
    )
    private fun ask(question: String) = briefing(question, agents, mapOf("DigitalOcean" to "Retrying"), now)

    @Test fun scopesAndCounts() {
        assertTrue("1 active" in ask("What is happening on Alto?"))
        assertTrue("0 active" in ask("What is happening on Tower?"))
        assertTrue("1 need attention" in ask("Give me my morning project briefing"))
        assertTrue("NetLens" in ask("Which projects need my attention?"))
        assertTrue("Build" in ask("Which agents have finished?"))
        assertTrue("1 active" in ask("Atlas status"))
    }

    @Test fun disconnectedIsNotIdle() {
        assertTrue("No live data" in ask("What is happening on DigitalOcean?"))
        assertTrue("No hosts connected" in briefing("briefing", emptyMap(), mapOf("Alto" to "offline")))
    }

    @Test fun overnightUsesRecentReportsOnly() {
        val response = ask("Summarize what Codex accomplished overnight.")
        assertTrue("Fixed tests" in response)
        assertFalse("Old tests" in response)
        assertFalse("Fixed tests" in briefing("Codex overnight", agents, emptyMap(), now + 50_000_000))
    }

    @Test fun commandsAreNeverInterpretedAsActions() {
        assertTrue("Try a project briefing" in ask("deploy a release"))
    }
}
