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

import android.content.Context
import android.view.View
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.R
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.views.ActivityContext
import com.android.quickstep.SystemUiProxy

/** A single menu item shortcut to minimize the window of a running app in Desktop Mode. */
class MinimizeAppTaskbarShortcut<T>(
    target: T,
    itemInfo: ItemInfo?,
    originalView: View?,
    private val taskId: Int,
) :
    SystemShortcut<T>(
        R.drawable.ic_gm_minimize_24,
        R.string.minimize_app_taskbar,
        target,
        itemInfo,
        originalView,
    ) where T : Context?, T : ActivityContext? {

    override fun onClick(v: View?) {
        // The same Shell path as a tap on the icon of the focused app.
        val context = mTarget as Context
        UI_HELPER_EXECUTOR.execute { SystemUiProxy.INSTANCE.get(context).minimizeDesktopApp(taskId) }
        AbstractFloatingView.closeAllOpenViews(mTarget)
    }
}
