package dev.paseo.drive

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.pm.ServiceInfo
import android.os.*

/** Session data stays on the main looper. Socket callbacks never access the UI directly. */
object Hub {
    var changed: (() -> Unit)? = null
    val states = linkedMapOf<String, String>()
    val agents = linkedMapOf<String, List<Agent>>()
    val projects = mutableMapOf<String, List<String>>()
    private val directory = Directory()
    val running get() = service != null
    var response = ""
    var audioStatus = ""
    var deliveryStatus = ""
        private set
    val target get() = directory.target?.name.orEmpty()
    private var service: DriveService? = null
    private val conversation = Conversation(SystemClock::elapsedRealtime)
    private var spokenDraft = false
    private var voicedRequest: String? = null
    private val clients = mutableMapOf<String, PaseoClient>()
    private val main = Handler(Looper.getMainLooper())
    private var voice: Voice? = null
    private var driving = false
    private var quiet = false
    private val limit get() = if (driving) 125 else 300
    private val notices = linkedMapOf<String, String>()
    private data class Submission(val to: Target, val spoken: Boolean)
    private val pending = mutableMapOf<String, Submission>()

    fun preferences(context: Context) = context.getSharedPreferences("audio", Context.MODE_PRIVATE)
    fun configure(context: Context) {
        val prefs = preferences(context)
        driving = prefs.getBoolean("drive", false)
        quiet = prefs.getBoolean("quiet", false)
        voice?.setPrivacy(prefs.getBoolean("mute", false), quiet)
    }

    fun start(context: Context) {
        runCatching { context.startForegroundService(Intent(context, DriveService::class.java)) }
            .onFailure { show("Open the app to start a session.") }
    }
    fun stop(context: Context) { silence(); context.stopService(Intent(context, DriveService::class.java)) }
    private fun show(message: String) {
        response = message
        changed?.invoke()
    }
    fun attach(owner: DriveService) {
        service = owner
        voice = Voice(owner, { query(it, true) }) {
            if (it != "Listening…") {
                conversation.cancel()
                directory.dismiss()
            }
            audioStatus = it
            changed?.invoke()
        }
        configure(owner)
        val profiles = runCatching { Vault(owner).hosts }.getOrElse {
            show("Unlock the phone and restart to access your hosts.")
            return
        }
        profiles.forEach { host ->
            val name = host.name
            states[name] = "Connecting"
            val client = PaseoClient(object : PaseoClient.Listener {
                private fun update(block: () -> Unit) {
                    main.post { if (service === owner) { block(); changed?.invoke() } }
                }
                override fun onStatus(message: String, connected: Boolean) = update {
                    states[name] = message
                    if (!connected) {
                        agents.remove(name)
                        projects.remove(name)
                        if (directory.target?.host == name) {
                            directory.clear()
                            cancelDraft("Disconnected from $name.")
                        }
                    }
                }
                override fun onError(message: String) = update {
                    if (!conversation.confirming) response = "$name. $message"
                }
                override fun onProjects(projects: List<String>) = update { Hub.projects[name] = projects }
                override fun onAgents(agents: List<Agent>) = update {
                    Hub.agents[name] = agents
                    if (directory.refresh(name, agents)) cancelDraft("Agent changed. Select again before sending.")
                }
                override fun onDelivery(delivery: Delivery) = update {
                    val submitted = pending.remove(delivery.requestId) ?: return@update
                    val to = submitted.to
                    if (to.host != name || to.agent.generation != delivery.generation ||
                        to.agent.id != delivery.agentId) return@update
                    deliveryStatus = "${to.name}. ${delivery.state.description()}"
                    if (submitted.spoken && voicedRequest == delivery.requestId && directory.target?.destination?.let {
                            it.host == name && it.id == delivery.agentId && it.generation == delivery.generation
                        } == true && !conversation.confirming) {
                        voicedRequest = null
                        voice?.receipt(deliveryStatus)
                    }
                }
                override fun onAttention(agentId: String, kind: String) = update {
                    val title = agents[name]?.find { it.id == agentId }?.title?.take(45) ?: "Agent"
                    val done = kind == "finished"
                    val event = if (done) "finished a turn" else "needs attention when parked"
                    val notice = "$title on $name $event."
                    val key = "$name/$agentId"
                    owner.notifyTurn(key, notice)
                    val selected = directory.target
                    if (driving || quiet) notices[key] = notice
                    if (!quiet && !(driving && done) && !conversation.confirming &&
                        !(done && selected?.host == name && selected.agent.id == agentId))
                        voice?.announce(notice)
                }
                override fun onReply(agentId: String, text: String) = update {
                    val selected = directory.target ?: return@update
                    if (selected.agent.id == agentId && selected.host == name) {
                        directory.update(text)
                        if (!conversation.confirming) {
                            response = "${selected.name} update. ${directory.latest.take(limit)}"
                            voice?.announce(response, answer = true)
                        }
                    }
                }
            })
            clients[name] = client
            client.connect(host.url, host.password)
        }
        show("Session started. Say list hosts or talk to Atlas on Alto.")
    }
    private fun cancelDraft(reason: String) {
        if (conversation.confirming) {
            silence()
            response = "$reason Draft cancelled."
        }
    }
    fun detach(owner: DriveService) {
        if (service !== owner) return
        audioStatus = ""
        deliveryStatus = ""
        service = null
        conversation.cancel()
        directory.clear()
        pending.clear()
        voicedRequest = null
        notices.clear()
        voice?.close()
        voice = null
        clients.values.forEach { it.close() }
        clients.clear()
        agents.clear()
        projects.clear()
        states.clear()
        show("Session stopped.")
    }
    fun select(host: String, agentId: String) {
        silence()
        val picked = agents[host]?.targets(host)?.singleOrNull { it.agent.id == agentId }
        val row = picked?.agent
        if (row != null) clients[host]?.requestReport(row)
        show(if (picked == null) "Agent unavailable." else directory.select(picked))
    }
    fun beginTyping() {
        if (spokenDraft) cancelDraft("Switched to typing.")
        voicedRequest = null
        voice?.silence()
        audioStatus = ""
        changed?.invoke()
    }
    fun cancelTyping() { cancelDraft("Typing cancelled.") }
    fun silence() {
        voicedRequest = null
        conversation.cancel()
        directory.dismiss()
        voice?.silence()
        audioStatus = ""
        changed?.invoke()
    }
    fun listen() { voicedRequest = null; conversation.cancel(); voice?.listen() }
    fun handsFree(enabled: Boolean) { voicedRequest = null; conversation.cancel(); voice?.handsFree(enabled) }

    private fun ask(text: String): String {
        if (text.lowercase() in setOf("updates", "read alerts", "what did i miss")) {
            val alerts = notices.entries.take(if (driving) 2 else 5)
            if (alerts.isEmpty()) return "No saved alerts."
            val summary = alerts.joinToString(" ") { it.value }
            alerts.forEach { notices.remove(it.key) }
            return summary + if (notices.isEmpty()) "" else " ${notices.size} more."
        }
        val previous = directory.target
        val answer = directory.resolve(text, agents, states.keys, projects, limit)
        val selected = directory.target
        if (selected != null && previous != selected) clients[selected.host]?.requestReport(selected.agent)
        return answer ?: briefing(text, agents, states).take(if (driving) 180 else 360)
    }
    fun query(text: String, spoken: Boolean = false) {
        val owner = service ?: return
        audioStatus = ""
        if (conversation.confirming && spoken != spokenDraft) conversation.cancel()
        val choice = directory.target
        var delivery: Delivery? = null
        val result = conversation.respond(text, choice?.destination, { to, message ->
            if (choice == null || choice.destination != to) false else {
                val attempt = clients[to.host]?.send(choice.agent, message, allowBusy = to.busy)
                delivery = attempt
                if (attempt?.state == DeliveryState.SUBMITTED) {
                    pending[attempt.requestId] = Submission(choice, spoken)
                    if (spoken) {
                        voicedRequest = attempt.requestId
                        voice?.awaitAnswer()
                    }
                    true
                } else false
            }
        }, { note ->
            runCatching { Vault(owner).apply { notes = listOf(note) + notes } }.isSuccess
        }, ::ask, awaitingReceipt = pending.isNotEmpty())
        spokenDraft = spoken && result.prompt
        val attempt = delivery
        val answer = when {
            attempt != null -> attempt.state.description().also { deliveryStatus = "$target. $it" }
            result.prompt && choice?.agent?.canQueue != true -> {
                conversation.cancel()
                DeliveryState.UNSUPPORTED.description()
            }
            result.prompt && choice?.agent?.status !in setOf("idle", "running") -> {
                conversation.cancel()
                DeliveryState.BUSY.description()
            }
            else -> result.text
        }
        show(answer)
        when {
            conversation.confirming && spoken -> voice?.prompt(answer)
            spoken -> voice?.speak(answer)
            else -> voice?.silence()
        }
    }
}

internal fun DeliveryState.description() = when (this) {
    DeliveryState.SUBMITTED -> "Submitted. Waiting for the host."
    DeliveryState.ACCEPTED -> "Accepted by the host."
    DeliveryState.QUEUED -> "Queued by the host."
    DeliveryState.REJECTED -> "The host declined the message."
    DeliveryState.UNKNOWN -> "Delivery unknown. Check Paseo before sending again."
    DeliveryState.OFFLINE -> "Offline. Nothing was sent."
    DeliveryState.UNSUPPORTED -> "Host lacks safe queue support. Messaging disabled."
    DeliveryState.STALE -> "Agent changed. Nothing was sent."
    DeliveryState.BUSY -> "Agent unavailable. Nothing was sent."
}

class DriveService : Service() {
    private val manager by lazy { getSystemService(NotificationManager::class.java) }
    private fun notification(channel: String, message: String) =
        Notification.Builder(this, channel).setSmallIcon(R.drawable.drive)
            .setContentTitle("Paseo Drive").setContentText(message)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { stopSelf(); return START_NOT_STICKY }
        manager.createNotificationChannels(listOf(
            NotificationChannel("session", "Drive session", NotificationManager.IMPORTANCE_LOW),
            NotificationChannel("turns", "Agent updates", NotificationManager.IMPORTANCE_DEFAULT)))
        val stop = PendingIntent.getService(this, 1, Intent(this, DriveService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val note = notification("session", "Monitoring agents").setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build()).build()
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PERMISSION_GRANTED)
            types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        try { startForeground(1, note, types) } catch (_: SecurityException) {
            stopSelf()
            Hub.response = "Start again with the app visible."
            Hub.changed?.invoke()
            return START_NOT_STICKY
        }
        if (!Hub.running) Hub.attach(this)
        return START_NOT_STICKY
    }
    fun notifyTurn(key: String, message: String) {
        if (Build.VERSION.SDK_INT < 33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PERMISSION_GRANTED)
            manager.notify(key, 2, notification("turns", message).setAutoCancel(true).build())
    }
    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }
    override fun onDestroy() { Hub.detach(this); super.onDestroy() }
    override fun onBind(intent: Intent?) = null
}
