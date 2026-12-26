/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.recyclebin

import android.os.AsyncTask
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.RecycleBinFragmentBinding
import me.zhanghai.android.files.file.asFileSize
import me.zhanghai.android.files.ui.OverlayToolbarActionMode
import me.zhanghai.android.files.ui.ScrollingViewOnApplyWindowInsetsListener
import me.zhanghai.android.files.ui.ToolbarActionMode
import me.zhanghai.android.files.util.fadeToVisibilityUnsafe
import me.zhanghai.android.files.util.getQuantityString
import me.zhanghai.android.files.util.showToast
import java.io.IOException

class RecycleBinFragment : Fragment(), RecycleBinAdapter.Listener {
    private lateinit var binding: RecycleBinFragmentBinding

    private lateinit var adapter: RecycleBinAdapter
    private lateinit var overlayActionMode: ToolbarActionMode
    private var selectAllMenuItem: MenuItem? = null
    private var emptyMenuItem: MenuItem? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setHasOptionsMenu(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        RecycleBinFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        overlayActionMode = OverlayToolbarActionMode(binding.overlayToolbar, binding.toolbar)
        activity.onBackPressedDispatcher.addCallback(
            viewLifecycleOwner, overlayActionMode.onBackPressedCallback
        )
        binding.recyclerView.layoutManager = LinearLayoutManager(
            activity, RecyclerView.VERTICAL, false
        )
        adapter = RecycleBinAdapter(this)
        binding.recyclerView.adapter = adapter
        binding.recyclerView.setOnApplyWindowInsetsListener(
            ScrollingViewOnApplyWindowInsetsListener(binding.recyclerView)
        )

        RecycleBinLiveData.observe(viewLifecycleOwner) { onRecycleBinItemsChanged(it) }
    }

    override fun onResume() {
        super.onResume()

        RecycleBinLiveData.refreshAsync()
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        inflater.inflate(R.menu.recycle_bin, menu)
        val hasItems = adapter.itemCount > 0
        selectAllMenuItem = menu.findItem(R.id.action_select_all).apply {
            isEnabled = hasItems
        }
        emptyMenuItem = menu.findItem(R.id.action_empty_recycle_bin).apply {
            isEnabled = hasItems
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_select_all -> {
                adapter.selectAll()
                true
            }
            R.id.action_empty_recycle_bin -> {
                confirmEmptyRecycleBin()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun onRecycleBinItemsChanged(items: List<RecycleBinItem>) {
        binding.emptyView.fadeToVisibilityUnsafe(items.isEmpty())
        adapter.replaceItems(items)
        val hasItems = items.isNotEmpty()
        selectAllMenuItem?.isEnabled = hasItems
        emptyMenuItem?.isEnabled = hasItems
    }

    override fun onSelectionChanged(selectedCount: Int) {
        if (selectedCount == 0) {
            if (overlayActionMode.isActive) {
                overlayActionMode.finish()
            }
            return
        }
        if (!overlayActionMode.isActive) {
            overlayActionMode.start(object : ToolbarActionMode.Callback {
                override fun onToolbarActionModeStarted(toolbarActionMode: ToolbarActionMode) {
                    toolbarActionMode.setMenuResource(R.menu.recycle_bin_select)
                }

                override fun onToolbarActionModeMenuItemClicked(
                    toolbarActionMode: ToolbarActionMode,
                    item: MenuItem
                ): Boolean =
                    when (item.itemId) {
                        R.id.action_restore -> {
                            confirmRestoreItems(adapter.getSelectedItems())
                            true
                        }
                        R.id.action_delete -> {
                            confirmDeleteItems(adapter.getSelectedItems())
                            true
                        }
                        R.id.action_select_all -> {
                            adapter.selectAll()
                            true
                        }
                        else -> false
                    }

                override fun onToolbarActionModeFinished(toolbarActionMode: ToolbarActionMode) {
                    adapter.clearSelection()
                }
            })
        }
        overlayActionMode.title = getString(R.string.file_list_select_title_format, selectedCount)
    }

    override fun showItemActions(item: RecycleBinItem) {
        val context = requireContext()
        val retentionDays = RecycleBin.getRetentionDays()
        val remainingDays = RecycleBinRetention.remainingDays(item.deletedAtMillis, retentionDays)
        val expiryText = when {
            remainingDays < 0 -> getString(R.string.recycle_bin_never_expires)
            remainingDays == 0 -> getString(R.string.recycle_bin_expires_today)
            else -> getQuantityString(
                R.plurals.recycle_bin_expires_in_days_format, remainingDays, remainingDays
            )
        }
        val sizeText = item.size.asFileSize().formatHumanReadable(context)
        val message = getString(
            R.string.recycle_bin_item_details_format, item.originalPath, sizeText, expiryText
        )
        MaterialAlertDialogBuilder(context)
            .setTitle(item.name)
            .setMessage(message)
            .setPositiveButton(R.string.recycle_bin_restore_action) { _, _ ->
                restoreItems(listOf(item))
            }
            .setNeutralButton(R.string.recycle_bin_delete_permanently_action) { _, _ ->
                confirmDeleteItem(item)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun confirmRestoreItem(item: RecycleBinItem) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(
                getString(
                    R.string.recycle_bin_restore_confirm_message_format, item.name,
                    item.originalPath
                )
            )
            .setPositiveButton(R.string.recycle_bin_restore_action) { _, _ ->
                restoreItems(listOf(item))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmRestoreItems(items: List<RecycleBinItem>) {
        if (items.isEmpty()) {
            return
        }
        if (items.size == 1) {
            confirmRestoreItem(items.single())
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(
                getQuantityString(
                    R.plurals.recycle_bin_restore_multiple_confirm_message_format, items.size,
                    items.size
                )
            )
            .setPositiveButton(R.string.recycle_bin_restore_action) { _, _ ->
                restoreItems(items)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun restoreItems(items: List<RecycleBinItem>) {
        val context = requireContext().applicationContext
        AsyncTask.THREAD_POOL_EXECUTOR.execute {
            try {
                val restoredCount = RecycleBin.restoreAll(items)
                binding.root.post {
                    if (isAdded) {
                        adapter.clearSelection()
                        val message = if (restoredCount == 1) {
                            getString(
                                R.string.recycle_bin_restored_message_format, items.single().name
                            )
                        } else {
                            getQuantityString(
                                R.plurals.recycle_bin_restored_multiple_message_format,
                                restoredCount, restoredCount
                            )
                        }
                        showToast(message)
                    }
                }
            } catch (e: IOException) {
                e.printStackTrace()
                binding.root.post {
                    if (isAdded) {
                        val firstName = items.firstOrNull()?.name.orEmpty()
                        showToast(
                            context.getString(
                                R.string.recycle_bin_restore_error_format, firstName, e.toString()
                            )
                        )
                    }
                }
            }
        }
    }

    override fun confirmDeleteItem(item: RecycleBinItem) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(
                getString(R.string.recycle_bin_delete_permanently_confirm_message_format, item.name)
            )
            .setPositiveButton(R.string.recycle_bin_delete_permanently_action) { _, _ ->
                deleteItemsPermanently(listOf(item))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteItems(items: List<RecycleBinItem>) {
        if (items.isEmpty()) {
            return
        }
        if (items.size == 1) {
            confirmDeleteItem(items.single())
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(
                getQuantityString(
                    R.plurals.recycle_bin_delete_permanently_multiple_confirm_message_format,
                    items.size, items.size
                )
            )
            .setPositiveButton(R.string.recycle_bin_delete_permanently_action) { _, _ ->
                deleteItemsPermanently(items)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun deleteItemsPermanently(items: List<RecycleBinItem>) {
        val context = requireContext().applicationContext
        AsyncTask.THREAD_POOL_EXECUTOR.execute {
            try {
                val deletedCount = RecycleBin.deleteAllPermanently(items)
                binding.root.post {
                    if (isAdded) {
                        adapter.clearSelection()
                        if (deletedCount > 1) {
                            showToast(
                                getQuantityString(
                                    R.plurals.recycle_bin_deleted_multiple_message_format,
                                    deletedCount, deletedCount
                                )
                            )
                        }
                    }
                }
            } catch (e: IOException) {
                e.printStackTrace()
                binding.root.post {
                    if (isAdded) {
                        val firstName = items.firstOrNull()?.name.orEmpty()
                        showToast(
                            context.getString(
                                R.string.recycle_bin_delete_error_format, firstName, e.toString()
                            )
                        )
                    }
                }
            }
        }
    }

    private fun confirmEmptyRecycleBin() {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.recycle_bin_empty_confirm_message)
            .setPositiveButton(android.R.string.ok) { _, _ -> emptyRecycleBin() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun emptyRecycleBin() {
        AsyncTask.THREAD_POOL_EXECUTOR.execute {
            try {
                RecycleBin.empty()
                binding.root.post {
                    if (isAdded) {
                        adapter.clearSelection()
                        showToast(R.string.recycle_bin_emptied_message)
                    }
                }
            } catch (e: IOException) {
                e.printStackTrace()
                binding.root.post {
                    if (isAdded) {
                        showToast(e.toString())
                    }
                }
            }
        }
    }
}
