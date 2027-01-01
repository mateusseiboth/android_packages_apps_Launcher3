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

package com.android.launcher3.model

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.ShortcutInfo
import android.os.Bundle
import android.os.PersistableBundle
import android.os.SystemClock
import android.os.UserHandle
import android.util.Log
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.TextView
import com.android.launcher3.AbstractFloatingView
import com.android.launcher3.LauncherModel.ModelUpdateTask
import com.android.launcher3.LauncherSettings.Favorites.CONTAINER_ALL_APPS
import com.android.launcher3.R
import com.android.launcher3.icons.IconCache
import com.android.launcher3.model.data.AppInfo
import com.android.launcher3.model.data.ItemInfo
import com.android.launcher3.model.data.WorkspaceItemInfo
import com.android.launcher3.popup.SystemShortcut
import com.android.launcher3.shortcuts.ShortcutKey
import com.android.launcher3.shortcuts.ShortcutRequest
import com.android.launcher3.views.ActivityContext
import java.util.Locale

/**
 * Linux apps of LineageOS for PCs. PcWayland (packages/apps/PcWayland) publishes each app of the Linux
 * containers as a dynamic shortcut with [CATEGORY]; here each one is an app of its own in All Apps and the
 * taskbar's launcher panel, with its own label and icon. It starts through LauncherApps.startShortcut, and
 * pinning it places the shortcut itself (a deep shortcut item, pinned by the model). PcWayland's launcher
 * activities only hold the shortcuts and are hidden.
 *
 * The shortcut's extras (PcWayland's ShortcutSync) carry the rest: the app's actions, shown as its jump
 * list in the menu ([actionFactories]), search keywords ([matchesKeywords]), its XDG categories for the
 * App Library ([categoriesOf]) and whether a package installed it. "App info" and "Uninstall" open
 * PcWayland's own screens for the Linux app ([startInfo], [uninstall]).
 */
object LinuxApps {
    const val PACKAGE = "org.lineageos.pcwayland"
    const val CATEGORY = "org.lineageos.pcwayland.category.LINUX_APP"
    private const val CLASS_PREFIX = "linux:"
    private const val TAG = "LinuxApps"

    // The shortcut extras PcWayland writes (ShortcutSync there): keep both in step.
    private const val EXTRA_KEYWORDS = "keywords"
    private const val EXTRA_CATEGORIES = "categories"
    private const val EXTRA_ACTION_IDS = "action_ids"
    private const val EXTRA_ACTION_NAMES = "action_names"
    private const val EXTRA_CAN_UNINSTALL = "can_uninstall"

    // PcWayland's screens for a Linux app; launchers (ACCESS_SHORTCUTS) may start them.
    private const val LAUNCH_ACTION = "$PACKAGE.LaunchAction"
    private const val APP_INFO = "$PACKAGE.LinuxAppInfoActivity"
    private const val UNINSTALL = "$PACKAGE.UninstallActivity"
    private const val EXTRA_SHORTCUT = "$PACKAGE.extra.SHORTCUT"
    private const val EXTRA_ACTION = "$PACKAGE.extra.ACTION"

    /** The most actions a Linux app shows in its menu (pc-containerd lists at most 8). */
    private const val MAX_ACTIONS = 8

    /**
     * Every Linux window is a task of PcWayland's package. PcWayland names the window's Linux app in
     * the identifier of the task's intent (WindowHub): this prefix, then the app's shortcut id, or the
     * window's Wayland app_id when no launcher entry matches it.
     */
    private const val TASK_PREFIX = "org.lineageos.pcwayland.app:"

    /** PcWayland's launcher activities: they hold the shortcuts, the person sees the apps instead. */
    @JvmStatic
    fun isHolder(component: ComponentName?): Boolean =
        component?.packageName == PACKAGE && !component.className.startsWith(CLASS_PREFIX)

    /** Replaces the Linux apps of [user] in [apps] with what PcWayland publishes now. */
    @JvmStatic
    fun reload(context: Context, iconCache: IconCache, apps: AllAppsList, user: UserHandle) {
        apps.removePackage(PACKAGE, user)
        ShortcutRequest(context, user)
            .forPackage(PACKAGE)
            .query(ShortcutRequest.PUBLISHED)
            .filter { it.isEnabled && it.categories?.contains(CATEGORY) == true }
            .forEach { shortcut ->
                val info = LinuxAppInfo(shortcut)
                apps.add(info, null, false)
                info.title = shortcut.shortLabel ?: shortcut.id
                iconCache.getShortcutIcon(info, shortcut)
                apps.updateSectionName(info)
            }
    }

    /**
     * A Linux app that is gone, uninstalled or with its container deleted (#799): PcWayland disables its
     * shortcut, and pinned it would stay as a disabled icon that the taskbar cannot unpin. The model removes
     * its items instead (ShortcutsChangedTask). Shortcuts disabled by a restore are not PcWayland's doing.
     */
    @JvmStatic
    fun isRemovedApp(packageName: String?, disabledReason: Int): Boolean =
        packageName == PACKAGE && disabledReason == ShortcutInfo.DISABLED_REASON_BY_APP

    @JvmStatic
    fun isRemovedApp(shortcut: ShortcutInfo): Boolean = isRemovedApp(shortcut.`package`, shortcut.disabledReason)

    /** Starts the Linux app of [info]; true when the shortcut service took it. */
    @JvmStatic
    fun start(context: Context, info: LinuxAppInfo, options: Bundle?): Boolean {
        context.getSystemService(LauncherApps::class.java)
            ?.startShortcut(PACKAGE, info.shortcutId, null, options, info.user) ?: return false
        return true
    }

    /**
     * The app a Linux window's task belongs to, as "<package>/<shortcut id or app_id>", or null for a
     * task that is no Linux window. The taskbar tells the Linux apps apart by it.
     */
    @JvmStatic
    fun appKeyOf(taskIntent: Intent?): String? = linuxAppOf(taskIntent)?.let(::keyOf)

    /** The same key for a Linux app's launcher item (All Apps entry or pinned shortcut), or null. */
    @JvmStatic
    fun appKeyOf(item: ItemInfo?): String? =
        item?.takeIf { it.targetPackage == PACKAGE }
            ?.intent?.getStringExtra(ShortcutKey.EXTRA_SHORTCUT_ID)
            ?.let(::keyOf)

    /** The name of a Linux window's app, as its launcher entry shows it. Blocking: asks the shortcut service. */
    @JvmStatic
    fun labelOf(context: Context, taskIntent: Intent?, user: UserHandle): CharSequence? {
        val id = linuxAppOf(taskIntent) ?: return null
        return ShortcutRequest(context, user).forPackage(PACKAGE, id)
            .query(ShortcutRequest.PUBLISHED)
            .firstOrNull()?.shortLabel
    }

    private fun linuxAppOf(taskIntent: Intent?): String? =
        taskIntent?.takeIf { it.component?.packageName == PACKAGE }
            ?.identifier?.takeIf { it.startsWith(TASK_PREFIX) }
            ?.removePrefix(TASK_PREFIX)

    private fun keyOf(linuxApp: String) = "$PACKAGE/$linuxApp"

    /** The component that keys a Linux app in All Apps (it names no activity). */
    fun componentOf(shortcutId: String) = ComponentName(PACKAGE, CLASS_PREFIX + shortcutId)

    /** The PcWayland shortcut id of a Linux app's item (All Apps entry, pinned shortcut, taskbar), or null. */
    @JvmStatic
    fun shortcutIdOf(item: ItemInfo?): String? =
        (item as? LinuxAppInfo)?.shortcutId
            ?: item?.takeIf { it.targetPackage == PACKAGE }?.intent?.getStringExtra(ShortcutKey.EXTRA_SHORTCUT_ID)

    /** The last shortcut asked for: one menu asks once per action factory. */
    private class AskedExtras(val id: String, val extras: PersistableBundle?, val atMs: Long)

    @Volatile
    private var lastAsked: AskedExtras? = null
    private const val ASKED_FOR_MS = 2_000L

    // An All Apps entry holds its shortcut; a pinned one or a window's is asked for (blocking, but one id).
    private fun extrasOf(context: Context, item: ItemInfo): PersistableBundle? {
        (item as? LinuxAppInfo)?.let { return it.shortcut.extras }
        val id = shortcutIdOf(item) ?: return null
        val now = SystemClock.uptimeMillis()
        lastAsked?.takeIf { it.id == id && now - it.atMs < ASKED_FOR_MS }?.let { return it.extras }
        val extras = ShortcutRequest(context, item.user).forPackage(PACKAGE, id)
            .query(ShortcutRequest.PUBLISHED)
            .firstOrNull()?.extras
        lastAsked = AskedExtras(id, extras, now)
        return extras
    }

    /**
     * One menu entry per action of a Linux app (its jump list), each null when the app has fewer: the menus
     * take a fixed list of factories, so there are [MAX_ACTIONS] of them.
     */
    @JvmStatic
    fun <T : ActivityContext> actionFactories(): List<SystemShortcut.Factory<T>> =
        (0 until MAX_ACTIONS).map { index ->
            SystemShortcut.Factory<T> { target, item, view -> actionShortcutOf(target, item, view, index) }
        }

    private fun <T : ActivityContext> actionShortcutOf(target: T, item: ItemInfo, view: View, index: Int): SystemShortcut<T>? {
        val id = shortcutIdOf(item) ?: return null
        val extras = extrasOf(view.context, item) ?: return null
        val actionId = extras.getStringArray(EXTRA_ACTION_IDS)?.getOrNull(index) ?: return null
        val name = extras.getStringArray(EXTRA_ACTION_NAMES)?.getOrNull(index) ?: return null
        return LinuxActionShortcut(target, item, view, LinuxAction(id, actionId, name), index)
    }

    /** Opens an action of a Linux app (PcWayland's LaunchActivity, through its LaunchAction alias). */
    fun startAction(context: Context, action: LinuxAction, options: Bundle?) {
        val intent = Intent().setClassName(PACKAGE, LAUNCH_ACTION)
            .putExtra(EXTRA_SHORTCUT, action.shortcutId)
            .putExtra(EXTRA_ACTION, action.id)
        startScreen(context, intent, options)
    }

    /** "App info" of a Linux app opens PcWayland's screen for it; false for other items. */
    @JvmStatic
    fun startInfo(context: Context, item: ItemInfo?, options: Bundle?): Boolean {
        val id = shortcutIdOf(item) ?: return false
        startScreen(context, Intent().setClassName(PACKAGE, APP_INFO).putExtra(EXTRA_SHORTCUT, id), options)
        return true
    }

    /** The target "Uninstall" acts on for a Linux app installed by a package, or null. */
    @JvmStatic
    fun uninstallTargetOf(item: ItemInfo?): ComponentName? {
        val info = item as? LinuxAppInfo ?: return null
        if (info.shortcut.extras?.getBoolean(EXTRA_CAN_UNINSTALL) != true) return null
        return componentOf(info.shortcutId)
    }

    /** Uninstalls the Linux app [target] names (from [uninstallTargetOf]) in its container; false for others. */
    @JvmStatic
    fun uninstall(context: Context, target: ComponentName?): Boolean {
        if (target?.packageName != PACKAGE || !target.className.startsWith(CLASS_PREFIX)) return false
        val intent = Intent().setClassName(PACKAGE, UNINSTALL).putExtra(EXTRA_SHORTCUT, target.className.removePrefix(CLASS_PREFIX))
        startScreen(context, intent, null)
        return true
    }

    /** A Linux app whose Keywords= has a word starting with [queryLower] (search beyond the name). */
    @JvmStatic
    fun matchesKeywords(info: AppInfo, queryLower: String): Boolean {
        if (queryLower.isBlank()) return false
        val keywords = (info as? LinuxAppInfo)?.shortcut?.extras?.getStringArray(EXTRA_KEYWORDS) ?: return false
        return keywords.any { keyword ->
            keyword.lowercase(Locale.getDefault()).split(' ', '-').any { it.startsWith(queryLower) }
        }
    }

    /** The XDG categories of a Linux app (Categories=), empty for other apps. */
    @JvmStatic
    fun categoriesOf(info: AppInfo): List<String> =
        (info as? LinuxAppInfo)?.shortcut?.extras?.getStringArray(EXTRA_CATEGORIES)?.toList().orEmpty()

    private fun startScreen(context: Context, intent: Intent, options: Bundle?) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "PcWayland cannot open ${intent.component}: ${e.message}")
        } catch (e: SecurityException) {
            Log.w(TAG, "PcWayland cannot open ${intent.component}: ${e.message}")
        }
    }
}

/** One action ([Desktop Action]) of the Linux app of [shortcutId]. */
data class LinuxAction(val shortcutId: String, val id: String, val name: String)

/** An action of a Linux app in its menu: the jump list of the desktop entry's Actions=. */
class LinuxActionShortcut<T : ActivityContext>(
    target: T,
    item: ItemInfo,
    view: View,
    private val action: LinuxAction,
    index: Int,
) : SystemShortcut<T>(R.drawable.ic_desktop_open_with, R.string.app_info_drop_target_label, target, item, view) {

    init {
        mAccessibilityActionId = ACCESSIBILITY_IDS[index]
    }

    override fun setIconAndLabelFor(iconView: View, labelView: TextView) {
        iconView.setBackgroundResource(iconResId)
        labelView.text = action.name
    }

    override fun setIconAndContentDescriptionFor(view: ImageView) {
        view.setImageResource(iconResId)
        view.contentDescription = action.name
    }

    override fun createAccessibilityAction(context: Context) =
        AccessibilityNodeInfo.AccessibilityAction(mAccessibilityActionId, action.name)

    override fun onClick(view: View) {
        dismissTaskMenuView()
        AbstractFloatingView.closeAllOpenViews(mTarget)
        LinuxApps.startAction(view.context, action, mTarget.getActivityLaunchOptions(view, mItemInfo).toBundle())
    }

    private companion object {
        /** One accessibility action id per menu position, apart from the system shortcuts' label ids. */
        val ACCESSIBILITY_IDS = IntArray(8) { View.generateViewId() }
    }
}

/** A Linux app in All Apps: an app entry backed by PcWayland's shortcut. */
class LinuxAppInfo(val shortcut: ShortcutInfo) :
    AppInfo(
        LinuxApps.componentOf(shortcut.id),
        shortcut.shortLabel ?: shortcut.id,
        shortcut.userHandle,
        ShortcutKey.makeIntent(shortcut),
    ) {

    init {
        container = CONTAINER_ALL_APPS
    }

    val shortcutId: String
        get() = shortcut.id

    /** Pinned or dropped on the desktop, it becomes the deep shortcut itself. */
    override fun makeWorkspaceItem(context: Context): WorkspaceItemInfo =
        WorkspaceItemInfo(shortcut, context).also { it.bitmap = bitmap }

    override fun clone(): AppInfo = LinuxAppInfo(shortcut).also {
        it.title = title
        it.bitmap = bitmap
        it.sectionName = sectionName
    }
}

/** PcWayland changed its shortcuts or was updated: list its Linux apps again. */
class LinuxAppsChangedTask(private val user: UserHandle) : ModelUpdateTask {
    override fun execute(taskController: ModelTaskController, dataModel: BgDataModel, apps: AllAppsList) {
        LinuxApps.reload(taskController.context, taskController.iconCache, apps, user)
        taskController.bindApplicationsIfNeeded()
    }
}
