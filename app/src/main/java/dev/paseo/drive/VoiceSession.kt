package dev.paseo.drive

/** Main-thread policy. Only an explicit listening action clears an interruption. */
internal class VoiceSession(private val now: () -> Long) {
    enum class Next { LISTEN, WAIT, PLAY_ANSWER, END }
    private var blocked = false
    private var conversation = false
    private var turns = 0
    private var until = 0L
    private var waitingUntil = 0L
    private var answerReady = false
    private var confirmationUsed = false
    private var receiptExpected = false
    val active get() = until > now()
    val waiting get() = active && waitingUntil > now()
    val canAnnounce get() = !blocked
    val canListen get() = active && turns > 0

    fun start(handsFree: Boolean) {
        end()
        blocked = false
        conversation = handsFree
        turns = if (handsFree) 5 else 1
        until = now() + 90_000
    }

    fun heard() {
        if (turns > 0) turns--
    }

    fun confirm() {
        if (active && !conversation && !confirmationUsed) {
            turns = 1
            confirmationUsed = true
        }
    }

    fun awaitAnswer() {
        receiptExpected = active && canAnnounce
        if (canListen && conversation) waitingUntil = minOf(until, now() + 15_000)
    }

    fun takeReceipt(): Boolean {
        if (!receiptExpected || blocked) return false
        receiptExpected = false
        return true
    }

    fun queueAnswer(): Boolean {
        if (!waiting || answerReady) return false
        answerReady = true
        return true
    }

    fun next(): Next = when {
        !active -> Next.END
        // Another client can trigger this update. Give our own receipt priority.
        waiting && receiptExpected -> Next.WAIT
        answerReady -> {
            answerReady = false
            waitingUntil = 0
            Next.PLAY_ANSWER
        }
        waiting -> Next.WAIT
        waitingUntil != 0L || !canListen -> Next.END
        else -> Next.LISTEN
    }

    fun interrupt() {
        blocked = true
        end()
    }

    fun end(keepReceipt: Boolean = false) {
        if (!keepReceipt) receiptExpected = false
        confirmationUsed = false
        turns = 0
        until = 0
        waitingUntil = 0
        answerReady = false
    }
}
