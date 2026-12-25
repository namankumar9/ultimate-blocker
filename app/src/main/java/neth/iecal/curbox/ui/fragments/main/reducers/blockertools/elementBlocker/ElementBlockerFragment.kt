package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.elementBlocker

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import neth.iecal.curbox.Constants
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.elementblocker.ElementPicker
import neth.iecal.curbox.data.models.AppGroup
import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.databinding.DialogBlockedElementBinding
import neth.iecal.curbox.databinding.FragmentElementBlockerBinding
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.DisableWarningGate
import neth.iecal.curbox.utils.AntiUninstallBridge
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.GroupPasswordPrompt
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.RestrictionComparator
import neth.iecal.curbox.utils.SystemPermission

/**
 * The parts of apps the user picked. They are only made, renamed, and deleted here. Blocks in App
 * Pause use them, so loosening one has to pass the hurdles of the blocks that do.
 */
class ElementBlockerFragment : Fragment() {

    private var _binding: FragmentElementBlockerBinding? = null
    private val binding get() = _binding!!

    private val dataStoreManager by lazy { DataStoreManager(requireContext().applicationContext) }
    private val warningGate = DisableWarningGate(this)
    private val adapter = BlockedElementAdapter(::openEditor)

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentElementBlockerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvElements.layoutManager = LinearLayoutManager(requireContext())
        binding.rvElements.adapter = adapter
        binding.btnPick.setOnClickListener { startPicking() }
        binding.waitingChange.bindTo(viewLifecycleOwner, GatedSettingsField.BLOCKED_ELEMENTS)
        viewLifecycleOwner.lifecycleScope.launch {
            dataStoreManager.settings.map { it.blockedElements to it.blockedAppGroups }.distinctUntilChanged()
                .collect { (elements, groups) ->
                    binding.textEmpty.isVisible = elements.isEmpty()
                    adapter.submitList(elements.sortedBy { it.packageName }.map { element ->
                        BlockedElementAdapter.Item(
                            element,
                            groups.filter { element.id in it.blockedElementIds }.map { it.name }
                        )
                    })
                }
        }
    }

    override fun onStart() {
        super.onStart()
        // Back here, the user is done picking, and the floating button would cover the list.
        sendToPicker(ElementPicker.ACTION_CLOSE)
    }

    private fun sendToPicker(action: String) {
        val context = requireContext()
        context.sendBroadcast(Intent(action).setPackage(context.packageName))
    }

    private fun startPicking() {
        val context = requireContext()
        if (!PermissionUtils.isAccessibilityServiceEnabled(context, AppBlockerService::class.java)) {
            PermissionDisclosure.ACCESSIBILITY.show(context) { SystemPermission.ACCESSIBILITY.open(context) }
            return
        }
        sendToPicker(ElementPicker.ACTION_OPEN)
        Toast.makeText(context, R.string.element_blocker_started, Toast.LENGTH_LONG).show()
        startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
    }

    private fun openEditor(element: BlockedElement) {
        val editor = DialogBlockedElementBinding.inflate(layoutInflater)
        editor.inputName.setText(element.name)
        editor.switchGreyOut.isChecked = element.isGreyedOut
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(element.name.ifEmpty { getString(R.string.element_picker_unnamed) })
            .setView(editor.root)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = editor.inputName.text?.toString().orEmpty().trim()
                val isGreyedOut = editor.switchGreyOut.isChecked
                edit(element) { it.copy(name = name, isGreyedOut = isGreyedOut) }
            }
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.delete) { _, _ -> edit(element) { null } }
            .show()
    }

    /** Changes one part, or deletes it when [change] returns null. */
    private fun edit(element: BlockedElement, change: (BlockedElement) -> BlockedElement?) {
        val transform = { elements: List<BlockedElement> ->
            elements.mapNotNull { if (it.id == element.id) change(it) else it }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val live = dataStoreManager.settings.first()
            val groups = RestrictionComparator.groupsLoosenedByElements(live, transform(live.blockedElements))
            passHurdles(live, groups, emptyMap()) { passwords ->
                lifecycleScope.launch { dataStoreManager.updateBlockedElements(passwords, transform) }
            }
        }
    }

    /**
     * Asks for what each of [groups] asks for before it can be loosened: its edit password, or
     * its warning screen when no wait holds the change. [onPassed] gets the typed passwords.
     */
    private fun passHurdles(
        live: Settings,
        groups: List<AppGroup>,
        passwords: Map<String, String>,
        onPassed: (Map<String, String>) -> Unit
    ) {
        val group = groups.firstOrNull() ?: return onPassed(passwords)
        val rest = groups.drop(1)
        when {
            group.editPasswordHash.isNotEmpty() -> GroupPasswordPrompt.show(
                requireContext(),
                layoutInflater,
                group.editPasswordHash,
                getString(R.string.group_password_edit_message, group.name),
                onPassword = { passHurdles(live, rest, passwords + (group.id to it), onPassed) },
                onWait = { passHurdles(live, rest, passwords, onPassed) }
            )
            isHeldByWait(live, group) -> passHurdles(live, rest, passwords, onPassed)
            else -> warningGate.launch(
                Constants.WARNING_SCREEN_MODE_APP_BLOCKER, group.id, group.warningScreenConfig
            ) { passHurdles(live, rest, passwords, onPassed) }
        }
    }

    private fun isHeldByWait(live: Settings, group: AppGroup): Boolean {
        val config = live.settingsChangeDelayConfig2
        return config.isHeldByLock(AntiUninstallBridge.isLocked(requireContext())) ||
            RestrictionComparator.groupDelayMinutes(group, RestrictionComparator.mainDelayMinutes(config)) > 0
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "element_blocker"
    }
}
