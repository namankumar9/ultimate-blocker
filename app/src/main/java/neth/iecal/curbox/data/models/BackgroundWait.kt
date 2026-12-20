package neth.iecal.curbox.data.models

/** The longest background wait, one day. */
const val MAX_BACKGROUND_WAIT_MINUTES = 24 * 60

/**
 * A wait the user started on the warning screen. It runs while they do something else, and is
 * measured with [WaitClock] so moving the phone's clock does not end it.
 */
data class BackgroundWait(
    /** When the wait is over, in the time of [clock]. */
    val endsAtMs: Long = 0L,
    val clock: WaitClock = WaitClock(),
    /** The app to open from the notification. Empty when there is none. */
    val launchPackage: String = "",
    /** The wait is for turning the block off, not for going in. */
    val isForTurningOff: Boolean = false
) {
    val remainingMs: Long get() = (endsAtMs - clock.timeMs).coerceAtLeast(0L)

    val isReady: Boolean get() = remainingMs == 0L

    /** How much longer a finished wait can still be used. */
    val usableForMs: Long get() = (endsAtMs + READY_FOR_MS - clock.timeMs).coerceAtLeast(0L)

    companion object {
        /** Without an end, a wait could be finished early in the day and saved for a weak moment. */
        const val READY_FOR_MS = 60 * 60_000L
    }
}
