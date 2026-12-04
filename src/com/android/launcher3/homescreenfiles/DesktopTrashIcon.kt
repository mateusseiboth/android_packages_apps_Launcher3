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

import android.content.ComponentName
import android.content.Intent
import android.view.View
import com.android.launcher3.EncryptionType
import com.android.launcher3.LauncherModel.ModelUpdateTask
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.nonRestorableItem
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
 */
object DesktopTrashIcon {
    /** Keep in sync with PcFiles' manifest (the "TrashActivity" alias) and its MainActivity extras. */
    @JvmField
    val COMPONENT = ComponentName("org.lineageos.pcfiles", "org.lineageos.pcfiles.TrashActivity")
    private const val EXTRA_EMPTY_TRASH = "org.lineageos.pcfiles.extra.EMPTY_TRASH"

    @JvmField
    val PREF_TRASH_ADDED =
        nonRestorableItem("pc_desktop_trash_added", false, EncryptionType.DEVICE_PROTECTED)

    @JvmStatic fun isTrash(item: ItemInfo): Boolean = item.targetComponent == COMPONENT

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
