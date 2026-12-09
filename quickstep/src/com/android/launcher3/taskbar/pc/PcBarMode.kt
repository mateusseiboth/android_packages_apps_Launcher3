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

/**
 * The layouts of a PC's bars, from Settings.Secure pc_single_bar, pc_classic_bar and pc_bar_dock.
 * SystemUI keeps the same table (desktop/PcBarMetrics.kt): the status window sits on this bar.
 */
enum class PcBarMode(
    /** Height of the bar itself, in dp. */
    val barHeightDp: Int,
    /** Rounded and lifted above the screen's bottom edge. */
    val isFloating: Boolean,
    /** As wide as what it holds and centered, instead of the screen's width. */
    val isDock: Boolean,
) {
    /** Two bars: a status bar at the top, the apps at the center of the taskbar. */
    DOUBLE(barHeightDp = 52, isFloating = false, isDock = false),
    DOUBLE_DOCK(barHeightDp = 56, isFloating = true, isDock = true),
    /** One bar: the buttons at the left, the apps at the center, SystemUI's status at the right. */
    SINGLE(barHeightDp = 56, isFloating = true, isDock = false),
    SINGLE_DOCK(barHeightDp = 56, isFloating = true, isDock = true),
    /** One bar from edge to edge: Start and the apps at the left, status and buttons at the right. */
    CLASSIC(barHeightDp = 50, isFloating = false, isDock = false);

    /** Space between the bar and the screen's bottom edge, in dp. */
    val bottomGapDp: Int
        get() = if (isFloating) 10 else 0

    /**
     * Whether Back, Home, Overview and the phone can sit at the bar's start instead of its end
     * (Settings.Secure pc_nav_buttons_start, #249): the two bars only. The single bar has them at
     * the start already, and the classic layout keeps them after the status area.
     */
    val hasNavSideChoice: Boolean
        get() = this == DOUBLE || this == DOUBLE_DOCK

    /** Whether SystemUI's status window sits inside this bar. */
    val hasStatus: Boolean
        get() = this == SINGLE || this == SINGLE_DOCK || this == CLASSIC

    companion object {
        @JvmStatic
        fun of(isSingleBar: Boolean, isClassicBar: Boolean, isDock: Boolean): PcBarMode =
            when {
                isClassicBar -> CLASSIC
                isSingleBar && isDock -> SINGLE_DOCK
                isSingleBar -> SINGLE
                isDock -> DOUBLE_DOCK
                else -> DOUBLE
            }
    }
}
