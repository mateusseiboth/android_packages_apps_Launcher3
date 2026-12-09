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
import android.util.DisplayMetrics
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
 * The stock [GridSize] specs match px breakpoints at the stable density instead, so the grid never
 * followed the display size.
 */
internal object AutoGridSize {

    const val TAG_NAME = "AutoGridSize"

    /** The grid of [element] for the smallest display of [displayInfo], [minDisplaySizePx]. */
    fun parse(
        element: XmlElement,
        displayInfo: LauncherDisplayInfo,
        minDisplaySizePx: Point,
    ): GridOption.GridSize {
        val ta = element.obtainAttrs(displayInfo.context, R.styleable.AutoGridSize)
        val dpPerPx = DisplayMetrics.DENSITY_DEFAULT.toFloat() / displayInfo.densityDpi
        val widthDp = max(minDisplaySizePx.x, minDisplaySizePx.y) * dpPerPx
        val heightDp = min(minDisplaySizePx.x, minDisplaySizePx.y) * dpPerPx
        val columns =
            fit(
                    widthDp - ta.getFloat(R.styleable.AutoGridSize_reservedWidthDp, 0f),
                    ta.getFloat(R.styleable.AutoGridSize_columnPitchDp, DEFAULT_PITCH_DP),
                )
                .coerceIn(
                    ta.getInt(R.styleable.AutoGridSize_minGridColumns, MIN_COLUMNS),
                    ta.getInt(R.styleable.AutoGridSize_maxGridColumns, MAX_COLUMNS),
                )
        val rows =
            fit(
                    heightDp - ta.getFloat(R.styleable.AutoGridSize_reservedHeightDp, 0f),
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

    /** The database of a grid, named like the stock ones (launcher_10_by_8.db). */
    private fun dbFileFor(columns: Int, rows: Int) = "launcher_${columns}_by_${rows}.db"

    private fun fit(lengthDp: Float, pitchDp: Float) = floor(lengthDp / pitchDp).toInt()

    private const val DEFAULT_PITCH_DP = 112f
    private const val MIN_COLUMNS = 4
    private const val MAX_COLUMNS = 30
    private const val MIN_ROWS = 3
    private const val MAX_ROWS = 20
}
