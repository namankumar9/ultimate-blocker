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
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.elementblocker.ElementPicker
import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.databinding.DialogBlockedElementBinding
import neth.iecal.curbox.databinding.FragmentElementBlockerBinding
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.GroupHurdles
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.UiHiderFolderDialogs
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.UiHiderItem
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.UiHiderItemAdapter
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.appLabel
import neth.iecal.curbox.utils.DataStoreManager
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
    private val groupHurdles = GroupHurdles(this)
    private val folderDialogs = UiHiderFolderDialogs(this)

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentElementBlockerBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.rvElements.layoutManager = LinearLayoutManager(requireContext())
        val adapter = UiHiderItemAdapter(
            requireContext(), { openEditor(it.id) }, { folderDialogs.moveItem(it.id) }, folderDialogs::editFolder
        )
        binding.rvElements.adapter = adapter
        binding.btnPick.setOnClickListener { startPicking() }
        binding.waitingChange.bindTo(viewLifecycleOwner, GatedSettingsField.BLOCKED_ELEMENTS)
        viewLifecycleOwner.lifecycleScope.launch {
            dataStoreManager.settings
                .map { Triple(it.blockedElements, it.blockedAppGroups, it.uiHiderFolders) }
                .distinctUntilChanged()
                .collect { (elements, groups, folders) ->
                    binding.textEmpty.isVisible = elements.isEmpty()
                    binding.textFoldersHint.isVisible = elements.isNotEmpty()
                    val context = requireContext()
                    adapter.submit(context, elements.map { element ->
                        UiHiderItem(
                            element.id,
                            element.packageName,
                            element.name.ifEmpty { getString(R.string.element_picker_unnamed) },
                            context.appLabel(element.packageName),
                            groups.filter { element.id in it.blockedElementIds }.map { it.name }
                        )
                    }, folders)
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

    private fun openEditor(elementId: String) {
        viewLifecycleOwner.lifecycleScope.launch {
            dataStoreManager.settings.first().blockedElements.find { it.id == elementId }?.let(::showEditor)
        }
    }

    private fun showEditor(element: BlockedElement) {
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
            groupHurdles.pass(live, groups) { passwords ->
                lifecycleScope.launch { dataStoreManager.updateBlockedElements(passwords, transform) }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "element_blocker"
    }
}
