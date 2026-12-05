/*
 * Copyright (C) 2026 The LineageOS Project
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

package com.android.launcher3.homescreenfiles

import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.util.Log
import android.view.View
import com.android.launcher3.EncryptionType
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherModel.ModelUpdateTask
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.nonRestorableItem
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_SHORTCUT
import com.android.launcher3.dragndrop.SystemDragItemInfo
import com.android.launcher3.model.AddToDesktopTask
import com.android.launcher3.model.AllAppsList
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.ModelTaskController
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.views.ActivityContext

/**
 * The Trash icon of a PC's desktop: the Files app's (PcFiles) "Trash" entry, an app of its own that
 * opens a Files window on the trash. It is put on the desktop once ([AddTrashToDesktopTask]), like a
 * computer's first desktop, and the person can take it off ("Remove from desktop") and send it back
 * from All Apps. Its menu has "Empty trash", which asks the Files app to do it (with the Files app's
 * confirmation), so every volume's trash is handled by the code that owns the trash layout.
 *
 * It is also a drop target: files dragged from the Files app go to the trash through the Files app's
 * TrashService, desktop files go through the desktop's own Move to trash, and an app icon of the
 * desktop is taken off it, like the Remove target does.
 */
object DesktopTrashIcon {
    /** Keep in sync with PcFiles' manifest (the "TrashActivity" alias) and its MainActivity extras. */
    @JvmField
    val COMPONENT = ComponentName("org.lineageos.pcfiles", "org.lineageos.pcfiles.TrashActivity")
    private const val EXTRA_EMPTY_TRASH = "org.lineageos.pcfiles.extra.EMPTY_TRASH"
    private const val TAG = "DesktopTrashIcon"

    /** Keep in sync with PcFiles' manifest: the service that moves the URIs of the intent's ClipData to the Trash. */
    private val TRASH_SERVICE = ComponentName("org.lineageos.pcfiles", "org.lineageos.pcfiles.TrashService")
    private const val ACTION_TRASH = "org.lineageos.pcfiles.action.TRASH"
    private val ICON_TYPES = setOf(ITEM_TYPE_APPLICATION, ITEM_TYPE_SHORTCUT, ITEM_TYPE_DEEP_SHORTCUT)

    @JvmField
    val PREF_TRASH_ADDED =
        nonRestorableItem("pc_desktop_trash_added", false, EncryptionType.DEVICE_PROTECTED)

    @JvmStatic fun isTrash(item: ItemInfo): Boolean = item.targetComponent == COMPONENT

    @JvmStatic
    fun isTrashView(view: View?): Boolean = (view?.tag as? ItemInfo)?.let(::isTrash) == true

    /**
     * Whether [dragInfo] dropped on [dropOverView] goes to the trash: a system drag (the payload is only
     * known at the drop, so the hover takes any), a desktop file, or an icon of the desktop ([draggedCell]
     * is the icon being moved). The Trash icon itself, and anything dropped from All Apps, is not.
     */
    @JvmStatic
    fun willAccept(dragInfo: ItemInfo, dropOverView: View?, draggedCell: View?): Boolean {
        if (!isTrashView(dropOverView) || dropOverView === draggedCell) return false
        if (dragInfo is SystemDragItemInfo) return dragInfo.payload.isFilesPayload()
        if (dragInfo.isFileSystemItem()) return true
        return draggedCell != null && dragInfo.itemType in ICON_TYPES
    }

    private fun SystemDragItemInfo.Payload.isFilesPayload() =
        this === SystemDragItemInfo.EmptyPayload || this is SystemDragItemInfo.UriListPayload

    /** Sends what was dropped on the trash: [info] is the dragged item, [cell] its icon when it is the desktop's. */
    @JvmStatic
    fun drop(launcher: Launcher, info: ItemInfo, cell: View?) {
        when {
            info is SystemDragItemInfo -> trashUris(launcher, info.payload)
            info.isFileSystemItem() -> launcher.dropTargetHandler.trashHomeScreenFiles(listOf(info))
            else -> removeIcon(launcher, info, cell)
        }
    }

    private fun removeIcon(launcher: Launcher, info: ItemInfo, cell: View?) {
        launcher.dropTargetHandler.prepareToUndoDelete(info)
        launcher.dropTargetHandler.onDeleteComplete(info, cell)
    }

    private fun trashUris(launcher: Launcher, payload: SystemDragItemInfo.Payload) {
        val files = payload as? SystemDragItemInfo.UriListPayload ?: return
        val uris = files.uriList.orEmpty()
        if (uris.isEmpty()) return
        val clip = ClipData.newRawUri("", uris.first())
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        val intent = Intent(ACTION_TRASH).setComponent(TRASH_SERVICE).apply { clipData = clip }
        runCatching { launcher.startService(intent) }
            .onFailure { Log.e(TAG, "Cannot ask the Files app to trash the dropped items", it) }
        // The Files app resolves the URIs by itself (it holds all files access), so the drop's grants end here.
        files.permissions?.release()
    }

    /** Opens the trash in the Files app and asks to empty it. */
    @JvmStatic
    fun askToEmpty(activityContext: ActivityContext, view: View, item: ItemInfo) {
        val intent =
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(COMPONENT)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_EMPTY_TRASH, true)
        activityContext.startActivitySafely(view, intent, item)
    }
}

/**
 * Puts the Trash icon on the desktop the first time (and after a restore, which clears the desktop's
 * app icons once). Nothing happens, and it is tried again later, while the Files app has no Trash
 * entry in the list of apps.
 */
class AddTrashToDesktopTask : ModelUpdateTask {
    override fun execute(
        taskController: ModelTaskController,
        dataModel: BgDataModel,
        apps: AllAppsList,
    ) {
        val trash = apps.data.firstOrNull { it.componentName == DesktopTrashIcon.COMPONENT } ?: return
        AddToDesktopTask(trash).execute(taskController, dataModel, apps)
        LauncherPrefs.get(taskController.context).put(DesktopTrashIcon.PREF_TRASH_ADDED, true)
    }
}
