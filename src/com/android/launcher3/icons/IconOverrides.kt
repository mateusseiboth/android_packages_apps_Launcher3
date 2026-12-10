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
import android.content.Intent.ACTION_PACKAGE_ADDED
import android.content.Intent.ACTION_PACKAGE_CHANGED
import android.content.Intent.ACTION_PACKAGE_REMOVED
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.UserHandle
import android.os.UserManager
import android.util.Log
import com.android.launcher3.InvariantDeviceProfile
import com.android.launcher3.dagger.ApplicationContext
import com.android.launcher3.dagger.LauncherAppSingleton
import com.android.launcher3.graphics.ThemeManager
import com.android.launcher3.icons.BaseIconFactory.IconOptions
import com.android.launcher3.icons.LauncherIcons.IconPool
import com.android.launcher3.util.DaggerSingletonTracker
import com.android.launcher3.util.Executors.MAIN_EXECUTOR
import com.android.launcher3.util.SimpleBroadcastReceiver
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import org.json.JSONObject

/** Where the icon of an app edited by the user comes from. */
object IconSource {
    /** The icon the launcher shows without an edit: the global icon pack's or the app's own. */
    const val DEFAULT = "default"

    /** The icon the app ships, even when a global icon pack is chosen. */
    const val APP = "app"

    /** One icon of an installed icon pack. */
    const val PACK = "pack"

    /** An image the user chose, kept in the launcher's own storage. */
    const val IMAGE = "image"
}

/**
 * What the user changed of one app: its [label] (null keeps the app's own) and its icon, by
 * [source]. [pack] and [drawable] say which icon of which pack, [file] the stored image.
 */
data class IconOverride(
    val label: String?,
    val source: String,
    val pack: String? = null,
    val drawable: String? = null,
    val file: String? = null,
) {
    val isEmpty: Boolean
        get() = label == null && source == IconSource.DEFAULT

    fun toJson(): String =
        JSONObject()
            .put(LABEL, label)
            .put(SOURCE, source)
            .put(PACK, pack)
            .put(DRAWABLE, drawable)
            .put(FILE, file)
            .toString()

    companion object {
        private const val LABEL = "label"
        private const val SOURCE = "source"
        private const val PACK = "pack"
        private const val DRAWABLE = "drawable"
        private const val FILE = "file"

        fun fromJson(json: String): IconOverride? =
            try {
                JSONObject(json).let {
                    IconOverride(
                        label = it.optString(LABEL).takeIf { v -> v.isNotEmpty() },
                        source = it.optString(SOURCE, IconSource.DEFAULT),
                        pack = it.optString(PACK).takeIf { v -> v.isNotEmpty() },
                        drawable = it.optString(DRAWABLE).takeIf { v -> v.isNotEmpty() },
                        file = it.optString(FILE).takeIf { v -> v.isNotEmpty() },
                    )
                }
            } catch (e: Exception) {
                null
            }
    }
}

/**
 * The icon and name an app was given on the Edit dialog, per component and user. They live in the
 * launcher's own preferences (the images in its files), and [IconCache] applies them over what it
 * loaded, so they win over the global icon pack and show wherever the app does.
 */
@LauncherAppSingleton
class IconOverrides
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val idp: InvariantDeviceProfile,
    private val iconPool: IconPool,
    private val themeManager: ThemeManager,
    private val iconChangeTracker: IconChangeTracker,
    lifecycle: DaggerSingletonTracker,
) {

    private class Built(val state: Any, val bitmap: BitmapInfo)

    private val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val userManager = context.getSystemService(UserManager::class.java)!!
    private val launcherApps = context.getSystemService(LauncherApps::class.java)!!

    private val overrides: ConcurrentHashMap<String, IconOverride> by lazy {
        ConcurrentHashMap<String, IconOverride>().also { map ->
            prefs.all.forEach { (key, value) ->
                (value as? String)?.let(IconOverride::fromJson)?.let { map[key] = it }
            }
        }
    }
    private val built = ConcurrentHashMap<String, Built>()
    private val packs = ConcurrentHashMap<String, Pair<String, IconPack>>()

    private val loaders: Map<String, (ComponentName, UserHandle, IconOverride) -> Drawable?> =
        mapOf(
            IconSource.DEFAULT to { cn, user, _ -> loadCurrent(cn, user) },
            IconSource.APP to { cn, user, _ -> loadApp(cn, user) },
            IconSource.PACK to { _, _, o -> loadFromPack(o) },
            IconSource.IMAGE to { _, _, o -> loadImage(o) },
        )

    init {
        // An icon pack installed, updated or removed: the apps that use it change their icons.
        val receiver = SimpleBroadcastReceiver(context, MAIN_EXECUTOR) { onPackageEvent(it.data) }
        receiver.register(
            SimpleBroadcastReceiver.packageFilter(
                null,
                ACTION_PACKAGE_ADDED,
                ACTION_PACKAGE_CHANGED,
                ACTION_PACKAGE_REMOVED,
            )
        )
        lifecycle.addCloseable(receiver)
    }

    /** What the user changed of [component], null when nothing. */
    fun get(component: ComponentName, user: UserHandle): IconOverride? =
        overrides[keyOf(component, user)]

    /** Whether any app was edited: lets [IconCache] skip the lookups when none was. */
    fun hasAny(): Boolean = overrides.isNotEmpty()

    /** Keeps [override] for [component], and shows it right away. */
    fun save(component: ComponentName, user: UserHandle, override: IconOverride) {
        if (override.isEmpty) return reset(component, user)
        val key = keyOf(component, user)
        val old = overrides.put(key, override)
        prefs.edit().putString(key, override.toJson()).apply()
        old?.file?.takeIf { it != override.file }?.let(::deleteFile)
        changed(key, component, user)
    }

    /** Gives [component] back its own icon and name (or the global icon pack's icon). */
    fun reset(component: ComponentName, user: UserHandle) {
        val key = keyOf(component, user)
        val old = overrides.remove(key) ?: return
        prefs.edit().remove(key).apply()
        old.file?.let(::deleteFile)
        changed(key, component, user)
    }

    private fun changed(key: String, component: ComponentName, user: UserHandle) {
        built.remove(key)
        iconChangeTracker.notifyIconChanged(component.packageName, user)
    }

    /** The icon [override] gives [component], as the launcher shows it; null keeps the cache's. */
    fun getBitmap(component: ComponentName, user: UserHandle, override: IconOverride): BitmapInfo? {
        if (override.source == IconSource.DEFAULT) return null
        val key = keyOf(component, user)
        val state = themeManager.iconState
        built[key]?.takeIf { it.state === state }?.let {
            return it.bitmap
        }
        val drawable = loadDrawable(component, user, override) ?: return null
        val bitmap =
            iconPool.obtain().use { li ->
                li.createBadgedIconBitmap(drawable, IconOptions().setUser(user))
            }
        built[key] = Built(state, bitmap)
        return bitmap
    }

    /** The icon [override] picks for [component], or the one shown now when it is null. */
    fun loadDrawable(
        component: ComponentName,
        user: UserHandle,
        override: IconOverride?,
    ): Drawable? {
        val source = override?.source ?: IconSource.DEFAULT
        return loaders.getValue(source)(component, user, override ?: IconOverride(null, source))
    }

    /** The name the app has without an edit. */
    fun loadOriginalLabel(component: ComponentName, user: UserHandle): CharSequence? =
        findActivity(component, user)?.label

    /** The installed icon pack [pkg], null when it is gone. */
    fun getPack(pkg: String): IconPack? {
        val key = IconPack.stateKey(context, pkg).takeIf { it.isNotEmpty() } ?: return null
        packs[pkg]?.takeIf { it.first == key }?.let {
            return it.second
        }
        return IconPack(context, pkg).also { packs[pkg] = key to it }
    }

    /**
     * Copies the image at [uri] into the launcher's storage, scaled to fit the icon size, and
     * returns its file name; null when it cannot be read. Call it off the main thread.
     */
    fun saveImage(uri: Uri): String? =
        try {
            val size = idp.iconBitmapSize
            val source = decode(uri, size) ?: return null
            val icon = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val scale = size.toFloat() / maxOf(source.width, source.height)
            val width = (source.width * scale).toInt().coerceAtLeast(1)
            val height = (source.height * scale).toInt().coerceAtLeast(1)
            val scaled = Bitmap.createScaledBitmap(source, width, height, true)
            Canvas(icon).drawBitmap(scaled, (size - width) / 2f, (size - height) / 2f, null)
            val name = "image_${System.nanoTime()}.png"
            imagesDir().also { it.mkdirs() }
            File(imagesDir(), name).outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }
            name
        } catch (e: Exception) {
            Log.w(TAG, "Cannot use the image $uri", e)
            null
        }

    /** Removes a stored image that no edit uses. */
    fun deleteFile(name: String) {
        File(imagesDir(), name).delete()
    }

    private fun decode(uri: Uri, size: Int): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= size) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }

    private fun imagesDir() = File(context.filesDir, IMAGES_DIR)

    private fun findActivity(component: ComponentName, user: UserHandle) =
        launcherApps.getActivityList(component.packageName, user).firstOrNull {
            it.componentName == component
        }

    private fun loadApp(component: ComponentName, user: UserHandle): Drawable? =
        findActivity(component, user)?.getIcon(idp.fillResIconDpi)

    /** The icon without an edit: the global icon pack's, else the app's own. */
    private fun loadCurrent(component: ComponentName, user: UserHandle): Drawable? {
        val app = loadApp(component, user)
        val pack = themeManager.iconState.iconPack ?: return app
        return pack.getIcon(component, idp.fillResIconDpi) { app }
    }

    private fun loadFromPack(override: IconOverride): Drawable? {
        val name = override.drawable ?: return null
        val pack = getPack(override.pack ?: return null) ?: return null
        return pack.loadIcon(name, idp.fillResIconDpi)?.let(IconPack::flat)
    }

    private fun loadImage(override: IconOverride): Drawable? {
        val file = override.file ?: return null
        val bitmap = BitmapFactory.decodeFile(File(imagesDir(), file).path) ?: return null
        return IconPack.flat(BitmapDrawable(context.resources, bitmap))
    }

    private fun onPackageEvent(data: Uri?) {
        val pkg = data?.schemeSpecificPart ?: return
        overrides.forEach { (key, override) ->
            if (override.pack != pkg) return@forEach
            val component = ComponentName.unflattenFromString(key.substringBefore(SEPARATOR))
            val user = userManager.getUserForSerialNumber(key.substringAfter(SEPARATOR).toLong())
            if (component != null && user != null) changed(key, component, user)
        }
    }

    private fun keyOf(component: ComponentName, user: UserHandle) =
        component.flattenToString() + SEPARATOR + userManager.getSerialNumberForUser(user)

    companion object {
        private const val TAG = "IconOverrides"
        private const val PREFS = "icon_overrides"
        private const val IMAGES_DIR = "icon_overrides"
        private const val SEPARATOR = "|"
    }
}
