package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.Settings
import neth.iecal.curbox.data.models.uiHiderFolderNames
import neth.iecal.curbox.data.models.withFolderRenamed
import neth.iecal.curbox.data.models.withItemInFolder
import neth.iecal.curbox.databinding.DialogFolderNameBinding
import neth.iecal.curbox.utils.DataStoreManager

/** Lets the user put scripts and picked parts in folders, which UI Hider 1 and 2 share. */
class UiHiderFolderDialogs(private val fragment: Fragment) {

    private val dataStoreManager by lazy { DataStoreManager(fragment.requireContext().applicationContext) }

    fun moveItem(itemId: String) {
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val settings = dataStoreManager.settings.first()
            val current = settings.uiHiderFolders[itemId]
            val names = settings.uiHiderFolderNames - setOfNotNull(current)
            val choices = names.map { name -> name to { save { it.withItemInFolder(itemId, name) } } } +
                (fragment.getString(R.string.ui_hider_folder_new) to {
                    askName(R.string.ui_hider_folder_new, "") { name -> save { it.withItemInFolder(itemId, name) } }
                }) +
                listOfNotNull(current?.let {
                    fragment.getString(R.string.ui_hider_folder_take_out, it) to
                        { save { settings -> settings.withItemInFolder(itemId, "") } }
                })
            choose(fragment.getString(R.string.ui_hider_folder_move), choices)
        }
    }

    fun editFolder(name: String) = choose(
        name,
        listOf(
            fragment.getString(R.string.ui_hider_folder_rename) to {
                askName(R.string.ui_hider_folder_rename, name) { new -> save { it.withFolderRenamed(name, new) } }
            },
            fragment.getString(R.string.ui_hider_folder_remove) to { confirmRemove(name) }
        )
    )

    private fun confirmRemove(name: String) {
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(R.string.ui_hider_folder_remove)
            .setMessage(R.string.ui_hider_folder_remove_message)
            .setPositiveButton(R.string.ui_hider_folder_remove) { _, _ -> save { it.withFolderRenamed(name, "") } }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun choose(title: String, choices: List<Pair<String, () -> Unit>>) {
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(title)
            .setItems(choices.map { it.first }.toTypedArray()) { _, which -> choices[which].second() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun askName(title: Int, name: String, onName: (String) -> Unit) {
        val dialog = DialogFolderNameBinding.inflate(fragment.layoutInflater)
        dialog.inputName.setText(name)
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(title)
            .setView(dialog.root)
            .setPositiveButton(R.string.save) { _, _ ->
                dialog.inputName.text?.toString()?.takeIf { it.isNotBlank() }?.let(onName)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun save(transform: (Settings) -> Settings) {
        fragment.lifecycleScope.launch {
            dataStoreManager.updateUiHiderFolders { transform(it).uiHiderFolders }
        }
    }
}
