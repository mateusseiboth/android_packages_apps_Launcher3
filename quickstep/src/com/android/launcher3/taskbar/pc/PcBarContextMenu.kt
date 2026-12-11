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

package com.android.launcher3.taskbar.pc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ListPopupWindow
import com.android.launcher3.R

/**
 * The menu a right click on the taskbar's empty area opens (#285): the taskbar's settings and the
 * task manager. Each entry is a label and the intent it starts.
 */
class PcBarContextMenu(private val context: Context) {
    private class Entry(val labelRes: Int, val intent: Intent)

    private val entries =
        listOf(
            Entry(R.string.pc_bar_menu_settings, taskbarSettingsIntent()),
            Entry(R.string.pc_bar_menu_task_manager, taskManagerIntent()),
        )

    /** Opens the menu over [anchor] at [x], the pointer's place in the anchor. */
    fun show(anchor: View, x: Float) {
        val labels = entries.map { context.getString(it.labelRes) }
        val popup = ListPopupWindow(context)
        popup.anchorView = anchor
        popup.setAdapter(ArrayAdapter(context, android.R.layout.simple_list_item_1, labels))
        popup.width = (MENU_WIDTH_DP * context.resources.displayMetrics.density).toInt()
        popup.horizontalOffset = x.toInt()
        popup.isModal = true
        popup.setOnItemClickListener { _, _, position, _ ->
            popup.dismiss()
            context.startActivity(entries[position].intent)
        }
        popup.show()
    }

    private fun taskbarSettingsIntent(): Intent =
        Intent.parseUri(SETTINGS_URI, 0).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun taskManagerIntent(): Intent =
        Intent(Intent.ACTION_MAIN)
            .setComponent(ComponentName(TASK_MANAGER_PACKAGE, "$TASK_MANAGER_PACKAGE.MainActivity"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private companion object {
        const val MENU_WIDTH_DP = 260
        const val TASK_MANAGER_PACKAGE = "org.lineageos.pctaskmanager"

        // Settings opens a screen by its fragment through this trampoline (as the launcher's
        // all set screen does for the navigation settings).
        const val SETTINGS_URI =
            "#Intent;action=com.android.settings.SEARCH_RESULT_TRAMPOLINE;" +
                "S.:settings:show_fragment=com.android.settings.system.PcTaskbarFragment;end"
    }
}
