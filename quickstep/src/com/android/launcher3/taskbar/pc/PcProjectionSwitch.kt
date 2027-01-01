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

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.SystemProperties
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.android.launcher3.R
import com.android.launcher3.taskbar.overlay.TaskbarOverlayContext
import com.android.launcher3.taskbar.overlay.TaskbarOverlayController
import com.android.launcher3.util.Themes
import com.android.launcher3.views.BaseDragLayer

/**
 * Meta+P (#772): what a connected monitor shows, chosen over whatever is on the screen like the
 * Alt+Tab switcher (same panel, corners and colors). Meta+P again or the arrow keys move between
 * the choices, Enter applies, Esc closes, a click applies at once. With more than one monitor a
 * second row picks which one to extend or duplicate to (all, or only one).
 *
 * Letting go of Meta cannot apply: KeyGestureController consumes both Meta keys, so the window
 * never sees them (Alt+Tab gets its Alt release as a gesture from the system instead).
 *
 * The choice is Settings.Global pc_projection_mode (and pc_projection_display for the monitor),
 * the setting of Settings > Display > Multiple screens; DisplayManagerService applies it.
 */
class PcProjectionSwitch(
    private val context: Context,
    private val overlayController: TaskbarOverlayController,
) {
    private var overlayContext: TaskbarOverlayContext? = null
    private var panel: Panel? = null
    private var modeIndex = 0
    private var monitorIndex = 0
    private var isMonitorRowFocused = false
    private var monitors: List<Display> = emptyList()

    /** Opens the switcher on the current choice, or moves to the next one when it is open. */
    fun openOrAdvance() {
        if (panel != null) {
            moveFocus(1)
            return
        }
        monitors = findMonitors()
        modeIndex = MODES.indexOf(currentMode()).coerceAtLeast(0)
        val target = Settings.Global.getString(context.contentResolver, DISPLAY_SETTING)
        monitorIndex = monitors.indexOfFirst { it.uniqueId == target } + 1
        isMonitorRowFocused = false
        val overlay = overlayController.requestWindow()
        overlayContext = overlay
        val view = Panel(overlay)
        panel = view
        // BaseDragLayer takes only its own LayoutParams and would rebuild others without gravity.
        val params = BaseDragLayer.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.gravity = Gravity.CENTER
        overlay.dragLayer.addView(view, params)
        view.requestFocus()
        view.refresh()
    }

    fun close() {
        val view = panel ?: return
        panel = null
        (view.parent as? ViewGroup)?.removeView(view)
        overlayContext = null
        overlayController.hideWindow()
    }

    private fun moveFocus(step: Int) {
        if (isMonitorRowFocused) {
            val count = monitors.size + 1
            monitorIndex = (monitorIndex + step + count) % count
        } else {
            modeIndex = (modeIndex + step + MODES.size) % MODES.size
        }
        panel?.refresh()
    }

    private fun apply() {
        val mode = MODES[modeIndex]
        val target = if (monitorIndex == 0) null else monitors.getOrNull(monitorIndex - 1)?.uniqueId
        runCatching {
            Settings.Global.putString(context.contentResolver, DISPLAY_SETTING, target)
            Settings.Global.putString(context.contentResolver, MODE_SETTING, mode)
        }.onFailure { Log.w(TAG, "Cannot save the projection mode", it) }
        close()
    }

    private fun currentMode(): String {
        if (SystemProperties.getBoolean(EXTERNAL_ONLY_PROPERTY, false)) return SECOND_ONLY
        val mode = Settings.Global.getString(context.contentResolver, MODE_SETTING)
        if (mode == PC_ONLY) return PC_ONLY
        val isMirroring = Settings.Secure.getIntForUser(
            context.contentResolver, Settings.Secure.MIRROR_BUILT_IN_DISPLAY, 0,
            UserHandle.USER_CURRENT) != 0
        return if (isMirroring) DUPLICATE else EXTEND
    }

    // Monitors, also those "PC screen only" turned off; not casts or virtual displays.
    private fun findMonitors(): List<Display> =
        context.getSystemService(DisplayManager::class.java)
            ?.getDisplays(DisplayManager.DISPLAY_CATEGORY_ALL_INCLUDING_DISABLED)
            ?.filter { it.type == Display.TYPE_EXTERNAL }
            .orEmpty()

    private fun titleOf(mode: String): Int =
        when (mode) {
            PC_ONLY -> R.string.pc_projection_pc_only
            DUPLICATE -> R.string.pc_projection_duplicate
            SECOND_ONLY -> R.string.pc_projection_second_only
            else -> R.string.pc_projection_extend
        }

    /** The panel: a title, the four modes and, with two monitors or more, the monitor row. */
    private inner class Panel(context: Context) : LinearLayout(context) {
        private val res = context.resources
        private val spacing = res.getDimensionPixelSize(R.dimen.keyboard_quick_switch_view_spacing)
        private val tileRadius =
            res.getDimensionPixelSize(R.dimen.keyboard_quick_switch_task_view_radius).toFloat()
        private val border =
            res.getDimensionPixelSize(R.dimen.keyboard_quick_switch_border_stroke)
        private val accent = Themes.getColorAccent(context)
        private val modeRow = LinearLayout(context)
        private val monitorRow = LinearLayout(context)

        init {
            orientation = VERTICAL
            // KeyboardQuickSwitchView paints this in onDraw (its drawable is transparent).
            background = GradientDrawable().apply {
                cornerRadius =
                    res.getDimensionPixelSize(R.dimen.keyboard_quick_switch_view_radius).toFloat()
                setColor(context.getColor(R.color.materialColorSurfaceBright))
                setStroke(res.getDimensionPixelSize(R.dimen.transient_taskbar_stroke_width),
                    context.getColor(R.color.taskbar_stroke))
            }
            setPadding(spacing, spacing, spacing, spacing)
            isFocusable = true
            isFocusableInTouchMode = true
            addView(label(R.string.pc_projection_switch_title, isTitle = true))
            modeRow.orientation = HORIZONTAL
            MODES.forEachIndexed { index, mode ->
                modeRow.addView(tile(context.getString(titleOf(mode))) {
                    modeIndex = index
                    isMonitorRowFocused = false
                    apply()
                })
            }
            addView(modeRow)
            if (monitors.size > 1) {
                addView(label(R.string.pc_projection_switch_monitors, isTitle = false))
                monitorRow.orientation = HORIZONTAL
                monitorRow.addView(tile(context.getString(R.string.pc_projection_all_monitors)) {
                    monitorIndex = 0
                    isMonitorRowFocused = true
                    refresh()
                })
                monitors.forEachIndexed { index, display ->
                    val name = context.getString(
                        R.string.pc_projection_monitor, index + 1, display.name)
                    monitorRow.addView(tile(name) {
                        monitorIndex = index + 1
                        isMonitorRowFocused = true
                        refresh()
                    })
                }
                addView(monitorRow)
            }
        }

        private fun label(text: Int, isTitle: Boolean) =
            TextView(context, null, 0, R.style.KeyboardQuickSwitchText_OnBackground).apply {
                setText(text)
                if (isTitle) textSize = 18f
                setPadding(0, if (isTitle) 0 else spacing, 0, spacing / 2)
            }

        private fun tile(text: String, onClick: () -> Unit) =
            TextView(context, null, 0, R.style.KeyboardQuickSwitchText_OnTaskView).apply {
                this.text = text
                gravity = Gravity.CENTER
                minWidth = res.getDimensionPixelSize(R.dimen.keyboard_quick_switch_taskview_width)
                minHeight = res.getDimensionPixelSize(R.dimen.keyboard_quick_switch_taskview_width)
                setPadding(spacing, spacing, spacing, spacing)
                setOnClickListener { onClick() }
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = spacing / 2 }
            }

        fun refresh() {
            markChosen(modeRow, modeIndex, !isMonitorRowFocused)
            markChosen(monitorRow, monitorIndex, isMonitorRowFocused)
        }

        // The chosen tile of each row has the switcher's border; the focused row's is the accent.
        private fun markChosen(row: LinearLayout, chosen: Int, isFocusedRow: Boolean) {
            for (i in 0 until row.childCount) {
                val background = GradientDrawable().apply {
                    cornerRadius = tileRadius
                    setColor(context.getColor(R.color.materialColorSurfaceContainer))
                    if (i == chosen) {
                        setStroke(border, if (isFocusedRow) accent else
                            context.getColor(R.color.materialColorOutline))
                    }
                }
                row.getChildAt(i).background = background
            }
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            val down = event.action == KeyEvent.ACTION_DOWN
            when (event.keyCode) {
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE ->
                    if (!down) apply()
                KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_BACK -> if (!down) close()
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_P ->
                    if (down) moveFocus(if (event.isShiftPressed) -1 else 1)
                KeyEvent.KEYCODE_DPAD_LEFT -> if (down) moveFocus(-1)
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN ->
                    if (down && monitors.size > 1) {
                        isMonitorRowFocused = !isMonitorRowFocused
                        refresh()
                    }
                else -> return super.dispatchKeyEvent(event)
            }
            return true
        }
    }

    companion object {
        private const val TAG = "PcProjectionSwitch"
        /** Read by DisplayManagerService (frameworks/base pc, ExternalDisplayPolicy). */
        const val MODE_SETTING = "pc_projection_mode"
        const val DISPLAY_SETTING = "pc_projection_display"
        const val PC_ONLY = "pc_only"
        const val DUPLICATE = "duplicate"
        const val EXTEND = "extend"
        const val SECOND_ONLY = "second_only"
        private val MODES = listOf(PC_ONLY, DUPLICATE, EXTEND, SECOND_ONLY)
        private const val EXTERNAL_ONLY_PROPERTY = "persist.sys.pc.display.external_only"
    }
}
