package neth.iecal.curbox.data.models

/** Something another app offers to do when a goal is missed, such as sending a mail. */
data class GoalStakeProvider(
    val packageName: String = "",
    val id: String = "",
    val label: String = "",
    /** Its screen that asks the user for the details, such as an address. */
    val activityName: String = "",
    val signingCertificates: List<String> = emptyList()
)

/**
 * A [GoalStakeProvider] the user added to a goal. The details are kept here and not in the other
 * app, so changing them waits for the change delay like the rest of the goal.
 */
data class GoalAppStake(
    val packageName: String = "",
    val stakeId: String = "",
    val label: String = "",
    val signingCertificates: List<String> = emptyList(),
    /** What the other app needs. Curbox never looks inside. */
    val payload: String = "",
    /** The same in words the user can read. */
    val summary: String = "",
    /** False means only the first miss counts, and the stake is then used up. */
    val isEveryMiss: Boolean = false,
    /** Only days and weeks that begin after this one count. */
    val since: String = ""
) {
    companion object {
        const val MAX_PAYLOAD_LENGTH = 4_000
        const val MAX_SUMMARY_LENGTH = 200
    }
}

/** A miss another app has to be told about. Kept until that app confirms it has it. */
data class GoalMiss(
    /** The same for the same goal and day or week, so the other app can spot a repeat. */
    val id: String = "",
    val packageName: String = "",
    val signingCertificates: List<String> = emptyList(),
    val stakeId: String = "",
    val label: String = "",
    val payload: String = "",
    val goalId: String = "",
    val goalName: String = "",
    val isAtLeast: Boolean = true,
    val targetMinutes: Int = 0,
    val usedMinutes: Int = 0,
    val startDay: String = "",
    val endDay: String = ""
) {
    companion object {
        /** The oldest go first when an app never comes to collect them. */
        const val MAX_WAITING = 60
    }
}
