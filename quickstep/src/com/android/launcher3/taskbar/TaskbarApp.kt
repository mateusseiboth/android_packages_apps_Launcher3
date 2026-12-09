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

package com.android.launcher3.taskbar

import com.android.launcher3.model.LinuxApps
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.quickstep.util.GroupTask
import com.android.systemui.shared.recents.model.Task

/**
 * The app a taskbar icon stands for: its package, for each user. A Linux app of LineageOS for PCs is
 * its own app although all Linux windows are tasks of PcWayland's package ([LinuxApps.appKeyOf]), so
 * Waterfox and Vesktop get an icon each and a pinned Linux app matches only its own windows.
 */
data class TaskbarApp(val key: String?, val userId: Int) {
    companion object {
        @JvmStatic
        fun of(task: Task): TaskbarApp =
            TaskbarApp(LinuxApps.appKeyOf(task.key.baseIntent) ?: task.key.packageName, task.key.userId)

        @JvmStatic
        fun of(item: ItemInfo): TaskbarApp =
            TaskbarApp(LinuxApps.appKeyOf(item) ?: item.targetPackage, item.user.identifier)

        /** The All Apps entry of [task]'s app: the one of its activity first, else any of the same app. */
        @JvmStatic
        fun findApp(task: Task, apps: Array<AppInfo>): AppInfo? {
            val app = of(task)
            val sameApp = apps.filter { of(it) == app }
            return sameApp.firstOrNull { it.targetComponent == task.key.component } ?: sameApp.firstOrNull()
        }
    }
}

/** True when [item] is the app of this task (see [TaskbarApp]). */
fun Task.isAppOf(item: ItemInfo?): Boolean = item != null && TaskbarApp.of(this) == TaskbarApp.of(item)

/** True when a task of this group is of [item]'s app. */
fun GroupTask.containsApp(item: ItemInfo?): Boolean = tasks.any { it.isAppOf(item) }
