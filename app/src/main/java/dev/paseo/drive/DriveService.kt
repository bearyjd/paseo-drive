package dev.paseo.drive

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.content.pm.ServiceInfo
import android.os.*

/** All session state is confined to the main looper. */
object Hub {
    var changed: (() -> Unit)? = null
    val states = linkedMapOf<String, String>()
    val agents = linkedMapOf<String, List<Agent>>()
    val running get() = service != null
    var response = ""
    var audioStatus = ""
    private var selected: Destination? = null
    val target get() = selected?.let { "${it.title} on ${it.host}" }.orEmpty()
    private var service: DriveService? = null
    private val conversation = Conversation(SystemClock::elapsedRealtime)
    private val clients = mutableMapOf<String, PaseoClient>()
    private val main = Handler(Looper.getMainLooper())
    private var voice: Voice? = null

    fun start(context: Context) {
        runCatching { context.startForegroundService(Intent(context, DriveService::class.java)) }
            .onFailure { show("Open the app to start a session.") }
    }
    fun stop(context: Context) { context.stopService(Intent(context, DriveService::class.java)) }
    private fun show(message: String) {
        response = message
        changed?.invoke()
    }
    fun attach(owner: DriveService) {
        service = owner
        voice = Voice(owner, { query(it, true) }) {
            if (it != "Listening…") conversation.cancel()
            audioStatus = it
            changed?.invoke()
        }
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
                        if (selected?.host == name) { selected = null; conversation.cancel() }
                    }
                }
                override fun onError(message: String) = update { response = "$name. $message" }
                override fun onAgents(agents: List<Agent>) = update {
                    val old = Hub.agents.put(name, agents).orEmpty().associateBy { it.id }
                    for (agent in agents) {
                        if (old[agent.id]?.status != "running") continue
                        val event = when (agent.status) {
                            "idle" -> "finished a turn"
                            "permission", "error" -> "needs attention when parked"
                            else -> continue
                        }
                        val notice = "${agent.title.take(50)} on $name $event."
                        owner.notifyTurn(name + agent.id, notice)
                        if (selected?.id != agent.id || selected?.host != name || agent.status != "idle")
                            voice?.announce(notice)
                    }
                }
                override fun onReply(agentId: String, text: String) = update {
                    if (selected?.id == agentId && selected?.host == name) {
                        response = "Agent reply. ${text.take(320)}"
                        voice?.announce(response)
                    }
                }
            })
            clients[name] = client
            client.connect(host.url, host.password)
        }
        show("Session started. Ask for a briefing or save an idea.")
    }
    fun detach(owner: DriveService) {
        if (service !== owner) return
        audioStatus = ""
        service = null
        conversation.cancel()
        selected = null
        voice?.close()
        voice = null
        clients.values.forEach { it.close() }
        clients.clear()
        agents.clear()
        states.clear()
        show("Session stopped.")
    }
    fun select(host: String, agentId: String) {
        silence()
        val row = agents[host]?.find { it.id == agentId && it.status == "idle" }
        selected = row?.let { Destination(host, agentId, it.title.take(50)) }
        show(if (row == null) "Choose an idle agent." else "Talking to $target. Say tell agent, then your message.")
    }
    fun silence() {
        conversation.cancel()
        voice?.silence()
        audioStatus = ""
        changed?.invoke()
    }
    fun listen() { voice?.listen() }
    fun handsFree(enabled: Boolean) { voice?.handsFree(enabled) }
    fun query(text: String, spoken: Boolean = false) {
        val owner = service ?: return
        audioStatus = ""
        val result = conversation.respond(text, selected, { to, message ->
            agents[to.host]?.any { it.id == to.id && it.status == "idle" } == true &&
                clients[to.host]?.send(to.id, message) == true
        }, { note ->
            runCatching { Vault(owner).apply { notes = listOf(note) + notes } }.isSuccess
        }, { briefing(it, agents, states) })
        show(result.text)
        when {
            result.prompt && spoken -> voice?.prompt(result.text)
            result.prompt -> voice?.silence()
            spoken -> voice?.speak(result.text)
        }
    }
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
