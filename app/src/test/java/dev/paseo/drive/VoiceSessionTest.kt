package dev.paseo.drive

import dev.paseo.drive.VoiceSession.Next
import org.junit.Assert.*
import org.junit.Test

class VoiceSessionTest {
    private var clock = 0L
    private val voice = VoiceSession { clock }

    private fun send() {
        voice.start(true)
        voice.heard()
        voice.confirm()
        assertEquals(Next.LISTEN, voice.next())
        voice.heard()
        voice.awaitAnswer()
    }

    @Test fun answerAfterReceiptReopensBoundedListening() {
        send()
        assertEquals(Next.WAIT, voice.next())
        assertTrue(voice.takeReceipt())
        clock += 14_999
        assertTrue(voice.queueAnswer())
        assertEquals(Next.PLAY_ANSWER, voice.next())
        assertEquals(Next.LISTEN, voice.next())
        clock = 90_000
        assertFalse(voice.canListen)
        assertEquals(Next.END, voice.next())
    }

    @Test fun receiptIsOneShotAndDoesNotConsumeTheAnswerWindow() {
        send()
        assertTrue(voice.takeReceipt())
        assertFalse(voice.takeReceipt())
        assertEquals(Next.WAIT, voice.next())
        assertTrue(voice.queueAnswer())
        assertEquals(Next.PLAY_ANSWER, voice.next())
    }

    @Test fun interruptionRevokesEvenAnIdleReceipt() {
        send()
        voice.end(keepReceipt = true)
        voice.interrupt()
        assertFalse(voice.takeReceipt())
        voice.start(false)
        assertFalse(voice.takeReceipt())
    }

    @Test fun rapidAnswerQueuesOnceDuringReceipt() {
        send()
        assertTrue(voice.queueAnswer())
        assertFalse(voice.queueAnswer())
        assertEquals(Next.WAIT, voice.next())
        assertTrue(voice.takeReceipt())
        assertFalse(voice.takeReceipt())
        assertEquals(Next.PLAY_ANSWER, voice.next())
        assertEquals(Next.LISTEN, voice.next())
    }

    @Test fun overdueReceiptRemainsAvailableAfterListeningWindowCloses() {
        send()
        clock += 15_000
        assertEquals(Next.END, voice.next())
        voice.end(keepReceipt = true)
        assertTrue(voice.takeReceipt())
        assertFalse(voice.canListen)
        assertFalse(voice.takeReceipt())
    }

    @Test fun competingUpdateDoesNotConsumeLateUnknownReceipt() {
        send()
        assertTrue(voice.queueAnswer())
        assertEquals(Next.WAIT, voice.next())
        clock += 15_000
        assertEquals(Next.PLAY_ANSWER, voice.next())
        assertTrue(voice.takeReceipt())
    }

    @Test fun lateAnswerCannotReopenCapture() {
        send()
        clock += 15_000
        assertFalse(voice.queueAnswer())
        assertEquals(Next.END, voice.next())
    }

    @Test fun interruptionDuringConfirmationSurvivesCleanupAndFocusGain() {
        voice.start(true)
        voice.heard()
        voice.confirm()
        voice.interrupt()
        voice.end()
        assertFalse(voice.canListen)
        assertFalse(voice.canAnnounce)
        assertEquals(Next.END, voice.next())
        voice.start(false)
        assertTrue(voice.canAnnounce)
        assertTrue(voice.canListen)
    }

    @Test fun routeChangeDropsQueuedAudioAndLateCallbacks() {
        send()
        assertTrue(voice.queueAnswer())
        voice.interrupt()
        assertEquals(Next.END, voice.next())
        assertFalse(voice.queueAnswer())
        assertFalse(voice.canAnnounce)
        voice.start(true)
        assertEquals(Next.LISTEN, voice.next())
    }

    @Test fun confirmationNeverExtendsConversationBudget() {
        voice.start(true)
        repeat(5) {
            assertTrue(voice.canListen)
            voice.heard()
            voice.confirm()
        }
        assertFalse(voice.canListen)
        voice.awaitAnswer()
        assertEquals(Next.END, voice.next())
    }

    @Test fun singleTurnAllowsConfirmationButNoFurtherCapture() {
        voice.start(false)
        voice.heard()
        voice.confirm()
        assertEquals(Next.LISTEN, voice.next())
        voice.heard()
        voice.awaitAnswer()
        assertEquals(Next.END, voice.next())
    }
}
