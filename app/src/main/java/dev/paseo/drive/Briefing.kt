package dev.paseo.drive

private fun String.spoken(limit: Int = 42): String =
    replace(Regex("https?://\\S+"), "link").replace(Regex("[`*_#\\s]+"), " ").trim().take(limit)

private fun Agent.project() = cwd.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').spoken()
private fun Agent.name() = title.spoken().ifBlank { project().ifBlank { "Untitled agent" } }

/** Only current snapshots count. An idle agent is not evidence of successful completion. */
fun briefing(
    question: String,
    agents: Map<String, List<Agent>>,
    states: Map<String, String>,
    now: Long = System.currentTimeMillis()
): String {
    val q = question.lowercase()
    fun mentioned(text: String) = text.isNotBlank() &&
        Regex("(?<![a-z0-9])" + Regex.escape(text.lowercase()) + "(?![a-z0-9])").containsMatchIn(q)
    val hosts = (states.keys + agents.keys).sortedByDescending { it.length }
    if (hosts.isEmpty()) return "No hosts yet. Add one when parked."
    val host = hosts.firstOrNull { mentioned(it) }
    if (host != null && host !in agents) return "No live data from ${host.spoken()}."
    if (agents.isEmpty()) return "No hosts connected. Try again when you're online."
    val all = if (host == null) agents.values.flatten() else agents.getValue(host)
    val project = all.map { it.project() }.sortedByDescending { it.length }.firstOrNull { mentioned(it) }
    val entries = all.filter { project == null || it.project().equals(project, true) }
        .filter { "codex" !in q || it.provider.equals("codex", true) }
        .filter { "claude" !in q || it.provider.contains("claude", true) }
        .sortedByDescending { it.updatedAt }
    val needs = entries.filter { it.status in setOf("error", "permission") }
    val idle = entries.filter { it.status == "idle" || it.status == "closed" }
    val active = entries.filter { it.status == "running" || it.status == "initializing" }
    val scope = (project ?: host?.spoken())?.let { "$it. " }
        ?: if (agents.size < hosts.size) "${agents.size} of ${hosts.size} hosts connected. " else ""
    fun listNames(names: List<String>): String = names.take(3).joinToString(", ") +
        if (names.size > 3) " and ${names.size - 3} more." else "."
    return scope + when {
        "overnight" in q || "accomplish" in q || "summar" in q -> {
            val recent = idle.filter { "overnight" !in q || it.updatedAt in (now - 43_200_000L)..now }
            val report = recent.firstOrNull { it.summary.isNotBlank() }
            val period = if ("overnight" in q) "In the last 12 hours, " else ""
            when {
                recent.isEmpty() -> period + "no matching idle agents."
                report == null -> period + "no report available for ${recent.first().name()}."
                else -> period + "${report.name()} reported: ${report.summary.spoken(160)}"
            }
        }
        "attention" in q || "error" in q || "permission" in q ->
            if (needs.isEmpty()) "No reported issues."
            else "Review when parked. " + listNames(needs.map { it.project().ifBlank { it.name() } }.distinct())
        "finish" in q || "done" in q || "idle" in q || "complete" in q ->
            if (idle.isEmpty()) "No idle or closed agents." else "Idle or closed. " + listNames(idle.map { it.name() })
        "project" in q && "brief" !in q && project == null -> {
            val projects = entries.map { it.project() }.filter { it.isNotBlank() }.distinct()
            if (projects.isEmpty()) "No projects found." else "Projects. " + listNames(projects)
        }
        host != null || project != null || listOf("brief", "status", "agent", "running", "happening",
            "morning", "codex", "claude", "update").any { it in q } -> {
            if (entries.isEmpty()) "No matching agents."
            else "${active.size} active, ${idle.size} idle or closed, ${needs.size} need attention." +
                (needs.firstOrNull()?.let { " Check ${it.name()} when parked." }
                    ?: active.firstOrNull()?.let { " Working now: ${it.name()}." }.orEmpty())
        }
        else -> "Try a project briefing, finished agents, or save an idea."
    }
}
