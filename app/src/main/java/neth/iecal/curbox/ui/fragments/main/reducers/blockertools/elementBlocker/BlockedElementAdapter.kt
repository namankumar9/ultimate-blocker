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
    private val onClick: (BlockedElement) -> Unit,
    private val onToggle: (BlockedElement, Boolean) -> Unit
) : ListAdapter<BlockedElement, BlockedElementAdapter.ViewHolder>(DiffCallback) {

    class ViewHolder(val binding: ItemBlockedElementBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        ViewHolder(ItemBlockedElementBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val element = getItem(position)
        val context = holder.itemView.context
        holder.binding.run {
            textName.text = element.name.ifEmpty { context.getString(R.string.element_picker_unnamed) }
            textApp.text = appName(context, element.packageName)
            switchEnabled.isChecked = element.isEnabled
            switchEnabled.setOnClickListener {
                val isChecked = switchEnabled.isChecked
                // Shows what works right now, so it only moves once the change is live.
                switchEnabled.isChecked = element.isEnabled
                onToggle(element, isChecked)
            }
            root.setOnClickListener { onClick(element) }
        }
    }

    private fun appName(context: Context, packageName: String): String = try {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(packageName, 0)).toString() }
    } catch (_: PackageManager.NameNotFoundException) {
        packageName
    }

    companion object DiffCallback : DiffUtil.ItemCallback<BlockedElement>() {
        override fun areItemsTheSame(oldItem: BlockedElement, newItem: BlockedElement) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: BlockedElement, newItem: BlockedElement) = oldItem == newItem
    }
}
