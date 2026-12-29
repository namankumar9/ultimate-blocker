package neth.iecal.curbox.ui.fragments.main.reducers.blockertools.uiHider

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import neth.iecal.curbox.R
import neth.iecal.curbox.data.models.UiHiderScript
import neth.iecal.curbox.databinding.ItemUiHiderScriptBinding

class UiHiderScriptAdapter(
    private val onClick: (UiHiderScript) -> Unit
) : ListAdapter<UiHiderScriptAdapter.Item, UiHiderScriptAdapter.ViewHolder>(DiffCallback) {

    /** A script and the names of the blocks and focus groups that use it. */
    data class Item(val script: UiHiderScript, val usedIn: List<String>)

    inner class ViewHolder(val binding: ItemUiHiderScriptBinding) :
        RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemUiHiderScriptBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val (script, usedIn) = getItem(position)
        val context = holder.itemView.context
        holder.binding.run {
            tvScriptTitle.text = script.label.ifBlank {
                script.packageName.substringAfterLast('.')
            }
            tvScriptSubtitle.text = script.packageName
            tvScriptBlocks.text = if (usedIn.isEmpty()) context.getString(R.string.element_blocker_not_used)
            else context.getString(R.string.element_blocker_used_in, usedIn.joinToString(", "))
            root.setOnClickListener { onClick(script) }
        }
    }

    companion object DiffCallback : DiffUtil.ItemCallback<Item>() {
        override fun areItemsTheSame(oldItem: Item, newItem: Item) = oldItem.script.id == newItem.script.id
        override fun areContentsTheSame(oldItem: Item, newItem: Item) = oldItem == newItem
    }
}
