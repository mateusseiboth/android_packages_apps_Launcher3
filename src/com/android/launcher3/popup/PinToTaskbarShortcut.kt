/*
 * Copyright (C) 2025 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.launcher3.popup

import android.content.Context
import android.util.Log
import android.util.SparseArray
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.core.util.isEmpty
import androidx.core.util.size
import com.android.launcher3.DeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherAppState
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.R
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.IModelWriter
import com.android.launcher3.model.TransactionContext
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.popup.SystemShortcut.Factory
import com.android.launcher3.views.ActivityContext

/**
 * A single menu item shortcut to allow users to pin an item to the taskbar and unpin an item from
 * the taskbar.
 */
class PinToTaskbarShortcut<T>
@JvmOverloads
constructor(
    target: T,
    itemInfo: ItemInfo?,
    originalView: View,
    @get:VisibleForTesting val isPin: Boolean,
    private val maxPinnableItems: Int,
    private val pinnedInfoList: SparseArray<ItemInfo?>,
    private val onClickCallback: Runnable? = null,
) :
    SystemShortcut<T>(
        if (isPin) R.drawable.ic_pin else R.drawable.ic_unpin,
        if (isPin) R.string.add_to_taskbar else R.string.remove_from_taskbar,
        target,
        itemInfo,
        originalView,
    ) where T : Context?, T : ActivityContext? {

    override fun onClick(v: View?) {
        if (isPin && pinnedInfoList.size >= maxPinnableItems) {
            dismissTaskMenuView()
            showNoSpaceMessage(requireNotNull(mTarget))
            return
        }

        // Create a placeholder callbacks for the writer to notify other launcher model callbacks
        // after update.
        val callbacks: BgDataModel.Callbacks = object : BgDataModel.Callbacks {}

        val writer =
            LauncherAppState.getInstance(mOriginalView.context)
                .model
                .getWriter(true, requireNotNull(mTarget), callbacks)

        if (!isPin) {
            var infoToUnpin = mItemInfo
            // If the shortcut is not triggered from the taskbar, find the info in the taskbar to
            // unpin. Otherwise, directly unpin the info on the taskbar.
            if (mItemInfo.container != Favorites.CONTAINER_HOTSEAT) {
                val targetKey = mItemInfo.componentKey
                for (i in 0 until pinnedInfoList.size) {
                    val taskbarItem = pinnedInfoList.valueAt(i)
                    if (taskbarItem?.componentKey == targetKey) {
                        infoToUnpin = taskbarItem
                        break
                    }
                }
            }
            unpinItem(writer, infoToUnpin)
            onClickCleanUp(v)
            return
        }

        if (maxPinnableItems < 0) return

        val newInfo =
            when (mItemInfo) {
                is com.android.launcher3.model.data.AppInfo ->
                    mItemInfo.makeWorkspaceItem(mOriginalView.context)

                is WorkspaceItemInfo -> mItemInfo.clone().apply { id = ItemInfo.NO_ID }
                else -> return
            }

        // The rank is chosen inside the model's transaction, from the model's own items, and not
        // from the UI's copy of the taskbar: that copy can be older than a pin or a move that is
        // still on its way to the database, and two pins would end up with the same rank.
        val deviceProfile = requireNotNull(mTarget).deviceProfile
        val dataModel = LauncherAppState.getInstance(mOriginalView.context).model.dataModel
        pinItem(writer, dataModel, newInfo) { rank -> getCellCoordinates(deviceProfile, rank) }
        onClickCleanUp(v)
    }

    /**
     * Called in [onClick] after the item is pinned/unpinned and right before [onClick] returns to
     * reset the UI.
     */
    private fun onClickCleanUp(shortcutView: View?) {
        sendAccessibilityAnnouncement(shortcutView)
        dismissTaskMenuView()
        onClickCallback?.run()
    }

    private fun sendAccessibilityAnnouncement(shortcutView: View?) {
        if (
            shortcutView == null ||
                mTarget == null ||
                mTarget.getSystemService(AccessibilityManager::class.java)?.isEnabled != true
        ) {
            return
        }
        val announcementText =
            if (isPin) mTarget.getString(R.string.app_added_to_taskbar)
            else mTarget.getString(R.string.app_removed_from_taskbar)

        shortcutView.setContentDescription(announcementText)
        shortcutView.sendAccessibilityEventUnchecked(
            AccessibilityEvent().apply {
                eventType = AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
                contentChangeTypes = AccessibilityEvent.CONTENT_CHANGE_TYPE_CONTENT_DESCRIPTION
            }
        )
    }

    /* Functions that are non-companion to be easier to spy in tests. */

    /** This should be the same as how Hotseat calculates cellX and cellY from a rank. */
    private fun getCellCoordinates(dp: DeviceProfile, rank: Int): Pair<Int, Int> {
        val cellX = if (dp.isVerticalBarLayout) 0 else rank
        val cellY = if (dp.isVerticalBarLayout) (dp.hotseatProfile.numShownIcons - (rank + 1)) else 0

        return Pair(cellX, cellY)
    }

    /**
     * Adds [info] at the first rank after the last pinned app. When that rank is past the end, or
     * two pinned apps share a rank, the pinned apps are first moved to ranks 0..n-1. Runs on the
     * model's thread, in one transaction, so the ranks it reads are the saved ones.
     */
    @VisibleForTesting
    fun pinItem(
        writer: IModelWriter,
        dataModel: BgDataModel,
        info: WorkspaceItemInfo,
        cellsOf: (Int) -> Pair<Int, Int>,
    ) {
        val maxPinnable = maxPinnableItems
        writer.scheduleTransaction<Unit> { transaction ->
            val pinned =
                synchronized(dataModel) {
                    dataModel.itemsIdMap
                        .filter { it.container == Favorites.CONTAINER_HOTSEAT }
                        .sortedBy { it.screenId }
                }
            val key = info.componentKey
            if (key != null && pinned.any { it.componentKey == key }) return@scheduleTransaction
            if (pinned.size >= maxPinnable) {
                Log.e(TAG, "No valid space for $info to pin to Taskbar")
                return@scheduleTransaction
            }

            val hasSharedRank = pinned.zipWithNext().any { (a, b) -> a.screenId == b.screenId }
            val lastRank = pinned.lastOrNull()?.screenId ?: -1
            val rank =
                if (hasSharedRank || lastRank + 1 >= maxPinnable) {
                    compactPinned(transaction, pinned, cellsOf)
                    pinned.size
                } else {
                    lastRank + 1
                }

            val (cellX, cellY) = cellsOf(rank)
            info.container = Favorites.CONTAINER_HOTSEAT
            info.screenId = rank
            info.cellX = cellX
            info.cellY = cellY
            transaction.addItemToDatabase(info)
        }
    }

    private fun compactPinned(
        transaction: TransactionContext,
        pinned: List<ItemInfo>,
        cellsOf: (Int) -> Pair<Int, Int>,
    ) {
        for ((rank, item) in pinned.withIndex()) {
            val (cellX, cellY) = cellsOf(rank)
            if (item.screenId == rank && item.cellX == cellX && item.cellY == cellY) continue
            item.screenId = rank
            item.cellX = cellX
            item.cellY = cellY
            transaction.updateItemInDatabase(item)
        }
    }

    @VisibleForTesting
    fun unpinItem(writer: IModelWriter, info: ItemInfo) {
        writer.deleteItemFromDatabase(info, "item unpinned through long-press menu")
    }

    @VisibleForTesting
    fun showNoSpaceMessage(context: Context) {
        Toast.makeText(context, R.string.no_room_in_taskbar, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "PinToTaskbarShortcut"

        @JvmStatic
        fun getPinShortcutFactoryFromLauncher(
            maxPinnableItems: Int,
            supportsPinnedAppsOverflow: Boolean,
        ): Factory<Launcher> {
            return Factory { context, itemInfo, originalView ->
                val allPinnedItems = context.pinnedItems

                if (allPinnedItems == null) {
                    Log.e(TAG, "Can not load the valid list of pinned apps")
                    return@Factory null
                }

                // If the target ItemInfo is already pinned on taskbar. Show the unpin option
                // instead.
                var isPinnedInHotseat = false
                for (i in 0 until allPinnedItems.size) {
                    if (allPinnedItems.valueAt(i).getComponentKey() == itemInfo.componentKey) {
                        isPinnedInHotseat = true
                        break
                    }
                }

                if (isPinnedInHotseat) {
                    // As the item is already pinned, return a shortcut to UNPIN it.
                    return@Factory PinToTaskbarShortcut<Launcher>(
                        context,
                        itemInfo,
                        originalView,
                        false,
                        maxPinnableItems,
                        allPinnedItems,
                    )
                }

                if (supportsPinnedAppsOverflow || allPinnedItems.size < maxPinnableItems) {
                    return@Factory PinToTaskbarShortcut<Launcher>(
                        context,
                        itemInfo,
                        originalView,
                        true,
                        maxPinnableItems,
                        allPinnedItems,
                        context::onItemPinnedFromContextMenu,
                    )
                }

                return@Factory null
            }
        }
    }
}
