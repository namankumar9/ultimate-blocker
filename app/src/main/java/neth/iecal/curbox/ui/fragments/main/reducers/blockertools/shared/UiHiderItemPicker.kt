package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import neth.iecal.curbox.data.models.UiHiderFolder
import neth.iecal.curbox.databinding.ItemUiHiderFolderBinding
import neth.iecal.curbox.databinding.ItemUiHiderPickBinding

/**
 * Ticks scripts or parts for a block, under the same headings as their own list. Ticking a heading
 * ticks what is in it now. The block keeps only the items, so later changes to a folder never
 * change what it blocks.
 */
class UiHiderItemPicker(
    private val folders: List<UiHiderFolder<Choice>>,
    pickedIds: Collection<String>
) : ListAdapter<UiHiderItemPicker.Row, RecyclerView.ViewHolder>(DiffCallback) {

    data class Choice(val id: String, val packageName: String, val label: String)

    sealed class Row {
        data class Heading(val folder: UiHiderFolder<Choice>, val isOpen: Boolean, val pickedCount: Int) : Row()
        data class Entry(val choice: Choice, val isPicked: Boolean) : Row()
    }

    class HeadingHolder(val binding: ItemUiHiderFolderBinding) : RecyclerView.ViewHolder(binding.root)
    class EntryHolder(val binding: ItemUiHiderPickBinding) : RecyclerView.ViewHolder(binding.root)

    private val shownIds = folders.flatMap { it.items }.map { it.id }
    private val picked = pickedIds.toMutableSet()
    private val openKeys = folders
        .filter { folder -> folders.size == 1 || folder.items.any { it.id in picked } }
        .mapTo(HashSet()) { it.key }

    init {
        showRows()
    }

    /** [before] with this picker's ticks. Keeps ids it did not show, such as deleted items. */
    fun applyTo(before: List<String>): List<String> =
        before - shownIds.toSet() + shownIds.filter { it in picked }

    private fun showRows() = submitList(folders.flatMap { folder ->
        val isOpen = folder.key in openKeys
        listOf(Row.Heading(folder, isOpen, folder.items.count { it.id in picked })) +
            if (isOpen) folder.items.map { Row.Entry(it, it.id in picked) } else emptyList()
    })

    override fun getItemViewType(position: Int) = if (getItem(position) is Row.Heading) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) HeadingHolder(ItemUiHiderFolderBinding.inflate(inflater, parent, false))
        else EntryHolder(ItemUiHiderPickBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is Row.Heading -> (holder as HeadingHolder).binding.run {
                val folder = row.folder
                bindHeading(folder, row.isOpen)
                checkFolder.isVisible = true
                checkFolder.contentDescription = folder.name
                checkFolder.checkedState = when (row.pickedCount) {
                    0 -> MaterialCheckBox.STATE_UNCHECKED
                    folder.items.size -> MaterialCheckBox.STATE_CHECKED
                    else -> MaterialCheckBox.STATE_INDETERMINATE
                }
                checkFolder.setOnClickListener {
                    val ids = folder.items.map { it.id }
                    if (picked.containsAll(ids)) picked.removeAll(ids.toSet()) else picked.addAll(ids)
                    showRows()
                }
                root.setOnClickListener {
                    if (!openKeys.remove(folder.key)) openKeys.add(folder.key)
                    showRows()
                }
            }
            is Row.Entry -> (holder as EntryHolder).binding.checkItem.run {
                text = row.choice.label
                isChecked = row.isPicked
                setOnClickListener {
                    if (!picked.remove(row.choice.id)) picked.add(row.choice.id)
                    showRows()
                }
            }
        }
    }

    private companion object {
        val DiffCallback = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row) = when {
                oldItem is Row.Heading && newItem is Row.Heading -> oldItem.folder.key == newItem.folder.key
                oldItem is Row.Entry && newItem is Row.Entry -> oldItem.choice.id == newItem.choice.id
                else -> false
            }

            override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem == newItem

            // Rebinds the row in place, so the tick does not flicker.
            override fun getChangePayload(oldItem: Row, newItem: Row): Any = Unit
        }
    }
}
