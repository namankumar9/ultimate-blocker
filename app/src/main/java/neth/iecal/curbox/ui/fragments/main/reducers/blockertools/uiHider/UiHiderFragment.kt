package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import neth.iecal.curbox.utils.ViewUtils
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.GatedSettingsField
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.databinding.FragmentUiHiderBinding
import neth.iecal.curbox.hardcoded.allScripts
import neth.iecal.curbox.ui.activity.FragmentActivity
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.elementBlocker.BlockedElementEditor
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.elementBlocker.closeElementPicker
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.UiHiderFolderDialogs
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.UiHiderItemAdapter

/**
 * The parts of apps the user picked and their scripts. They are only made, edited, and deleted
 * here. Blocks in App Pause and focus groups decide when they work.
 */
class UiHiderFragment : Fragment() {

    private var _binding: FragmentUiHiderBinding? = null
    private val binding get() = _binding!!

    private val viewModel: UiHiderViewModel by activityViewModels()

    private val folderDialogs = UiHiderFolderDialogs(this)
    private val elementEditor = BlockedElementEditor(this)

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        _binding = FragmentUiHiderBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.rvItems.layoutManager = LinearLayoutManager(requireContext())
        val adapter = UiHiderItemAdapter(
            requireContext(),
            { if (it.isScript) openEditor(it.id) else elementEditor.open(it.id) },
            { folderDialogs.moveItem(it.id) },
            folderDialogs::editFolder
        )
        binding.rvItems.adapter = adapter

        binding.btnAdd.setOnClickListener { openEditor(null) }

        binding.btnHelp.setOnClickListener {
            ViewUtils.showHelpPopup(it, getString(R.string.help_ui_hider), "https://curbox.app/docs/reducers/hide-ui-elements/")
        }

        binding.waitingParts.bindTo(viewLifecycleOwner, GatedSettingsField.BLOCKED_ELEMENTS)
        binding.waitingScripts.bindTo(viewLifecycleOwner, GatedSettingsField.UI_HIDER)
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.items.collectLatest { (items, folders) ->
                adapter.submit(requireContext(), items, folders)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        closeElementPicker(requireContext())
    }

    private fun openEditor(scriptId: String?) {
        viewLifecycleOwner.lifecycleScope.launch {
            showEditor(viewModel.liveSettings().uiHiderConfig.allScripts().find { it.id == scriptId })
        }
    }

    private fun showEditor(script: UiHiderScript?) {
        val intent = Intent(requireContext(), FragmentActivity::class.java).apply {
            putExtra("fragment", UiHiderEditorFragment.FRAGMENT_ID)
            if (script != null) {
                putExtra(UiHiderEditorFragment.EXTRA_SCRIPT_ID, script.id)
                putExtra(UiHiderEditorFragment.EXTRA_PACKAGE_NAME, script.packageName)
                putExtra(UiHiderEditorFragment.EXTRA_LABEL, script.label)
                putExtra(UiHiderEditorFragment.EXTRA_SOURCE, script.source)
                putExtra(UiHiderEditorFragment.EXTRA_NOTES, script.notes)
            }
        }
        startActivity(intent)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val FRAGMENT_ID = "ui_hider"
    }
}
