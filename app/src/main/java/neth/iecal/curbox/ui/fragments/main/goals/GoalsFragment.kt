package neth.iecal.curbox.ui.fragments.main.goals

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.Goal
import neth.iecal.curbox.data.models.GoalRecord
import neth.iecal.curbox.databinding.FragmentGoalsBinding
import neth.iecal.curbox.databinding.ItemGoalBinding
import neth.iecal.curbox.ui.fragments.main.usage.AllAppsUsageFragment
import neth.iecal.curbox.ui.openScreen
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.GoalJudge
import neth.iecal.curbox.utils.GoalRules
import neth.iecal.curbox.utils.GoalUsage
import java.time.LocalDate

/** The goals and how today or this week is going. Usage opens from its menu. */
class GoalsFragment : Fragment() {

    private data class Shown(
        val goal: Goal,
        val record: GoalRecord?,
        val isTracked: Boolean,
        /** The app stake that has not been told about a miss yet. */
        val waitingLabel: String?
    )
    private data class Item(val shown: Shown, val usedMs: Long, val today: LocalDate)

    private var _binding: FragmentGoalsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentGoalsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val context = requireContext().applicationContext
        val adapter = GoalAdapter()
        binding.rvGoals.layoutManager = LinearLayoutManager(requireContext())
        binding.rvGoals.adapter = adapter
        binding.waitingChange.bindTo(viewLifecycleOwner, GatedSettingsField.GOALS)
        binding.fabAddGoal.setOnClickListener { parentFragmentManager.openScreen(EditGoalFragment()) }
        binding.btnMenu.setOnClickListener { button ->
            PopupMenu(requireContext(), button).apply {
                menuInflater.inflate(R.menu.goals_options, menu)
                setOnMenuItemClickListener {
                    this@GoalsFragment.parentFragmentManager.openScreen(AllAppsUsageFragment())
                    true
                }
            }.show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                DataStoreManager(context).settings
                    .map { settings ->
                        settings.goals.map { goal ->
                            Shown(
                                goal,
                                settings.goalRecords.find { it.goalId == goal.id },
                                GoalJudge.isTracked(goal, settings),
                                settings.goalMisses.lastOrNull { it.goalId == goal.id }?.label
                            )
                        }
                    }
                    .distinctUntilChanged()
                    .collectLatest { goals ->
                        while (true) {
                            val today = LocalDate.now()
                            val items = withContext(Dispatchers.IO) {
                                goals.map {
                                    val period = GoalRules.periodAround(it.goal, today)
                                    Item(it, GoalUsage.usedMs(context, it.goal, period), today)
                                }
                            }
                            adapter.submitList(items)
                            binding.textEmpty.isVisible = items.isEmpty()
                            delay(REFRESH_MS)
                        }
                    }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private inner class GoalAdapter : ListAdapter<Item, GoalAdapter.Holder>(object : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(old: Item, new: Item) = old.shown.goal.id == new.shown.goal.id
        override fun areContentsTheSame(old: Item, new: Item) = old == new
    }) {
        inner class Holder(val views: ItemGoalBinding) : RecyclerView.ViewHolder(views.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Holder(ItemGoalBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) = holder.views.run {
            val (shown, usedMs, today) = getItem(position)
            val goal = shown.goal
            val context = root.context
            val hasEnded = GoalRules.hasEnded(goal, today)
            val next = GoalRules.nextPeriod(goal, today)
            val countsNow = next == GoalRules.periodAround(goal, today)

            textName.text = goal.name
            textSummary.text = context.goalSummary(goal)
            progress.isVisible = !hasEnded && shown.isTracked && countsNow
            progress.max = goal.minutes
            progress.setProgressCompat((usedMs / 60_000L).toInt().coerceAtMost(goal.minutes), false)
            textProgress.text = when {
                hasEnded -> context.getString(R.string.goal_ended)
                !shown.isTracked -> context.getString(R.string.goal_on_hold)
                countsNow -> context.getString(
                    if (goal.isWeekly) R.string.goal_progress_week else R.string.goal_progress_today,
                    goalTime((usedMs / 60_000L).toInt()), goalTime(goal.minutes)
                )
                next != null -> context.getString(R.string.goal_counts_from, goalDate(next.start))
                else -> context.getString(R.string.goal_ended)
            }
            textStake.isVisible = !hasEnded || shown.waitingLabel != null
            textStake.text = context.goalStakeText(goal, shown.record?.results.orEmpty(), shown.waitingLabel)
            root.setOnClickListener {
                parentFragmentManager.openScreen(EditGoalFragment.newInstance(goal.id))
            }
        }
    }

    private companion object {
        const val REFRESH_MS = 20_000L
    }
}
