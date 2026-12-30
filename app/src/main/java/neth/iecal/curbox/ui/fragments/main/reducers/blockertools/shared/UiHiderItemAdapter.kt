package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.shared

import android.content.Context
import android.content.pm.PackageManager
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UiHiderFolder
import neth.iecal.curbox.data.models.groupIntoFolders
import neth.iecal.curbox.databinding.ItemUiHiderBinding
import neth.iecal.curbox.databinding.ItemUiHiderFolderBinding

/** A script or a picked part, with the names of the blocks and focus groups that use it. */
data class UiHiderItem(
    val id: String,
    val packageName: String,
    val title: String,
    val subtitle: String,
    val isScript: Boolean,
    val usedIn: List<String>
)

/** The UI Hider list, under folders and apps that open and close. */
class UiHiderItemAdapter(
    context: Context,
    private val onClick: (UiHiderItem) -> Unit,
    private val onLongClick: (UiHiderItem) -> Unit,
    private val onFolderLongClick: (String) -> Unit
) : ListAdapter<UiHiderItemAdapter.Row, RecyclerView.ViewHolder>(DiffCallback) {

    sealed class Row {
        data class Heading(val folder: UiHiderFolder<UiHiderItem>, val isOpen: Boolean) : Row()
        data class Entry(val item: UiHiderItem) : Row()
    }

    class HeadingHolder(val binding: ItemUiHiderFolderBinding) : RecyclerView.ViewHolder(binding.root)
    class EntryHolder(val binding: ItemUiHiderBinding) : RecyclerView.ViewHolder(binding.root)

    private val prefs = context.getSharedPreferences("AppPreferences", Context.MODE_PRIVATE)
    private var folders: List<UiHiderFolder<UiHiderItem>> = emptyList()

    fun submit(context: Context, items: List<UiHiderItem>, folderOfItem: Map<String, String>) {
        folders = groupIntoFolders(items, folderOfItem, { it.id }, { it.packageName }, context::appLabel)
        showRows()
    }

    private fun closedKeys(): Set<String> = prefs.getStringSet(CLOSED_FOLDERS, null).orEmpty()

    private fun showRows() {
        val closed = closedKeys()
        submitList(folders.flatMap { folder ->
            val isOpen = folder.key !in closed
            listOf(Row.Heading(folder, isOpen)) + if (isOpen) folder.items.map(Row::Entry) else emptyList()
        })
    }

    private fun toggle(key: String) {
        val closed = closedKeys()
        prefs.edit().putStringSet(CLOSED_FOLDERS, if (key in closed) closed - key else closed + key).apply()
        showRows()
    }

    override fun getItemViewType(position: Int) = if (getItem(position) is Row.Heading) 0 else 1

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == 0) HeadingHolder(ItemUiHiderFolderBinding.inflate(inflater, parent, false))
        else EntryHolder(ItemUiHiderBinding.inflate(inflater, parent, false))
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is Row.Heading -> (holder as HeadingHolder).binding.run {
                bindHeading(row.folder, row.isOpen)
                root.setOnClickListener { toggle(row.folder.key) }
                if (row.folder.isUserMade) root.setOnLongClickListener {
                    onFolderLongClick(row.folder.name)
                    true
                } else {
                    root.setOnLongClickListener(null)
                    root.isLongClickable = false
                }
            }
            is Row.Entry -> (holder as EntryHolder).binding.run {
                val context = root.context
                textTitle.text = row.item.title
                textSubtitle.text = row.item.subtitle
                textBlocks.text =
                    if (row.item.usedIn.isEmpty()) context.getString(R.string.element_blocker_not_used)
                    else context.getString(R.string.element_blocker_used_in, row.item.usedIn.joinToString(", "))
                root.setOnClickListener { onClick(row.item) }
                root.setOnLongClickListener {
                    onLongClick(row.item)
                    true
                }
            }
        }
    }

    private companion object {
        const val CLOSED_FOLDERS = "closedUiHiderFolders"

        val DiffCallback = object : DiffUtil.ItemCallback<Row>() {
            override fun areItemsTheSame(oldItem: Row, newItem: Row) = when {
                oldItem is Row.Heading && newItem is Row.Heading -> oldItem.folder.key == newItem.folder.key
                oldItem is Row.Entry && newItem is Row.Entry -> oldItem.item.id == newItem.item.id
                else -> false
            }

            override fun areContentsTheSame(oldItem: Row, newItem: Row) = oldItem == newItem
        }
    }
}

internal fun ItemUiHiderFolderBinding.bindHeading(folder: UiHiderFolder<*>, isOpen: Boolean) {
    val context = root.context
    textFolder.text = context.getString(R.string.ui_hider_folder_heading, folder.name, folder.items.size)
    iconFolder.isVisible = folder.isUserMade
    iconOpen.rotation = if (isOpen) 180f else 0f
    iconOpen.contentDescription =
        context.getString(if (isOpen) R.string.ui_hider_folder_close else R.string.ui_hider_folder_open)
}

internal fun Context.appLabel(packageName: String): String = try {
    packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)).toString() }
} catch (_: PackageManager.NameNotFoundException) {
    packageName
}
