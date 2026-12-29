package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.appBlocker

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import neth.iecal.curbox.CrashLogger
import kotlinx.coroutines.flow.collectLatest
import neth.iecal.curbox.BuildConfig
import neth.iecal.curbox.Constants
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.elementblocker.ElementPicker
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.OWN_CHANGE_DELAY_CHOICES
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.ownChangeDelayLabel
import neth.iecal.curbox.data.models.AppBlockerWarningScreenConfig
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.AppGroupAutostartConfig
import neth.iecal.curbox.data.models.AppGroupConfig
import neth.iecal.curbox.data.models.groupIntoFolders
import neth.iecal.curbox.databinding.FragmentCreateAppGroupBinding
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.activity.SelectAppsActivity
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.elementBlocker.ElementBlockerFragment
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.UiHiderItemPicker
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.appLabel
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider.UiHiderFragment
import neth.iecal.curbox.utils.GroupPasswordPrompt
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.DisableWarningGate
import neth.iecal.curbox.utils.scheduleConflictsWith
import neth.iecal.curbox.ui.openScreenOver
import java.util.UUID

class CreateAppGroupFragment : Fragment() {

    companion object {
        const val FRAGMENT_ID = "create_app_group"
    }

    private var _binding: FragmentCreateAppGroupBinding? = null
    private val binding get() = _binding!!

    private var selectedApps: ArrayList<String> = arrayListOf()
    private var selectedListIds: ArrayList<String> = arrayListOf()
    private var selectedActivities: ArrayList<String> = arrayListOf()
    /** Also holds ids of deleted parts, since dropping an id counts as loosening the group. */
    private var blockedElementIds: List<String> = emptyList()
    private var uiHiderScriptIds: List<String> = emptyList()
    private var isPrefilled = false
    private var autoAddNewApps = false
    /** This group's own settings change delay. Null uses the main delay. */
    private var changeDelayMinutes: Int? = null
    /** "salt:hash" of this group's edit password, empty for none. */
    private var editPasswordHash = ""
    private val viewModel: AppBlockerSettingViewModel by activityViewModels()
    private val locationEditor = GroupLocationEditor(
        this,
        getConfig = { viewModel.currentLocationConfig },
        setConfig = { viewModel.currentLocationConfig = it }
    )
    private val disableWarningGate = DisableWarningGate(this)

    private val selectAppsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == AppCompatActivity.RESULT_OK) {
            val apps = result.data?.getStringArrayListExtra("SELECTED_APPS")
            if (apps != null) {
                selectedApps = apps
                result.data?.getStringArrayListExtra(SelectAppsActivity.EXTRA_APP_LIST_IDS)?.let {
                    selectedListIds = it
                }
                result.data?.getStringArrayListExtra(SelectAppsActivity.EXTRA_SELECTED_ACTIVITIES)?.let {
                    selectedActivities = it
                }
                autoAddNewApps = result.data?.getBooleanExtra(SelectAppsActivity.EXTRA_AUTO_ADD_NEW_APPS, false) == true
                updateSelectAppsButton()
            }
        }
    }

    private var isDeleting = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentCreateAppGroupBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        var isEditing = false
        val groupId = requireActivity().intent.getStringExtra("group_id") ?: arguments?.getString("group_id")
        val prefillPackage = requireActivity().intent.getStringExtra("prefill_package")
        binding.btnDeleteGroup.visibility = View.GONE

        if (groupId == null && !isPrefilled && prefillPackage != null) {
            isPrefilled = true
            selectedApps = arrayListOf(prefillPackage)
            updateSelectAppsButton()
        }

        if (groupId != null) {
            viewLifecycleOwner.lifecycleScope.launch {
                viewModel.groups.collectLatest { groups ->
                    val group = groups.find { it.id == groupId }
                    if (group != null && !isEditing) {
                        isEditing = true
                        binding.textView2.text = getString(R.string.app_group_edit_title)
                        binding.etGroupName.setText(group.name)
                        selectedApps = ArrayList(group.selectedPackages)
                        selectedListIds = ArrayList(group.appListIds)
                        selectedActivities = ArrayList(group.selectedActivities)
                        blockedElementIds = group.blockedElementIds
                        updateElementsButton()
                        uiHiderScriptIds = group.uiHiderScriptIds
                        updateScriptsButton()
                        autoAddNewApps = group.autoAddNewApps
                        changeDelayMinutes = group.changeDelayMinutes
                        editPasswordHash = group.editPasswordHash
                        updateSelectAppsButton()
                        updateChangeDelayButton()
                        updatePasswordButton()
                        viewModel.selectedKeywords = group.selectedKeywords.toCollection(LinkedHashSet())
                        viewModel.websiteLists = group.websiteLists.toMutableList()
                        updateWebsitesButton()

                        binding.btnDeleteGroup.visibility = View.VISIBLE
                        binding.btnDeleteGroup.setOnClickListener {
                            val stored = viewModel.groups.value.find { it.id == group.id }
                            val delete = {
                                withPasswordIfLoosening(group.id, null) { password -> deleteGroup(group.id, password) }
                            }
                            if (stored?.isActive == true && !viewModel.turnOffIsGuarded(stored)) {
                                disableWarningGate.launch(
                                    Constants.WARNING_SCREEN_MODE_APP_BLOCKER,
                                    stored.id,
                                    stored.warningScreenConfig
                                ) { delete() }
                            } else {
                                delete()
                            }
                        }

                        group.config?.let { config ->
                            viewModel.currentTimeConfig = config.schedule
                            viewModel.currentUsageConfig = config.usage
                        }
                        viewModel.warningScrnConfig = group.warningScreenConfig
                        viewModel.currentLocationConfig = group.locationConfig
                        locationEditor.render()
                    }
                }
            }
        }

        binding.btnSelectApps.setOnClickListener { openAppSelector() }
        binding.btnGroupChangeDelay.setOnClickListener { pickChangeDelay() }
        updateChangeDelayButton()
        binding.btnGroupPassword.setOnClickListener { editPassword() }
        updatePasswordButton()
        binding.btnSelectWebsites.setOnClickListener { openWebsitesEditor() }
        updateWebsitesButton()
        binding.btnSelectElements.isVisible = BuildConfig.SUPPORTS_UI_HIDER
        binding.btnSelectElements.setOnClickListener { pickElements() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.blockedElements.collect { updateElementsButton() }
        }
        binding.btnSelectScripts.isVisible = BuildConfig.SUPPORTS_UI_HIDER
        binding.btnSelectScripts.setOnClickListener { pickScripts() }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.uiHiderScripts.collect { updateScriptsButton() }
        }

        binding.btnConfigureSchedule.setOnClickListener { openScheduleEditor() }
        binding.btnConfigureUsage.setOnClickListener { openUsageEditor() }
        locationEditor.bind(binding.locationSection)
        binding.configureWarningScreen.setOnClickListener {
            val configFragment = neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.WarningConfigFragment.newInstance(
                viewModel.warningScrnConfig, 
                "result_warning_config",
                isNew = groupId == null,
                supportsOnEachOpen = true
            )
            parentFragmentManager.openScreenOver(this, configFragment)
        }

        parentFragmentManager.setFragmentResultListener("result_warning_config", viewLifecycleOwner) { _, bundle ->
            val configStr = bundle.getString("result_config")
            if (configStr != null) {
                viewModel.warningScrnConfig =
                    Gson().fromJson(configStr, AppBlockerWarningScreenConfig::class.java)
            }
        }
        binding.fabSaveGroup.setOnClickListener {
            saveGroup()
        }
    }

    private fun saveGroup(skipConflictCheck: Boolean = false) {
        if (_binding == null || isDeleting) return
        val name = binding.etGroupName.text.toString().trim()
        if (name.isEmpty()) {
            binding.etGroupName.error = getString(R.string.group_name_required)
            return
        }

        if (selectedApps.isEmpty() && selectedListIds.isEmpty() && selectedActivities.isEmpty() &&
            !autoAddNewApps && viewModel.selectedKeywords.isEmpty() && viewModel.websiteLists.isEmpty() &&
            chosenElements().isEmpty() && chosenScripts().isEmpty()
        ) {
            Toast.makeText(requireContext(), getString(R.string.please_select_something_to_block), Toast.LENGTH_SHORT).show()
            return
        }

        val savedGroupId =
            requireActivity().intent.getStringExtra("group_id") ?: arguments?.getString("group_id")
        val isEditingRecord = savedGroupId != null
        val targetExistingGroup = viewModel.groups.value.find { it.id == savedGroupId }

        val newGroupId = if (isEditingRecord && targetExistingGroup != null) {
            targetExistingGroup.id
        } else {
            UUID.randomUUID().toString()
        }

        val newGroup = AppGroup(
            id = newGroupId,
            name = name,
            selectedPackages = selectedApps.toList(),
            appListIds = selectedListIds.toList(),
            selectedActivities = selectedActivities.toList(),
            selectedKeywords = viewModel.selectedKeywords.toList(),
            websiteLists = viewModel.websiteLists.toList(),
            blockedElementIds = blockedElementIds,
            uiHiderScriptIds = uiHiderScriptIds,
            config = AppGroupConfig(
                schedule = viewModel.currentTimeConfig,
                usage = viewModel.currentUsageConfig
            ),
            isActive =
                if (isEditingRecord && targetExistingGroup != null) targetExistingGroup.isActive
                else true,
            temporarilyDisabledUntilMs = targetExistingGroup?.temporarilyDisabledUntilMs ?: 0L,
            warningScreenConfig = viewModel.warningScrnConfig,
            locationConfig = viewModel.currentLocationConfig,
            autoAddNewApps = autoAddNewApps,
            changeDelayMinutes = changeDelayMinutes,
            editPasswordHash = editPasswordHash,
            // The editor has no autostart controls, so keep whatever the group already has.
            autostartConfig = targetExistingGroup?.autostartConfig ?: AppGroupAutostartConfig(),
            // Turning auto-add on only covers apps installed from now on.
            autoAddCheckedUntilMs =
                if (autoAddNewApps && targetExistingGroup?.autoAddNewApps == true) targetExistingGroup.autoAddCheckedUntilMs
                else System.currentTimeMillis()
        )

        val conflicts = newGroup.scheduleConflictsWith(viewModel.groups.value, viewModel.appLists.value)
        if (!skipConflictCheck && conflicts.isNotEmpty()) {
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.schedule_conflict_title)
                .setMessage(requireContext().appGroupConflictMessage(conflicts))
                .setNegativeButton(R.string.schedule_conflict_edit_apps) { _, _ ->
                    openAppSelector()
                }
                .setNeutralButton(R.string.schedule_conflict_edit_schedule) { _, _ ->
                    openScheduleEditor()
                }
                .setPositiveButton(R.string.schedule_conflict_keep_both) { _, _ ->
                    saveGroup(skipConflictCheck = true)
                }
                .show()
            return
        }

        if (isEditingRecord && targetExistingGroup != null) {
            withPasswordIfLoosening(newGroupId, newGroup) { password ->
                persistGroup(newGroup, true, password)
            }
        } else {
            persistGroup(newGroup, false, null)
        }
    }

    /**
     * Runs [action] right away unless saving [newGroup] (null: deleting) loosens a group that
     * has an edit password. Then it asks for the password, or lets the change wait.
     * [action] gets the password, or null to let the change wait.
     */
    private fun withPasswordIfLoosening(groupId: String, newGroup: AppGroup?, action: (String?) -> Unit) {
        viewLifecycleOwner.lifecycleScope.launch {
            val live = viewModel.liveGroup(groupId)
            if (live == null || live.editPasswordHash.isEmpty() || !viewModel.loosensGroup(groupId, newGroup)) {
                action(null)
                return@launch
            }
            GroupPasswordPrompt.show(
                requireContext(),
                layoutInflater,
                live.editPasswordHash,
                getString(R.string.group_password_edit_message, live.name),
                onPassword = { action(it) },
                onWait = { action(null) },
            )
        }
    }

    private fun persistGroup(newGroup: AppGroup, isEditingRecord: Boolean, password: String?) {
        if (_binding == null) return
        val newGroupId = newGroup.id
        binding.fabSaveGroup.isEnabled = false
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                if (isEditingRecord) {
                    viewModel.updateGroupById(newGroup, password)
                } else {
                    viewModel.addGroupAndWait(newGroup)
                    if (arguments == null) {
                        arguments = Bundle()
                    }
                    arguments?.putString("group_id", newGroupId)
                }

                // A change that has to wait is announced by the settings change delay.
                if (!viewModel.hasWaitingChange(newGroupId)) {
                    Toast.makeText(requireContext(), getString(R.string.group_saved_successfully), Toast.LENGTH_SHORT).show()
                }
                requireActivity().finish()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogger(requireContext().applicationContext).logNonFatalError(e)
                Toast.makeText(requireContext(), R.string.settings_save_failed, Toast.LENGTH_SHORT).show()
            } finally {
                _binding?.fabSaveGroup?.isEnabled = true
            }
        }
    }

    private fun openAppSelector() {
        val intent = Intent(requireContext(), SelectAppsActivity::class.java).apply {
            putStringArrayListExtra("PRE_SELECTED_APPS", selectedApps)
            putExtra(SelectAppsActivity.EXTRA_ALLOW_CURBOX, true)
            putExtra(SelectAppsActivity.EXTRA_AUTO_ADD_NEW_APPS, autoAddNewApps)
            putStringArrayListExtra(SelectAppsActivity.EXTRA_APP_LIST_IDS, selectedListIds)
            putStringArrayListExtra(SelectAppsActivity.EXTRA_SELECTED_ACTIVITIES, selectedActivities)
        }
        selectAppsLauncher.launch(intent)
    }

    private fun updateSelectAppsButton() {
        val apps = getString(
            if (autoAddNewApps) R.string.select_apps_count_plus_new else R.string.select_apps_count,
            selectedApps.size
        )
        val withLists = if (selectedListIds.isEmpty()) apps
        else getString(
            R.string.select_apps_with_lists,
            apps,
            resources.getQuantityString(R.plurals.app_list_count, selectedListIds.size, selectedListIds.size)
        )
        binding.btnSelectApps.text = if (selectedActivities.isEmpty()) withLists
        else getString(
            R.string.select_apps_activities_part,
            withLists,
            resources.getQuantityString(R.plurals.activity_count, selectedActivities.size, selectedActivities.size)
        )
    }

    private fun updateChangeDelayButton() {
        if (_binding == null) return
        binding.btnGroupChangeDelay.text = when {
            changeDelayMinutes == null -> getString(R.string.group_change_delay_main)
            // No delay plus a password: without the password, changes wait the longest delay.
            changeDelayMinutes == 0 && editPasswordHash.isNotEmpty() ->
                getString(R.string.group_change_delay_password_only)
            else -> getString(R.string.group_change_delay_own, requireContext().ownChangeDelayLabel(changeDelayMinutes))
        }
    }

    private fun pickChangeDelay() {
        val labels = OWN_CHANGE_DELAY_CHOICES.map { getString(it.second) }.toTypedArray()
        val checked = OWN_CHANGE_DELAY_CHOICES.indexOfFirst { it.first == changeDelayMinutes }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.group_change_delay_dialog_title)
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                changeDelayMinutes = OWN_CHANGE_DELAY_CHOICES[which].first
                updateChangeDelayButton()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun updatePasswordButton() {
        if (_binding == null) return
        updateChangeDelayButton()
        binding.btnGroupPassword.setText(
            if (editPasswordHash.isEmpty()) R.string.group_password_none else R.string.group_password_is_set
        )
    }

    /** Sets, changes or removes the password. Saving the group applies it like any edit. */
    private fun editPassword() {
        if (editPasswordHash.isEmpty()) {
            GroupPasswordPrompt.pickNew(requireContext(), layoutInflater) {
                editPasswordHash = it
                updatePasswordButton()
            }
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.group_password_section_title)
            .setItems(arrayOf(getString(R.string.group_password_change), getString(R.string.group_password_remove))) { _, which ->
                if (which == 0) {
                    GroupPasswordPrompt.pickNew(requireContext(), layoutInflater) {
                        editPasswordHash = it
                        updatePasswordButton()
                    }
                } else {
                    editPasswordHash = ""
                    updatePasswordButton()
                }
            }
            .show()
    }

    private fun openWebsitesEditor() {
        parentFragmentManager.openScreenOver(this, GroupWebsitesFragment())
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden && _binding != null) updateWebsitesButton()
    }

    private fun updateWebsitesButton() {
        val count = viewModel.selectedKeywords.size + viewModel.websiteLists.sumOf { it.count }
        binding.btnSelectWebsites.text = if (count == 0) {
            getString(R.string.add_websites_and_keywords)
        } else {
            getString(R.string.websites_and_keywords_count, count)
        }
    }

    private fun chosenElements() = viewModel.blockedElements.value.filter { it.id in blockedElementIds }

    private fun updateElementsButton() {
        if (_binding == null) return
        val count = chosenElements().size
        binding.btnSelectElements.text = if (count == 0) getString(R.string.add_app_parts)
        else getString(R.string.app_parts_count, count)
        binding.textElementsHint.isVisible = count > 0
    }

    private fun pickElements() {
        val choices = viewModel.blockedElements.value.map {
            val name = it.name.ifEmpty { getString(R.string.element_picker_unnamed) }
            UiHiderItemPicker.Choice(
                it.id, it.packageName,
                getString(R.string.app_parts_item, name, requireContext().appLabel(it.packageName))
            )
        }
        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.app_parts_title)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.app_parts_open_ui_hider) { _, _ -> openElementBlocker() }
        if (choices.isEmpty()) {
            dialog.setMessage(R.string.app_parts_empty).show()
            return
        }
        dialog.showPicker(choices, blockedElementIds) {
            blockedElementIds = it
            updateElementsButton()
        }
    }

    /** Lets the user tick [choices] under their folders and apps. */
    private fun MaterialAlertDialogBuilder.showPicker(
        choices: List<UiHiderItemPicker.Choice>, pickedIds: List<String>, onPicked: (List<String>) -> Unit
    ) {
        val folders = groupIntoFolders(
            choices, viewModel.uiHiderFolders, { it.id }, { it.packageName }, requireContext()::appLabel
        )
        val picker = UiHiderItemPicker(folders, pickedIds)
        val list = RecyclerView(context).apply {
            layoutManager = LinearLayoutManager(context)
            adapter = picker
            val side = (16 * resources.displayMetrics.density).toInt()
            setPadding(side, side / 2, side, 0)
        }
        setView(list)
        setPositiveButton(R.string.okay) { _, _ -> onPicked(picker.applyTo(pickedIds)) }
        show()
    }

    private fun chosenScripts() = viewModel.uiHiderScripts.value.filter { it.id in uiHiderScriptIds }

    private fun updateScriptsButton() {
        if (_binding == null) return
        val count = chosenScripts().size
        binding.btnSelectScripts.text = if (count == 0) getString(R.string.add_scripts)
        else getString(R.string.scripts_count, count)
        binding.textScriptsHint.isVisible = count > 0
    }

    private fun pickScripts() {
        val choices = viewModel.uiHiderScripts.value.map {
            UiHiderItemPicker.Choice(
                it.id, it.packageName, it.label.ifBlank { requireContext().appLabel(it.packageName) }
            )
        }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.ui_hider_scripts)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.scripts_open_ui_hider) { _, _ -> openUiHider() }
            .showPicker(choices, uiHiderScriptIds) {
                uiHiderScriptIds = it
                updateScriptsButton()
            }
    }

    private fun openUiHider() {
        startActivity(Intent(requireContext(), FragmentActivity::class.java).apply {
            putExtra("fragment", UiHiderFragment.FRAGMENT_ID)
        })
    }

    private fun openElementBlocker() {
        startActivity(Intent(requireContext(), FragmentActivity::class.java).apply {
            putExtra("fragment", ElementBlockerFragment.FRAGMENT_ID)
        })
    }

    private fun openScheduleEditor() {
        TimeBasedSettingsFragment().show(
            parentFragmentManager,
            TimeBasedSettingsFragment.FRAGMENT_ID
        )
    }

    private fun openUsageEditor() {
        UsageBasedSettingsFragment().show(
            parentFragmentManager,
            UsageBasedSettingsFragment.FRAGMENT_ID
        )
    }

    override fun onStart() {
        super.onStart()
        // The floating Pick button of UI Hider 2 would cover this screen.
        val context = requireContext()
        context.sendBroadcast(Intent(ElementPicker.ACTION_CLOSE).setPackage(context.packageName))
    }

    override fun onResume() {
        super.onResume()
        locationEditor.updatePermissionCard()
    }

    override fun onDestroyView() {
        locationEditor.unbind()
        super.onDestroyView()
        _binding = null
    }

    private fun deleteGroup(groupId: String, password: String?) {
        isDeleting = true
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.deleteGroup(groupId, password)
            if (!viewModel.hasWaitingChange(groupId)) {
                Toast.makeText(requireContext(), getString(R.string.group_deleted), Toast.LENGTH_SHORT).show()
            }
            requireActivity().finish()
        }
    }
}
