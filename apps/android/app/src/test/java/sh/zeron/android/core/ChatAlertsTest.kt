package sh.zeron.android.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import uniffi.zeron_core.ChatIndicator.AWAITING_INPUT
import uniffi.zeron_core.ChatIndicator.COMPLETED
import uniffi.zeron_core.ChatIndicator.ERRORED
import uniffi.zeron_core.ChatIndicator.IDLE
import uniffi.zeron_core.ChatIndicator.WAITING
import uniffi.zeron_core.ChatIndicator.WORKING
import uniffi.zeron_core.ChatStanding
import uniffi.zeron_core.WatchState

class ChatAlertsTest {
    private fun told(state: WatchState, news: Boolean) = ChatStanding("c", state, null, news, "", null)

    @Test fun `the first answer is held against what the phone saw itself`() {
        assertEquals(ChatAlert.Finished, alertFor(false, WORKING, told(WatchState.REST, false)))
        assertEquals(ChatAlert.Asks, alertFor(false, WORKING, told(WatchState.ASKS, false)))
        assertNull(alertFor(false, COMPLETED, told(WatchState.REST, false)))
        assertNull(alertFor(false, null, told(WatchState.ASKS, false)))
    }

    @Test fun `later answers say themselves what is news`() {
        assertEquals(ChatAlert.Finished, alertFor(true, COMPLETED, told(WatchState.REST, true)))
        assertEquals(ChatAlert.Failed, alertFor(true, ERRORED, told(WatchState.FAILED, true)))
        assertNull(alertFor(true, WORKING, told(WatchState.REST, false)))
        assertNull(alertFor(true, AWAITING_INPUT, told(WatchState.BUSY, true)))
    }

    @Test fun aQuestionIsSaidWhateverCameBefore() {
        for (before in listOf(WORKING, WAITING, IDLE, COMPLETED)) assertEquals(ChatAlert.Asks, alertFor(before, AWAITING_INPUT))
    }

    @Test fun theEndOfARunIsSaid() {
        for (before in listOf(WORKING, WAITING, AWAITING_INPUT)) {
            assertEquals(ChatAlert.Finished, alertFor(before, COMPLETED))
            assertEquals(ChatAlert.Finished, alertFor(before, IDLE))
            assertEquals(ChatAlert.Failed, alertFor(before, ERRORED))
        }
    }

    @Test fun nothingIsSaidWhenNothingHappened() {
        assertNull(alertFor(null, AWAITING_INPUT))
        assertNull(alertFor(null, COMPLETED))
        assertNull(alertFor(AWAITING_INPUT, AWAITING_INPUT))
        assertNull(alertFor(COMPLETED, IDLE))
        assertNull(alertFor(IDLE, ERRORED))
    }

    @Test fun startingOrGoingBackToWorkIsSilent() {
        for (before in listOf(IDLE, COMPLETED, AWAITING_INPUT, WAITING)) assertNull(alertFor(before, WORKING))
    }
}
