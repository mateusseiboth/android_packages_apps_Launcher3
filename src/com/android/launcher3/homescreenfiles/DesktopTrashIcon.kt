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
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap.Config
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.util.Log
import android.view.View
import androidx.core.graphics.PathParser
import androidx.core.graphics.createBitmap
import com.android.launcher3.EncryptionType
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.Launcher
import com.android.launcher3.LauncherModel.ModelUpdateTask
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.nonRestorableItem
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_APPLICATION
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_DEEP_SHORTCUT
import com.android.launcher3.LauncherSettings.Favorites.ITEM_TYPE_SHORTCUT
import com.android.launcher3.dragndrop.SystemDragItemInfo
import com.android.launcher3.icons.BitmapInfo
import com.android.launcher3.icons.FastBitmapDrawable
import com.android.launcher3.icons.FastBitmapDrawableDelegate
import com.android.launcher3.icons.FastBitmapDrawableDelegate.Companion.drawShaderInBounds
import com.android.launcher3.icons.GraphicsUtils
import com.android.launcher3.icons.GraphicsUtils.resize
import com.android.launcher3.icons.GraphicsUtils.resizeToContentSize
import com.android.launcher3.icons.IconShape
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

    /**
     * The Trash's icon, drawn by the launcher like the desktop's folder icons: a light gray trash can
     * with no background plate and the folders' soft shadow. The Files app's adaptive icon has a
     * transparent background, and full-bleed icons (icon shapes) are rendered on black, which made a
     * black square around it (#165).
     */
    @JvmStatic
    fun newIcon(context: Context, creationFlags: Int): FastBitmapDrawable =
        findBitmap(context).newIcon(context, creationFlags)

    // Lid with its handle and the can, in a 24x24 box, sized like the folder icon's 20 units.
    private const val CAN_PATH =
        "M9.25,2h5.5a0.5,0.5 0 0 1 0.5,0.5V3h5.5a0.5,0.5 0 0 1 0.5,0.5V5.75H19.75V20.5" +
            "a1.5,1.5 0 0 1 -1.5,1.5H5.75a1.5,1.5 0 0 1 -1.5,-1.5V5.75H2.75V3.5" +
            "a0.5,0.5 0 0 1 0.5,-0.5H8.75V2.5a0.5,0.5 0 0 1 0.5,-0.5z"
    private const val SLOTS_PATH = "M8.75,8h2v10.5h-2zM13.25,8h2v10.5h-2z"
    private const val PATH_SIZE = 24
    private const val CAN_COLOR = 0xFFC5C5C5.toInt()
    private const val SLOT_COLOR = 0xFF848484.toInt()
    private val ALPHA_BITMAP = createBitmap(1, 1, Config.ALPHA_8)
    private var cachedBitmap: BitmapInfo? = null

    @Synchronized
    private fun findBitmap(context: Context): BitmapInfo {
        val size = InvariantDeviceProfile.INSTANCE.get(context).iconBitmapSize
        cachedBitmap?.takeIf { it.defaultIconShape.pathSize == size }?.let { return it }
        return buildBitmap(size).also { cachedBitmap = it }
    }

    private fun buildBitmap(size: Int): BitmapInfo {
        val can = PathParser.createPathFromPathData(CAN_PATH).resize(PATH_SIZE, size)
        val slots = PathParser.createPathFromPathData(SLOTS_PATH).resize(PATH_SIZE, size)
        return BitmapInfo(
            icon = ALPHA_BITMAP,
            color = Color.TRANSPARENT,
            defaultIconShape = GraphicsUtils.generateIconShape(size, can),
            delegateFactory = TrashDelegateFactory(slots),
        )
    }

    private class TrashDelegateFactory(private val slots: Path) :
        FastBitmapDrawableDelegate.DelegateFactory {
        override fun newDelegate(
            bitmapInfo: BitmapInfo,
            iconShape: IconShape,
            paint: Paint,
            host: FastBitmapDrawable,
        ): FastBitmapDrawableDelegate = TrashDelegate(slots)
    }

    private class TrashDelegate(private val slots: Path) : FastBitmapDrawableDelegate {
        override fun drawContent(
            info: BitmapInfo,
            iconShape: IconShape,
            canvas: Canvas,
            bounds: Rect,
            paint: Paint,
        ) {
            val oldColor = paint.color
            val alpha = paint.alpha
            val shape = info.defaultIconShape
            paint.color = GraphicsUtils.setColorAlphaBound(CAN_COLOR, alpha)
            canvas.drawShaderInBounds(bounds, shape, paint, null)
            paint.color = GraphicsUtils.setColorAlphaBound(SLOT_COLOR, alpha)
            canvas.resizeToContentSize(bounds, shape.pathSize.toFloat()) { drawPath(slots, paint) }
            paint.color = oldColor
        }
    }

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
