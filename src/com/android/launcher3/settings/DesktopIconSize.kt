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
package com.android.launcher3.settings

import android.content.Context
import androidx.preference.ListPreference
import androidx.preference.PreferenceDataStore
import com.android.launcher3.ConstantItem
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.deviceprofile.parser.AutoGridSize

/**
 * "Desktop icon size" in the home settings of a PC (#223). Each size is one of the desktop's grid
 * options in device_profiles.xml (its gridTitle is the entry, its name the value), in their order
 * there, so the list is the grid_control provider's list. Picking one sets the launcher's grid,
 * which migrates the desktop items to the new rows and columns.
 */
object DesktopIconSize {

    const val KEY = "pref_desktop_icon_size"

    /** Fills [list] with the desktop's grids; false, to remove it, when this is not a PC. */
    @JvmStatic
    fun bind(list: ListPreference): Boolean {
        val context = list.context
        if (!Utilities.isDesktopFormFactor(context)) return false
        val idp = InvariantDeviceProfile.INSTANCE.get(context)
        val grids = idp.parseAllGridOptions(context).filter { it.gridTitle != null }
        if (grids.size < 2) return false
        list.setEntries(grids.mapNotNull { it.gridTitle }.toTypedArray<CharSequence>())
        list.setEntryValues(grids.map { it.name }.toTypedArray<CharSequence>())
        list.preferenceDataStore = GridStore(context.applicationContext, idp)
        list.setValue(LauncherPrefs.get(context).get(LauncherPrefs.GRID_NAME))
        return true
    }

    /** Backs the list with the launcher's current grid instead of a preference of its own. */
    private class GridStore(
        private val context: Context,
        private val idp: InvariantDeviceProfile,
    ) : PreferenceDataStore() {

        override fun getString(key: String, defValue: String?): String? =
            LauncherPrefs.get(context).get(LauncherPrefs.GRID_NAME) ?: defValue

        override fun putString(key: String, value: String?) {
            value?.let(idp::setCurrentGrid)
        }
    }
}

/**
 * "Desktop columns" and "Desktop rows" in the home settings of a PC (#239), as Trebuchet's grid
 * options on a phone. Each is Automatic, the count that fits the display at the chosen icon size,
 * or a fixed count up to the most that fit the display ([AutoGridSize.maxChoosable]). The counts
 * live in [LauncherPrefs], which [InvariantDeviceProfile] listens to: a change rebuilds the grid
 * and migrates the desktop items, moving those beyond the new grid to free cells.
 */
object DesktopGridSize {

    const val KEY_COLUMNS = "pref_desktop_grid_columns"
    const val KEY_ROWS = "pref_desktop_grid_rows"

    /** Fills [list] with the counts of its key; false, to remove it, when this is not a PC. */
    @JvmStatic
    fun bind(list: ListPreference): Boolean {
        val context = list.context
        if (!Utilities.isDesktopFormFactor(context)) return false
        val idp = InvariantDeviceProfile.INSTANCE.get(context)
        val maxChoosable = AutoGridSize.maxChoosable(idp.displayInfo)
        val (item, counts) =
            when (list.key) {
                KEY_COLUMNS ->
                    LauncherPrefs.DESKTOP_GRID_COLUMNS to AutoGridSize.MIN_COLUMNS..maxChoosable.x
                else -> LauncherPrefs.DESKTOP_GRID_ROWS to AutoGridSize.MIN_ROWS..maxChoosable.y
            }
        val automatic = context.getString(R.string.desktop_grid_automatic)
        list.setEntries(
            (listOf(automatic) + counts.map(Int::toString)).toTypedArray<CharSequence>()
        )
        list.setEntryValues(
            (listOf(AUTOMATIC) + counts).map(Int::toString).toTypedArray<CharSequence>()
        )
        val store = CountStore(LauncherPrefs.get(context), item, counts)
        list.preferenceDataStore = store
        list.setValue(store.getString(list.key, null))
        return true
    }

    /**
     * Backs a list with a count in [LauncherPrefs]; a fixed count the display no longer fits shows
     * as the most it fits, which is what the grid uses.
     */
    private class CountStore(
        private val prefs: LauncherPrefs,
        private val item: ConstantItem<Int>,
        private val counts: IntRange,
    ) : PreferenceDataStore() {

        override fun getString(key: String, defValue: String?): String =
            prefs.get(item).let { if (it == AUTOMATIC) it else it.coerceIn(counts) }.toString()

        override fun putString(key: String, value: String?) {
            value?.toIntOrNull()?.let { prefs.put(item to it) }
        }
    }

    private const val AUTOMATIC = 0
}
