package neth.iecal.curbox.data.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundWaitTest {
    private val wait = BackgroundWait(
        endsAtMs = 1_000_000L + 10 * MINUTE,
        clock = WaitClock(timeMs = 1_000_000L, elapsedMs = 50 * MINUTE)
    )

    private fun BackgroundWait.at(wallMs: Long, elapsedMs: Long) = copy(clock = clock.at(wallMs, elapsedMs))

    @Test
    fun `is ready once the time has passed`() {
        assertEquals(1 * MINUTE, wait.at(0L, 59 * MINUTE).remainingMs)
        assertFalse(wait.at(0L, 59 * MINUTE).isReady)
        assertTrue(wait.at(0L, 60 * MINUTE).isReady)
    }

    @Test
    fun `moving the phone clock does not end it`() {
        assertFalse(wait.at(Long.MAX_VALUE, 51 * MINUTE).isReady)
    }

    @Test
    fun `keeps counting after a restart`() {
        val afterRestart = wait.at(0L, 54 * MINUTE).at(0L, 2 * MINUTE)
        assertEquals(4 * MINUTE, afterRestart.remainingMs)
    }

    @Test
    fun `can be used for an hour after it is over`() {
        assertEquals(1 * MINUTE, wait.at(0L, 119 * MINUTE).usableForMs)
        assertEquals(0L, wait.at(0L, 120 * MINUTE).usableForMs)
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
