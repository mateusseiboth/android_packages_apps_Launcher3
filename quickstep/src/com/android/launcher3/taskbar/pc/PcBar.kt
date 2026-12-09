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

import android.app.ActivityTaskManager
import android.app.TaskStackListener
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.RemoteException
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.android.launcher3.BubbleTextView
import com.android.launcher3.DeviceProfile
import com.android.launcher3.R
import com.android.launcher3.model.data.TaskItemInfo
import com.android.launcher3.taskbar.TaskbarActivityContext
import com.android.launcher3.taskbar.customization.TaskbarContainer
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.launcher3.util.Executors.getTaskbarUiThread
import com.android.launcher3.views.IconButtonView
import com.android.quickstep.util.SingleTask
import com.android.systemui.shared.system.ActivityManagerWrapper
import java.util.Collections
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * The look of a PC's taskbar (desktop form factor): the sizes, colors and places of the concept
 * approved for the bars, for each [PcBarMode]. The taskbar's own classes ask it where they would
 * otherwise use the phone and tablet values, so the PC's look stays in this package.
 *
 * Surfaces are solid: no translucency and no blur, which would cost a full screen pass per frame.
 */
class PcBar(private val context: TaskbarActivityContext, val mode: PcBarMode) {

    private val density = context.resources.displayMetrics.density

    private fun px(dp: Float): Int = (dp * density).roundToInt()

    private val isClassic = mode == PcBarMode.CLASSIC

    val barHeightPx = px(mode.barHeightDp.toFloat())
    val bottomGapPx = px(mode.bottomGapDp.toFloat())

    /** Space the taskbar takes at the screen's bottom: the bar and the gap under it. */
    val taskbarHeightPx: Int
        get() = barHeightPx + bottomGapPx

    private val sideInsetPx = if (mode == PcBarMode.SINGLE) px(10f) else 0
    private val cornerRadiusPx = px(16f).toFloat()
    private val paddingPx = px(if (isClassic) 6f else 8f)
    // Between the groups of a dock: a gap, a 1 dp line with 4 dp on each side, a gap.
    private val groupGapPx = px(6f)
    private val dividerSlotPx = px(9f)
    private val dividerHeightPx = px(24f).toFloat()
    private val lineWidthPx = max(1, px(1f)).toFloat()
    private val shadowBlurPx = px(18f).toFloat()
    private val shadowOffsetPx = px(6f).toFloat()

    /** App buttons: a 46 dp tile holding a 30 dp icon (40 and 26 in the classic layout). */
    val tileSizeDp = if (isClassic) 40 else 46

    /** Size of the icon bitmap whose visible part is 30 dp (26 in the classic layout). */
    val iconSpecDp = if (isClassic) 28 else 33
    val iconSizePx = px(iconSpecDp.toFloat())

    /** Half of the space between two app buttons. */
    val tileMarginPx = px(if (isClassic) 2f else 1f)
    private val tileRadiusPx = px(if (isClassic) 10f else 12f).toFloat()
    private val markHeightPx = px(3f).toFloat()
    private val markShortPx = px(6f).toFloat()
    private val markLongPx = px(16f).toFloat()
    private val markBottomPx = px(if (isClassic) 2f else 3f).toFloat()

    private val tilePx = px(tileSizeDp.toFloat())

    val dividerButtonWidthPx = dividerSlotPx

    /** The apps button takes an app button's place; its glyph is as big as an app icon. */
    val appsButtonWidthPx = tilePx
    private val iconVisualDp = if (isClassic) 26f else 30f
    // The Start glyph (ic_taskbar_all_apps_start) fills about 81% of its box.
    val appsGlyphSizePx = px(iconVisualDp / START_GLYPH_FILL)

    /**
     * Background of the apps button: transparent, an app icon's size in the theme's highlight
     * while the app list is open (the button's background tint).
     */
    fun createAppsButtonBackground(): Drawable {
        val inset = max(0, (tilePx - px(iconVisualDp)) / 2 - px(3f))
        val square =
            GradientDrawable().apply {
                setColor(Color.WHITE)
                cornerRadius = tileRadiusPx
            }
        return android.graphics.drawable.InsetDrawable(square, inset)
    }

    // Back, Home and Overview are tiles like the apps, spaced like them, on the same center line.
    private val navGroupHeightPx = tilePx
    private val navButtonSizePx = tilePx
    private val navButtonGapPx = tileMarginPx * 2
    private val classicNavPaddingPx = px(4f)

    val surfaceColor = context.getColor(R.color.pc_bar_surface)
    val lineColor = context.getColor(R.color.pc_bar_line)
    val chipColor = context.getColor(R.color.pc_bar_chip)
    val chipHoverColor = context.getColor(R.color.pc_bar_chip_hover)
    val textColor = context.getColor(R.color.pc_bar_text)
    val mutedColor = context.getColor(R.color.pc_bar_muted)
    val accentColor = context.getColor(R.color.pc_bar_accent)
    val accentSoftColor = context.getColor(R.color.pc_bar_accent_soft)

    /** Behind the buttons: their pill, or the bar itself in the classic layout. */
    val navBackgroundColor = if (isClassic) surfaceColor else chipColor

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = lineWidthPx
            color = lineColor
        }
    private val barRect = RectF()

    // Dock: where the bar's ends and the lines between its groups are, from the last layout.
    private var dockLeft = 0f
    private var dockRight = 0f
    private val dividerXs = FloatArray(2)
    private var dividerCount = 0
    private var publishedStatusEnd = Int.MIN_VALUE

    private var taskbarView: View? = null
    private var navContainer: View? = null

    /** CapivaConnect's button ([PcPhoneButton]), first of the buttons, when the taskbar has it. */
    var phoneButton: View? = null

    // The app buttons styled here, to draw them again when the focused task changes.
    private val tiles = Collections.newSetFromMap(WeakHashMap<BubbleTextView, Boolean>())
    private var focusedTaskId = INVALID_TASK_ID
    private var isListeningToFocus = false
    private val focusListener =
        object : TaskStackListener() {
            override fun onTaskFocusChanged(taskId: Int, focused: Boolean) {
                getTaskbarUiThread().execute { setFocusedTask(taskId, focused) }
            }
        }

    /** The taskbar's own device profile: its height is the bar's and the gap's. */
    fun applyTaskbarHeight(deviceProfile: DeviceProfile) {
        val profile = deviceProfile.taskbarProfile
        if (profile.height == 0 || profile.height == taskbarHeightPx) return
        deviceProfile.taskbarProfile = profile.copy(height = taskbarHeightPx)
    }

    /** Top of the app buttons in the taskbar view, centered on the bar above the gap. */
    fun getIconTopPx(viewHeight: Int, iconHeight: Int): Int =
        viewHeight - bottomGapPx - barHeightPx + (barHeightPx - iconHeight) / 2

    // ---- Background ----

    /** Draws the bar on the taskbar window's [canvas], [alpha] being the taskbar's background's. */
    fun drawBackground(canvas: Canvas, alpha: Int) {
        if (alpha == 0) return
        val bottom = (canvas.height - bottomGapPx).toFloat()
        val top = bottom - barHeightPx
        fillPaint.color = surfaceColor
        fillPaint.alpha = alpha
        linePaint.alpha = alpha
        if (!mode.isFloating) {
            fillPaint.clearShadowLayer()
            canvas.drawRect(0f, top, canvas.width.toFloat(), bottom, fillPaint)
            val lineY = top + lineWidthPx / 2
            canvas.drawLine(0f, lineY, canvas.width.toFloat(), lineY, linePaint)
            return
        }
        if (mode.isDock) {
            if (dockRight <= dockLeft) return
            barRect.set(dockLeft, top, dockRight, bottom)
        } else {
            barRect.set(sideInsetPx.toFloat(), top, (canvas.width - sideInsetPx).toFloat(), bottom)
        }
        // A short shadow under a solid bar (0 6 18 at 22% of black); no blur behind it.
        fillPaint.setShadowLayer(
            shadowBlurPx,
            0f,
            shadowOffsetPx,
            Color.argb((SHADOW_ALPHA * alpha).roundToInt(), 0, 0, 0),
        )
        canvas.drawRoundRect(barRect, cornerRadiusPx, cornerRadiusPx, fillPaint)
        fillPaint.clearShadowLayer()
        val half = lineWidthPx / 2
        barRect.inset(half, half)
        canvas.drawRoundRect(barRect, cornerRadiusPx - half, cornerRadiusPx - half, linePaint)
        val lineTop = top + (barHeightPx - dividerHeightPx) / 2
        for (i in 0 until dividerCount) {
            canvas.drawLine(dividerXs[i], lineTop, dividerXs[i], lineTop + dividerHeightPx, linePaint)
        }
    }

    // ---- Dock layout ----

    private fun navWidth(): Int = navContainer?.takeIf { it.visibility == View.VISIBLE }?.width ?: 0

    private val groupJointPx: Int
        get() = groupGapPx * 2 + dividerSlotPx

    private val statusWidthPx: Int
        get() = if (mode == PcBarMode.SINGLE_DOCK) context.classicStatusWidthPx else 0

    /** A group after the apps, with the line before it, or nothing when it is empty. */
    private fun groupWidth(width: Int): Int = if (width > 0) width + groupJointPx else 0

    /** What follows the apps in a dock: the status area (single bar), then the buttons. */
    private fun rightExtra(): Int = groupWidth(statusWidthPx) + groupWidth(navWidth())

    /**
     * How far the apps move left of the screen's center: in a dock the whole group (apps, status
     * and buttons) is centered, not only the apps.
     */
    fun getIconsCenterShiftPx(): Int = if (mode.isDock) -rightExtra() / 2 else 0

    /**
     * The apps were laid out from [iconsLeft] to [iconsRight]: the dock's ends, its lines, the
     * buttons and SystemUI's status window follow them.
     */
    fun onIconsLaidOut(view: View, iconsLeft: Int, iconsRight: Int) {
        taskbarView = view
        if (!mode.isDock) return
        var count = 0
        val dividerCenter = groupGapPx + dividerSlotPx / 2f
        var end = iconsRight
        if (statusWidthPx > 0) {
            dividerXs[count++] = end + dividerCenter
            end += groupWidth(statusWidthPx)
            publishStatusEnd(view.width - end)
        }
        val nav = navWidth()
        if (nav > 0) {
            dividerXs[count++] = end + dividerCenter
            placeNav(end + groupJointPx)
            end += groupWidth(nav)
        }
        dockLeft = (iconsLeft - paddingPx).toFloat()
        dockRight = (end + paddingPx).toFloat()
        dividerCount = count
        context.dragLayer.invalidate()
    }

    // The dock's buttons start here; a margin, since the bubble bar's code owns their translation.
    private var navStartPx = 0

    private fun placeNav(left: Int) {
        val nav = navContainer ?: return
        if (navStartPx == left) return
        navStartPx = left
        val params = nav.layoutParams as? FrameLayout.LayoutParams ?: return
        params.marginStart = left
        nav.post { nav.layoutParams = params }
    }

    /**
     * SystemUI's status window ends where the dock's status area ends: it reads the distance from
     * the screen's right edge (Settings.System pc_dock_status_end_px).
     */
    private fun publishStatusEnd(endPx: Int) {
        if (endPx == publishedStatusEnd) return
        publishedStatusEnd = endPx
        Settings.System.putInt(context.contentResolver, DOCK_STATUS_END, endPx)
    }

    // ---- Navigation buttons ----

    /** Where the group of Back, Home and Overview sits in the taskbar. */
    fun applyNavContainerParams(params: FrameLayout.LayoutParams) {
        val isAtStart = mode == PcBarMode.SINGLE || mode.isDock
        params.height = navGroupHeightPx
        // Centered on the bar, which sits the gap above the window's bottom.
        params.bottomMargin = bottomGapPx + (barHeightPx - navGroupHeightPx) / 2
        params.gravity = (if (isAtStart) Gravity.START else Gravity.END) or Gravity.BOTTOM
        params.marginStart =
            when {
                mode == PcBarMode.SINGLE -> sideInsetPx + paddingPx
                mode.isDock -> navStartPx
                else -> 0
            }
        params.marginEnd = if (isAtStart) 0 else paddingPx
    }

    /** The buttons in one pill, or after a line in the classic layout, with the concept's glyphs. */
    fun styleNavButtons(container: LinearLayout) {
        attachNavContainer(container)
        phoneButton?.let { placeFirst(container, it) }
        if (isClassic) {
            container.background = LeftLineDrawable(lineColor, lineWidthPx)
            container.setPaddingRelative(classicNavPaddingPx * 2, 0, 0, 0)
        } else {
            container.background =
                GradientDrawable().apply {
                    setColor(chipColor)
                    cornerRadius = navGroupHeightPx / 2f
                }
            container.setPadding(0, 0, 0, 0)
        }
        for (i in 0 until container.childCount) {
            val button = container.getChildAt(i)
            val params = button.layoutParams as LinearLayout.LayoutParams
            params.width = navButtonSizePx
            params.height = navButtonSizePx
            params.marginStart = if (i == 0) 0 else navButtonGapPx
            params.marginEnd = 0
            params.gravity = Gravity.CENTER_VERTICAL
            button.layoutParams = params
            val glyph =
                when (button.id) {
                    R.id.back -> R.drawable.ic_pc_bar_back
                    R.id.home -> R.drawable.ic_pc_bar_home
                    R.id.recent_apps -> R.drawable.ic_pc_bar_overview
                    R.id.pc_phone_hub_button -> R.drawable.ic_pc_bar_phone
                    else -> 0
                }
            if (glyph != 0) (button as? ImageView)?.setImageResource(glyph)
        }
    }

    // The layout of the 3 buttons puts back only them: the phone goes back in front.
    private fun placeFirst(container: LinearLayout, button: View) {
        if (container.indexOfChild(button) == 0) return
        (button.parent as? ViewGroup)?.removeView(button)
        container.addView(button, 0)
    }

    private fun attachNavContainer(container: View) {
        if (navContainer === container) return
        navContainer = container
        // A dock places the apps around the buttons' width: lay them out again when it changes.
        container.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (mode.isDock && r - l != or - ol) taskbarView?.requestLayout()
        }
    }

    // ---- Divider ----

    /** The line between the apps button and the apps: 1 dp wide, 24 dp tall. */
    fun styleDivider(divider: IconButtonView) {
        divider.setIconDrawable(ColorDrawable(Color.TRANSPARENT))
        divider.background = CenterLineDrawable(lineColor, lineWidthPx, dividerHeightPx)
        divider.backgroundTintList = null
        divider.setPadding(0, 0, 0, 0)
        divider.width = dividerButtonWidthPx
        divider.height = px(tileSizeDp.toFloat())
    }

    // ---- App buttons ----

    /** An app button joining the taskbar: the concept's icon size, tile and marks. */
    fun styleAppIcon(child: View) {
        if (child !is BubbleTextView || child is TaskbarContainer) return
        child.setIconSize(iconSizePx)
        if (child.background !is TileDrawable) child.background = TileDrawable(child)
        tiles += child
        listenToFocus()
    }

    private fun taskIdOf(icon: BubbleTextView): Int =
        when (val tag = icon.tag) {
            is TaskItemInfo -> tag.taskId
            is SingleTask -> tag.task.key.id
            else -> INVALID_TASK_ID
        }

    private fun isFocused(icon: BubbleTextView): Boolean =
        focusedTaskId != INVALID_TASK_ID && taskIdOf(icon) == focusedTaskId

    private fun setFocusedTask(taskId: Int, focused: Boolean) {
        val newId =
            when {
                focused -> taskId
                taskId == focusedTaskId -> INVALID_TASK_ID
                else -> return
            }
        if (newId == focusedTaskId) return
        focusedTaskId = newId
        tiles.forEach { it.invalidate() }
    }

    /** Follows the focused task; the first value is the top task when the taskbar starts. */
    private fun listenToFocus() {
        if (isListeningToFocus) return
        isListeningToFocus = true
        UI_HELPER_EXECUTOR.execute {
            try {
                ActivityTaskManager.getService().registerTaskStackListener(focusListener)
            } catch (e: RemoteException) {
                Log.w(TAG, "No task focus changes", e)
            }
            val top = ActivityManagerWrapper.getInstance().getRunningTask()?.taskId
            if (top != null) getTaskbarUiThread().execute { setFocusedTask(top, true) }
        }
    }

    fun onDestroy() {
        if (!isListeningToFocus) return
        UI_HELPER_EXECUTOR.execute {
            try {
                ActivityTaskManager.getService().unregisterTaskStackListener(focusListener)
            } catch (e: RemoteException) {
                Log.w(TAG, "Task focus listener not removed", e)
            }
        }
    }

    /**
     * Background of an app button: the tile while the app has the focus or the pointer is over
     * it, and the mark under the icon: short and grey for an open app, long in the accent color for
     * the focused one.
     */
    private inner class TileDrawable(private val icon: BubbleTextView) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rect = RectF()
        private var isHovered = false

        override fun draw(canvas: Canvas) {
            val focused = isFocused(icon)
            val b = bounds
            if (focused || isHovered) {
                paint.color = if (focused) chipColor else chipHoverColor
                rect.set(b)
                canvas.drawRoundRect(rect, tileRadiusPx, tileRadiusPx, paint)
            }
            val state = icon.runningAppState
            if (state == null || state == BubbleTextView.RunningAppState.NOT_RUNNING) return
            val width = if (focused) markLongPx else markShortPx
            paint.color = if (focused) accentColor else mutedColor
            val bottom = b.bottom - markBottomPx
            val radius = markHeightPx / 2
            canvas.drawRoundRect(
                b.exactCenterX() - width / 2,
                bottom - markHeightPx,
                b.exactCenterX() + width / 2,
                bottom,
                radius,
                radius,
                paint,
            )
        }

        override fun isStateful() = true

        override fun onStateChange(state: IntArray): Boolean {
            val hovered = state.contains(android.R.attr.state_hovered)
            if (hovered == isHovered) return false
            isHovered = hovered
            return true
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** A vertical line at the center of the bounds. */
    private class CenterLineDrawable(color: Int, width: Float, private val height: Float) :
        Drawable() {
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                strokeWidth = width
            }

        override fun draw(canvas: Canvas) {
            val x = bounds.exactCenterX()
            val top = bounds.exactCenterY() - height / 2
            canvas.drawLine(x, top, x, top + height, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /** A vertical line along the left edge of the bounds. */
    private class LeftLineDrawable(color: Int, private val width: Float) : Drawable() {
        private val paint =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color
                strokeWidth = width
            }

        override fun draw(canvas: Canvas) {
            val x = bounds.left + width / 2
            canvas.drawLine(x, bounds.top.toFloat(), x, bounds.bottom.toFloat(), paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    companion object {
        private const val TAG = "PcBar"
        private const val INVALID_TASK_ID = -1
        private const val SHADOW_ALPHA = 0.22f
        private const val START_GLYPH_FILL = 0.81f

        /** Settings.System, read by SystemUI: see [publishStatusEnd]. */
        const val DOCK_STATUS_END = "pc_dock_status_end_px"
    }
}
