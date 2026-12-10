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
package com.android.launcher3.icons

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import android.util.Xml
import androidx.preference.ListPreference
import androidx.preference.PreferenceDataStore
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.graphics.ThemeManager
import java.util.concurrent.ConcurrentHashMap
import java.util.function.Supplier
import kotlin.math.roundToInt
import org.xmlpull.v1.XmlPullParser

/**
 * A third-party icon pack in the common ADW/Nova format: an app with an activity for one of
 * [ACTIONS] and an appfilter.xml, in res/xml or in assets, that maps "ComponentInfo{pkg/cls}" to
 * its drawables. The apps it does not draw get their own icon scaled by its "scale", cut by its
 * "iconmask", over one of its "iconback" images and under its "iconupon".
 *
 * Chosen in the home settings ([IconPackSettings]); [ThemeManager] keeps the chosen one in its
 * icon state, so a change reloads the icon cache like a theme change does.
 */
class IconPack(private val context: Context, val packageName: String) {

    private class AppFilter(
        val components: Map<ComponentName, String>,
        val packages: Map<String, String>,
        val backs: List<String>,
        val mask: String?,
        val upon: String?,
        val scale: Float,
    ) {
        val hasFallback = backs.isNotEmpty() || mask != null || upon != null
    }

    private val res: Resources? by lazy {
        try {
            context.packageManager.getResourcesForApplication(packageName)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
    }

    private val appFilter: AppFilter by lazy { readAppFilter() }

    private val drawableIds = ConcurrentHashMap<String, Int>()

    /**
     * The icon of [component]: the pack's own, else the app's [original] drawn on the pack's
     * fallback images, else the app's [original] as it is.
     */
    fun getIcon(component: ComponentName, dpi: Int, original: Supplier<Drawable?>): Drawable? =
        iconOrFallback(
            appFilter.components[component] ?: appFilter.packages[component.packageName],
            component.hashCode(),
            dpi,
            original,
        )

    /** The icon of a whole app, by its package: see [getIcon]. */
    fun getIcon(pkg: String, dpi: Int, original: Supplier<Drawable?>): Drawable? =
        iconOrFallback(appFilter.packages[pkg], pkg.hashCode(), dpi, original)

    private fun iconOrFallback(
        drawableName: String?,
        seed: Int,
        dpi: Int,
        original: Supplier<Drawable?>,
    ): Drawable? {
        drawableName?.let { loadDrawable(it, dpi) }?.let { return PackIconDrawable(it) }
        val icon = original.get() ?: return null
        // A live clock or calendar keeps its own drawing: flattening it would stop it.
        if (!appFilter.hasFallback || icon is BitmapInfo.Extender) return icon
        return drawOnFallback(icon, seed, dpi) ?: icon
    }

    private fun drawOnFallback(icon: Drawable, seed: Int, dpi: Int): Drawable? {
        val filter = appFilter
        val back =
            filter.backs.takeIf { it.isNotEmpty() }?.let {
                loadDrawable(it[Math.floorMod(seed, it.size)], dpi)
            }
        val mask = filter.mask?.let { loadDrawable(it, dpi) }
        val upon = filter.upon?.let { loadDrawable(it, dpi) }
        if (back == null && mask == null && upon == null) return null
        val size =
            listOfNotNull(back, mask, upon).maxOf { it.intrinsicWidth }.takeIf { it > 0 }
                ?: FALLBACK_SIZE

        val app = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(app).run {
            val inset = (size * (1 - filter.scale) / 2).roundToInt()
            icon.setBounds(inset, inset, size - inset, size - inset)
            icon.draw(this)
            mask?.let {
                // What the mask covers is cut out of the app's icon.
                it.setBounds(0, 0, size, size)
                val cut = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) }
                saveLayer(null, cut)
                it.draw(this)
                restore()
            }
        }

        val result = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        Canvas(result).run {
            back?.let {
                it.setBounds(0, 0, size, size)
                it.draw(this)
            }
            drawBitmap(app, 0f, 0f, null)
            upon?.let {
                it.setBounds(0, 0, size, size)
                it.draw(this)
            }
        }
        app.recycle()
        return PackIconDrawable(BitmapDrawable(context.resources, result))
    }

    private fun loadDrawable(name: String, dpi: Int): Drawable? {
        val r = res ?: return null
        val id = drawableIds.getOrPut(name) { r.getIdentifier(name, "drawable", packageName) }
        if (id == 0) return null
        return try {
            r.getDrawableForDensity(id, dpi, null)
        } catch (e: Resources.NotFoundException) {
            null
        }
    }

    private fun readAppFilter(): AppFilter {
        val filter =
            try {
                withParser("appfilter") { read(it) }
            } catch (e: Exception) {
                Log.w(TAG, "No usable appfilter.xml in $packageName", e)
                null
            }
        return filter ?: EMPTY
    }

    /** Runs [block] on the pack's res/xml or assets file called [name], null when it has none. */
    private fun <T> withParser(name: String, block: (XmlPullParser) -> T): T? {
        val r = res ?: return null
        val id = r.getIdentifier(name, "xml", packageName)
        if (id != 0) return r.getXml(id).use(block)
        return r.assets.open("$name.xml").use { stream ->
            block(Xml.newPullParser().apply { setInput(stream, null) })
        }
    }

    /**
     * The drawable of this pack that is its own match for [component], null when it has none.
     * Without it the app's icon is drawn on the pack's fallback images.
     */
    fun findMatch(component: ComponentName): String? =
        appFilter.components[component] ?: appFilter.packages[component.packageName]

    /** The icon [name] as the pack drew it, to show in a list; null when the pack has no such. */
    fun loadIcon(name: String, dpi: Int): Drawable? = loadDrawable(name, dpi)

    /**
     * Every icon the pack offers: the ones in its drawable.xml (or the appfilter when it has none)
     * that exist as drawables, by name.
     */
    fun listIcons(): List<String> {
        val r = res ?: return emptyList()
        val listed =
            try {
                withParser("drawable") { parser -> parser.readDrawableNames() }
            } catch (e: Exception) {
                null
            }
        val names = listed.orEmpty() + appFilter.components.values
        return names
            .distinct()
            .filter { r.getIdentifier(it, "drawable", packageName) != 0 }
            .sortedBy { it.lowercase() }
    }

    /** The drawable attribute of every item of a drawable.xml. */
    private fun XmlPullParser.readDrawableNames(): List<String> {
        val names = ArrayList<String>()
        var type = eventType
        while (type != XmlPullParser.END_DOCUMENT) {
            if (type == XmlPullParser.START_TAG && name == "item") {
                getAttributeValue(null, "drawable")?.takeIf(String::isNotBlank)?.let(names::add)
            }
            type = next()
        }
        return names
    }

    private fun read(parser: XmlPullParser): AppFilter {
        val components = HashMap<ComponentName, String>()
        val packages = HashMap<String, String>()
        val backs = ArrayList<String>()
        var mask: String? = null
        var upon: String? = null
        var scale = 1f
        var type = parser.eventType
        while (type != XmlPullParser.END_DOCUMENT) {
            if (type == XmlPullParser.START_TAG) {
                when (parser.name) {
                    "item" -> parser.readItem()?.let { (component, drawable) ->
                        components.putIfAbsent(component, drawable)
                        packages.putIfAbsent(component.packageName, drawable)
                    }
                    "iconback" -> backs += parser.images()
                    "iconmask" -> mask = parser.images().firstOrNull() ?: mask
                    "iconupon" -> upon = parser.images().firstOrNull() ?: upon
                    "scale" ->
                        scale =
                            parser.getAttributeValue(null, "factor")?.toFloatOrNull()?.takeIf {
                                it > 0f
                            } ?: scale
                }
            }
            type = parser.next()
        }
        return AppFilter(components, packages, backs, mask, upon, scale)
    }

    /** An item's component and drawable; null for the entries that are not an app's activity. */
    private fun XmlPullParser.readItem(): Pair<ComponentName, String>? {
        val drawable =
            getAttributeValue(null, "drawable")?.takeIf(String::isNotBlank) ?: return null
        val component =
            getAttributeValue(null, "component")
                ?.trim()
                ?.removePrefix("ComponentInfo{")
                ?.removeSuffix("}")
                ?.let(ComponentName::unflattenFromString) ?: return null
        return component to drawable
    }

    /** The img1, img2... attributes of iconback, iconmask and iconupon. */
    private fun XmlPullParser.images(): List<String> =
        (0 until attributeCount)
            .filter { getAttributeName(it).startsWith("img") }
            .mapNotNull { getAttributeValue(it).takeIf(String::isNotBlank) }

    /**
     * Keeps a pack's icon as the pack drew it. Being an adaptive icon, the icon factory neither
     * puts it on a plate nor gives it the shape's shadow; it draws the whole image.
     */
    private class PackIconDrawable(private val icon: Drawable) :
        AdaptiveIconDrawable(ColorDrawable(Color.TRANSPARENT), icon) {

        override fun draw(canvas: Canvas) {
            icon.bounds = bounds
            icon.draw(canvas)
        }

        override fun getIconMask(): Path = Path()
    }

    companion object {
        private const val TAG = "IconPack"
        private const val FALLBACK_SIZE = 192

        private val EMPTY = AppFilter(emptyMap(), emptyMap(), emptyList(), null, null, 1f)

        /** The intents icon packs answer to, from ADW, Nova and the launchers that copied them. */
        private val ACTIONS =
            listOf(
                "org.adw.launcher.THEMES",
                "com.novalauncher.THEME",
                "com.teslacoilsw.launcher.THEME",
                "com.anddoes.launcher.THEME",
                "com.gau.go.launcherex.theme",
                "com.fede.launcher.THEME_ICONPACK",
            )

        /** The installed icon packs, as package name to label, by label. */
        @JvmStatic
        fun findInstalled(context: Context): List<Pair<String, CharSequence>> {
            val pm = context.packageManager
            return ACTIONS.asSequence()
                .flatMap { pm.queryIntentActivities(Intent(it), 0).asSequence() }
                .map { it.activityInfo.applicationInfo }
                .distinctBy { it.packageName }
                .map { it.packageName to it.loadLabel(pm) }
                .sortedBy { it.second.toString().lowercase() }
                .toList()
        }

        /** [icon] kept as it is drawn, as a pack's icon is: for an icon the user picked. */
        @JvmStatic fun flat(icon: Drawable): Drawable = PackIconDrawable(icon)

        /**
         * What identifies the icons of [pkg] as installed now, for the icon state: empty when
         * there is no pack or it is not installed, so the system icons are used.
         */
        @JvmStatic
        fun stateKey(context: Context, pkg: String): String {
            if (pkg.isEmpty()) return ""
            return try {
                "|iconpack:$pkg:" + context.packageManager.getPackageInfo(pkg, 0).lastUpdateTime
            } catch (e: PackageManager.NameNotFoundException) {
                ""
            }
        }
    }
}

/**
 * "Icon pack" in the home settings: System default or one of the installed icon packs. The
 * choice lives in [ThemeManager.PREF_ICON_PACK], which [ThemeManager] listens to.
 */
object IconPackSettings {

    const val KEY = "pref_icon_pack"

    /** Fills [list] with System default and the installed icon packs. */
    @JvmStatic
    fun bind(list: ListPreference): Boolean {
        val context = list.context
        val packs = IconPack.findInstalled(context)
        list.setEntries(
            (listOf<CharSequence>(context.getString(R.string.icon_pack_system_default)) +
                    packs.map { it.second })
                .toTypedArray()
        )
        val values = listOf("") + packs.map { it.first }
        list.setEntryValues(values.toTypedArray<CharSequence>())
        val store = PackStore(LauncherPrefs.get(context), values)
        list.preferenceDataStore = store
        list.setValue(store.getString(list.key, null))
        return true
    }

    /** Backs the list with the launcher's choice; a pack no longer installed shows as default. */
    private class PackStore(private val prefs: LauncherPrefs, private val values: List<String>) :
        PreferenceDataStore() {

        override fun getString(key: String, defValue: String?): String =
            prefs.get(ThemeManager.PREF_ICON_PACK).takeIf { it in values } ?: ""

        override fun putString(key: String, value: String?) {
            prefs.put(ThemeManager.PREF_ICON_PACK to (value ?: ""))
        }
    }
}
