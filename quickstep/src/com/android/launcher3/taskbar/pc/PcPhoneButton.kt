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

import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.provider.Settings
import android.widget.ImageView
import com.android.launcher3.R
import com.android.launcher3.taskbar.TaskbarActivityContext
import com.android.launcher3.util.Executors.getTaskbarUiThread
import com.android.quickstep.SystemUiProxy
import kotlin.math.roundToInt

/**
 * CapivaConnect's button on a PC's taskbar: first of the bar's buttons, in every layout, while the
 * app's main switch is on (Settings.Secure capiva_connect_enabled; the taskbar is made again when
 * it changes). A click asks SystemUI to open the phone panel above the button
 * (ISystemUiProxy.togglePhoneHub). A dot says the phone is connected, in the attention color when
 * its battery runs low; the glyph fades while the paired phone is out of reach. SystemUI tells how
 * the phone is in Settings.Secure pc_phone_hub_badge.
 */
class PcPhoneButton(
    private val context: TaskbarActivityContext,
    private val pcBar: PcBar,
    private val view: ImageView,
) {
    private val density = context.resources.displayMetrics.density
    private val dot = DotDrawable()
    private val location = IntArray(2)

    private val badgeObserver =
        object : ContentObserver(getTaskbarUiThread().handler) {
            override fun onChange(selfChange: Boolean) = showBadge(readBadge())
        }

    init {
        view.setOnClickListener { togglePanel() }
        view.overlay.add(dot)
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeDot() }
        context.contentResolver.registerContentObserver(
            Settings.Secure.getUriFor(BADGE),
            false,
            badgeObserver,
        )
        showBadge(readBadge())
    }

    fun onDestroy() {
        context.contentResolver.unregisterContentObserver(badgeObserver)
    }

    /** The panel opens above the bar, centered on the button: SystemUI gets the bar's top. */
    private fun togglePanel() {
        view.getLocationOnScreen(location)
        val centerY = location[1] + view.height / 2
        val bounds =
            Rect(
                location[0],
                centerY - pcBar.barHeightPx / 2,
                location[0] + view.width,
                centerY + pcBar.barHeightPx / 2,
            )
        SystemUiProxy.INSTANCE.get(context).togglePhoneHub(context.displayId, bounds)
    }

    private fun readBadge(): Int = Settings.Secure.getInt(context.contentResolver, BADGE, BADGE_NONE)

    private fun showBadge(badge: Int) {
        val isConnected = badge >= 0 || badge == BADGE_CONNECTED
        dot.isShown = isConnected
        dot.color =
            if (badge in 0..LOW_BATTERY) context.getColor(R.color.pc_bar_attention) else pcBar.accentColor
        dot.invalidateSelf()
        view.imageAlpha = if (badge == BADGE_AWAY) AWAY_IMAGE_ALPHA else OPAQUE
        val label = labelOf(badge)
        view.contentDescription = label
        view.tooltipText = label
    }

    private fun labelOf(badge: Int): String =
        when {
            badge >= 0 -> context.getString(R.string.pc_phone_hub_battery, badge)
            badge == BADGE_CONNECTED -> context.getString(R.string.pc_phone_hub_connected)
            badge == BADGE_AWAY -> context.getString(R.string.pc_phone_hub_away)
            else -> context.getString(R.string.pc_phone_hub_label)
        }

    // The glyph is centered in the button: the dot sits at the phone's top right corner.
    private fun placeDot() {
        val radius = ((DOT_RADIUS_DP + DOT_RING_DP) * density).roundToInt()
        val x = view.width / 2 + (DOT_OFFSET_X_DP * density).roundToInt()
        val y = view.height / 2 - (DOT_OFFSET_Y_DP * density).roundToInt()
        dot.setBounds(x - radius, y - radius, x + radius, y + radius)
    }

    /** The connection dot, in a ring of the buttons' background that keeps it off the glyph. */
    private inner class DotDrawable : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var isShown = false
        var color = 0

        override fun draw(canvas: Canvas) {
            if (!isShown) return
            val cx = bounds.exactCenterX()
            val cy = bounds.exactCenterY()
            paint.color = pcBar.navBackgroundColor
            canvas.drawCircle(cx, cy, bounds.width() / 2f, paint)
            paint.color = color
            canvas.drawCircle(cx, cy, DOT_RADIUS_DP * density, paint)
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

    private companion object {
        /** A copy of SystemUI's PcBarSettings.PHONE_HUB_BADGE and its values: change both together. */
        const val BADGE = "pc_phone_hub_badge"
        const val BADGE_NONE = -1
        const val BADGE_AWAY = -2
        const val BADGE_CONNECTED = -3

        const val LOW_BATTERY = 15
        const val OPAQUE = 255
        const val AWAY_IMAGE_ALPHA = 140
        const val DOT_RADIUS_DP = 3f
        const val DOT_RING_DP = 1.5f
        const val DOT_OFFSET_X_DP = 4.5f
        const val DOT_OFFSET_Y_DP = 6.5f
    }
}
