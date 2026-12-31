package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.os.Bundle
import android.transition.TransitionManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.databinding.FragmentUiHiderEditorBinding
import neth.iecal.curbox.hardcoded.isPresetUiHiderScript
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.services.NodePickerService
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.elementBlocker.startPickingElement
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.GroupHurdles
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.RestrictionComparator
import neth.iecal.curbox.utils.SystemPermission

/** Edits a script, or adds an item: a script, or in Easy mode a part of an app the user picks. */
class UiHiderEditorFragment : Fragment() {

    private var _binding: FragmentUiHiderEditorBinding? = null
    private val binding get() = _binding!!

    private val viewModel: UiHiderViewModel by activityViewModels()
    private val groupHurdles = GroupHurdles(this)

    private var scriptId: String? = null
    private var isPicking = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentUiHiderEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        scriptId = arguments?.getString(EXTRA_SCRIPT_ID)
        val isEditing = scriptId != null
        val isPreset = scriptId?.let { isPresetUiHiderScript(it) } == true

        if (isEditing) {
            binding.editPackage.setText(arguments?.getString(EXTRA_PACKAGE_NAME).orEmpty())
            binding.editLabel.setText(arguments?.getString(EXTRA_LABEL).orEmpty())
            binding.editSource.setText(arguments?.getString(EXTRA_SOURCE).orEmpty())
            binding.editNotes.setText(arguments?.getString(EXTRA_NOTES).orEmpty())
        }

        if (isPreset) {
            binding.editPackage.isEnabled = false
            binding.editLabel.isEnabled = false
            binding.editSource.isEnabled = false
            binding.layoutNotes.visibility = View.GONE
            binding.textPresetNote.visibility = View.VISIBLE
            binding.btnSave.visibility = View.GONE
            binding.btnDelete.visibility = View.GONE
            binding.btnStartNodePicker.visibility = View.GONE
            return
        }

        binding.btnDelete.visibility = if (isEditing) View.VISIBLE else View.GONE
        binding.btnStartNodePicker.setOnClickListener { startNodePicker() }
        if (!isEditing) setUpNewItem()
        binding.btnSave.setOnClickListener { save() }
        binding.btnDelete.setOnClickListener { delete() }
    }

    private fun setUpNewItem() {
        binding.textTitle.setText(R.string.ui_hider_new_item)
        binding.easyMode.isVisible = true
        binding.switchEasyMode.setOnCheckedChangeListener { _, isEasy ->
            TransitionManager.beginDelayedTransition(binding.content)
            binding.btnPick.isVisible = isEasy
            binding.scriptFields.isVisible = !isEasy
        }
        binding.btnPick.setOnClickListener { isPicking = startPickingElement(requireContext()) }
    }

    override fun onStart() {
        super.onStart()
        // Back here, the user is done picking, and the list shows what they picked.
        if (isPicking) requireActivity().finish()
    }

    private fun startNodePicker() {
        val context = requireContext()
        if (!PermissionUtils.isAccessibilityServiceEnabled(context, AppBlockerService::class.java)) {
            PermissionDisclosure.ACCESSIBILITY.show(context) { SystemPermission.ACCESSIBILITY.open(context) }
            return
        }
        if (!PermissionUtils.hasOverlayPermission(context)) {
            PermissionDisclosure.OVERLAY.show(context) { SystemPermission.OVERLAY.open(context) }
            return
        }
        NodePickerService.start(context)
        Toast.makeText(context, R.string.node_picker_started_hint, Toast.LENGTH_LONG).show()
    }

    private fun save() {
        val id = scriptId ?: viewModel.newScriptId()
        val packageName = binding.editPackage.text?.toString()?.trim().orEmpty()
        val source = binding.editSource.text?.toString().orEmpty()
        val label = binding.editLabel.text?.toString()?.trim().orEmpty()

        if (packageName.isEmpty()) {
            Toast.makeText(requireContext(), R.string.uihider_enter_package, Toast.LENGTH_SHORT).show()
            return
        }

        val error = viewModel.validate(source)
        if (error != null) {
            binding.textOutput.text = error
            binding.textOutput.visibility = View.VISIBLE
            return
        }

        val script = UiHiderScript(
            id = id,
            packageName = packageName,
            label = label.ifEmpty { packageName.substringAfterLast('.') },
            source = source,
            notes = binding.editNotes.text?.toString()?.trim().orEmpty()
        )
        applyAndClose { config ->
            val scripts = if (config.scripts.any { it.id == id }) {
                config.scripts.map { if (it.id == id) script else it }
            } else {
                config.scripts + script
            }
            config.copy(scripts = scripts)
        }
    }

    private fun delete() {
        val id = scriptId ?: return
        applyAndClose { config -> config.copy(scripts = config.scripts.filterNot { it.id == id }) }
    }

    /** Blocks in App Pause use the scripts, so loosening one has to pass the hurdles of the blocks that do. */
    private fun applyAndClose(transform: (UiHiderConfig) -> UiHiderConfig) {
        viewLifecycleOwner.lifecycleScope.launch {
            val live = viewModel.liveSettings()
            val groups = RestrictionComparator.groupsLoosenedByScripts(live, transform(live.uiHiderConfig))
            groupHurdles.pass(live, groups) { passwords ->
                // Finish only after the write lands; finishing earlier cancels the scope and with it the save.
                _binding?.btnSave?.isEnabled = false
                _binding?.btnDelete?.isEnabled = false
                lifecycleScope.launch {
                    viewModel.update(passwords, transform)
                    requireActivity().finish()
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "ui_hider_editor"
        const val EXTRA_SCRIPT_ID = "scriptId"
        const val EXTRA_PACKAGE_NAME = "packageName"
        const val EXTRA_LABEL = "label"
        const val EXTRA_SOURCE = "source"
        const val EXTRA_NOTES = "notes"
    }
}
