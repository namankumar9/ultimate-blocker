package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.elementBlocker

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import neth.iecal.curbox.R
import neth.iecal.curbox.blockers.elementblocker.ElementPicker
import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.databinding.DialogBlockedElementBinding
import neth.iecal.curbox.services.AppBlockerService
import neth.iecal.curbox.ui.PermissionDisclosure
import neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared.GroupHurdles
import neth.iecal.curbox.utils.DataStoreManager
import neth.iecal.curbox.utils.PermissionUtils
import neth.iecal.curbox.utils.RestrictionComparator
import neth.iecal.curbox.utils.SystemPermission

/**
 * Renames and deletes a part of an app the user picked. Blocks in App Pause use the parts, so
 * loosening one has to pass the hurdles of the blocks that do.
 */
class BlockedElementEditor(private val fragment: Fragment) {

    private val dataStoreManager by lazy { DataStoreManager(fragment.requireContext().applicationContext) }
    private val groupHurdles = GroupHurdles(fragment)

    fun open(elementId: String) {
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            dataStoreManager.settings.first().blockedElements.find { it.id == elementId }?.let(::show)
        }
    }

    private fun show(element: BlockedElement) {
        val editor = DialogBlockedElementBinding.inflate(fragment.layoutInflater)
        editor.inputName.setText(element.name)
        editor.switchGreyOut.isChecked = element.isGreyedOut
        editor.inputNotes.setText(element.notes)
        MaterialAlertDialogBuilder(fragment.requireContext())
            .setTitle(element.name.ifEmpty { fragment.getString(R.string.element_picker_unnamed) })
            .setView(editor.root)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = editor.inputName.text?.toString().orEmpty().trim()
                val isGreyedOut = editor.switchGreyOut.isChecked
                val notes = editor.inputNotes.text?.toString().orEmpty().trim()
                edit(element) { it.copy(name = name, isGreyedOut = isGreyedOut, notes = notes) }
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
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val live = dataStoreManager.settings.first()
            val groups = RestrictionComparator.groupsLoosenedByElements(live, transform(live.blockedElements))
            groupHurdles.pass(live, groups) { passwords ->
                fragment.lifecycleScope.launch { dataStoreManager.updateBlockedElements(passwords, transform) }
            }
        }
    }
}

/** Shows the floating Pick button over the home screen. False when accessibility has to be turned on first. */
fun startPickingElement(context: Context): Boolean {
    if (!PermissionUtils.isAccessibilityServiceEnabled(context, AppBlockerService::class.java)) {
        PermissionDisclosure.ACCESSIBILITY.show(context) { SystemPermission.ACCESSIBILITY.open(context) }
        return false
    }
    context.sendBroadcast(Intent(ElementPicker.ACTION_OPEN).setPackage(context.packageName))
    Toast.makeText(context, R.string.element_blocker_started, Toast.LENGTH_LONG).show()
    context.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
    return true
}

/** Closes the floating Pick button, which would cover Curbox's own screens. */
fun closeElementPicker(context: Context) {
    context.sendBroadcast(Intent(ElementPicker.ACTION_CLOSE).setPackage(context.packageName))
}
