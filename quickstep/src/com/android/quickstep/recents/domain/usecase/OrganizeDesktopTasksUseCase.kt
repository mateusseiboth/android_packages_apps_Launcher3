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

package com.android.quickstep.recents.domain.usecase

import android.graphics.Rect
import android.graphics.RectF
import androidx.core.graphics.toRect
import com.android.quickstep.recents.domain.model.TaskLayoutConfig.DesktopLayoutConfig
import com.android.quickstep.recents.domain.model.TaskPosition
import com.android.quickstep.recents.domain.model.TaskPosition.Hidden
import com.android.quickstep.recents.domain.model.TaskPosition.Rendered
import javax.inject.Inject
import kotlin.math.sqrt

/**
 * This usecase is responsible for organizing desktop windows in a non-overlapping way, and can also
 * reflow a layout when a task is dismissed.
 */
class OrganizeDesktopTasksUseCase @Inject constructor() {

    /**
     * Arranges desktop tasks or rebalances layout after a task dismissal.
     *
     * @param allCurrentOriginalTaskBounds List of all tasks currently considered for layout, with
     *   their original, unorganized bounds.
     * @param layoutConfig Configuration for layout (margins, padding, etc.).
     * @param taskPositionsHint A hint of the previous task positions, used to decide whether to
     *   reflow.
     * @param dismissedTaskId Optional ID of a task to be dismissed. If provided, the logic may
     *   choose to reflow the existing layout or perform a full reorganization.
     * @return A list of [TaskPosition] representing the new layout. Tasks that are laid out are
     *   [Rendered]; tasks that are hidden (due to empty original bounds or inability to fit) are
     *   [Hidden].
     */
    operator fun invoke(
        allCurrentOriginalTaskBounds: List<Rendered>,
        layoutConfig: DesktopLayoutConfig,
        taskPositionsHint: List<TaskPosition>? = null,
        dismissedTaskId: Int? = null,
    ): List<TaskPosition> {
        if (dismissedTaskId == null || layoutConfig.keepDesktopArrangement) {
            // No task dismissed, perform full organization on all current tasks. The desktop
            // arrangement is always laid out again, so the windows left grow into the room.
            return performFullOrganization(allCurrentOriginalTaskBounds, layoutConfig)
        }

        if (allCurrentOriginalTaskBounds.isEmpty() || taskPositionsHint == null) {
            // Last task was dismissed or we don't have any previous layout position data,
            // performFullOrganization will be performed.
            return performFullOrganization(allCurrentOriginalTaskBounds, layoutConfig)
        }

        val dismissedTaskData = taskPositionsHint.find { it.taskId == dismissedTaskId }
        // If the dismissed task window was a hidden task window, we can still use the previous
        // layout.
        if (dismissedTaskData is Hidden) {
            return taskPositionsHint.filterNot { it.taskId == dismissedTaskId }
        }

        val hadHiddenTasksInPreviousLayout = taskPositionsHint.any { it is Hidden }
        if (hadHiddenTasksInPreviousLayout) {
            // Now, check whether the new full layout can show/hide different set of task
            // windows, if so, use the full layout, otherwise, use the reflow layout.
            val tentativeLayoutForRemaining =
                performFullOrganization(allCurrentOriginalTaskBounds, layoutConfig)

            val taskIds1 =
                tentativeLayoutForRemaining.filterIsInstance<Rendered>().map { it.taskId }.toSet()
            val taskIds2 = taskPositionsHint.filterIsInstance<Rendered>().map { it.taskId }.toSet()
            if (taskIds1 != taskIds2) {
                return tentativeLayoutForRemaining
            }
        }

        // Pass only rendered tasks for reflow logic
        val reflowedRenderedTasks =
            performReflowRebalance(
                currentLayout = taskPositionsHint.filterIsInstance<Rendered>(),
                taskIdToRemove = dismissedTaskId,
                layoutConfig = layoutConfig,
            )

        // Preserve hidden tasks from the previous layout (that were not the dismissed task).
        val hiddenTasksToPreserve = taskPositionsHint.filterIsInstance<Hidden>()

        return reflowedRenderedTasks + hiddenTasksToPreserve
    }

    /**
     * Arranges a list of desktop tasks within specified screen bounds for display in Overview. The
     * layout process aims to maximize task visibility and create a balanced, non-overlapping
     * arrangement.
     *
     * The layout is performed in several stages:
     * 1. Optimal Height Determination: The algorithm bisects for an optimal height for task
     *    previews to maximize their size while ensuring all valid tasks can fit.
     * 2. Row Width Balancing: The available width is iteratively adjusted to balance the widths of
     *    task rows, minimizing wasted space and preventing overly sparse or dense rows.
     * 3. Centering: The successfully arranged tasks are then centered collectively within the
     *    effective layout area.
     *
     * Input tasks ([taskBounds]) are provided as [Rendered]. Tasks from this list that have empty
     * `bounds` are immediately converted to [Hidden]. For the remaining tasks with valid bounds,
     * the algorithm attempts to lay them out.
     *
     * Constraints such as minimum task width (`layoutConfig.minTaskWidth`) and a maximum number of
     * rows (`layoutConfig.maxRows`, which influences minimum task height) are respected for tasks
     * that can be rendered.
     *
     * Tasks that cannot be successfully placed by the layout algorithm (e.g., due to insufficient
     * space or exceeding the maximum number of displayable items based on constraints) are also
     * returned as [Hidden]. The visual representation of these hidden tasks (e.g., as placeholders)
     * is handled by the caller.
     *
     * For more details on the original layout strategy and goals, see b/421417134.
     *
     * @param taskBounds A list of [Rendered] representing the tasks to be arranged. Each item
     *   includes the task's ID and its original bounds.
     * @param layoutConfig Configuration parameters for the layout, including margins, padding,
     *   minimum task dimensions, and maximum row count.
     * @return A list of [TaskPosition], with each element corresponding to an input task. Elements
     *   will be [Rendered] with new, calculated bounds if the task is laid out, or [Hidden] if the
     *   task was initially empty-bounded or could not fit into the layout.
     */
    private fun performFullOrganization(
        taskBounds: List<Rendered>,
        layoutConfig: DesktopLayoutConfig,
    ): List<TaskPosition> {
        if (taskBounds.isEmpty()) {
            return emptyList()
        }

        val validTaskBounds =
            taskBounds
                .filterNot { it.bounds.isEmpty }
                .map { Rendered(taskId = it.taskId, bounds = it.bounds) }
                .let { tasks ->
                    // Rows are filled in this order, so take the windows from the top down.
                    if (layoutConfig.keepDesktopArrangement) {
                        tasks.sortedWith(
                            compareBy({ it.bounds.centerY() }, { it.bounds.centerX() })
                        )
                    } else {
                        tasks
                    }
                }

        if (layoutConfig.desktopBounds.isEmpty || validTaskBounds.isEmpty()) {
            return taskBounds.map { Hidden(it.taskId) }
        }

        // Assuming we can place all windows in one row, do one pass first to check whether all
        // windows can fit.
        // Use [validTaskBounds] here to calculate the desired effective layout bounds.
        var availableLayoutBounds =
            layoutConfig.desktopBounds.getLayoutEffectiveBounds(
                singleRow = true,
                taskNumber = validTaskBounds.size,
                layoutConfig,
            )
        var resultRects =
            findOptimalHeightAndBalancedWidth(availableLayoutBounds, validTaskBounds, layoutConfig)
        // Task ids of [resultRects], index by index.
        var resultTaskIds = validTaskBounds.map { it.taskId }

        // If the windows can't fit in one row, try to fit them in multiple rows.
        if (!canFitInOneRow(resultRects)) {
            availableLayoutBounds =
                layoutConfig.desktopBounds.getLayoutEffectiveBounds(
                    singleRow = false,
                    taskNumber = validTaskBounds.size,
                    layoutConfig,
                )
            resultRects =
                findOptimalHeightAndBalancedWidth(
                    availableLayoutBounds,
                    validTaskBounds,
                    layoutConfig,
                )
        }

        // If there are hidden windows in [resultRects] at the moment, this means the current height
        // in [resultRects] might not be the optimal height for the visible windows since the layout
        // calculation requires shrinking the height to find a height that can fit all windows until
        // it can no longer shrink because of the size constraints, by when we know some windows can
        // not fit in Overview and need to be hidden. So here, we should run the layout algorithm
        // again to find the optimal height to fit all visible windows, without considering hidden
        // windows.
        val (visibleResultRects, invisibleResultRects) =
            resultRects.withIndex().partition { !it.value.isEmpty }
        if (visibleResultRects.isNotEmpty()) {
            val visibleTaskBounds = visibleResultRects.map { validTaskBounds[it.index] }
            // Re-run the layout logic with just the visible windows to ensure they are
            // optimally sized.
            val singleRow = canFitInOneRow(resultRects)
            availableLayoutBounds =
                layoutConfig.desktopBounds.getLayoutEffectiveBounds(
                    singleRow = singleRow,
                    taskNumber = visibleTaskBounds.size,
                    layoutConfig,
                )
            val newLaidOutRects =
                findOptimalHeightAndBalancedWidth(
                    availableLayoutBounds,
                    visibleTaskBounds,
                    layoutConfig,
                )
            if (layoutConfig.keepDesktopArrangement) {
                arrangeRowsLikeDesktop(
                    availableLayoutBounds,
                    visibleTaskBounds.map { it.bounds },
                    newLaidOutRects,
                    layoutConfig,
                )
            }
            resultRects = newLaidOutRects + invisibleResultRects.map { it.value }
            resultTaskIds =
                visibleResultRects.map { validTaskBounds[it.index].taskId } +
                    invisibleResultRects.map { validTaskBounds[it.index].taskId }
        }

        val successfullyLaidOutRectFs = resultRects.filter { !it.isEmpty }
        // The desktop arrangement is already centered, row by row.
        if (successfullyLaidOutRectFs.isNotEmpty() && !layoutConfig.keepDesktopArrangement) {
            val maxBottom = successfullyLaidOutRectFs.maxOfOrNull { it.bottom } ?: 0f
            centerTaskWindows(
                availableLayoutBounds,
                maxBottom.toInt(),
                successfullyLaidOutRectFs,
                layoutConfig,
            )
        }

        val laidOutBoundsMap = mutableMapOf<Int, RectF>()
        resultTaskIds.forEachIndexed { index, taskId ->
            val rectF = resultRects.getOrNull(index)
            if (rectF != null && !rectF.isEmpty) {
                laidOutBoundsMap[taskId] = rectF
            }
        }

        return taskBounds.map { originalInputTask ->
            val taskId = originalInputTask.taskId
            val laidOutRectF = laidOutBoundsMap[taskId]
            if (laidOutRectF != null) { // Successfully laid out
                Rendered(taskId = taskId, bounds = laidOutRectF.toRect())
            } else {
                Hidden(taskId)
            }
        }
    }

    /**
     * @param currentLayout The list of [Rendered] representing the current layout.
     * @param taskIdToRemove The ID of the task to remove.
     * @return A new list of [Rendered] with the task removed and layout rebalanced.
     */
    private fun performReflowRebalance(
        currentLayout: List<Rendered>,
        taskIdToRemove: Int,
        layoutConfig: DesktopLayoutConfig,
    ): List<Rendered> {
        val taskToRemoveData =
            currentLayout.find { it.taskId == taskIdToRemove }
                ?: return currentLayout // Task not found, return original layout

        val remainingTasks = currentLayout.filterNot { it.taskId == taskIdToRemove }
        if (remainingTasks.isEmpty()) {
            return emptyList()
        }

        // Get the overall bounds of the current tasks.
        val overallBounds =
            currentLayout.fold(Rect()) { acc, taskData -> acc.apply { union(taskData.bounds) } }

        val remainingRows = remainingTasks.groupBy { it.bounds.top }.toSortedMap()

        val newLayout = mutableListOf<Rendered>()
        // Check if the removed task was on its own row.
        if (currentLayout.count { it.bounds.top == taskToRemoveData.bounds.top } == 1) {
            val layoutCenterY = overallBounds.centerY().toFloat()
            val totalHeight =
                remainingRows.entries.sumOf { (_, tasks) -> tasks.maxOf { it.bounds.height() } } +
                    (remainingRows.size - 1) * layoutConfig.verticalPaddingBetweenTasks

            var currentY = layoutCenterY - totalHeight / 2f
            for ((_, tasks) in remainingRows.entries) {
                for (taskData in tasks) {
                    val newBounds = Rect(taskData.bounds)
                    newBounds.offsetTo(newBounds.left, currentY.toInt())
                    newLayout.add(Rendered(taskData.taskId, newBounds))
                }
                currentY +=
                    tasks.maxOf { it.bounds.height() } + layoutConfig.verticalPaddingBetweenTasks
            }
        } else {
            for ((rowY, tasks) in remainingRows.entries) {
                // Re-center tasks that were on the same row as the removed task.
                if (rowY != taskToRemoveData.bounds.top) {
                    // This row is not affected, add tasks with their original bounds
                    newLayout.addAll(tasks)
                    continue
                }

                val layoutCenterX = overallBounds.centerX().toFloat()

                // This is the affected row, re-calculate X positions.
                val totalWidth =
                    tasks.sumOf { it.bounds.width() } +
                        (tasks.size - 1) * layoutConfig.horizontalPaddingBetweenTasks
                var currentX = layoutCenterX - totalWidth.toFloat() / 2f
                for (taskData in tasks) {
                    val newBounds = Rect(taskData.bounds)
                    newBounds.offsetTo(currentX.toInt(), rowY)
                    newLayout.add(Rendered(taskData.taskId, newBounds))
                    currentX +=
                        taskData.bounds.width() +
                            layoutConfig.horizontalPaddingBetweenTasks.toFloat()
                }
            }
        }

        return newLayout
    }

    /**
     * Determines the optimal height for task windows and balances the row widths to minimize wasted
     * space. Returns the bounds for each task window after layout.
     */
    private fun findOptimalHeightAndBalancedWidth(
        availableLayoutBounds: Rect,
        validTaskBounds: List<Rendered>,
        layoutConfig: DesktopLayoutConfig,
    ): List<RectF> {
        // Right bound of the narrowest row.
        var minRight: Int
        // Right bound of the widest row.
        var maxRight: Int

        // Keep track of the difference between the narrowest and the widest row.
        // Initially this is set to the worst it can ever be assuming the windows fit.
        var widthDiff = availableLayoutBounds.width()

        // Initially allow the windows to occupy all available width. Shrink this available space
        // horizontally to find the breakdown into rows that achieves the minimal [widthDiff].
        var rightBound = availableLayoutBounds.right

        // Determine the optimal height bisecting between [lowHeight] and [highHeight]. Once this
        // optimal height is known, [heightFixed] is set to `true` and the rows are balanced by
        // repeatedly squeezing the widest row to cause windows to overflow to the subsequent rows.
        var lowHeight =
            maxOf(
                DesktopLayoutUtils.getMinTaskHeightGivenMaxRows(
                    availableLayoutBounds,
                    layoutConfig,
                ),
                DesktopLayoutUtils.getRequiredHeightForMinWidth(
                    validTaskBounds.map { it.bounds },
                    layoutConfig,
                ),
            )
        // Windows share one height, so capping it at the tallest window's height at
        // [DesktopLayoutConfig.maxTaskScale] keeps a lone small window from being blown up.
        val maxHeight =
            minOf(
                availableLayoutBounds.height(),
                DesktopLayoutUtils.getMaxTaskHeightAtScale(
                    validTaskBounds.map { it.bounds },
                    layoutConfig.maxTaskScale,
                ),
            )
        var highHeight = maxOf(lowHeight, maxHeight + 1)
        var optimalHeight = 0.5f * (lowHeight + highHeight)
        var heightFixed = false

        // Repeatedly try to fit the windows [resultRects] within [rightBound]. If a maximum
        // [optimalHeight] is found such that all window [resultRects] fit, this fitting continues
        // while shrinking the [rightBound] in order to balance the rows. If the windows fit the
        // [rightBound] would have been decremented at least once so it needs to be incremented once
        // before getting out of this loop and one additional pass made to actually fit the
        // [resultRects]. If the [resultRects] cannot fit (e.g. there are too many windows) the
        // bisection will still finish and we might increment the [rightBound] one pixel extra
        // which is acceptable since there is an unused margin on the right.
        var makeLastAdjustment = false
        var resultRects: List<RectF>

        while (true) {
            val fitWindowResult =
                fitWindowRectsInBounds(
                    Rect(availableLayoutBounds).apply { right = rightBound },
                    validTaskBounds,
                    minOf(
                        DesktopLayoutUtils.getMaxTaskHeight(availableLayoutBounds),
                        optimalHeight.toInt(),
                    ),
                    layoutConfig,
                )
            val allWindowsFit = fitWindowResult.allWindowsFit
            resultRects = fitWindowResult.calculatedBounds
            minRight = fitWindowResult.minRight
            maxRight = fitWindowResult.maxRight

            if (heightFixed) {
                if (!allWindowsFit) {
                    // Revert the previous change to [rightBound] and do one last pass.
                    rightBound++
                    makeLastAdjustment = true
                    break
                }
                // Break if all the windows are zero-width at the current scale.
                if (maxRight <= availableLayoutBounds.left) {
                    break
                }
            } else {
                // Find the optimal row height bisecting between [lowHeight] and [highHeight].
                if (allWindowsFit) {
                    lowHeight = optimalHeight.toInt()
                } else {
                    highHeight = optimalHeight.toInt()
                }
                optimalHeight = 0.5f * (lowHeight + highHeight)
                // When height can no longer be improved, start balancing the rows.
                if (optimalHeight.toInt() == lowHeight) {
                    heightFixed = true
                }
            }

            if (allWindowsFit && heightFixed) {
                if (maxRight - minRight <= widthDiff) {
                    // Row alignment is getting better. Try to shrink the [rightBound] in order to
                    // squeeze the widest row.
                    rightBound = maxRight - 1
                    widthDiff = maxRight - minRight
                } else {
                    // Row alignment is getting worse.
                    // Revert the previous change to [rightBound] and do one last pass.
                    rightBound++
                    makeLastAdjustment = true
                    break
                }
            }
        }

        // Once the windows no longer fit, the change to [rightBound] was reverted. Perform one last
        // pass to position the [resultRects].
        if (makeLastAdjustment) {
            val fitWindowResult =
                fitWindowRectsInBounds(
                    Rect(availableLayoutBounds).apply { right = rightBound },
                    validTaskBounds,
                    minOf(
                        DesktopLayoutUtils.getMaxTaskHeight(availableLayoutBounds),
                        optimalHeight.toInt(),
                    ),
                    layoutConfig,
                )
            resultRects = fitWindowResult.calculatedBounds
        }

        return resultRects
    }

    /**
     * Data structure to hold the returned result of [fitWindowRectsInBounds] function.
     * [allWindowsFit] specifies whether all windows can be fit into the provided layout bounds.
     * [calculatedBounds] specifies the output bounds for all provided task windows. [minRight]
     * specifies the right bound of the narrowest row. [maxRight] specifies the right bound of the
     * widest rows.
     */
    data class FitWindowResult(
        val allWindowsFit: Boolean,
        val calculatedBounds: List<RectF>,
        val minRight: Int,
        val maxRight: Int,
    )

    /**
     * Attempts to fit all [taskBounds] inside [layoutBounds]. The method ensures that the returned
     * output bounds list has appropriate size and populates it with the values placing task windows
     * next to each other left-to-right in rows of equal [optimalWindowHeight].
     */
    private fun fitWindowRectsInBounds(
        layoutBounds: Rect,
        taskBounds: List<Rendered>,
        optimalWindowHeight: Int,
        layoutConfig: DesktopLayoutConfig,
    ): FitWindowResult {
        val numTasks = taskBounds.size
        val outRects = MutableList(numTasks) { RectF() }

        val verticalPadding = layoutConfig.verticalPaddingBetweenTasks
        val horizontalPadding = layoutConfig.horizontalPaddingBetweenTasks

        // Start in the top-left corner of [layoutBounds].
        var left = layoutBounds.left
        var top = layoutBounds.top

        // Right bound of the narrowest row.
        var minRight = layoutBounds.right
        // Right bound of the widest row.
        var maxRight = layoutBounds.left

        var allWindowsFit = true
        val tallestHeight = taskBounds.maxOfOrNull { it.bounds.height() } ?: 0
        for (i in 0 until numTasks) {
            val taskBounds = taskBounds[i].bounds
            val windowHeight =
                getWindowHeight(taskBounds, optimalWindowHeight, tallestHeight, layoutConfig)

            // Use the height to calculate the width
            val scale = windowHeight / taskBounds.height().toFloat()
            val width = (taskBounds.width() * scale).toInt()
            val optimalRowHeight = optimalWindowHeight + verticalPadding

            if (left + width + horizontalPadding > layoutBounds.right) {
                // Move to the next row if possible.
                minRight = minOf(minRight, left)
                maxRight = maxOf(maxRight, left)
                top += optimalRowHeight

                // Check if the new row reaches the bottom or if the first item in the new
                // row does not fit within the available width.
                if (
                    (top + optimalRowHeight) > layoutBounds.bottom ||
                        layoutBounds.left + width + horizontalPadding > layoutBounds.right
                ) {
                    allWindowsFit = false
                    break
                }
                left = layoutBounds.left
            }

            // Position the current rect.
            outRects[i] =
                RectF(
                    left.toFloat(),
                    top.toFloat(),
                    (left + width).toFloat(),
                    (top + windowHeight).toFloat(),
                )

            // Increment horizontal position.
            left += (width + horizontalPadding)
        }

        // Update the narrowest and widest row width for the last row.
        minRight = minOf(minRight, left)
        maxRight = maxOf(maxRight, left)

        return FitWindowResult(allWindowsFit, outRects, minRight, maxRight)
    }

    /**
     * Height of a window in a row of [rowHeight]. In the desktop arrangement a window keeps part of
     * its size against the tallest one (the square root of the ratio, so a small window stays
     * readable), and is never taller than [DesktopLayoutConfig.maxTaskScale] of its own height.
     */
    private fun getWindowHeight(
        taskBounds: Rect,
        rowHeight: Int,
        tallestHeight: Int,
        layoutConfig: DesktopLayoutConfig,
    ): Int {
        if (!layoutConfig.keepDesktopArrangement || tallestHeight <= 0) {
            return rowHeight
        }
        val sizeRatio = sqrt(taskBounds.height().toFloat() / tallestHeight)
        val ownLimit = taskBounds.height() * layoutConfig.maxTaskScale
        return minOf(rowHeight * sizeRatio, ownLimit).toInt().coerceAtLeast(1)
    }

    /**
     * Places the rows found by [fitWindowRectsInBounds] like the desktop: each row's windows from
     * left to right as they are on the desktop ([originalBounds], index by index with [rects]),
     * windows centered vertically in their row, rows centered in [layoutBounds] with even gaps.
     */
    private fun arrangeRowsLikeDesktop(
        layoutBounds: Rect,
        originalBounds: List<Rect>,
        rects: List<RectF>,
        layoutConfig: DesktopLayoutConfig,
    ) {
        val rows =
            rects.indices.filterNot { rects[it].isEmpty }.groupBy { rects[it].top }.toSortedMap()
        if (rows.isEmpty()) {
            return
        }
        val horizontalPadding = layoutConfig.horizontalPaddingBetweenTasks
        val verticalPadding = layoutConfig.verticalPaddingBetweenTasks
        val rowHeights = rows.values.map { row -> row.maxOf { rects[it].height() } }
        val totalHeight = rowHeights.sum() + (rows.size - 1) * verticalPadding
        var rowTop = layoutBounds.top + (layoutBounds.height() - totalHeight) / 2f
        rows.values.forEachIndexed { rowIndex, row ->
            val rowHeight = rowHeights[rowIndex]
            val orderedRow = row.sortedBy { originalBounds[it].exactCenterX() }
            val rowWidth =
                orderedRow.sumOf { rects[it].width().toDouble() }.toFloat() +
                    (orderedRow.size - 1) * horizontalPadding
            var left = layoutConfig.desktopBounds.exactCenterX() - rowWidth / 2f
            orderedRow.forEach { index ->
                val rect = rects[index]
                rect.offsetTo(left, rowTop + (rowHeight - rect.height()) / 2f)
                left += rect.width() + horizontalPadding
            }
            rowTop += rowHeight + verticalPadding
        }
    }

    /** Centers task windows in the center of Overview. */
    private fun centerTaskWindows(
        layoutBounds: Rect,
        maxBottom: Int,
        outWindowRects: List<RectF>,
        layoutConfig: DesktopLayoutConfig,
    ) {
        if (outWindowRects.isEmpty()) {
            return
        }

        val currentRowUnionRange = RectF(outWindowRects[0])
        var currentRowY = outWindowRects[0].top
        var currentRowFirstItemIndex = 0
        val offsetY = (layoutBounds.bottom - maxBottom) / 2f
        val horizontal_padding =
            if (outWindowRects.size == 1) 0 else layoutConfig.horizontalPaddingBetweenTasks

        // Batch process to center overview desktop task windows within the same row.
        fun batchCenterDesktopTaskWindows(endIndex: Int) {
            // Calculate the shift amount required to center the desktop task items.
            val rangeCenterX =
                (currentRowUnionRange.left + currentRowUnionRange.right + horizontal_padding) / 2f
            val currentDiffX = (layoutBounds.centerX() - rangeCenterX).coerceAtLeast(0f)
            for (j in currentRowFirstItemIndex until endIndex) {
                outWindowRects[j].offset(currentDiffX, offsetY)
            }
        }

        outWindowRects.forEachIndexed { index, rect ->
            if (rect.top != currentRowY) {
                // As a new row begins processing, batch-shift the previous row's rects
                // and reset its parameters.
                batchCenterDesktopTaskWindows(index)
                currentRowUnionRange.set(rect)
                currentRowY = rect.top
                currentRowFirstItemIndex = index
            }

            // Extend the range by adding the [rect]'s width and extra in-between items
            // spacing.
            currentRowUnionRange.right = rect.right
        }

        // Post-processing rects in the last row.
        batchCenterDesktopTaskWindows(outWindowRects.size)
    }

    /** Returns true if all task windows can fit in one row. */
    private fun canFitInOneRow(resultRect: List<RectF>): Boolean {
        val visibleRects = resultRect.filter { !it.isEmpty }
        if (visibleRects.isEmpty()) {
            return true
        }

        val firstTop = visibleRects.first().top
        return visibleRects.all { it.top == firstTop }
    }
}
