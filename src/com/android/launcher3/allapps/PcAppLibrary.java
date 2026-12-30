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
package com.android.launcher3.allapps;

import static com.android.launcher3.LauncherPrefs.ALLAPPS_THEMED_ICONS;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_PC_LIBRARY_FOLDER;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_PC_LIBRARY_HINT;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_PC_LIBRARY_SWITCH;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_PC_LIBRARY_TILES;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_PC_LIBRARY_TITLE;
import static com.android.launcher3.icons.BitmapInfo.FLAG_CUSTOM_SHAPE;
import static com.android.launcher3.icons.BitmapInfo.FLAG_THEMED;
import static com.android.launcher3.util.Executors.MAIN_EXECUTOR;
import static com.android.launcher3.util.Executors.MODEL_EXECUTOR;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherApps;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.UserHandle;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.preference.PreferenceDataStore;
import androidx.recyclerview.widget.RecyclerView;
import com.android.launcher3.BubbleTextView;
import com.android.launcher3.R;
import com.android.launcher3.allapps.AlphabeticalAppsList.FastScrollSectionInfo;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.allapps.BaseAllAppsAdapter.ViewHolder;
import com.android.launcher3.icons.BitmapInfo.DrawableCreationFlags;
import com.android.launcher3.model.LinuxApps;
import com.android.launcher3.model.data.AppInfo;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * All apps as an App Library, after the iPad's: a square tile per category with three of its apps
 * and a cluster of four more that opens the whole category, its name under the tile; "Recently
 * added" first.
 *
 * A switch at the top picks the view: each category as a card of icons, the tiles, or the
 * alphabetical grid, which can have folders (PcAppFolders).
 *
 * Called from AlphabeticalAppsList.updateAdapterItems (builds the list) and BaseAllAppsAdapter's
 * onCreateViewHolder and onBindViewHolder (switch, tiles, titles and folders).
 */
public final class PcAppLibrary {
    private static final String TAG = "PcAppLibrary";

    /**
     * The views, as stored; until one is picked, `settings put global pc_app_library N` picks the
     * default.
     */
    private static final int MODE_ALPHABETICAL = 0, MODE_TILES = 1, MODE_CARDS = 2;
    /**
     * How much larger than the app list's icons the Tiles view draws its big icons at most. The
     * icon cache makes its bitmaps that large on a PC (InvariantDeviceProfile), so they stay sharp.
     */
    public static final float TILE_ICON_SCALE = 1.6f;
    private static final int[] MODES = {MODE_CARDS, MODE_TILES, MODE_ALPHABETICAL};
    private static final int[] MODE_LABELS = {R.string.all_apps_library_mode_categories,
            R.string.all_apps_library_mode_tiles, R.string.all_apps_library_mode_alphabetical};

    private static final int SOCIAL = 0, PRODUCTIVITY = 1, INTERNET = 2, GAMES = 3, VIDEO = 4,
            AUDIO = 5, IMAGES = 6, MAPS = 7, NEWS = 8, LINUX = 9, STORES = 10, UTILITIES = 11,
            SYSTEM = 12, ACCESSIBILITY = 13, OTHER = 14, RECENT = 15, COUNT = 16;

    private static final int[] TITLES = {R.string.all_apps_library_social,
            R.string.all_apps_library_productivity, R.string.all_apps_library_internet,
            R.string.all_apps_library_games, R.string.all_apps_library_video,
            R.string.all_apps_library_audio, R.string.all_apps_library_images,
            R.string.all_apps_library_maps, R.string.all_apps_library_news,
            R.string.all_apps_library_linux, R.string.all_apps_library_stores,
            R.string.all_apps_library_utilities, R.string.all_apps_library_system,
            R.string.all_apps_library_accessibility, R.string.all_apps_library_other,
            R.string.all_apps_library_recent};
    private static final int[] SHORT_TITLES = {R.string.all_apps_library_social_short,
            R.string.all_apps_library_productivity_short, R.string.all_apps_library_internet_short,
            R.string.all_apps_library_games_short, R.string.all_apps_library_video_short,
            R.string.all_apps_library_audio_short, R.string.all_apps_library_images_short,
            R.string.all_apps_library_maps_short, R.string.all_apps_library_news_short,
            R.string.all_apps_library_linux_short, R.string.all_apps_library_stores_short,
            R.string.all_apps_library_utilities_short, R.string.all_apps_library_system_short,
            R.string.all_apps_library_accessibility_short, R.string.all_apps_library_other_short,
            R.string.all_apps_library_recent_short};

    /** This build's own apps and a few common ones whose package name says little. */
    private static final HashMap<String, Integer> KNOWN = new HashMap<>();
    static {
        KNOWN.put("org.lineageos.pcwayland", LINUX);
        KNOWN.put("org.lineageos.pcviewer", IMAGES);
        KNOWN.put("org.lineageos.pctexteditor", PRODUCTIVITY);
        KNOWN.put("org.lineageos.pcfiles", UTILITIES);
        KNOWN.put("org.lineageos.twelve", AUDIO);
        KNOWN.put("org.lineageos.audiofx", AUDIO);
        KNOWN.put("org.lineageos.etar", PRODUCTIVITY);
        KNOWN.put("org.lineageos.aperture", IMAGES);
        KNOWN.put("org.lineageos.glimpse", IMAGES);
        KNOWN.put("org.lineageos.jelly", INTERNET);
        KNOWN.put("com.android.chrome", INTERNET);
        KNOWN.put("org.lineageos.recorder", AUDIO);
        KNOWN.put("com.android.settings", SYSTEM);
        KNOWN.put("com.android.vending", STORES);
        KNOWN.put("com.android.calculator2", UTILITIES);
        KNOWN.put("com.android.deskclock", UTILITIES);
        KNOWN.put("com.google.android.gm", SOCIAL);
        KNOWN.put("com.google.android.googlequicksearchbox", INTERNET);
        KNOWN.put("com.google.android.apps.googleassistant", UTILITIES);
        KNOWN.put("com.google.android.apps.nbu.files", UTILITIES);
        KNOWN.put("com.google.android.inputmethod.latin", SYSTEM);
        KNOWN.put("org.thoughtcrime.securesms", SOCIAL);
        KNOWN.put("im.vector.app", SOCIAL);
        KNOWN.put("com.microsoft.emmx", INTERNET);
    }

    /**
     * The category of a Linux app by the XDG categories of its desktop entry (LinuxApps.categoriesOf),
     * checked in this order: the more telling ones first.
     */
    private static final String[] XDG_NAMES = {"Game", "Email", "Chat", "InstantMessaging",
            "WebBrowser", "Video", "Audio", "Graphics", "Photography", "Office", "Development",
            "Education", "Science", "Network", "Settings", "System", "Accessibility", "Utility",
            "AudioVideo"};
    private static final int[] XDG_CATEGORIES = {GAMES, SOCIAL, SOCIAL, SOCIAL, INTERNET, VIDEO,
            AUDIO, IMAGES, IMAGES, PRODUCTIVITY, PRODUCTIVITY, PRODUCTIVITY, PRODUCTIVITY, INTERNET,
            SYSTEM, SYSTEM, ACCESSIBILITY, UTILITIES, VIDEO};

    /** The category a Linux app's desktop entry names, or -1 (also for other apps). */
    private static int linuxCategory(AppInfo app) {
        List<String> declared = LinuxApps.categoriesOf(app);
        for (int i = 0; i < XDG_NAMES.length && !declared.isEmpty(); i++) {
            if (declared.contains(XDG_NAMES[i])) return XDG_CATEGORIES[i];
        }
        return -1;
    }

    /** Checked in this order against the package name. */
    private static final int[] KEYWORD_CATEGORY = {STORES, INTERNET, SOCIAL, MAPS, NEWS, GAMES,
            VIDEO, AUDIO, IMAGES, PRODUCTIVITY, SYSTEM, UTILITIES};
    private static final String[][] KEYWORDS = {
        {"fdroid", "uptodown", "aurora", "apkpure", "apkmirror", "appgallery"},
        {"chrome", "chromium", "firefox", "fennec", "browser", "brave", "opera", "duckduckgo",
            "vivaldi"},
        {"whatsapp", "telegram", "discord", "signal", "messag", "mms", "dialer", "contacts",
            "instagram", "facebook", "twitter", "reddit", "mastodon", "tusky", "mail", "outlook",
            "thunderbird", "k9", "teams", "slack", "skype", "zoom", "meet", "jitsi", "tiktok",
            "linkedin", "snapchat", "viber"},
        {"maps", "navigation", "osmand", "waze"},
        {"news", "rss", "feedly", "reader", "kindle", "magazine", "wikipedia"},
        {"game", "chess", "callofduty", "activision", "supertuxkart", "minecraft", "mojang",
            "roblox", "supercell", "rovio", "gameloft", "mihoyo", "hoyoverse", "pubg", "tencent.ig",
            "ubisoft", "zynga", "nintendo", "com.ea.", "com.king."},
        {"video", "youtube", "netflix", "stremio", "vlc", "player", "primevideo", "disney",
            "twitch", "kodi", "plex", "jellyfin", "newpipe", "raiplay", "mediaset", "dazn",
            "crunchyroll"},
        {"music", "spotify", "audio", "radio", "podcast", "deezer", "soundcloud", "tidal", "shazam",
            "audible"},
        {"camera", "gallery", "photo", "snapseed", "lightroom", "picsart", "canva", "gimp", "image",
            "krita"},
        {"docs", "drive", "office", "sheets", "slides", "calendar", "notes", "keep", "todo",
            "tasks", "editor", "pdf", "stocks", "bank", "finance", "wallet", "paypal", "invest",
            "trading", "word", "excel", "powerpoint", "onenote", "notion", "obsidian", "evernote",
            "trello"},
        {"settings", "terminal", "termux", "inputmethod", "diagnostic", "taskmanager",
            "keymapper", "magisk", "shizuku", "org.lineageos.pc"},
        {"rdp", "remote", "vnc", "calculator", "clock", "files", "filemanager", "assistant",
            "scanner", "translate", "weather", "flashlight", "authenticator", "vpn"},
    };

    /** The order of the tiles, after Recently added. */
    private static final int[] ORDER = {SOCIAL, PRODUCTIVITY, INTERNET, GAMES, VIDEO, AUDIO, IMAGES,
            MAPS, NEWS, LINUX, STORES, UTILITIES, SYSTEM, ACCESSIBILITY, OTHER};

    /** Apps installed in the last RECENT_DAYS days, newest first, are Recently added. */
    private static final long RECENT_DAYS = 30;
    private static final int RECENT_MAX = 24;

    /**
     * Per package: category, whether a system app, first install time. Read on the model's thread
     * (load), dropped when the package changes or goes away (PackageWatcher).
     */
    private static final ConcurrentHashMap<String, long[]> sPackages = new ConcurrentHashMap<>();
    /** The packages a load is reading. */
    private static final Set<String> sLoading = ConcurrentHashMap.newKeySet();
    private static boolean sWatching;
    /** The category each list shows opened, if any. */
    private static final WeakHashMap<AlphabeticalAppsList, Integer> sOpen = new WeakHashMap<>();
    private static final WeakHashMap<RecyclerView, Boolean> sWatched = new WeakHashMap<>();
    /**
     * The lists built so far, the taskbar's and the home screen's, to rebuild when the view
     * changes.
     */
    private static final WeakHashMap<AlphabeticalAppsList, Boolean> sLists = new WeakHashMap<>();

    private PcAppLibrary() {}

    private static String title(Context context, int category) {
        return context.getString(TITLES[category]);
    }

    private static String shortTitle(Context context, int category) {
        return context.getString(SHORT_TITLES[category]);
    }

    /** A title over a category's apps: an opened category's, which closes it, or a card's. */
    static final class Title extends AdapterItem {
        final int category;
        final CharSequence title;
        final boolean opened;

        Title(int category, CharSequence title, boolean opened) {
            super(VIEW_TYPE_PC_LIBRARY_TITLE);
            this.category = category;
            this.title = title;
            this.opened = opened;
        }

        @Override
        public boolean isSameAs(AdapterItem other) {
            return other instanceof Title && ((Title) other).category == category;
        }

        @Override
        public boolean isContentSame(AdapterItem other) {
            return other instanceof Title && TextUtils.equals(((Title) other).title, title)
                    && ((Title) other).opened == opened;
        }
    }

    /** The switch between the views, and the alphabetical grid's Edit button. */
    static final class Switch extends AdapterItem {
        final int mode;
        final boolean editing;

        Switch(int mode, boolean editing) {
            super(VIEW_TYPE_PC_LIBRARY_SWITCH);
            this.mode = mode;
            this.editing = editing;
        }

        @Override
        public boolean isSameAs(AdapterItem other) {
            return other instanceof Switch;
        }

        @Override
        public boolean isContentSame(AdapterItem other) {
            return other instanceof Switch && ((Switch) other).mode == mode
                    && ((Switch) other).editing == editing;
        }
    }

    /** A row of category tiles. */
    static final class TileRow extends AdapterItem {
        final int columns;
        final int[] categories;
        final ArrayList<List<AppInfo>> apps;

        TileRow(int columns, int[] categories, ArrayList<List<AppInfo>> apps) {
            super(VIEW_TYPE_PC_LIBRARY_TILES);
            this.columns = columns;
            this.categories = categories;
            this.apps = apps;
        }

        @Override
        public boolean isSameAs(AdapterItem other) {
            return other instanceof TileRow
                    && java.util.Arrays.equals(((TileRow) other).categories, categories);
        }

        @Override
        public boolean isContentSame(AdapterItem other) {
            if (!(other instanceof TileRow) || ((TileRow) other).columns != columns) return false;
            for (int i = 0; i < apps.size(); i++) {
                List<AppInfo> a = apps.get(i), b = ((TileRow) other).apps.get(i);
                if (a.size() != b.size()) return false;
                for (int j = 0; j < Math.min(a.size(), 7); j++) {
                    if (a.get(j) != b.get(j)) return false;
                }
            }
            return true;
        }
    }

    /**
     * Adds the main list's apps to adapterItems and their sections to fastScrollerSections, as the
     * App Library: returns the next position, or -1 to leave it to addAppsWithSections.
     */
    static int addApps(Context context, AlphabeticalAppsList list, List<AppInfo> apps,
            int appsPerRow, List<AdapterItem> adapterItems,
            List<FastScrollSectionInfo> fastScrollerSections, int position) {
        try {
            if (apps.isEmpty()) return -1;
            int mode = mode(context);
            sLists.put(list, Boolean.TRUE);
            load(context, apps);

            ArrayList<List<AppInfo>> groups = new ArrayList<>();
            for (int i = 0; i < COUNT; i++) groups.add(new ArrayList<AppInfo>());
            final HashMap<AppInfo, Long> installed = new HashMap<>();
            long since = System.currentTimeMillis() - RECENT_DAYS * 24 * 3600 * 1000;
            for (AppInfo app : apps) {
                long[] p = describe(context, app);
                groups.get((int) p[0]).add(app);
                // A Linux app is in Linux apps and also in the category its desktop entry names.
                int linux = linuxCategory(app);
                if (linux >= 0 && linux != p[0]) groups.get(linux).add(app);
                if (p[1] == 0 && p[2] > since) {
                    groups.get(RECENT).add(app);
                    installed.put(app, p[2]);
                }
            }
            List<AppInfo> recent = groups.get(RECENT);
            Collections.sort(recent, new Comparator<AppInfo>() {
                @Override
                public int compare(AppInfo a, AppInfo b) {
                    return Long.compare(installed.get(b), installed.get(a));
                }
            });
            if (recent.size() > RECENT_MAX) {
                groups.set(RECENT, new ArrayList<>(recent.subList(0, RECENT_MAX)));
            }

            ArrayList<AdapterItem> items = new ArrayList<>();
            ArrayList<FastScrollSectionInfo> sections = new ArrayList<>();
            Integer open = sOpen.get(list);
            if (open != null && groups.get(open).isEmpty()) {
                sOpen.remove(list);
                open = null;
            }
            if (open == null) {
                items.add(new Switch(mode, PcAppFolders.isEditing()));
                position++;
            }
            if (open == null && mode == MODE_ALPHABETICAL) {
                position = PcAppFolders.addApps(context, apps, items, sections, position);
            } else if (open != null || mode == MODE_CARDS) {
                // One category opened, or every category as a card of icons.
                for (int category = 0; category < COUNT; category++) {
                    int c = open != null ? open : category == 0 ? RECENT : ORDER[category - 1];
                    List<AppInfo> group = groups.get(c);
                    // The cards, as before the tiles, leave Recently added to the tiles.
                    if (group.isEmpty() || (open == null && c == RECENT)) continue;
                    items.add(new Title(c, open != null
                            ? context.getString(R.string.all_apps_library_opened, title(context, c))
                            : title(context, c), open != null));
                    sections.add(new FastScrollSectionInfo(shortTitle(context, c), position));
                    position++;
                    for (AppInfo app : group) {
                        items.add(AdapterItem.asApp(app));
                        position++;
                    }
                    if (open != null) break;
                }
            } else {
                ArrayList<Integer> tiles = new ArrayList<>();
                if (!groups.get(RECENT).isEmpty()) tiles.add(RECENT);
                for (int c : ORDER) {
                    if (!groups.get(c).isEmpty()) tiles.add(c);
                }
                int columns = Math.max(2, appsPerRow / 2);
                for (int i = 0; i < tiles.size(); i += columns) {
                    int n = Math.min(columns, tiles.size() - i);
                    int[] categories = new int[n];
                    ArrayList<List<AppInfo>> rowApps = new ArrayList<>();
                    for (int j = 0; j < n; j++) {
                        categories[j] = tiles.get(i + j);
                        rowApps.add(groups.get(categories[j]));
                    }
                    items.add(new TileRow(columns, categories, rowApps));
                    sections.add(new FastScrollSectionInfo(shortTitle(context, categories[0]),
                            position));
                    position++;
                }
            }
            adapterItems.addAll(items);
            fastScrollerSections.addAll(sections);
            return position;
        } catch (Throwable t) {
            Log.e(TAG, "addApps", t);
            return -1;
        }
    }

    static android.content.SharedPreferences prefs(Context context) {
        // Device-protected: the launcher runs before the user unlocks.
        return context.createDeviceProtectedStorageContext().getSharedPreferences("pc_app_library",
                Context.MODE_PRIVATE);
    }

    /** Key of the "Open the app drawer in" setting, in the same prefs as the last view used. */
    public static final String PREF_DEFAULT_VIEW = "pref_drawer_default_view";
    private static final String DEFAULT_VIEW_LAST = "last";
    private static final Map<String, Integer> DEFAULT_VIEWS = Map.of(
            "categories", MODE_CARDS, "tiles", MODE_TILES, "alphabetical", MODE_ALPHABETICAL);

    /** Stores the setting next to the mode, where the drawer reads it. */
    public static PreferenceDataStore defaultViewStore(Context context) {
        final Context app = context.getApplicationContext();
        return new PreferenceDataStore() {
            @Override
            public String getString(String key, String defValue) {
                return prefs(app).getString(key, defValue);
            }

            @Override
            public void putString(String key, String value) {
                prefs(app).edit().putString(key, value).apply();
            }
        };
    }

    /**
     * Called when the drawer is reset (it was closed): goes back to the view chosen in the
     * settings, unless that is "the last one used".
     */
    static void applyDefaultView(Context context) {
        try {
            Integer wanted = DEFAULT_VIEWS.get(
                    prefs(context).getString(PREF_DEFAULT_VIEW, DEFAULT_VIEW_LAST));
            if (wanted == null || wanted == mode(context)) return;
            prefs(context).edit().putInt("mode", wanted).apply();
            sOpen.clear();
            refresh();
        } catch (Exception e) {
            Log.w(TAG, "applyDefaultView", e);
        }
    }

    private static int mode(Context context) {
        int mode = Settings.Global.getInt(context.getContentResolver(), "pc_app_library",
                MODE_CARDS);
        try {
            mode = prefs(context).getInt("mode", mode);
        } catch (Exception e) {
            Log.w(TAG, "mode", e);
        }
        return mode == MODE_ALPHABETICAL || mode == MODE_TILES ? mode : MODE_CARDS;
    }

    /** Switches every list to the alphabetical view, where folders are made, if it is not there. */
    static void showAlphabetical(View from) {
        if (mode(from.getContext()) != MODE_ALPHABETICAL) setMode(from, MODE_ALPHABETICAL);
    }

    /** Switches every list to a view. */
    static void setMode(View from, int mode) {
        try {
            prefs(from.getContext()).edit().putInt("mode", mode).apply();
        } catch (Exception e) {
            Log.w(TAG, "setMode", e);
        }
        sOpen.clear();
        PcAppFolders.stopEditing();
        refresh();
        scrollToTop(from);
    }

    /** Rebuilds every list, the taskbar's and the home screen's, each on its own window's thread. */
    static void refresh() {
        for (AlphabeticalAppsList list : new ArrayList<>(sLists.keySet())) list.postAppsUpdated();
    }

    /** A name for a new folder of target and app: their category, the more telling one. */
    static String folderName(Context context, AppInfo target, AppInfo app) {
        int category = (int) describe(context, target)[0];
        if (category == OTHER || category == UTILITIES) {
            int other = (int) describe(context, app)[0];
            if (other != OTHER) category = other;
        }
        return shortTitle(context, category);
    }

    private static void scrollToTop(View from) {
        for (ViewParent p = from.getParent(); p != null; p = p.getParent()) {
            if (p instanceof RecyclerView) {
                ((RecyclerView) p).scrollToPosition(0);
                break;
            }
        }
    }

    private static String packageOf(AppInfo app) {
        return app.componentName == null ? "" : app.componentName.getPackageName();
    }

    /**
     * {category, 1 if a system app, first install time}: what load read, or until then a guess from
     * the package name, which asks the system nothing.
     */
    private static long[] describe(Context context, AppInfo app) {
        String pkg = packageOf(app);
        long[] p = sPackages.get(pkg);
        if (p != null) return p;
        Integer known = KNOWN.get(pkg);
        return new long[] {known != null ? known : keywords(pkg, OTHER), 0, 0};
    }

    /** The category of the first keyword in the package name, else fallback. */
    private static int keywords(String pkg, int fallback) {
        String p = pkg.toLowerCase(Locale.ROOT);
        for (int k = 0; k < KEYWORDS.length; k++) {
            for (String word : KEYWORDS[k]) {
                if (p.contains(word)) return KEYWORD_CATEGORY[k];
            }
        }
        return fallback;
    }

    /**
     * Reads, on the model's thread, the packages of the apps not read yet, then rebuilds the lists:
     * LauncherApps and PackageManager answer through the system, too slowly for the main thread
     * when there are many apps.
     */
    private static void load(Context context, List<AppInfo> apps) {
        watchPackages(context);
        final ArrayList<String> packages = new ArrayList<>();
        final ArrayList<UserHandle> users = new ArrayList<>();
        for (AppInfo app : apps) {
            String pkg = packageOf(app);
            if (!sPackages.containsKey(pkg) && sLoading.add(pkg)) {
                packages.add(pkg);
                users.add(app.user);
            }
        }
        if (packages.isEmpty()) return;
        final Context appContext = context.getApplicationContext();
        MODEL_EXECUTOR.execute(() -> {
            for (int i = 0; i < packages.size(); i++) {
                String pkg = packages.get(i);
                sPackages.put(pkg, read(appContext, pkg, users.get(i)));
                sLoading.remove(pkg);
            }
            MAIN_EXECUTOR.execute(PcAppLibrary::refresh);
        });
    }

    /** The same as describe, but read from the system: not on the main thread. */
    @SuppressWarnings("deprecation") // FLAG_IS_GAME, still set by older games
    private static long[] read(Context context, String pkg, UserHandle user) {
        ApplicationInfo info = null;
        try {
            info = context.getSystemService(LauncherApps.class).getApplicationInfo(pkg, 0, user);
        } catch (Exception e) {
            // keep the package name's guess
        }
        long installed = 0;
        try {
            installed = context.getPackageManager().getPackageInfo(pkg, 0).firstInstallTime;
        } catch (Exception e) {
            // not in Recently added
        }
        boolean system = info != null && (info.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        int category;
        Integer known = KNOWN.get(pkg);
        if (known != null) {
            category = known;
        } else if (info != null && declared(info.category) >= 0) {
            category = declared(info.category);
        } else if (info != null && (info.flags & ApplicationInfo.FLAG_IS_GAME) != 0) {
            category = GAMES;
        } else {
            category = keywords(pkg, system ? UTILITIES : OTHER);
        }
        Log.i(TAG, pkg + " (declared " + (info == null ? "?" : info.category) + ") -> " + category);
        return new long[] {category, system ? 1 : 0, installed};
    }

    /** Starts PackageWatcher, once. */
    private static void watchPackages(Context context) {
        if (sWatching) return;
        sWatching = true;
        context.getSystemService(LauncherApps.class).registerCallback(new PackageWatcher(),
                MODEL_EXECUTOR.getHandler());
    }

    /**
     * Forgets what was read about a package when it is installed, updated, changed or removed, and
     * rebuilds the lists, which read it again.
     */
    private static final class PackageWatcher extends LauncherApps.Callback {
        @Override
        public void onPackageAdded(String packageName, UserHandle user) {
            forget(packageName);
        }

        @Override
        public void onPackageChanged(String packageName, UserHandle user) {
            forget(packageName);
        }

        @Override
        public void onPackageRemoved(String packageName, UserHandle user) {
            forget(packageName);
        }

        @Override
        public void onPackagesAvailable(String[] packageNames, UserHandle user, boolean replacing) {
            forget(packageNames);
        }

        @Override
        public void onPackagesUnavailable(String[] packageNames, UserHandle user,
                boolean replacing) {
            forget(packageNames);
        }

        private static void forget(String... packageNames) {
            for (String pkg : packageNames) sPackages.remove(pkg);
            MAIN_EXECUTOR.execute(PcAppLibrary::refresh);
        }
    }

    private static int declared(int category) {
        switch (category) {
            case ApplicationInfo.CATEGORY_GAME: return GAMES;
            case ApplicationInfo.CATEGORY_AUDIO: return AUDIO;
            case ApplicationInfo.CATEGORY_VIDEO: return VIDEO;
            case ApplicationInfo.CATEGORY_IMAGE: return IMAGES;
            case ApplicationInfo.CATEGORY_SOCIAL: return SOCIAL;
            case ApplicationInfo.CATEGORY_NEWS: return NEWS;
            case ApplicationInfo.CATEGORY_MAPS: return MAPS;
            case ApplicationInfo.CATEGORY_PRODUCTIVITY: return PRODUCTIVITY;
            case ApplicationInfo.CATEGORY_ACCESSIBILITY: return ACCESSIBILITY;
            default: return -1;
        }
    }

    /** Opens a category in place of the tiles, or closes it (category -1). */
    static void open(BaseAllAppsAdapter adapter, View from, int category) {
        AlphabeticalAppsList list = adapter.mApps;
        if (category < 0) {
            if (sOpen.remove(list) == null) return;
        } else {
            sOpen.put(list, category);
        }
        list.onAppsUpdated();
        scrollToTop(from);
    }

    /**
     * Closes an opened category when the apps go away (the taskbar's apps are a window of their
     * own).
     */
    private static void watch(final BaseAllAppsAdapter adapter, ViewGroup parent) {
        if (!(parent instanceof RecyclerView) || sWatched.containsKey(parent)) return;
        sWatched.put((RecyclerView) parent, Boolean.TRUE);
        parent.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {}

            @Override
            public void onViewDetachedFromWindow(View v) {
                if (sOpen.remove(adapter.mApps) != null) adapter.mApps.onAppsUpdated();
            }
        });
    }

    static int textColor(Context context) {
        TypedArray a = context.obtainStyledAttributes(new int[] {android.R.attr.textColorPrimary});
        int color = a.getColor(0, 0xffffffff);
        a.recycle();
        return color;
    }

    private static int accentColor(Context context) {
        TypedArray a = context.obtainStyledAttributes(new int[] {android.R.attr.colorAccent});
        int color = a.getColor(0, textColor(context));
        a.recycle();
        return color;
    }

    /**
     * The icon flags of an app drawn by the Start menu itself (a category's small icons, a
     * folder preview, a dragged app): themed when "Use themed icons in drawer" is on, like the
     * Start menu's app icons (BubbleTextView#shouldUseTheme), and in the chosen icon shape.
     */
    @DrawableCreationFlags
    static int iconFlags(Context context) {
        return ALLAPPS_THEMED_ICONS.get(context) ? FLAG_THEMED : FLAG_CUSTOM_SHAPE;
    }

    static int fillColor(Context context) {
        int fill = 0x1fffffff;
        int attr = context.getResources()
                .getIdentifier("groupHighlight", "attr", context.getPackageName());
        if (attr != 0) {
            TypedArray a = context.obtainStyledAttributes(new int[] {attr});
            fill = a.getColor(0, fill);
            a.recycle();
        }
        return fill;
    }

    /** The view of a title, a row of tiles or a folder, or null for the adapter's own types. */
    static ViewHolder createHolder(BaseAllAppsAdapter adapter, ViewGroup parent,
            int viewType) {
        if (viewType == VIEW_TYPE_PC_LIBRARY_SWITCH) {
            SwitchView view = new SwitchView(parent.getContext());
            view.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            PcAppFolders.attach(adapter, parent);
            return new ViewHolder(view);
        }
        if (viewType == VIEW_TYPE_PC_LIBRARY_FOLDER || viewType == VIEW_TYPE_PC_LIBRARY_HINT) {
            return PcAppFolders.createHolder(adapter, parent, viewType);
        }
        if (viewType == VIEW_TYPE_PC_LIBRARY_TILES) {
            TileRowView row = new TileRowView(parent.getContext(), adapter);
            row.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            watch(adapter, parent);
            return new ViewHolder(row);
        }
        if (viewType != VIEW_TYPE_PC_LIBRARY_TITLE) return null;
        Context context = parent.getContext();
        float dp = context.getResources().getDisplayMetrics().density;
        TextView title = new TextView(context);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
        title.setTextColor(textColor(context));
        title.setPadding(Math.round(20 * dp), Math.round((Cards.GAP_DP + 14) * dp),
                Math.round(20 * dp), Math.round(2 * dp));
        title.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        if (parent instanceof RecyclerView) Cards.addTo((RecyclerView) parent);
        watch(adapter, parent);
        return new ViewHolder(title);
    }

    /** Binds a title, a row of tiles or a folder: false for the adapter's own types. */
    static boolean bindHolder(final BaseAllAppsAdapter adapter, ViewHolder holder,
            int position) {
        int type = holder.getItemViewType();
        if (type != VIEW_TYPE_PC_LIBRARY_TITLE && type != VIEW_TYPE_PC_LIBRARY_TILES
                && type != VIEW_TYPE_PC_LIBRARY_SWITCH && type != VIEW_TYPE_PC_LIBRARY_FOLDER
                && type != VIEW_TYPE_PC_LIBRARY_HINT) {
            return false;
        }
        List<AdapterItem> items = adapter.mApps.getAdapterItems();
        AdapterItem item = position >= 0 && position < items.size() ? items.get(position) : null;
        if (type == VIEW_TYPE_PC_LIBRARY_FOLDER) {
            PcAppFolders.bind(holder, item);
        } else if (item instanceof Switch) {
            ((SwitchView) holder.itemView).bind(((Switch) item).mode, ((Switch) item).editing);
        } else if (item instanceof TileRow) {
            ((TileRowView) holder.itemView).bind((TileRow) item);
        } else if (item instanceof Title) {
            Title title = (Title) item;
            ((TextView) holder.itemView).setText(title.title);
            if (title.opened) {
                holder.itemView.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        open(adapter, v, -1);
                    }
                });
            } else {
                holder.itemView.setOnClickListener(null);
                holder.itemView.setClickable(false);
            }
        }
        holder.itemView.setVisibility(View.VISIBLE);
        return true;
    }

    /**
     * A segmented switch, as iOS draws one: Categories, Tiles, A–Z; at its end, in the
     * alphabetical grid, the Edit button.
     */
    static final class SwitchView extends FrameLayout {
        private final TextView[] mSegments = new TextView[MODES.length];
        private final GradientDrawable[] mSelected = new GradientDrawable[MODES.length];
        private final TextView mEdit;
        private boolean mEditing;

        SwitchView(Context context) {
            super(context);
            float dp = context.getResources().getDisplayMetrics().density;
            setPadding(0, Math.round(12 * dp), 0, Math.round(2 * dp));
            LinearLayout group = new LinearLayout(context);
            GradientDrawable background = new GradientDrawable();
            background.setColor(fillColor(context));
            background.setCornerRadius(10 * dp);
            group.setBackground(background);
            int pad = Math.round(2 * dp);
            group.setPadding(pad, pad, pad, pad);
            int color = textColor(context);
            for (int i = 0; i < MODES.length; i++) {
                final int mode = MODES[i];
                TextView segment = new TextView(context);
                segment.setText(MODE_LABELS[i]);
                segment.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                segment.setTextColor(color);
                segment.setGravity(Gravity.CENTER);
                segment.setMinWidth(Math.round(84 * dp));
                segment.setPadding(Math.round(14 * dp), Math.round(5 * dp), Math.round(14 * dp),
                        Math.round(5 * dp));
                segment.setOnClickListener(v -> setMode(SwitchView.this, mode));
                mSelected[i] = new GradientDrawable();
                mSelected[i].setColor((color & 0x00ffffff) | 0x30000000);
                mSelected[i].setCornerRadius(8 * dp);
                mSegments[i] = segment;
                group.addView(segment);
            }
            addView(group, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

            mEdit = new TextView(context);
            mEdit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            mEdit.setTypeface(Typeface.create(Typeface.DEFAULT, 600, false));
            mEdit.setTextColor(accentColor(context));
            mEdit.setGravity(Gravity.CENTER);
            mEdit.setPadding(Math.round(16 * dp), Math.round(5 * dp), Math.round(20 * dp),
                    Math.round(5 * dp));
            mEdit.setOnClickListener(v -> PcAppFolders.setEditing(v, !mEditing));
            addView(mEdit, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END | Gravity.CENTER_VERTICAL));
        }

        void bind(int mode, boolean editing) {
            for (int i = 0; i < MODES.length; i++) {
                boolean selected = MODES[i] == mode;
                mSegments[i].setBackground(selected ? mSelected[i] : null);
                mSegments[i].setTypeface(
                        Typeface.create(Typeface.DEFAULT, selected ? 600 : 400, false));
                mSegments[i].setSelected(selected);
            }
            mEditing = editing;
            mEdit.setVisibility(mode == MODE_ALPHABETICAL ? VISIBLE : INVISIBLE);
            mEdit.setText(editing ? R.string.all_apps_library_edit_done
                    : R.string.all_apps_library_edit);
        }
    }

    /** A row of tiles, each as wide as two columns of icons. */
    static final class TileRowView extends ViewGroup {
        private final BaseAllAppsAdapter mAdapter;
        private final ArrayList<TileView> mTiles = new ArrayList<>();
        private int mColumns = 3;

        TileRowView(Context context, BaseAllAppsAdapter adapter) {
            super(context);
            mAdapter = adapter;
        }

        void bind(TileRow row) {
            mColumns = row.columns;
            while (mTiles.size() < mColumns) {
                TileView tile = new TileView(getContext(), mAdapter);
                mTiles.add(tile);
                addView(tile);
            }
            for (int i = 0; i < mTiles.size(); i++) {
                TileView tile = mTiles.get(i);
                if (i < row.categories.length) {
                    tile.setVisibility(VISIBLE);
                    tile.bind(row.categories[i], row.apps.get(i));
                } else {
                    tile.setVisibility(i < mColumns ? INVISIBLE : GONE);
                }
            }
            requestLayout();
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int slot = width / mColumns;
            int height = 0;
            for (TileView tile : mTiles) {
                if (tile.getVisibility() == GONE) continue;
                tile.measure(MeasureSpec.makeMeasureSpec(slot, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                height = Math.max(height, tile.getMeasuredHeight());
            }
            setMeasuredDimension(width, height);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int slot = (r - l) / mColumns;
            for (int i = 0; i < mTiles.size(); i++) {
                TileView tile = mTiles.get(i);
                if (tile.getVisibility() == GONE) continue;
                tile.layout(i * slot, 0, i * slot + tile.getMeasuredWidth(),
                        tile.getMeasuredHeight());
            }
        }
    }

    /**
     * A category's tile: up to four apps in a rounded square, three when a cluster of four more
     * stands in for the rest, the category's name under it. The apps are the launcher's own icons,
     * so a tap opens the app and a long press drags it; the cluster, the square and the name open
     * the category.
     */
    static final class TileView extends ViewGroup implements View.OnClickListener {
        private final BaseAllAppsAdapter mAdapter;
        private final BubbleTextView[] mIcons = new BubbleTextView[4];
        private final ClusterView mCluster;
        private final TextView mLabel;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mSquare = new RectF();
        private final float mDp;
        private final int mIconSize;
        private int mCategory = -1;

        TileView(Context context, BaseAllAppsAdapter adapter) {
            super(context);
            mAdapter = adapter;
            mDp = context.getResources().getDisplayMetrics().density;
            setWillNotDraw(false);
            mPaint.setColor(fillColor(context));
            for (int i = 0; i < mIcons.length; i++) {
                mIcons[i] = adapter.getIconOnCreateSetup(this);
                mIcons[i].setCenterVertically(false);
                addView(mIcons[i]);
            }
            mIconSize = mIcons[0].getIconSize();
            mCluster = new ClusterView(context);
            mCluster.setOnClickListener(this);
            addView(mCluster);
            mLabel = new TextView(context);
            mLabel.setSingleLine(true);
            mLabel.setEllipsize(TextUtils.TruncateAt.END);
            mLabel.setGravity(Gravity.CENTER_HORIZONTAL);
            mLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            mLabel.setTypeface(Typeface.create(Typeface.DEFAULT, 500, false));
            mLabel.setTextColor(textColor(context));
            mLabel.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            addView(mLabel);
            setOnClickListener(this);
        }

        void bind(int category, List<AppInfo> apps) {
            mCategory = category;
            String name = title(getContext(), category);
            mLabel.setText(name);
            setContentDescription(name);
            mCluster.setContentDescription(name);
            boolean cluster = apps.size() > 4;
            int big = cluster ? 3 : Math.min(4, apps.size());
            for (int i = 0; i < mIcons.length; i++) {
                BubbleTextView icon = mIcons[i];
                if (i < big) {
                    icon.setVisibility(VISIBLE);
                    icon.reset();
                    icon.applyFromApplicationInfo(apps.get(i));
                    icon.setContainerTextVisibility(false);
                } else {
                    icon.setVisibility(GONE);
                }
            }
            mCluster.setVisibility(cluster ? VISIBLE : GONE);
            if (cluster) mCluster.setApps(apps.subList(3, Math.min(7, apps.size())));
        }

        @Override
        public void onClick(View v) {
            if (mCategory >= 0) open(mAdapter, this, mCategory);
        }

        private int square(int slot) {
            float margin = Math.max(8 * mDp, slot * 0.07f);
            return Math.round(Math.min(slot - 2 * margin, mIconSize * 4.6f));
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int slot = MeasureSpec.getSize(widthSpec);
            int s = square(slot);
            int q = Math.round((s - 2 * s * 0.08f) / 2);
            int iconSize = Math.round(Math.min(q * 0.84f, mIconSize * TILE_ICON_SCALE));
            int exact = MeasureSpec.makeMeasureSpec(q, MeasureSpec.EXACTLY);
            for (BubbleTextView icon : mIcons) {
                icon.setIconSize(iconSize);
                icon.setPadding(0, (q - iconSize) / 2, 0, 0);
                icon.measure(exact, exact);
            }
            mCluster.measure(exact, exact);
            mLabel.measure(MeasureSpec.makeMeasureSpec(slot, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int height = Math.round(12 * mDp) + s + Math.round(6 * mDp) + mLabel.getMeasuredHeight()
                    + Math.round(6 * mDp);
            setMeasuredDimension(slot, height);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int slot = r - l;
            int s = square(slot);
            int left = (slot - s) / 2;
            int top = Math.round(12 * mDp);
            mSquare.set(left, top, left + s, top + s);
            int pad = Math.round(s * 0.08f);
            int q = mCluster.getMeasuredWidth();
            for (int i = 0; i < 4; i++) {
                View child = i < 3 || mIcons[3].getVisibility() != GONE ? mIcons[i] : mCluster;
                int x = left + pad + (i % 2) * q;
                int y = top + pad + (i / 2) * q;
                child.layout(x, y, x + q, y + q);
            }
            if (mIcons[3].getVisibility() != GONE) mCluster.layout(0, 0, 0, 0);
            int y = top + s + Math.round(6 * mDp);
            mLabel.layout(0, y, slot, y + mLabel.getMeasuredHeight());
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float radius = mSquare.width() * 0.2f;
            canvas.drawRoundRect(mSquare, radius, radius, mPaint);
        }
    }

    /** Four small icons that stand in for the rest of a category. */
    static final class ClusterView extends View {
        private final ArrayList<Drawable> mIcons = new ArrayList<>();

        ClusterView(Context context) {
            super(context);
        }

        void setApps(List<AppInfo> apps) {
            mIcons.clear();
            for (AppInfo app : apps) {
                if (app.bitmap != null) {
                    mIcons.add(app.newIcon(getContext(), iconFlags(getContext())));
                }
            }
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            int size = Math.round(Math.min(w, h) * 0.3f);
            int gap = Math.round(Math.min(w, h) * 0.07f);
            int x0 = Math.round((w - 2 * size - gap) / 2);
            int y0 = Math.round((h - 2 * size - gap) / 2);
            for (int i = 0; i < mIcons.size() && i < 4; i++) {
                int x = x0 + (i % 2) * (size + gap), y = y0 + (i / 2) * (size + gap);
                Drawable d = mIcons.get(i);
                d.setBounds(x, y, x + size, y + size);
                d.draw(canvas);
            }
        }
    }

    /** Draws a rounded card behind each title and its apps. */
    static final class Cards extends RecyclerView.ItemDecoration {
        static final int GAP_DP = 20;
        private static final WeakHashMap<RecyclerView, Boolean> sPending = new WeakHashMap<>();
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float mRadius, mGap, mBottom;

        Cards(Context context) {
            float dp = context.getResources().getDisplayMetrics().density;
            mRadius = 24 * dp;
            mGap = GAP_DP * dp;
            mBottom = 8 * dp;
            mPaint.setColor(fillColor(context));
        }

        /**
         * Adds the cards to rv after the layout in progress: RecyclerView refuses a decoration
         * during one.
         */
        static void addTo(final RecyclerView rv) {
            if (has(rv) || sPending.containsKey(rv)) return;
            sPending.put(rv, Boolean.TRUE);
            rv.post(new Runnable() {
                @Override
                public void run() {
                    if (rv.isComputingLayout()) {
                        rv.post(this);
                        return;
                    }
                    sPending.remove(rv);
                    if (!has(rv)) rv.addItemDecoration(new Cards(rv.getContext()));
                }
            });
        }

        private static boolean has(RecyclerView rv) {
            for (int i = 0; i < rv.getItemDecorationCount(); i++) {
                if (rv.getItemDecorationAt(i) instanceof Cards) return true;
            }
            return false;
        }

        @Override
        public void onDraw(Canvas canvas, RecyclerView rv, RecyclerView.State state) {
            if (!(rv.getAdapter() instanceof BaseAllAppsAdapter)) return;
            List<AdapterItem> items =
                    ((BaseAllAppsAdapter) rv.getAdapter()).mApps.getAdapterItems();
            // Per card, by its title's position: top, bottom, title seen, last app seen.
            HashMap<Integer, float[]> cards = new HashMap<>();
            for (int i = 0; i < rv.getChildCount(); i++) {
                View child = rv.getChildAt(i);
                int pos = rv.getChildAdapterPosition(child);
                if (pos < 0 || pos >= items.size()) continue;
                int start = pos;
                while (start >= 0 && !(items.get(start) instanceof Title)) {
                    if (!BaseAllAppsAdapter.isIconViewType(items.get(start).viewType)) {
                        start = -1;
                        break;
                    }
                    start--;
                }
                if (start < 0) continue;
                float top = child.getY() + (pos == start ? mGap : 0);
                float bottom = child.getY() + child.getHeight() * child.getScaleY();
                boolean last = pos + 1 >= items.size() || !BaseAllAppsAdapter.isIconViewType(
                        items.get(pos + 1).viewType);
                float[] card = cards.get(start);
                if (card == null) {
                    card = new float[] {top, bottom, 0, 0};
                    cards.put(start, card);
                }
                card[0] = Math.min(card[0], top);
                card[1] = Math.max(card[1], bottom);
                if (pos == start) card[2] = 1;
                if (last) card[3] = 1;
            }
            float left = rv.getPaddingLeft();
            float right = rv.getWidth() - rv.getPaddingRight();
            for (float[] card : cards.values()) {
                float top = card[2] != 0 ? card[0] : Math.min(card[0], -mRadius);
                float bottom = card[3] != 0
                        ? card[1] + mBottom
                        : Math.max(card[1], rv.getHeight() + mRadius);
                canvas.drawRoundRect(left, top, right, bottom, mRadius, mRadius, mPaint);
            }
        }
    }
}
