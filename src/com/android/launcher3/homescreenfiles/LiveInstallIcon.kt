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
import com.android.launcher3.EncryptionType
import com.android.launcher3.LauncherModel.ModelUpdateTask
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.nonRestorableItem
import com.android.launcher3.model.AddToDesktopTask
import com.android.launcher3.model.AllAppsList
import com.android.launcher3.model.BgDataModel
import com.android.launcher3.model.ModelTaskController
import java.io.File

/**
 * "Install LineageOS" on the desktop of the live session. The icon is not a <favorite> of the default
 * layout: that file is read once, while the desktop's database is created, and the launcher's first
 * load can come before the Install entry is in the list of apps, which skips the favorite for good.
 * Like the Trash ([AddTrashToDesktopTask]), it is put on the desktop by a task that runs after each
 * load until the entry is listed. An installed system never has the "pc.live=1" boot argument, and
 * PcInstaller keeps the entry off there.
 */
object LiveInstallIcon {
    /** Keep in sync with PcInstaller's manifest (the "InstallEntry" alias). */
    @JvmField
    val COMPONENT =
        ComponentName("org.lineageos.pcinstaller", "org.lineageos.pcinstaller.InstallEntry")

    @JvmField
    val PREF_INSTALL_ADDED =
        nonRestorableItem("pc_desktop_install_added", false, EncryptionType.DEVICE_PROTECTED)

    /** Same test as PcInstaller's LauncherEntry: the live ISO's boot entries carry pc.live=1. */
    @JvmStatic
    fun isLiveSession(): Boolean =
        runCatching { File("/proc/cmdline").readText() }
            .getOrDefault("")
            .split(' ', '\n')
            .contains("pc.live=1")
}

/** Puts the Install icon on the live session's desktop once, when the entry is in the list of apps. */
class AddInstallToDesktopTask : ModelUpdateTask {
    override fun execute(
        taskController: ModelTaskController,
        dataModel: BgDataModel,
        apps: AllAppsList,
    ) {
        val install = apps.data.firstOrNull { it.componentName == LiveInstallIcon.COMPONENT } ?: return
        AddToDesktopTask(install).execute(taskController, dataModel, apps)
        LauncherPrefs.get(taskController.context).put(LiveInstallIcon.PREF_INSTALL_ADDED, true)
    }
}
