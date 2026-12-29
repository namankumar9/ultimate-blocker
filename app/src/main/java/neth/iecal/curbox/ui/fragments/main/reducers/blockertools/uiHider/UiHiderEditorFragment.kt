package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UiHiderConfig
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.databinding.FragmentUiHiderEditorBinding
import neth.iecal.curbox.hardcoded.isPresetUiHiderScript
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.GroupHurdles
import neth.iecal.curbox.utils.RestrictionComparator

class UiHiderEditorFragment : Fragment() {

    private var _binding: FragmentUiHiderEditorBinding? = null
    private val binding get() = _binding!!

    private val viewModel: UiHiderViewModel by activityViewModels()
    private val groupHurdles = GroupHurdles(this)

    private var scriptId: String? = null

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
        }

        if (isPreset) {
            binding.editPackage.isEnabled = false
            binding.editLabel.isEnabled = false
            binding.editSource.isEnabled = false
            binding.textPresetNote.visibility = View.VISIBLE
            binding.btnSave.visibility = View.GONE
            binding.btnDelete.visibility = View.GONE
            return
        }

        binding.btnDelete.visibility = if (isEditing) View.VISIBLE else View.GONE
        binding.btnSave.setOnClickListener { save() }
        binding.btnDelete.setOnClickListener { delete() }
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
            source = source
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
    }
}
