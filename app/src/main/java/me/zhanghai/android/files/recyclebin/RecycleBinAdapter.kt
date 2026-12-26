/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.recyclebin

import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.RecycleBinItemBinding
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.ui.SimpleAdapter
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.getQuantityString
import me.zhanghai.android.files.util.layoutInflater

class RecycleBinAdapter(
    private val listener: Listener
) : SimpleAdapter<RecycleBinItem, RecycleBinAdapter.ViewHolder>() {
    private val selectedIds = mutableSetOf<String>()

    val selectedCount: Int
        get() = selectedIds.size

    val isSelectionMode: Boolean
        get() = selectedIds.isNotEmpty()

    override val hasStableIds: Boolean
        get() = true

    override fun getItemId(position: Int): Long = getItem(position).id.hashCode().toLong()

    fun replaceItems(list: List<RecycleBinItem>) {
        super.replace(list)
        val validIds = list.mapTo(mutableSetOf()) { it.id }
        if (selectedIds.retainAll(validIds)) {
            listener.onSelectionChanged(selectedIds.size)
        }
    }

    fun toggleSelection(item: RecycleBinItem) {
        if (!selectedIds.add(item.id)) {
            selectedIds.remove(item.id)
        }
        notifyDataSetChanged()
        listener.onSelectionChanged(selectedIds.size)
    }

    fun selectAll() {
        for (i in 0 until itemCount) {
            selectedIds.add(getItem(i).id)
        }
        notifyDataSetChanged()
        listener.onSelectionChanged(selectedIds.size)
    }

    fun clearSelection() {
        if (selectedIds.isEmpty()) {
            return
        }
        selectedIds.clear()
        notifyDataSetChanged()
        listener.onSelectionChanged(0)
    }

    fun getSelectedItems(): List<RecycleBinItem> {
        val result = mutableListOf<RecycleBinItem>()
        for (i in 0 until itemCount) {
            val item = getItem(i)
            if (selectedIds.contains(item.id)) {
                result.add(item)
            }
        }
        return result
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(
            RecycleBinItemBinding.inflate(parent.context.layoutInflater, parent, false)
        )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val binding = holder.binding
        val context = binding.root.context
        val isSelected = selectedIds.contains(item.id)
        val selectionMode = isSelectionMode
        binding.root.setBackgroundColor(
            context.getColorByAttr(
                if (isSelected) {
                    androidx.appcompat.R.attr.colorControlHighlight
                } else {
                    android.R.attr.colorBackground
                }
            )
        )
        binding.iconImage.setImageResource(
            if (item.isDirectory) {
                R.drawable.directory_icon_white_24dp
            } else {
                R.drawable.file_icon_white_24dp
            }
        )
        binding.checkIcon.isVisible = isSelected
        binding.nameText.text = item.name
        val retentionDays = RecycleBin.getRetentionDays()
        val remainingDays = RecycleBinRetention.remainingDays(item.deletedAtMillis, retentionDays)
        val expiryText = when {
            remainingDays < 0 -> context.getString(R.string.recycle_bin_never_expires)
            remainingDays == 0 -> context.getString(R.string.recycle_bin_expires_today)
            else -> context.getQuantityString(
                R.plurals.recycle_bin_expires_in_days_format, remainingDays, remainingDays
            )
        }
        val sizeText = item.size.asFileSize().formatHumanReadable(context)
        binding.descriptionText.text = context.getString(
            R.string.recycle_bin_subtitle_format, expiryText, sizeText, item.originalPath
        )
        binding.restoreButton.isVisible = !selectionMode
        binding.deleteButton.isVisible = !selectionMode
        binding.iconLayout.setOnClickListener { toggleSelection(item) }
        binding.root.setOnClickListener {
            if (isSelectionMode) {
                toggleSelection(item)
            } else {
                listener.showItemActions(item)
            }
        }
        binding.root.setOnLongClickListener {
            toggleSelection(item)
            true
        }
        binding.restoreButton.setOnClickListener { listener.confirmRestoreItem(item) }
        binding.deleteButton.setOnClickListener { listener.confirmDeleteItem(item) }
    }

    class ViewHolder(val binding: RecycleBinItemBinding) : RecyclerView.ViewHolder(binding.root)

    interface Listener {
        fun showItemActions(item: RecycleBinItem)
        fun confirmRestoreItem(item: RecycleBinItem)
        fun confirmDeleteItem(item: RecycleBinItem)
        fun onSelectionChanged(selectedCount: Int)
    }
}
