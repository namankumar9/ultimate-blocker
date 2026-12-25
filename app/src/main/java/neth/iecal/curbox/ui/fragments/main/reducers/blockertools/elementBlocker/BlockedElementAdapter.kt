package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.elementBlocker

import android.content.Context
import android.content.pm.PackageManager
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.BlockedElement
import neth.iecal.curbox.databinding.ItemBlockedElementBinding

class BlockedElementAdapter(
    private val onClick: (BlockedElement) -> Unit
) : ListAdapter<BlockedElementAdapter.Item, BlockedElementAdapter.ViewHolder>(DiffCallback) {

    /** A part and the names of the blocks that use it. */
    data class Item(val element: BlockedElement, val blockNames: List<String>)

    class ViewHolder(val binding: ItemBlockedElementBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        ViewHolder(ItemBlockedElementBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val (element, blockNames) = getItem(position)
        val context = holder.itemView.context
        holder.binding.run {
            textName.text = element.name.ifEmpty { context.getString(R.string.element_picker_unnamed) }
            textApp.text = context.appLabel(element.packageName)
            textBlocks.text = if (blockNames.isEmpty()) context.getString(R.string.element_blocker_not_used)
            else context.getString(R.string.element_blocker_used_in, blockNames.joinToString(", "))
            root.setOnClickListener { onClick(element) }
        }
    }

    companion object DiffCallback : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(oldItem: Item, newItem: Item) = oldItem.element.id == newItem.element.id
        override fun areContentsTheSame(oldItem: Item, newItem: Item) = oldItem == newItem
    }
}

internal fun Context.appLabel(packageName: String): String = try {
    packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)).toString() }
} catch (_: PackageManager.NameNotFoundException) {
    packageName
}
