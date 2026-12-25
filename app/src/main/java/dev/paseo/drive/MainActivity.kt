package dev.paseo.drive

import android.Manifest.permission.POST_NOTIFICATIONS
import android.Manifest.permission.RECORD_AUDIO
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val vault by lazy { Vault(this) }
    private val ink = Color.rgb(9, 23, 27)
    private val panel = Color.rgb(19, 42, 47)
    private val mint = Color.rgb(115, 237, 198)
    private val muted = Color.rgb(170, 199, 202)
    private val white = Color.rgb(239, 250, 247)
    private lateinit var hosts: LinearLayout
    private lateinit var notes: LinearLayout
    private lateinit var receipt: TextView
    private lateinit var response: TextView
    private lateinit var audioStatus: TextView
    private lateinit var target: TextView
    private lateinit var status: TextView
    private lateinit var session: Button
    private lateinit var actions: LinearLayout
    private lateinit var add: Button
    private var snapshot: List<Host> = emptyList()
    private var queue: List<String> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.setDecorFitsSystemWindows(false)
        val page = column().apply {
            setPadding(dp(20), dp(24), dp(20), dp(32))
            addView(row().apply {
                weighted(label("Paseo Drive", 28, white, true))
                status = label("", 12, mint, true)
                addView(status)
            })
            addView(label("Set up while parked. Keep your phone out of reach on the road.", 14))
            block(card().apply {
                addView(label("CONVERSATION", 12, mint, true))
                response = label("", 20, white)
                addView(response)
                receipt = label("", 14, mint)
                addView(receipt)
                audioStatus = label("", 14, mint)
                addView(audioStatus)
                session = button("", true) {
                    if (Hub.running) Hub.stop(this@MainActivity) else requestSession()
                }
                block(session)
                actions = column().apply {
                    target = label("", 15, mint, true)
                    addView(target)
                    block(row().apply {
                        weighted(button("Brief me") { Hub.query("Morning project briefing", spoken = true) })
                        weighted(button("Listen") { Hub.listen() }, 8)
                    })
                    block(button("Conversation · 90 seconds") { Hub.handsFree(true) })
                    block(row().apply {
                        weighted(button("Type a request") { typeRequest() })
                        weighted(button("Silence") {
                            Hub.handsFree(false)
                            Hub.silence()
                        }, 8)
                    })
                    addView(label("Conversation listens for up to five turns. Say “stop” to end.", 13))
                }
                addView(actions)
            })
            block(row().apply {
                weighted(label("Hosts", 22, white, true))
                add = button("+ Add host") { edit(null) }
                addView(add)
            }, 24)
            hosts = column()
            addView(hosts)
            block(label("Speech settings", 22, white, true), 24)
            block(card().apply {
                addView(label("Choose before departure. Driving mode uses phone audio alongside Android Auto.", 14))
                for ((key, title) in listOf("drive" to "Driving · short answers and grouped alerts",
                    "quiet" to "Quiet alerts · skip spoken notifications",
                    "mute" to "Screen only · mute all speech")) {
                    addView(CheckBox(this@MainActivity).apply {
                        text = title
                        setTextColor(white)
                        textSize = 15f
                        minHeight = dp(48)
                        isChecked = Hub.preferences(context).getBoolean(key, false)
                        setOnCheckedChangeListener { _, enabled ->
                            Hub.silence()
                            Hub.preferences(context).edit().putBoolean(key, enabled).apply()
                            Hub.configure(context)
                        }
                    })
                }
                addView(label("Say “read alerts” for saved notices. Use only restricted agents. Anyone nearby can confirm.", 14))
            })
            block(label("Review later", 22, white, true), 24)
            addView(label("Saved on this phone. Reminders stay here without an alarm.", 14))
            notes = column()
            addView(notes)
        }
        setContentView(ScrollView(this).apply {
            setBackgroundColor(ink)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
            addView(page)
        })
    }

    override fun onStart() {
        super.onStart()
        Hub.changed = { refresh() }
        refresh()
    }

    override fun onStop() {
        Hub.changed = null
        super.onStop()
    }

    private fun requestSession() {
        val missing = mutableListOf(RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) missing.add(POST_NOTIFICATIONS)
        missing.removeAll { checkSelfPermission(it) == PERMISSION_GRANTED }
        if (missing.isEmpty()) Hub.start(this)
        else requestPermissions(missing.toTypedArray(), 11)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == 11 && results.isNotEmpty()) {
            if (results.any { it != PERMISSION_GRANTED }) {
                toast("Missing permissions limit voice or notifications. Enable them in Settings.")
            }
            Hub.start(this)
        }
    }

    private fun refresh() {
        status.text = if (Hub.running) "●  ACTIVE" else "○  IDLE"
        audioStatus.text = Hub.audioStatus
        audioStatus.visibility = if (Hub.audioStatus.isBlank()) View.GONE else View.VISIBLE
        receipt.text = Hub.deliveryStatus
        receipt.visibility = if (Hub.deliveryStatus.isBlank()) View.GONE else View.VISIBLE
        response.text = Hub.response.ifBlank {
            if (Hub.running) "Try “Which agents have finished?”" else "Start a session to check on your agents or save an idea."
        }
        target.text = if (Hub.target.isBlank()) "Say “Talk to Atlas on Alto” or “List projects”."
            else "To ${Hub.target} · Say “Tell agent …”, then “confirm send” or “cancel”."
        session.text = if (Hub.running) "Stop session" else "Start session"
        actions.visibility = if (Hub.running) View.VISIBLE else View.GONE
        add.visibility = if (Hub.running) View.GONE else View.VISIBLE
        hosts.removeAllViews()
        notes.removeAllViews()
        stored {
            snapshot = vault.hosts
            queue = vault.notes
            if (snapshot.isEmpty()) hosts.addView(label("No hosts yet. Idea capture works offline.", 15))
            if (Hub.running) hosts.addView(label(
                "Select only a restricted agent while parked. Agents can use their configured tools. Stop the session to edit hosts.", 14
            ))
            snapshot.forEach { host ->
                hosts.block(card().apply {
                    addView(row().apply {
                        weighted(label(host.name, 19, white, true))
                        if (!Hub.running) addView(button("Edit") { edit(host) })
                    })
                    addView(label(Hub.states[host.name].takeIf { Hub.running } ?: host.url, 14, mint))
                    val projects = Hub.projects[host.name].orEmpty()
                    if (projects.isNotEmpty()) addView(label("Projects · " + projects.joinToString(", "), 14))
                    val agents = Hub.agents[host.name].orEmpty()
                    if (agents.isNotEmpty() && !agents.first().canQueue)
                        addView(label("Monitoring only. This host lacks safe queue support.", 14))
                    agents.targets(host.name).forEach { choice ->
                        val agent = choice.agent
                        val project = agent.projectName()
                        val context = listOf(project, agent.workspace, agent.provider, agent.status).filter { it.isNotBlank() }
                        block(label(agent.title.ifBlank { "Untitled agent" } + choice.qualifier, 16, white, true))
                        addView(label(context.joinToString("  ·  "), 14))
                        if (agent.queued >= 0) addView(label("Queued at last check · ${agent.queued}", 14))
                        if (Hub.running) {
                            block(button("Select agent") { Hub.select(host.name, agent.id) })
                        }
                    }
                })
            }
            if (queue.isEmpty()) notes.addView(label("No ideas saved yet.", 15))
            queue.forEachIndexed { index, note ->
                notes.block(card().apply {
                    addView(label(note, 17, white))
                    block(button("Remove") {
                        confirm("Remove this note?") {
                            stored {
                                val current = vault.notes.toMutableList()
                                if (current.getOrNull(index) == note) {
                                    current.removeAt(index)
                                    vault.notes = current
                                } else toast("The queue changed. Please try again.")
                                refresh()
                            }
                        }
                    })
                })
            }
        }
    }

    private fun edit(old: Host?) {
        if (Hub.running) return
        val name = field("Name, such as Alto", old?.name.orEmpty())
        val url = field("wss://host.example.ts.net/ws", old?.url.orEmpty())
        var changedEndpoint = false
        val password = field("Daemon password (optional)", old?.password.orEmpty()).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val fields = card().apply {
            addView(label("Use a trusted TLS endpoint. Cleartext is limited to localhost.", 14))
            block(name)
            block(url)
            block(password)
        }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle(if (old == null) "Add host" else "Edit host")
            .setView(ScrollView(this).apply { addView(fields) })
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save", null)
            .apply {
                if (old != null) setNeutralButton("Remove") { _, _ ->
                    confirm("Remove ${old.name} and its credentials?") {
                        stored {
                            vault.hosts = snapshot - old
                            refresh()
                        }
                    }
                }
            }.create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val title = name.text.toString().trim()
            val endpoint = PaseoClient.normalizeUrl(url.text.toString().trim())
            when {
                title.isEmpty() || title.length > 40 -> name.error = "Use 1 to 40 characters"
                snapshot.any { it != old && it.name.equals(title, true) } -> name.error = "Name in use"
                endpoint == null -> url.error = "Enter a valid wss:// address"
                !changedEndpoint && old != null && endpoint != old.url && old.password.isNotEmpty() &&
                    password.text.toString() == old.password -> {
                    changedEndpoint = true
                    password.text.clear()
                    password.error = "Re-enter the password for this new address"
                }
                else -> stored {
                    val host = Host(title, endpoint, password.text.toString())
                    vault.hosts = if (old == null) snapshot + host else snapshot.map { if (it == old) host else it }
                    dialog.dismiss()
                    refresh()
                }
            }
        }
    }

    private fun typeRequest() {
        Hub.beginTyping()
        var submitted = false
        val text = field("Save an idea to…", "")
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Ask, select or send")
            .setView(card().apply { addView(text) })
            .setPositiveButton("Submit") { _, _ ->
                text.text.toString().trim().takeIf { it.isNotEmpty() }?.let {
                    submitted = true
                    Hub.query(it)
                }
            }
            .setNegativeButton("Cancel", null).create()
        dialog.setOnDismissListener { if (!submitted) Hub.cancelTyping() }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
    }

    private fun confirm(question: String, remove: () -> Unit) {
        AlertDialog.Builder(this).setTitle(question).setNegativeButton("Cancel", null)
            .setPositiveButton("Remove") { _, _ -> remove() }.show()
    }

    private fun stored(action: () -> Unit) {
        try {
            action()
        } catch (_: Exception) {
            toast("Could not access secure storage. Unlock the phone and retry.")
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    private fun dp(value: Int) = (resources.displayMetrics.density * value).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun rounded(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(16).toFloat()
    }
    private fun card() = column().apply {
        background = rounded(panel)
        setPadding(dp(16), dp(16), dp(16), dp(16))
    }
    private fun LinearLayout.block(child: View, gap: Int = 10) =
        addView(child, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(gap) })
    private fun LinearLayout.weighted(child: View, gap: Int = 0) =
        addView(child, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(gap) })

    private fun label(value: String, size: Int, color: Int = muted, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun button(title: String, primary: Boolean = false, action: () -> Unit) =
        Button(this).apply {
            text = title
            textSize = 15f
            isAllCaps = false
            minHeight = dp(50)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setTextColor(if (primary) ink else mint)
            background = rounded(if (primary) mint else Color.rgb(29, 65, 70))
            setOnClickListener { action() }
        }

    private fun field(placeholder: String, value: String) = EditText(this).apply {
        setSingleLine()
        hint = placeholder
        setText(value)
        setTextColor(white)
        setHintTextColor(muted)
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        isSaveEnabled = false
    }
}
