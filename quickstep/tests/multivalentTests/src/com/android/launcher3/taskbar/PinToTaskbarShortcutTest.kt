/*
 * Copyright (C) 2025 The Android Open Source Project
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
import android.content.Intent
import android.os.UserHandle
import android.platform.test.annotations.DisableFlags
import android.platform.test.annotations.EnableFlags
import android.platform.test.flag.junit.SetFlagsRule
import android.util.SparseArray
import android.view.View
import androidx.core.util.containsValue
import androidx.core.util.size
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.android.launcher3.LauncherSettings.Favorites
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.popup.PinToTaskbarShortcut
import com.android.launcher3.taskbar.TaskbarControllerTestUtil.runOnTaskbarUiThreadSync
import com.android.launcher3.taskbar.rules.TaskbarUnitTestRule
import com.android.launcher3.taskbar.rules.TaskbarWindowSandboxContext
import com.android.launcher3.util.TestUtil.getOnTaskbarUiThread
import com.android.window.flags.Flags.FLAG_ENABLE_OVERFLOW_BUTTON_FOR_TASKBAR_PINNED_ITEMS
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.spy
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** Tests for [PinToTaskbarShortcut]. */
@RunWith(AndroidJUnit4::class)
class PinToTaskbarShortcutTest {
    @get:Rule(order = 0) val setFlagsRule = SetFlagsRule()

    @get:Rule(order = 1) val context = TaskbarWindowSandboxContext.create()

    @get:Rule(order = 2) val taskbarUnitTestRule = TaskbarUnitTestRule(context)

    private val taskbarActivityContext: TaskbarActivityContext
        get() = taskbarUnitTestRule.activityContext

    private val maxPinnableCount
        get() = taskbarActivityContext.taskbarSpecsEvaluator.maxPinnableCount

    private val pinnedInfoList = SparseArray<ItemInfo?>()
    private lateinit var view: View

    @Before
    fun setUp() {
        runOnTaskbarUiThreadSync { view = View(taskbarActivityContext) }
    }

    @Test
    fun testUnpin_removeItemFromTaskbar() {
        populatePinnedInfoList(0)
        assertThat(pinnedInfoList.size).isEqualTo(1)
        val shortcut = createShortcut(false, pinnedInfoList[0] ?: ItemInfo())
        mockUnpinItem(shortcut)

        runOnTaskbarUiThreadSync { shortcut.onClick(null) }

        verify(shortcut).unpinItem(anyOrNull(), anyOrNull())
        assertThat(pinnedInfoList.size).isEqualTo(0)
    }

    @Test
    fun testUnpin_triggeredFromTaskbar_directlyRemovesTaskbarItem() {
        populatePinnedInfoList(0)
        assertThat(pinnedInfoList.size).isEqualTo(1)

        // Simulate item clicked directly on the taskbar
        val taskbarItem = pinnedInfoList[0]!!
        taskbarItem.container = Favorites.CONTAINER_HOTSEAT

        val shortcut = createShortcut(false, taskbarItem)
        mockUnpinItem(shortcut)

        runOnTaskbarUiThreadSync { shortcut.onClick(null) }

        // Verify it unpins the clicked taskbar item directly
        verify(shortcut).unpinItem(anyOrNull(), eq(taskbarItem))
        assertThat(pinnedInfoList.size).isEqualTo(0)
    }

    @Test
    @EnableFlags(FLAG_ENABLE_OVERFLOW_BUTTON_FOR_TASKBAR_PINNED_ITEMS)
    fun testPin_overflowLimit_showsToast() {
        // Fill the pinned list to the maximum capacity
        val positions = IntArray(maxPinnableCount) { it }
        populatePinnedInfoList(*positions)
        assertThat(pinnedInfoList.size).isEqualTo(maxPinnableCount)

        // Attempt to pin one more item
        val newItemInfo = createItemInfoToPin()
        val shortcut = createShortcut(true, newItemInfo)

        runOnTaskbarUiThreadSync { shortcut.onClick(null) }

        // Verify that the error message is shown and no new item is pinned
        verify(shortcut).showNoSpaceMessage(any())
        assertThat(pinnedInfoList.size).isEqualTo(maxPinnableCount)
        assertThat(pinnedInfoList.containsValue(newItemInfo.makeWorkspaceItem(context))).isFalse()
    }

    private fun createItemInfoToPin(): AppInfo {
        return AppInfo().apply {
            user = UserHandle.CURRENT
            componentName = ComponentName(taskbarActivityContext, "new.test.class")
            intent = Intent().setComponent(componentName)
        }
    }

    private fun createShortcut(
        isPin: Boolean,
        itemInfo: ItemInfo,
    ): PinToTaskbarShortcut<TaskbarActivityContext> {
        return getOnTaskbarUiThread {
            spy(
                PinToTaskbarShortcut(
                    taskbarActivityContext,
                    itemInfo,
                    view,
                    isPin,
                    maxPinnableCount,
                    pinnedInfoList,
                )
            )
        }
    }

    private fun populatePinnedInfoList(vararg positions: Int) {
        for (pos in positions) {
            val info =
                AppInfo().apply {
                    screenId = pos
                    cellX = pos
                    user = UserHandle.CURRENT
                    componentName = ComponentName(taskbarActivityContext, "test.class.$pos")
                    intent = Intent().setComponent(componentName)
                }
            pinnedInfoList.put(pos, info.makeWorkspaceItem(context))
        }
    }

    private fun mockUnpinItem(shortcut: PinToTaskbarShortcut<TaskbarActivityContext>) {
        doAnswer {
                runOnTaskbarUiThreadSync {
                    val infoToUnpin = it.getArgument<ItemInfo>(1)
                    for (i in 0 until pinnedInfoList.size) {
                        if (
                            pinnedInfoList.valueAt(i)?.targetComponent ==
                                infoToUnpin?.targetComponent
                        ) {
                            pinnedInfoList.removeAt(i)
                            break
                        }
                    }
                }
                null
            }
            .whenever(shortcut)
            .unpinItem(anyOrNull(), anyOrNull())
    }
}
