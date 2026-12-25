package dev.paseo.drive

import org.junit.Assert.*
import org.junit.Test

class ConversationTest {
    private var clock = 0L
    private val conversation = Conversation { clock }
    private val agent = Destination("Alto", "123", "Atlas")
    private val sent = mutableListOf<Pair<Destination, String>>()
    private val saved = mutableListOf<String>()
    private fun say(text: String, to: Destination? = agent) =
        conversation.respond(text, to, { dest, body -> sent.add(dest to body) }, saved::add, { "Briefing" })

    @Test fun requiresExactSingleUseConfirmation() {
        assertTrue(say("Tell agent what changed").prompt)
        assertTrue(sent.isEmpty())
        say("Confirm send.")
        say("confirm send")
        assertEquals(listOf(agent to "what changed"), sent)
    }

    @Test fun interruptedExpiredAndRetargeted() {
        for (interrupt in listOf("cancel", "yes", "briefing", "don't confirm send")) {
            say("Tell agent hello")
            say(interrupt)
            say("confirm send")
        }
        say("Tell agent hello")
        conversation.cancel()
        say("confirm send")
        say("Tell agent hello")
        clock += 60000
        say("confirm send")
        say("Tell agent hello")
        say("confirm send", agent.copy(host = "Tower"))
        assertTrue(sent.isEmpty())
    }

    @Test fun localOnly() {
        say("Remind me to review the Atlas changes", null)
        say("Save an idea to improve NetLens", null)
        assertEquals(2, saved.size)
        for (body in listOf("deploy it", "approve everything", "run tests", "/do", "delete logs", "review code")) {
            assertFalse(say("Tell agent $body").prompt)
            say("confirm send")
        }
        assertTrue(sent.isEmpty())
    }

    @Test fun noOverlappingSubmissionWhileAwaitingReceipt() {
        say("Tell agent first")
        fun wait(input: String) = conversation.respond(input, agent, { _, _ -> error("duplicate send") },
            saved::add, { "briefing" }, awaitingReceipt = true)
        assertFalse(wait("confirm send").prompt)
        assertFalse(wait("tell agent second").prompt)
        say("confirm send")
        assertTrue(sent.isEmpty())
    }
}
