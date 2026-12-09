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
package com.android.launcher3.deviceprofile.parser

import android.graphics.Point
import android.graphics.PointF
import android.util.DisplayMetrics
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.LauncherPrefs.Companion.DESKTOP_GRID_COLUMNS
import com.android.launcher3.LauncherPrefs.Companion.DESKTOP_GRID_ROWS
import com.android.launcher3.R
import com.android.launcher3.display.LauncherDisplayInfo
import com.android.launcher3.util.XmlElement
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The rows and columns of a PC's desktop, from the display (#223): as many cells of a pitch (a
 * cell and the space after it) as fit the landscape display, in dp at its current density, less
 * the room of the status bar and the taskbar. A bigger display size (Settings > Display) gives
 * fewer cells, a smaller one more, and the icon size chosen in the home settings picks the pitch.
 *
 * The home settings can also fix the columns and the rows (#239), each on its own; 0 is automatic.
 * A fixed count is kept within [MIN_COLUMNS]..[maxChoosable] for the display it is on, so a later
 * smaller display or bigger display size never gets more cells than fit; the scalable desktop grid
 * shrinks its cells, and their icons, to the count.
 *
 * The stock [GridSize] specs match px breakpoints at the stable density instead, so the grid never
 * followed the display size.
 */
internal object AutoGridSize {

    const val TAG_NAME = "AutoGridSize"

    const val MIN_COLUMNS = 4
    const val MIN_ROWS = 3

    /** The grid of [element] for the smallest display of [displayInfo], [minDisplaySizePx]. */
    fun parse(
        element: XmlElement,
        displayInfo: LauncherDisplayInfo,
        minDisplaySizePx: Point,
    ): GridOption.GridSize {
        val ta = element.obtainAttrs(displayInfo.context, R.styleable.AutoGridSize)
        val displayDp = displaySizeDp(displayInfo, minDisplaySizePx)
        val prefs = LauncherPrefs.get(displayInfo.context)
        val limits = maxChoosable(displayDp)
        val columns =
            chosen(prefs.get(DESKTOP_GRID_COLUMNS), MIN_COLUMNS, limits.x)
                ?: fit(
                        displayDp.x - ta.getFloat(R.styleable.AutoGridSize_reservedWidthDp, 0f),
                        ta.getFloat(R.styleable.AutoGridSize_columnPitchDp, DEFAULT_PITCH_DP),
                    )
                    .coerceIn(
                        ta.getInt(R.styleable.AutoGridSize_minGridColumns, MIN_COLUMNS),
                        ta.getInt(R.styleable.AutoGridSize_maxGridColumns, MAX_COLUMNS),
                    )
        val rows =
            chosen(prefs.get(DESKTOP_GRID_ROWS), MIN_ROWS, limits.y)
                ?: fit(
                        displayDp.y - ta.getFloat(R.styleable.AutoGridSize_reservedHeightDp, 0f),
                        ta.getFloat(R.styleable.AutoGridSize_rowPitchDp, DEFAULT_PITCH_DP),
                    )
                    .coerceIn(
                        ta.getInt(R.styleable.AutoGridSize_minGridRows, MIN_ROWS),
                        ta.getInt(R.styleable.AutoGridSize_maxGridRows, MAX_ROWS),
                    )
        val defaultLayoutId = ta.getResourceId(R.styleable.AutoGridSize_defaultLayoutId, 0)
        ta.recycle()
        return GridOption.GridSize(
            numRows = rows,
            numColumns = columns,
            dbFile = dbFileFor(columns, rows),
            defaultLayoutId = defaultLayoutId,
        )
    }

    /**
     * The most columns (x) and rows (y) the home settings offer for the smallest display of
     * [displayInfo]: cells of [DENSEST_COLUMN_PITCH_DP] by [DENSEST_ROW_PITCH_DP], so that an icon
     * stays big enough to see and to click.
     */
    fun maxChoosable(displayInfo: LauncherDisplayInfo): Point =
        maxChoosable(
            displaySizeDp(displayInfo, GridOption.findMinWidthAndHeightPxForDevice(displayInfo))
        )

    private fun maxChoosable(displayDp: PointF) =
        Point(
            fit(displayDp.x - DENSEST_RESERVED_WIDTH_DP, DENSEST_COLUMN_PITCH_DP)
                .coerceIn(MIN_COLUMNS, MAX_COLUMNS),
            fit(displayDp.y - DENSEST_RESERVED_HEIGHT_DP, DENSEST_ROW_PITCH_DP)
                .coerceIn(MIN_ROWS, MAX_ROWS),
        )

    /** The landscape size of [minDisplaySizePx] in dp at the current density of [displayInfo]. */
    private fun displaySizeDp(displayInfo: LauncherDisplayInfo, minDisplaySizePx: Point): PointF {
        val dpPerPx = DisplayMetrics.DENSITY_DEFAULT.toFloat() / displayInfo.densityDpi
        return PointF(
            max(minDisplaySizePx.x, minDisplaySizePx.y) * dpPerPx,
            min(minDisplaySizePx.x, minDisplaySizePx.y) * dpPerPx,
        )
    }

    /** The count fixed in the home settings within [least]..[most], or null when it is automatic. */
    private fun chosen(count: Int, least: Int, most: Int) =
        count.takeIf { it > 0 }?.coerceIn(least, most)

    /** The database of a grid, named like the stock ones (launcher_10_by_8.db). */
    private fun dbFileFor(columns: Int, rows: Int) = "launcher_${columns}_by_${rows}.db"

    private fun fit(lengthDp: Float, pitchDp: Float) = floor(lengthDp / pitchDp).toInt()

    private const val DEFAULT_PITCH_DP = 112f
    private const val MAX_COLUMNS = 30
    private const val MAX_ROWS = 20

    // The densest grid on offer, a little denser than the small icons' 112x92dp pitch.
    // At a density of 160 it gives 16x9 on 1366x768, 23x13 on 1920x1080 and 30x18 on 2560x1440.
    private const val DENSEST_COLUMN_PITCH_DP = 80f
    private const val DENSEST_ROW_PITCH_DP = 72f
    private const val DENSEST_RESERVED_WIDTH_DP = 16f
    private const val DENSEST_RESERVED_HEIGHT_DP = 88f
}
