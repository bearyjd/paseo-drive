package dev.paseo.drive

// Keep identity separate from speech labels. A reconnect invalidates old targets.
fun List<Agent>.targets(host: String): List<Target> {
    val groups = groupBy { key(it.title.take(50)) }
    return map { row ->
        val siblings = groups.getValue(key(row.title.take(50)))
        val suffix = if (siblings.size == 1) "" else {
            val workspace = row.workspace.ifBlank { row.projectName() }.take(32)
            val unique = workspace.isNotBlank() && siblings.count {
                key(it.workspace.ifBlank { it.projectName() }.take(32)) == key(workspace)
            } == 1
            if (unique) ", $workspace" else {
                val length = (6..row.id.length).firstOrNull { n ->
                    siblings.none { it.id != row.id && it.id.take(n) == row.id.take(n) }
                } ?: row.id.length
                ", ID " + row.id.take(length)
            }
        }
        Target(host, row, suffix)
    }
}

data class Target(val host: String, val agent: Agent, val qualifier: String = "") {
    val destination get() = Destination(host, agent.id, agent.title.take(50) + qualifier, agent.generation, agent.status == "running")
    val name get() = "${agent.title.take(50)}$qualifier on $host"
    fun stillMatches(row: Agent) = agent.id == row.id && agent.generation == row.generation &&
        agent.title == row.title && agent.cwd == row.cwd && agent.provider == row.provider &&
        agent.workspaceId == row.workspaceId && agent.project == row.project && agent.workspace == row.workspace
}

fun Agent.projectName() = project.ifBlank { cwd.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\') }
private fun key(s: String) = s.lowercase().filter(Char::isLetterOrDigit)
private fun choices(names: List<String>) = names.distinct().take(4).joinToString(", ") { it.take(42) }

class Directory {
    var target: Target? = null
        private set
    private var options = emptyList<Target>()
    var latest = ""
        private set

    fun clear() { target = null; latest = ""; options = emptyList() }
    fun dismiss() { options = emptyList() }
    fun update(text: String) { latest = text.trim().take(320) }

    fun refresh(host: String, rows: List<Agent>): Boolean {
        val previous = target ?: return false
        if (previous.host != host) return false
        val current = rows.singleOrNull(previous::stillMatches)
        if (current == null) { clear(); return true }
        val refreshed = rows.targets(host).single { it.agent.id == current.id }
        target = refreshed
        if (current.summary.isNotBlank() && previous.agent.summary != current.summary) update(current.summary)
        return previous.qualifier != refreshed.qualifier || previous.agent.status != current.status || previous.agent.canQueue != current.canQueue
    }

    fun select(choice: Target): String {
        clear()
        target = choice
        update(choice.agent.summary)
        val next = when {
            !choice.agent.canQueue -> "Monitoring only."
            choice.agent.status == "running" -> "Say queue task to add a follow-up."
            choice.agent.status == "idle" -> "Say what changed, or tell agent."
            else -> "Check Paseo when parked."
        }
        return "Selected ${choice.name}. ${choice.agent.status}. $next"
    }

    fun resolve(input: String, agents: Map<String, List<Agent>>, hosts: Set<String>,
                projects: Map<String, List<String>>, limit: Int): String? {
        val text = input.trim().trimEnd('.', '!', '?').lowercase()
        val pending = options
        dismiss()
        val all = agents.flatMap { (host, rows) -> rows.targets(host) }
        fun exact(a: String, b: String) = key(a).isNotBlank() && key(a) == key(b)
        fun matches(t: Target, s: String) = listOf(t.agent.title, t.agent.projectName(),
            t.agent.workspace, t.agent.provider).any { exact(it, s) }
        val listing = Regex("""(?:list|show|which) (projects|agents|hosts)(?: on (.+))?""").matchEntire(text)
        if (listing != null) {
            val (kind, qualifier) = listing.destructured
            if (kind == "hosts") return if (hosts.isEmpty()) "No hosts saved." else "Hosts. " +
                choices(hosts.map { if (it in agents) it else "$it offline" })
            val scope = if (qualifier.isBlank()) agents.keys else setOf(hosts.singleOrNull { exact(it, qualifier) }
                ?: return "Name one saved host.")
            if (scope.none { it in agents }) return "No live directory for that request."
            val names = scope.flatMap { host ->
                val rows = agents[host].orEmpty()
                if (kind == "projects") projects[host].orEmpty() + rows.map { it.projectName() }
                else rows.map { it.title }
            }.filter { it.isNotBlank() }.distinct()
            return if (names.isEmpty()) "No $kind found." else "${names.size} $kind. ${choices(names)}."
        }
        val command = Regex("""(?:talk to|switch to|select|connect me to) (.+?)(?: on (.+))?""").matchEntire(text)
        if (command != null || pending.isNotEmpty() && text !in listOf("cancel", "stop")) {
            clear()
            val found = if (command != null) {
                val (what, where) = command.destructured
                val label = what.removePrefix("the ").removeSuffix(" agent")
                val host = if (where.isEmpty()) null else hosts.singleOrNull { exact(it, where) }
                    ?: return "I couldn't identify that host. Say list hosts."
                if (host != null && host !in agents) return "$host is offline."
                all.filter { (host == null || it.host == host) && matches(it, label) }
            } else {
                val label = text.removePrefix("on ")
                all.filter { candidate ->
                    pending.any { it.host == candidate.host && it.stillMatches(candidate.agent) } &&
                        (exact(candidate.host, label) || matches(candidate, label))
                }
            }
            return when (found.size) {
                0 -> "No exact match. Try talk to, then the agent name and host."
                1 -> select(found.single())
                else -> {
                    options = found
                    "Which one? " + choices(found.map { "${it.name}, ${it.agent.provider}" }) +
                        ". Say the host, provider or exact title."
                }
            }
        }
        if (text in listOf("what is queued", "what's queued", "queue status")) {
            val choice = target ?: return "Choose an agent first."
            val count = choice.agent.queued
            return if (count < 0) "No queue count available for ${choice.name}."
                else "Last check for ${choice.name}. $count queued."
        }
        if (text in listOf("what changed", "what did it accomplish", "repeat that", "repeat",
                "read the latest update", "tell me more", "what is it doing", "who am i talking to")) {
            val selected = target ?: return "Select an agent first. Say talk to, then its name."
            if (text == "who am i talking to" || text == "what is it doing")
                return "${selected.name} is ${selected.agent.status}."
            return if (latest.isBlank()) "${selected.name} is ${selected.agent.status}. No report available yet."
                else "${selected.name}. ${latest.take(limit)}"
        }
        return null
    }
}
