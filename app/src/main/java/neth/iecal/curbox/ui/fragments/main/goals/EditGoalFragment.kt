package neth.iecal.curbox.ui.fragments.main.goals

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.google.android.material.datepicker.CalendarConstraints
import com.google.android.material.datepicker.DateValidatorPointForward
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.CrashLogger
import neth.iecal.curbox.R
import neth.iecal.curbox.api.GoalStakes
import neth.iecal.curbox.data.models.Goal
import neth.iecal.curbox.data.models.GoalAppStake
import neth.iecal.curbox.data.models.GoalStakeProvider
import neth.iecal.curbox.databinding.FragmentEditGoalBinding
import neth.iecal.curbox.ui.activity.SelectAppsActivity
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.GoalRules
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import kotlin.math.roundToInt

class EditGoalFragment : Fragment() {

    /** What the views do not keep by themselves when the screen is made again. */
    class EditState : ViewModel() {
        var isLoaded = false
        var original: Goal? = null
        var packages = arrayListOf<String>()
        var days = Goal.ALL_DAYS.toSet()
        var startDay = ""
        var endDay = ""
        var appStake: GoalAppStake? = null
        var stakeProviders = listOf<GoalStakeProvider>()
        /** Whose screen is open. */
        var askedProvider: GoalStakeProvider? = null
    }

    private var _binding: FragmentEditGoalBinding? = null
    private val binding get() = _binding!!
    private val state: EditState by viewModels()
    private val dataStore by lazy { DataStoreManager(requireContext().applicationContext) }

    private val selectApps = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        state.packages = result.data?.getStringArrayListExtra("SELECTED_APPS") ?: return@registerForActivityResult
        if (_binding != null) showChoices()
    }

    private val setUpAppStake = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val provider = state.askedProvider ?: return@registerForActivityResult
        state.askedProvider = null
        if (result.resultCode != Activity.RESULT_OK) return@registerForActivityResult
        val stake = GoalStakes.readSetUp(provider, result.data)
        if (stake == null) {
            Toast.makeText(requireContext(), R.string.goal_app_stake_bad, Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        state.appStake = stake
        if (_binding != null) showChoices()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentEditGoalBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val goalId = arguments?.getString(ARG_GOAL_ID)
        binding.btnApps.setOnClickListener {
            selectApps.launch(Intent(requireContext(), SelectAppsActivity::class.java).apply {
                putStringArrayListExtra("PRE_SELECTED_APPS", state.packages)
            })
        }
        binding.togglePeriod.addOnButtonCheckedListener { _, _, _ -> showChoices() }
        binding.toggleAppStake.addOnButtonCheckedListener { _, _, _ -> showChoices() }
        binding.btnAppStake.setOnClickListener { onAppStakeTapped() }
        binding.btnStart.setOnClickListener { pickDate(state.startDay) { state.startDay = it } }
        binding.btnEnd.setOnClickListener { pickDate(state.endDay) { state.endDay = it } }
        binding.fabSave.setOnClickListener { save() }
        binding.btnDelete.setOnClickListener { confirmDelete() }
        binding.fabSave.isEnabled = false

        viewLifecycleOwner.lifecycleScope.launch {
            if (goalId != null) {
                val goal = dataStore.settingsForEditing.first().goals.find { it.id == goalId }
                if (goal == null && !state.isLoaded) {
                    // It is waiting to be deleted, so there is nothing to edit.
                    parentFragmentManager.popBackStack()
                    return@launch
                }
                if (!state.isLoaded) goal?.let(::fill)
                showHistory(goalId)
            }
            val context = requireContext().applicationContext
            state.stakeProviders = withContext(Dispatchers.IO) {
                dataStore.settings.first().goalStakeProviders.filter { GoalStakes.isAvailable(context, it) }
            }
            state.isLoaded = true
            addDayChips()
            showChoices()
            binding.textTitle.setText(if (goalId == null) R.string.goal_new else R.string.goal_edit)
            binding.btnDelete.isVisible = goalId != null
            binding.fabSave.isEnabled = true
        }
        binding.labelHistory.isVisible = goalId != null
        binding.textHistory.isVisible = goalId != null
    }

    private fun fill(goal: Goal) {
        state.original = goal
        state.packages = ArrayList(goal.packages)
        state.days = goal.days.toSet()
        state.startDay = goal.startDay
        state.endDay = goal.endDay
        state.appStake = goal.appStake
        val inHours = goal.minutes >= 60 && goal.minutes % 30 == 0
        binding.editName.setText(goal.name)
        binding.editWebsites.setText(goal.websites.joinToString("\n"))
        binding.editAmount.setText(
            if (!inHours) "${goal.minutes}"
            else (goal.minutes / 60.0).toString().removeSuffix(".0")
        )
        binding.editStake.setText(goal.stakeText)
        if (goal.appStake?.isEveryMiss == true) binding.toggleAppStake.check(R.id.btn_every_miss)
        binding.toggleKind.check(if (goal.isAtLeast) R.id.btn_at_least else R.id.btn_at_most)
        binding.toggleUnit.check(if (inHours) R.id.btn_hours else R.id.btn_minutes)
        binding.togglePeriod.check(if (goal.isWeekly) R.id.btn_weekly else R.id.btn_daily)
    }

    private suspend fun showHistory(goalId: String) {
        val results = dataStore.settings.first().goalRecords.find { it.goalId == goalId }?.results.orEmpty()
        binding.textHistory.text = if (results.isEmpty()) getString(R.string.goal_history_empty)
        else results.asReversed().joinToString("\n") { requireContext().goalResultText(it) }
    }

    private fun addDayChips() {
        val labels = resources.getStringArray(R.array.autostart_day_labels)
        binding.chipsDays.removeAllViews()
        GOAL_DAYS_SHOWN.forEachIndexed { index, day ->
            val chip = layoutInflater.inflate(R.layout.item_autostart_day_chip, binding.chipsDays, false) as Chip
            chip.text = labels[index]
            chip.isChecked = day in state.days
            chip.setOnCheckedChangeListener { _, isChecked ->
                state.days = if (isChecked) state.days + day else state.days - day
            }
            binding.chipsDays.addView(chip)
        }
    }

    private fun showChoices() {
        val isWeekly = binding.togglePeriod.checkedButtonId == R.id.btn_weekly
        binding.btnApps.text = getString(R.string.select_apps_count, state.packages.size)
        binding.chipsDays.isVisible = !isWeekly
        val start = GoalRules.parseDay(state.startDay) ?: state.original?.let(GoalRules::firstDay)
        binding.btnStart.text = when {
            start != null -> getString(R.string.goal_starts, goalDate(start))
            isWeekly -> getString(R.string.goal_starts_default_week)
            else -> getString(R.string.goal_starts_default)
        }
        binding.btnEnd.text = GoalRules.parseDay(state.endDay)
            ?.let { getString(R.string.goal_ends, goalDate(it)) } ?: getString(R.string.goal_ends_never)
        showAppStake()
    }

    private fun showAppStake() {
        val stake = state.appStake
        val isEveryMiss = binding.toggleAppStake.checkedButtonId == R.id.btn_every_miss
        binding.sectionAppStake.isVisible = stake != null || state.stakeProviders.isNotEmpty()
        binding.toggleAppStake.isVisible = stake != null
        binding.textAppStakeHint.isVisible = stake != null
        binding.textAppStakeHint.setText(
            if (isEveryMiss) R.string.goal_app_stake_hint_every else R.string.goal_app_stake_hint_first
        )
        binding.btnAppStake.text = when {
            stake != null && stake.summary.isEmpty() -> stake.label
            stake != null -> getString(R.string.goal_app_stake_set, stake.label, stake.summary)
            state.stakeProviders.size == 1 ->
                getString(R.string.goal_app_stake_add, state.stakeProviders.single().label)
            else -> getString(R.string.goal_app_stake_choose)
        }
    }

    private fun onAppStakeTapped() {
        val stake = state.appStake
        val providers = state.stakeProviders
        val dialog = MaterialAlertDialogBuilder(requireContext()).setNegativeButton(R.string.cancel, null)
        when {
            stake != null -> dialog.setTitle(stake.label).setItems(
                arrayOf(getString(R.string.goal_app_stake_edit), getString(R.string.goal_app_stake_remove))
            ) { _, choice ->
                if (choice == 0) {
                    openAppStake(providers.find { it.packageName == stake.packageName && it.id == stake.stakeId })
                } else {
                    state.appStake = null
                    showChoices()
                }
            }.show()
            providers.size == 1 -> openAppStake(providers.single())
            else -> dialog.setTitle(R.string.goal_app_stake_choose).setItems(
                providers.map { getString(R.string.goal_app_stake_from, it.label, it.packageName) }.toTypedArray()
            ) { _, choice -> openAppStake(providers[choice]) }.show()
        }
    }

    private fun openAppStake(provider: GoalStakeProvider?) {
        val context = requireContext()
        try {
            requireNotNull(provider)
            require(GoalStakes.isAvailable(context, provider))
            state.askedProvider = provider
            setUpAppStake.launch(
                GoalStakes.setUpIntent(provider, binding.editName.text.toString().trim(), state.appStake)
            )
        } catch (_: Exception) {
            state.askedProvider = null
            Toast.makeText(context, R.string.goal_app_stake_gone, Toast.LENGTH_LONG).show()
        }
    }

    private fun pickDate(current: String, onPicked: (String) -> Unit) {
        val today = MaterialDatePicker.todayInUtcMilliseconds()
        val selected = GoalRules.parseDay(current)?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
        val picker = MaterialDatePicker.Builder.datePicker()
            .setSelection(maxOf(selected ?: today, today))
            .setCalendarConstraints(
                CalendarConstraints.Builder().setValidator(DateValidatorPointForward.from(today)).build()
            )
            .setNegativeButtonText(R.string.goal_date_clear)
            .build()
        picker.addOnPositiveButtonClickListener {
            onPicked(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate().toString())
            if (_binding != null) showChoices()
        }
        picker.addOnNegativeButtonClickListener {
            onPicked("")
            if (_binding != null) showChoices()
        }
        picker.show(childFragmentManager, "goal_date")
    }

    private fun save() {
        val goal = readGoal() ?: return
        binding.fabSave.isEnabled = false
        change { goals ->
            if (goals.any { it.id == goal.id }) goals.map { if (it.id == goal.id) goal else it } else goals + goal
        }
    }

    /** The goal as typed, or null after saying what is missing. */
    private fun readGoal(): Goal? {
        val today = LocalDate.now()
        val old = state.original
        val isWeekly = binding.togglePeriod.checkedButtonId == R.id.btn_weekly
        val name = binding.editName.text.toString().trim()
        val websites = binding.editWebsites.text.toString().lines()
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val typed = binding.editAmount.text.toString().replace(',', '.').toDoubleOrNull() ?: 0.0
        val minutes = (if (binding.toggleUnit.checkedButtonId == R.id.btn_hours) typed * 60 else typed)
            .coerceAtMost(1_000_000.0).roundToInt()
        val stake = binding.editStake.text.toString().trim()
        val maxMinutes = if (isWeekly) Goal.MAX_WEEK_MINUTES else Goal.MAX_DAY_MINUTES

        if (name.isEmpty()) return fail(R.string.goal_error_name)
        if (state.packages.isEmpty() && websites.isEmpty()) return fail(R.string.goal_error_targets)
        if (minutes !in 1..maxMinutes) {
            return fail(if (isWeekly) R.string.goal_error_amount_week else R.string.goal_error_amount_day)
        }
        if (!isWeekly && state.days.isEmpty()) return fail(R.string.goal_error_days)

        // Days that passed under another kind of goal, or after it ended, are not judged by the new one.
        val startsOver = old == null || old.isWeekly != isWeekly || GoalRules.hasEnded(old, today)
        val startDay = if (startsOver && state.startDay < today.toString()) "" else state.startDay
        // A new goal that was set to start today puts its stakes up for today too.
        val newStakeSince = if (old == null && startDay == today.toString()) today.minusDays(1).toString()
        else today.toString()
        val stakeSince = when {
            stake.isEmpty() -> ""
            old != null && old.stakeText.isNotEmpty() -> old.stakeSince
            else -> newStakeSince
        }
        val goal = Goal(
            id = old?.id ?: UUID.randomUUID().toString(),
            name = name,
            packages = state.packages.toList(),
            websites = websites,
            isAtLeast = binding.toggleKind.checkedButtonId == R.id.btn_at_least,
            minutes = minutes,
            isWeekly = isWeekly,
            days = state.days.sorted(),
            createdDay = if (startsOver) today.toString() else old!!.createdDay,
            startDay = startDay,
            endDay = state.endDay,
            stakeText = stake,
            stakeSince = stakeSince,
            appStake = state.appStake?.copy(
                isEveryMiss = binding.toggleAppStake.checkedButtonId == R.id.btn_every_miss,
                since = old?.appStake?.since ?: newStakeSince
            )
        )
        if (GoalRules.nextPeriod(goal, today) == null) return fail(R.string.goal_error_dates)
        return goal
    }

    private fun fail(@StringRes message: Int): Goal? {
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
        return null
    }

    private fun confirmDelete() {
        val id = state.original?.id ?: return
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.goal_delete_confirm)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.delete) { _, _ -> change { goals -> goals.filterNot { it.id == id } } }
            .show()
    }

    private fun change(transform: (List<Goal>) -> List<Goal>) {
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                dataStore.updateGoals(transform)
                parentFragmentManager.popBackStack()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(requireContext().applicationContext).logNonFatalError(e)
                Toast.makeText(requireContext(), R.string.settings_save_failed, Toast.LENGTH_SHORT).show()
                _binding?.fabSave?.isEnabled = true
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        private const val ARG_GOAL_ID = "goal_id"

        fun newInstance(goalId: String) = EditGoalFragment().apply {
            arguments = bundleOf(ARG_GOAL_ID to goalId)
        }
    }
}
