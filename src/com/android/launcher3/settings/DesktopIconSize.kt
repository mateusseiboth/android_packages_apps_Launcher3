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
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.Utilities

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

        override fun getString(key: String?, defValue: String?): String? =
            LauncherPrefs.get(context).get(LauncherPrefs.GRID_NAME) ?: defValue

        override fun putString(key: String?, value: String?) {
            value?.let(idp::setCurrentGrid)
        }
    }
}
