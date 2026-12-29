package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.content.res.ColorStateList
import android.widget.Button
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.SearchView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.color.MaterialColors
import neth.iecal.curbox.utils.ViewUtils
import androidx.appcompat.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.switchmaterial.SwitchMaterial
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.Constants
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppGroupAutostartConfig
import neth.iecal.curbox.data.models.AutostartMode
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.DisableWarningGate
import neth.iecal.curbox.ui.fragments.main.usage.SmartGroupsBottomSheet
import neth.iecal.curbox.ui.views.WaitingChangeText
import neth.iecal.curbox.ui.views.WaitingChangeView
import neth.iecal.curbox.utils.AppGroupAutostartDialog
import neth.iecal.curbox.utils.AutostartSchedule
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.GroupPasswordPrompt
import neth.iecal.curbox.utils.ListedGroup
import neth.iecal.curbox.utils.TimeTools
import neth.iecal.curbox.utils.TemporaryDisableDialog
import neth.iecal.curbox.utils.WaitingChange
import neth.iecal.curbox.utils.scheduleConflictsWith
import java.text.Collator

class AppBlockerGroupsFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "app_blocker_groups"

        /** Search and sort appear once the list grows past this many groups. */
        private const val TOOLS_MIN_GROUPS = 16

        private val DIFF = object : DiffUtil.ItemCallback<ListedGroup<AppGroup>>() {
            override fun areItemsTheSame(oldItem: ListedGroup<AppGroup>, newItem: ListedGroup<AppGroup>) =
                oldItem.group.id == newItem.group.id

            override fun areContentsTheSame(oldItem: ListedGroup<AppGroup>, newItem: ListedGroup<AppGroup>) =
                oldItem == newItem
        }
    }

    private lateinit var rvGroups: RecyclerView
    private lateinit var emptyState: View
    private lateinit var fabAddGroup: FloatingActionButton
    private lateinit var tvNoMatch: TextView
    private lateinit var tvLongPressHint: TextView
    private lateinit var layoutTools: LinearLayout
    private lateinit var searchGroups: SearchView

    private var allGroups: List<ListedGroup<AppGroup>> = emptyList()
    private var searchQuery = ""
    private var sortByName = false

    private val viewModel: AppBlockerSettingViewModel by activityViewModels()
    private val adapter = AppGroupAdapter()
    private val disableWarningGate = DisableWarningGate(this)

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_app_blocker_groups, container, false)
        
        rvGroups = view.findViewById(R.id.rv_app_groups)
        emptyState = view.findViewById(R.id.empty_state)
        fabAddGroup = view.findViewById(R.id.fab_add_group)
        tvNoMatch = view.findViewById(R.id.tv_no_match)
        tvLongPressHint = view.findViewById(R.id.tv_long_press_hint)
        layoutTools = view.findViewById(R.id.layout_group_tools)
        searchGroups = view.findViewById(R.id.search_groups)

        searchGroups.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                searchGroups.clearFocus()
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                searchQuery = newText?.trim().orEmpty()
                showGroups()
                return true
            }
        })
        view.findViewById<Button>(R.id.btn_sort_groups).setOnClickListener { showSortMenu(it) }
        view.findViewById<Button>(R.id.btn_app_lists).setOnClickListener {
            startActivity(Intent(requireContext(), FragmentActivity::class.java).apply {
                putExtra("fragment", AppListsFragment.FRAGMENT_ID)
            })
        }

        view.findViewById<Button>(R.id.btn_smart_groups).setOnClickListener {
            if (childFragmentManager.findFragmentByTag(SmartGroupsBottomSheet.TAG) == null) {
                SmartGroupsBottomSheet().show(childFragmentManager, SmartGroupsBottomSheet.TAG)
            }
        }
        view.findViewById<Button>(R.id.btn_create_own).setOnClickListener { openCreateGroup() }

        view.findViewById<Button>(R.id.btn_help).setOnClickListener {
            ViewUtils.showHelpPopup(it, getString(R.string.help_app_blocker), "https://curbox.app/docs/reducers/app-pause/")
        }
        view.findViewById<Button>(R.id.btn_menu).setOnClickListener(::showOptionsMenu)


        fabAddGroup.setOnClickListener { openCreateGroup() }

        rvGroups.layoutManager = LinearLayoutManager(requireContext())
        rvGroups.adapter = adapter
        keepClearOfBottomNav()

        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.listedGroups.collectLatest { groups ->
                    allGroups = groups
                    showGroups()
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                DataStoreManager(requireContext()).settings
                    .map { it.appGroupsSortByName }
                    .distinctUntilChanged()
                    .collect { saved ->
                        sortByName = saved
                        showGroups()
                    }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                // App counts include linked lists, which can change while the groups do not.
                viewModel.appLists.collectLatest { adapter.notifyDataSetChanged() }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.blockedElements.collectLatest { adapter.notifyDataSetChanged() }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.uiHiderScripts.collectLatest { adapter.notifyDataSetChanged() }
            }
        }
    }

    /** Shows [allGroups] filtered by the search and in the chosen order. */
    private fun showGroups(onShown: (() -> Unit)? = null) {
        val showTools = allGroups.size >= TOOLS_MIN_GROUPS
        if (!showTools && layoutTools.visibility == View.VISIBLE) {
            // The list shrank back, so drop a search the user can no longer see.
            searchGroups.setQuery("", false)
            searchQuery = ""
        }
        layoutTools.visibility = if (showTools) View.VISIBLE else View.GONE

        val matching = if (searchQuery.isEmpty()) allGroups
            else allGroups.filter { it.group.name.contains(searchQuery, ignoreCase = true) }
        val shown = if (showTools && sortByName) {
            matching.sortedWith(compareBy(Collator.getInstance()) { it.group.name })
        } else matching

        val showEmpty = allGroups.isEmpty()
        if ((emptyState.visibility == View.VISIBLE) != showEmpty) {
            emptyState.animate().cancel()
            if (showEmpty) {
                emptyState.alpha = 0f
                emptyState.visibility = View.VISIBLE
                emptyState.animate().alpha(1f).setDuration(250)
            } else {
                emptyState.visibility = View.GONE
            }
        }
        // The empty state has its own create button, so the extra one would repeat it.
        if (showEmpty) fabAddGroup.hide() else fabAddGroup.show()
        tvNoMatch.visibility = if (!showEmpty && shown.isEmpty()) View.VISIBLE else View.GONE
        rvGroups.visibility = if (shown.isEmpty()) View.GONE else View.VISIBLE
        tvLongPressHint.visibility = if (showEmpty) View.GONE else View.VISIBLE
        adapter.submitList(shown) { onShown?.invoke() }
    }

    private fun showSortMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menu.add(0, 0, 0, R.string.app_groups_sort_default).isChecked = !sortByName
        popup.menu.add(0, 1, 1, R.string.app_groups_sort_name).isChecked = sortByName
        popup.menu.setGroupCheckable(0, true, true)
        popup.setOnMenuItemClickListener { item ->
            sortByName = item.itemId == 1
            showGroups { rvGroups.scrollToPosition(0) }
            viewLifecycleOwner.lifecycleScope.launch {
                DataStoreManager(requireContext()).updateAppGroupsSortByName(sortByName)
            }
            true
        }
        popup.show()
    }

    inner class AppGroupAdapter :
        ListAdapter<ListedGroup<AppGroup>, AppGroupAdapter.ViewHolder>(DIFF) {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvName: TextView = view.findViewById(R.id.tv_group_name)
            val tvDetails: TextView = view.findViewById(R.id.tv_group_details)
            val tvRemaining: TextView = view.findViewById(R.id.tv_group_remaining)
            val switchActive: SwitchMaterial = view.findViewById(R.id.switch_group_active)
            val waitingChange: WaitingChangeView = view.findViewById(R.id.waiting_change)
            val btnAutostart: ImageButton = view.findViewById(R.id.btn_group_autostart)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_app_group, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = getItem(position)
            val group = item.group
            holder.tvName.text = group.name

            holder.tvDetails.text = requireContext()
                .appGroupDetails(
                    group, viewModel.appLists.value, viewModel.blockedElements.value, viewModel.uiHiderScripts.value
                )

            holder.tvRemaining.visibility = View.GONE
            holder.tvRemaining.tag = group.id
            val temporaryRemaining = group.temporarilyDisabledUntilMs - System.currentTimeMillis()
            if (group.temporarilyDisabledUntilMs == TemporaryDisableDialog.UNTIL_MANUALLY_ENABLED) {
                holder.tvRemaining.text =
                    getString(R.string.temporary_disable_until_manually_enabled)
                holder.tvRemaining.visibility = View.VISIBLE
            } else if (temporaryRemaining > 0L) {
                holder.tvRemaining.text = getString(
                    R.string.temporary_disable_until,
                    neth.iecal.curbox.utils.SettingsChangeDelayUtils.formatRemaining(
                        requireContext(),
                        temporaryRemaining
                    )
                )
                holder.tvRemaining.visibility = View.VISIBLE
            } else {
                viewLifecycleOwner.lifecycleScope.launch {
                    val remaining = viewModel.getRemainingUsageMillis(group)
                    if (holder.tvRemaining.tag != group.id) return@launch
                    if (remaining == null) {
                        holder.tvRemaining.visibility = View.GONE
                    } else {
                        holder.tvRemaining.text = if (remaining <= 0L) {
                            getString(R.string.group_no_usage_left)
                        } else {
                            getString(
                                R.string.group_usage_left,
                                TimeTools.formatTimeForWidget(remaining)
                            )
                        }
                        holder.tvRemaining.visibility = View.VISIBLE
                    }
                }
            }

            val changes = WaitingChangeText(requireContext())
            holder.waitingChange.show(item.waiting, changes.groupDetails(item, changes::appGroup)) {
                viewModel.undoWaitingChange(group.id)
            }

            holder.switchActive.setOnCheckedChangeListener(null)
            holder.switchActive.isChecked = group.isActive

            holder.switchActive.setOnCheckedChangeListener { _, isChecked ->
                // The switch shows what works right now, so it only moves once the change is live.
                holder.switchActive.isChecked = group.isActive
                if (isChecked) turnOnGroup(group) else askToTurnOffGroup(item)
            }

            // Blue when an autostart is set, muted when it is off, like the row's other hints.
            val autostartOn = group.autostartConfig.mode != AutostartMode.None
            val tint = MaterialColors.getColor(
                holder.btnAutostart,
                if (autostartOn) com.google.android.material.R.attr.colorPrimary
                else com.google.android.material.R.attr.colorOnSurfaceVariant
            )
            holder.btnAutostart.imageTintList = ColorStateList.valueOf(tint)
            holder.btnAutostart.setOnClickListener {
                AppGroupAutostartDialog.show(
                    this@AppBlockerGroupsFragment,
                    getString(R.string.autostart_dialog_title, group.name),
                    group.autostartConfig
                ) { config -> saveAutostart(group.id, config) }
            }

            holder.itemView.setOnClickListener {
                // A group that is about to be deleted has nothing left to edit.
                if (item.waiting?.effect != WaitingChange.Effect.DELETE) openGroup(group.id)
            }
            holder.itemView.setOnLongClickListener {
                showGroupOptions(group)
                true
            }
        }
    }

    private fun turnOnGroup(group: AppGroup) {
        val conflicts = group.copy(isActive = true)
            .scheduleConflictsWith(viewModel.groups.value, viewModel.appLists.value)
        if (conflicts.isEmpty()) {
            viewModel.setGroupActive(group.id, true)
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.schedule_conflict_title)
            .setMessage(requireContext().appGroupConflictMessage(conflicts))
            .setNegativeButton(R.string.schedule_conflict_cancel, null)
            .setNeutralButton(R.string.schedule_conflict_edit_group) { _, _ -> openGroup(group.id) }
            .setPositiveButton(R.string.schedule_conflict_keep_both) { _, _ ->
                viewModel.setGroupActive(group.id, true)
            }
            .show()
    }

    private fun askToTurnOffGroup(item: ListedGroup<AppGroup>) {
        val effect = item.waiting?.effect
        if (effect == WaitingChange.Effect.TURN_OFF || effect == WaitingChange.Effect.DELETE) return
        if (viewModel.turnOffIsGuarded(item.group)) {
            turnOffGroup(item.group)
            return
        }
        disableWarningGate.launch(
            Constants.WARNING_SCREEN_MODE_APP_BLOCKER,
            item.group.id,
            item.group.warningScreenConfig
        ) {
            turnOffGroup(item.group)
        }
    }

    private fun turnOffGroup(group: AppGroup) {
        if (group.editPasswordHash.isNotEmpty()) {
            turnOffWithPassword(group.id)
            return
        }
        // A group with its own delay must wait it out, like any other change.
        if (viewModel.temporaryDisableAvailable.value && (group.changeDelayMinutes ?: 0) == 0) {
            TemporaryDisableDialog.show(
                this,
                getString(R.string.temporary_disable_title, group.name)
            ) { minutes ->
                viewModel.temporarilyDisableGroup(group.id, minutes)
            }
            return
        }
        viewModel.setGroupActive(group.id, false)
    }

    /**
     * Turning off a group with an edit password: the password turns it off now, for as long
     * as the user picks; without it the change waits like any other.
     */
    private fun turnOffWithPassword(groupId: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            val live = viewModel.liveGroup(groupId)
            val turnOffAndWait = { viewModel.setGroupActive(groupId, false) }
            if (live == null || live.editPasswordHash.isEmpty()) {
                turnOffAndWait()
                return@launch
            }
            GroupPasswordPrompt.show(
                requireContext(),
                layoutInflater,
                live.editPasswordHash,
                getString(R.string.group_password_turn_off_message, live.name),
                onPassword = { password ->
                    TemporaryDisableDialog.show(
                        this@AppBlockerGroupsFragment,
                        getString(R.string.temporary_disable_title, live.name)
                    ) { minutes ->
                        viewModel.temporarilyDisableGroup(groupId, minutes, password)
                    }
                },
                onWait = turnOffAndWait,
            )
        }
    }

    /**
     * Saves a new autostart config through the same gate as any other group edit. Gaining or
     * widening autostart is stricter and lands now; dropping or narrowing it waits out the
     * group's delay, or takes its edit password when it has one.
     */
    private fun saveAutostart(groupId: String, config: AppGroupAutostartConfig) {
        viewLifecycleOwner.lifecycleScope.launch {
            val live = viewModel.liveGroup(groupId) ?: return@launch
            val armed = AutostartSchedule.armed(config, System.currentTimeMillis())
            val newGroup = live.copy(autostartConfig = armed)
            if (newGroup == live) return@launch
            val save = { password: String? ->
                viewLifecycleOwner.lifecycleScope.launch { viewModel.updateGroupById(newGroup, password) }
                Unit
            }
            if (viewModel.loosensGroup(groupId, newGroup) && live.editPasswordHash.isNotEmpty()) {
                GroupPasswordPrompt.show(
                    requireContext(),
                    layoutInflater,
                    live.editPasswordHash,
                    getString(R.string.autostart_password_message, live.name),
                    onPassword = { password -> save(password) },
                    onWait = { save(null) },
                )
            } else {
                save(null)
            }
        }
    }

    private fun showGroupOptions(group: AppGroup) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(group.name)
            .setItems(arrayOf(getString(R.string.app_group_make_copy))) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    viewModel.copyGroup(group.id, getString(R.string.app_group_copy_name, group.name))
                    Toast.makeText(requireContext(), R.string.app_group_copied, Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }

    private fun showOptionsMenu(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menuInflater.inflate(R.menu.menu_keyword_blocker, popup.menu)
        popup.menu.findItem(R.id.menu_help).isVisible = false
        popup.menu.findItem(R.id.menu_block_unsupported_browsers).isChecked =
            viewModel.blockUnsupportedBrowsers.value
        popup.setOnMenuItemClickListener { item ->
            if (item.itemId != R.id.menu_block_unsupported_browsers) return@setOnMenuItemClickListener false
            viewModel.setBlockUnsupportedBrowsers(!item.isChecked)
            true
        }
        popup.show()
    }

    override fun onDestroyView() {
        bottomNavListener?.let { bottomNav?.removeOnLayoutChangeListener(it) }
        bottomNavListener = null
        bottomNav = null
        super.onDestroyView()
    }

    private var bottomNav: View? = null
    private var bottomNavListener: View.OnLayoutChangeListener? = null

    /**
     * As a main tab this screen sits under the activity's bottom bar, which would cover the add
     * button and the last group. Standalone it has no bar, so nothing moves.
     */
    private fun keepClearOfBottomNav() {
        val nav = requireActivity().findViewById<View>(R.id.bottom_nav) ?: return
        val baseMargin = (fabAddGroup.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin
        val basePadding = rvGroups.paddingBottom
        val listener = View.OnLayoutChangeListener { bar, _, _, _, _, _, _, _, _ ->
            val covered = if (bar.isShown) bar.height else 0
            val params = fabAddGroup.layoutParams as ViewGroup.MarginLayoutParams
            if (params.bottomMargin != baseMargin + covered) {
                params.bottomMargin = baseMargin + covered
                fabAddGroup.post { fabAddGroup.layoutParams = params }
            }
            if (rvGroups.paddingBottom != basePadding + covered) {
                rvGroups.post {
                    rvGroups.setPadding(rvGroups.paddingLeft, rvGroups.paddingTop, rvGroups.paddingRight, basePadding + covered)
                }
            }
        }
        bottomNav = nav
        bottomNavListener = listener
        nav.addOnLayoutChangeListener(listener)
        nav.post { listener.onLayoutChange(nav, 0, 0, 0, 0, 0, 0, 0, 0) }
    }

    private fun openCreateGroup() {
        val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
            putExtra("fragment", CreateAppGroupFragment.FRAGMENT_ID)
        }
        startActivity(intent)
    }

    private fun openGroup(groupId: String) {
        val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
            putExtra("fragment", CreateAppGroupFragment.FRAGMENT_ID)
            putExtra("group_id", groupId)
        }
        startActivity(intent)
    }

}
