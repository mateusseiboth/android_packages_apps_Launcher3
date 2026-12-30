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

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import com.android.launcher3.model.LinuxApps
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.quickstep.util.GroupTask
import com.android.systemui.shared.recents.model.Task
import java.util.concurrent.ConcurrentHashMap

/**
 * The app a taskbar icon stands for: its package, for each user. A Linux app of LineageOS for PCs is
 * its own app although all Linux windows are tasks of PcWayland's package ([LinuxApps.appKeyOf]), so
 * Waterfox and Vesktop get an icon each and a pinned Linux app matches only its own windows. So is an
 * activity that runs in a task of its own, with a taskAffinity other than its app's ([keyOf]).
 */
data class TaskbarApp(val key: String?, val userId: Int) {
    companion object {
        /** The application's PackageManager, set by [init]; until then every app is its package. */
        @Volatile private var packageManager: PackageManager? = null
        private val componentKeys = ConcurrentHashMap<ComponentName, String>()

        /** Called by the taskbar once it has a context. */
        @JvmStatic
        fun init(context: Context) {
            packageManager = context.applicationContext.packageManager
        }

        @JvmStatic
        fun of(task: Task): TaskbarApp =
            TaskbarApp(
                LinuxApps.appKeyOf(task.key.baseIntent)
                    ?: keyOf(task.key.baseIntent?.component, task.key.packageName),
                task.key.userId,
            )

        @JvmStatic
        fun of(item: ItemInfo): TaskbarApp =
            TaskbarApp(
                LinuxApps.appKeyOf(item) ?: keyOf(item.targetComponent, item.targetPackage),
                item.user.identifier,
            )

        /**
         * The app of an activity: its package, unless the activity has a taskAffinity of its own and
         * so its own task. The Terminal's Linux app store is a second launcher entry of the Terminal's
         * package with its own affinity: matched by package, its icon took the Terminal's window and a
         * click on it minimized the Terminal instead of opening the store. Its task's root activity
         * and its launcher entry give the same key, "package|affinity". Read once per activity.
         */
        private fun keyOf(component: ComponentName?, pkg: String?): String? {
            if (component == null || pkg == null || component.packageName != pkg) return pkg
            componentKeys[component]?.let { return it }
            val pm = packageManager ?: return pkg
            val key = affinityKeyOf(pm, component, pkg) ?: return pkg
            componentKeys[component] = key
            return key
        }

        /** The key by the activity's task affinity; null when the activity cannot be read now. */
        private fun affinityKeyOf(pm: PackageManager, component: ComponentName, pkg: String): String? {
            val info =
                runCatching {
                        pm.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
                    }
                    .getOrNull() ?: return null
            val affinity = info.taskAffinity ?: return pkg
            val appAffinity = info.applicationInfo?.taskAffinity ?: pkg
            if (affinity == appAffinity) return pkg
            return "$pkg|$affinity"
        }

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
