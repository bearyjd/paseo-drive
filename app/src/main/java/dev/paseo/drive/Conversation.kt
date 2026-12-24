package dev.paseo.drive

data class Destination(val host: String, val id: String, val title: String)
data class Answer(val text: String, val prompt: Boolean = false)

class Conversation(private val now: () -> Long) {
    private data class Draft(val to: Destination, val message: String, val expires: Long)
    private var draft: Draft? = null
    private val deferred = Regex("""(?i)\b(approv\w*|permissions?|authori[sz]\w*|deploy\w*|publish|push|merge|commit|delete|remove|drop|wipe|destroy|revert|reset|restart|install|run|execute|terminal|shell|sudo|review|release|production|override|bypass)\b""")
    fun cancel() { draft = null }

    fun respond(input: String, selected: Destination?, send: (Destination, String) -> Boolean,
                save: (String) -> Boolean, ask: (String) -> String): Answer {
        val prior = draft
        cancel()
        val text = input.trim().trimEnd('.', '?', '!')
        val command = text.lowercase()
        return when {
            command == "cancel" -> Answer("Cancelled.")
            command == "confirm send" -> when {
                prior == null || prior.to != selected || now() >= prior.expires ->
                    Answer("No current message. Dictate it again.")
                send(prior.to, prior.message) -> Answer("Submitted. Waiting for the agent.")
                else -> Answer("Could not submit. Check the agent when parked.")
            }
            command.startsWith("tell agent ") -> {
                val body = text.substring(11).trim()
                when {
                    selected == null -> Answer("Choose an idle agent while parked first.")
                    body.length !in 2..160 -> Answer("Keep your message under 160 characters.")
                    deferred.containsMatchIn(body) || body.startsWith("/") ->
                        Answer("Leave that action for when you're parked.")
                    else -> {
                        draft = Draft(selected, body, now() + 60000)
                        Answer("To ${selected.title} on ${selected.host}. $body. Say confirm send, or cancel.", true)
                    }
                }
            }
            listOf("save an idea ", "save idea ", "remind me ", "remember ", "save a task ", "note ").any(command::startsWith) ->
                Answer(if (save(input.trim())) "Saved for later review." else "Couldn't save the note.")
            else -> Answer(ask(text))
        }
    }
}
