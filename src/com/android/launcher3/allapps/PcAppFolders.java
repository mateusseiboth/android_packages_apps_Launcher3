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
import static com.android.launcher3.icons.cache.CacheLookupFlag.DEFAULT_LOOKUP_FLAG;
import static com.android.launcher3.allapps.BaseAllAppsAdapter.VIEW_TYPE_PC_LIBRARY_HINT;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import androidx.recyclerview.widget.RecyclerView;
import com.android.launcher3.BubbleTextView;
import com.android.launcher3.LauncherAppState;
import com.android.launcher3.R;
import com.android.launcher3.icons.IconCache;
import com.android.launcher3.icons.cache.CacheLookupFlag;
import com.android.launcher3.logging.StatsLogManager.LauncherEvent;
import com.android.launcher3.views.ActivityContext;
import com.android.launcher3.views.OptionsPopupView;
import com.android.launcher3.views.OptionsPopupView.OptionItem;
import com.android.launcher3.allapps.AlphabeticalAppsList.FastScrollSectionInfo;
import com.android.launcher3.allapps.BaseAllAppsAdapter.AdapterItem;
import com.android.launcher3.allapps.BaseAllAppsAdapter.ViewHolder;
import com.android.launcher3.graphics.ShapeDelegate;
import com.android.launcher3.graphics.ThemeManager;
import com.android.launcher3.model.data.AppInfo;
import java.lang.ref.WeakReference;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.WeakHashMap;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Folders in the App Library's alphabetical view, first in the grid.
 *
 * In Edit mode a hold on an app picks it up: dropped on another app it makes a folder of the two,
 * dropped on a folder it joins it, and dragged out of an open folder it leaves it. Dragged onto
 * another app of an open folder it takes that app's place. A folder of one app is no folder, as
 * on the home screen. A tap opens a folder over the apps, where a tap on its name renames it.
 *
 * Kept in the App Library's preferences, as lists of component#user.
 */
public final class PcAppFolders {
    private static final String TAG = "PcAppFolders";

    private static final String PREF_FOLDERS = "folders";

    /** Up to how many apps a folder's icon shows. */
    private static final int PREVIEW_APPS = 4;
    /** Up to how many columns an open folder has. */
    private static final int MAX_COLUMNS = 4;

    /** A folder: its name and its apps, in order. */
    static final class Folder {
        final long id;
        String name;
        final ArrayList<String> keys = new ArrayList<>();

        Folder(long id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    /** A folder in the grid, with those of its apps that are installed. */
    static final class FolderItem extends AdapterItem {
        final Folder folder;
        final String name;
        final List<AppInfo> apps;

        FolderItem(Folder folder, List<AppInfo> apps) {
            super(VIEW_TYPE_PC_LIBRARY_FOLDER);
            this.folder = folder;
            this.name = folder.name;
            this.apps = apps;
        }

        @Override
        public boolean isSameAs(AdapterItem other) {
            return other instanceof FolderItem && ((FolderItem) other).folder == folder;
        }

        @Override
        public boolean isContentSame(AdapterItem other) {
            return other instanceof FolderItem && TextUtils.equals(((FolderItem) other).name, name)
                    && ((FolderItem) other).apps.equals(apps);
        }
    }

    /** What Edit mode does, over the grid. */
    static final class Hint extends AdapterItem {
        Hint() {
            super(VIEW_TYPE_PC_LIBRARY_HINT);
        }

        @Override
        public boolean isSameAs(AdapterItem other) {
            return other instanceof Hint;
        }

        @Override
        public boolean isContentSame(AdapterItem other) {
            return other instanceof Hint;
        }
    }

    private static ArrayList<Folder> sFolders;
    private static boolean sEditing;
    /** What ends Edit mode when the drawer hides. */
    private static WeakReference<EditWatcher> sWatcher;
    /** The lists whose apps can be dragged in Edit mode. */
    private static final WeakHashMap<RecyclerView, Boolean> sDraggable = new WeakHashMap<>();

    private PcAppFolders() {}

    /** As ComponentKey.toString(). */
    private static String key(AppInfo app) {
        return app.componentName.flattenToString() + "#" + app.user.hashCode();
    }

    private static ArrayList<Folder> folders(Context context) {
        if (sFolders != null) return sFolders;
        sFolders = new ArrayList<>();
        try {
            JSONArray folders = new JSONArray(
                    PcAppLibrary.prefs(context).getString(PREF_FOLDERS, "[]"));
            for (int i = 0; i < folders.length(); i++) {
                JSONObject o = folders.getJSONObject(i);
                Folder folder = new Folder(o.getLong("id"), o.optString("name"));
                JSONArray apps = o.getJSONArray("apps");
                for (int j = 0; j < apps.length(); j++) folder.keys.add(apps.getString(j));
                sFolders.add(folder);
            }
        } catch (Exception e) {
            Log.w(TAG, "folders", e);
        }
        return sFolders;
    }

    /** Stores the folders and rebuilds the lists. */
    private static void save(Context context) {
        try {
            JSONArray folders = new JSONArray();
            for (Folder folder : folders(context)) {
                folders.put(new JSONObject().put("id", folder.id).put("name", folder.name)
                        .put("apps", new JSONArray(folder.keys)));
            }
            PcAppLibrary.prefs(context).edit().putString(PREF_FOLDERS, folders.toString())
                    .apply();
        } catch (Exception e) {
            Log.w(TAG, "save", e);
        }
        PcAppLibrary.refresh();
    }

    /** Takes app out of the folders it is in; one left with an app only goes away. */
    private static void takeOut(Context context, AppInfo app) {
        String key = key(app);
        ArrayList<Folder> folders = folders(context);
        for (int i = folders.size() - 1; i >= 0; i--) {
            Folder folder = folders.get(i);
            if (folder.keys.remove(key) && folder.keys.size() < 2) folders.remove(i);
        }
    }

    /** Makes a folder of target and app, named after their category. */
    private static Folder create(Context context, AppInfo target, AppInfo app) {
        takeOut(context, target);
        takeOut(context, app);
        long id = System.currentTimeMillis();
        for (Folder folder : folders(context)) id = Math.max(id, folder.id + 1);
        Folder folder = new Folder(id, PcAppLibrary.folderName(context, target, app));
        folder.keys.add(key(target));
        folder.keys.add(key(app));
        folders(context).add(folder);
        save(context);
        return folder;
    }

    private static void add(Context context, Folder folder, AppInfo app) {
        takeOut(context, app);
        // takeOut may have dropped the folder if app was one of its two.
        if (!folders(context).contains(folder)) folders(context).add(folder);
        folder.keys.add(key(app));
        save(context);
    }

    static boolean isEditing() {
        return sEditing;
    }

    /** Starts or ends Edit mode, in which apps can be dragged into folders. */
    static void setEditing(View from, boolean editing) {
        stopEditing();
        sEditing = editing;
        ViewGroup container = container(from);
        if (editing && container != null) {
            EditWatcher watcher = new EditWatcher(from.getContext());
            sWatcher = new WeakReference<>(watcher);
            container.addView(watcher, new ViewGroup.LayoutParams(0, 0));
        }
        PcAppLibrary.refresh();
    }

    /** Ends Edit mode, without rebuilding the lists. */
    static void stopEditing() {
        EditWatcher watcher = sWatcher == null ? null : sWatcher.get();
        sWatcher = null;
        sEditing = false;
        if (watcher != null && watcher.getParent() instanceof ViewGroup) {
            ((ViewGroup) watcher.getParent()).removeView(watcher);
        }
    }

    /** Ends Edit mode when the apps go away: the drawer hides, or its window closes. */
    private static final class EditWatcher extends View {
        EditWatcher(Context context) {
            super(context);
        }

        private boolean current() {
            return sWatcher != null && sWatcher.get() == this;
        }

        @Override
        public void onVisibilityAggregated(boolean isVisible) {
            super.onVisibilityAggregated(isVisible);
            if (!isVisible && current()) {
                post(() -> {
                    if (current()) setEditing(this, false);
                });
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (current()) {
                sWatcher = null;
                sEditing = false;
                new Handler(Looper.getMainLooper()).post(PcAppLibrary::refresh);
            }
        }
    }

    /** The apps' container, over which open folders and dragged apps are drawn. */
    private static ViewGroup container(View view) {
        for (ViewParent p = view.getParent(); p != null; p = p.getParent()) {
            if (p instanceof ActivityAllAppsContainerView) return (ViewGroup) p;
        }
        return null;
    }

    /**
     * Adds the alphabetical view to items and sections: the folders, then the apps in none, as
     * addAppsWithSections does. Returns the next position.
     */
    static int addApps(Context context, List<AppInfo> apps, List<AdapterItem> items,
            List<FastScrollSectionInfo> sections, int position) {
        if (sEditing) {
            items.add(new Hint());
            position++;
        }
        HashMap<String, AppInfo> installed = new HashMap<>();
        for (AppInfo app : apps) installed.put(key(app), app);
        HashSet<AppInfo> filed = new HashSet<>();
        ArrayList<FolderItem> shown = new ArrayList<>();
        for (Folder folder : folders(context)) {
            ArrayList<AppInfo> content = new ArrayList<>();
            for (String key : folder.keys) {
                AppInfo app = installed.get(key);
                if (app != null && !filed.contains(app)) content.add(app);
            }
            if (content.size() < 2) continue;
            filed.addAll(content);
            shown.add(new FolderItem(folder, content));
        }
        Collator collator = Collator.getInstance();
        shown.sort((a, b) -> collator.compare(a.name, b.name));
        int first = position;
        items.addAll(shown);
        position += shown.size();
        String section = null;
        for (AppInfo app : apps) {
            if (filed.contains(app)) continue;
            items.add(AdapterItem.asApp(app));
            if (app.sectionName != null && !app.sectionName.equals(section)) {
                // The first letter takes in the folders.
                sections.add(new FastScrollSectionInfo(app.sectionName,
                        section == null ? first : position));
                section = app.sectionName;
            }
            position++;
        }
        return position;
    }

    /** Lets the apps of rv be dragged in Edit mode. */
    static void attach(BaseAllAppsAdapter adapter, ViewGroup parent) {
        if (!(parent instanceof RecyclerView) || sDraggable.containsKey(parent)) return;
        final RecyclerView rv = (RecyclerView) parent;
        sDraggable.put(rv, Boolean.TRUE);
        final GridDrag drag = new GridDrag(adapter, rv);
        // RecyclerView refuses a decoration during a layout.
        rv.post(new Runnable() {
            @Override
            public void run() {
                if (rv.isComputingLayout()) {
                    rv.post(this);
                    return;
                }
                rv.addItemDecoration(drag.mHover);
                rv.addOnItemTouchListener(drag);
            }
        });
    }

    static ViewHolder createHolder(BaseAllAppsAdapter adapter, ViewGroup parent, int viewType) {
        Context context = parent.getContext();
        if (viewType == VIEW_TYPE_PC_LIBRARY_HINT) {
            float dp = context.getResources().getDisplayMetrics().density;
            TextView hint = new TextView(context);
            hint.setText(R.string.all_apps_library_edit_hint);
            hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            hint.setTextColor(PcAppLibrary.textColor(context));
            hint.setAlpha(0.7f);
            hint.setGravity(Gravity.CENTER);
            hint.setPadding(Math.round(16 * dp), Math.round(8 * dp), Math.round(16 * dp),
                    Math.round(4 * dp));
            hint.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            return new ViewHolder(hint);
        }
        // The launcher's own icon, but none of an app's actions.
        BubbleTextView icon = adapter.getIconOnCreateSetup(parent);
        icon.setCustomActionsListener(null);
        icon.setAccessibilityDelegate(null);
        icon.setOnClickListener(v -> {
            FolderItem item = itemOf(adapter, v);
            if (item != null) open(adapter, v, item);
        });
        icon.setOnLongClickListener(v -> {
            FolderItem item = itemOf(adapter, v);
            if (isEditing() || item == null) {
                setEditing(v, true);
                return true;
            }
            showFolderMenu(v, item);
            return true;
        });
        return new ViewHolder(icon);
    }

    /**
     * A hold on a folder outside Edit mode: its menu, "Pin to taskbar" where there is a taskbar
     * (#606: a Start menu folder could not go to the taskbar) and "Edit folders".
     */
    private static void showFolderMenu(View icon, FolderItem item) {
        Context context = icon.getContext();
        ActivityContext activity = ActivityContext.lookupContext(context);
        List<OptionItem> options = new ArrayList<>();
        if (activity.canPinFolderToTaskbar()) {
            options.add(new OptionItem(context, R.string.all_apps_library_pin_folder,
                    R.drawable.ic_pin, LauncherEvent.IGNORE, v -> {
                        boolean pinned = activity.pinFolderToTaskbar(item.name, item.apps);
                        if (!pinned) {
                            android.widget.Toast.makeText(context,
                                    R.string.all_apps_library_pin_folder_full,
                                    android.widget.Toast.LENGTH_SHORT).show();
                        }
                        return true;
                    }));
        }
        options.add(new OptionItem(context, R.string.all_apps_library_edit_folders,
                R.drawable.ic_edit_no_shadow, LauncherEvent.IGNORE, v -> {
                    setEditing(icon, true);
                    return true;
                }));
        int[] location = new int[2];
        icon.getLocationInWindow(location);
        RectF target = new RectF(location[0], location[1], location[0] + icon.getWidth(),
                location[1] + icon.getHeight());
        OptionsPopupView.showNoReturn(activity, target, options, true);
    }

    /**
     * "Add to folder" in the menu of an app of the Start menu: Edit mode in the alphabetical view,
     * where the app can be dropped on another app or a folder (#606).
     */
    public static void startEditingFrom(View from) {
        PcAppLibrary.showAlphabetical(from);
        setEditing(from, true);
    }

    /** The folder each preview icon shows now, so a late themed icon redraws only its own. */
    private static final WeakHashMap<BubbleTextView, FolderItem> sPreviews = new WeakHashMap<>();

    static void bind(ViewHolder holder, AdapterItem item) {
        if (!(item instanceof FolderItem)) return;
        FolderItem folder = (FolderItem) item;
        BubbleTextView icon = (BubbleTextView) holder.itemView;
        icon.reset();
        sPreviews.put(icon, folder);
        applyPreview(icon, folder);
        requestThemedIcons(icon, folder);
    }

    private static void applyPreview(BubbleTextView icon, FolderItem folder) {
        Context context = icon.getContext();
        icon.applyIconAndLabel(new FolderDrawable(context, folder.apps), folder.name,
                context.getString(R.string.apps_folder_name_format_exact,
                        context.getString(R.string.app_folder_type_name), folder.name,
                        folder.apps.size()));
    }

    /**
     * The apps of a folder are not in the list, so none of their icons asked the cache for its
     * themed version, as the list's icons do when shown (BubbleTextView.verifyHighRes): with themed
     * icons on, the preview drew the plain icon of every app whose themed one was never loaded
     * (#606). Asks for those, and redraws the preview when each one comes.
     */
    private static void requestThemedIcons(BubbleTextView icon, FolderItem folder) {
        Context context = icon.getContext();
        CacheLookupFlag expected =
                DEFAULT_LOOKUP_FLAG.withThemeIcon(ALLAPPS_THEMED_ICONS.get(context));
        IconCache cache = LauncherAppState.getInstance(context).getIconCache();
        for (AppInfo app : folder.apps) {
            if (!app.getMatchingLookupFlag().isVisuallyLessThan(expected)) continue;
            cache.updateIconInBackground(icon::post, info -> {
                if (sPreviews.get(icon) == folder) applyPreview(icon, folder);
            }, app, expected);
        }
    }

    private static FolderItem itemOf(BaseAllAppsAdapter adapter, View cell) {
        AdapterItem item = adapterItem(adapter, cell);
        return item instanceof FolderItem ? (FolderItem) item : null;
    }

    private static AdapterItem adapterItem(BaseAllAppsAdapter adapter, View cell) {
        if (cell == null || !(cell.getParent() instanceof RecyclerView)) return null;
        int position = ((RecyclerView) cell.getParent()).getChildAdapterPosition(cell);
        List<AdapterItem> items = adapter.mApps.getAdapterItems();
        return position >= 0 && position < items.size() ? items.get(position) : null;
    }

    /** Opens a folder over the apps; cell gives the size of its icons. */
    private static void open(BaseAllAppsAdapter adapter, View cell, FolderItem item) {
        ViewGroup container = container(cell);
        if (container == null || cell.getWidth() == 0) return;
        FolderPanel panel = new FolderPanel(container.getContext(), adapter, item,
                cell.getWidth(), cell.getHeight());
        container.addView(panel, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private static int themeColor(Context context, int attr, int fallback) {
        TypedArray a = context.obtainStyledAttributes(new int[] {attr});
        int color = a.getColor(0, fallback);
        a.recycle();
        return color;
    }

    private static ShapeDelegate folderShape(Context context) {
        return ThemeManager.INSTANCE.get(context).getFolderShape();
    }

    /** Where view is in ancestor. */
    private static void offsetIn(View view, View ancestor, int[] out) {
        int[] a = new int[2];
        view.getLocationInWindow(out);
        ancestor.getLocationInWindow(a);
        out[0] -= a[0];
        out[1] -= a[1];
    }

    /** A folder's icon as the home screen draws one: its shape and color, its first apps in it. */
    static final class FolderDrawable extends Drawable {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final ShapeDelegate mShape;
        private final ArrayList<Drawable> mIcons = new ArrayList<>();

        FolderDrawable(Context context, List<AppInfo> apps) {
            mPaint.setColor(themeColor(context, R.attr.folderPreviewColor,
                    PcAppLibrary.fillColor(context)));
            mShape = folderShape(context);
            for (AppInfo app : apps) {
                if (mIcons.size() == PREVIEW_APPS) break;
                if (app.bitmap != null) {
                    mIcons.add(app.newIcon(context, PcAppLibrary.iconFlags(context)));
                }
            }
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float size = Math.min(b.width(), b.height());
            float radius = size * 0.48f;
            mShape.drawShape(canvas, b.exactCenterX() - radius, b.exactCenterY() - radius, radius,
                    mPaint);
            // Two rows of two, centred.
            int icon = Math.round(size * 0.3f);
            int gap = Math.round(size * 0.06f);
            int n = mIcons.size();
            int rows = (n + 1) / 2;
            float top = b.exactCenterY() - (rows * icon + (rows - 1) * gap) / 2f;
            for (int i = 0; i < n; i++) {
                int inRow = i / 2 < n / 2 ? 2 : n % 2;
                float left = b.exactCenterX() - (inRow * icon + (inRow - 1) * gap) / 2f;
                int x = Math.round(left + (i % 2) * (icon + gap));
                int y = Math.round(top + (i / 2) * (icon + gap));
                Drawable d = mIcons.get(i);
                d.setBounds(x, y, x + icon, y + icon);
                d.draw(canvas);
            }
        }

        @Override
        public void setAlpha(int alpha) {
            mPaint.setAlpha(alpha);
            for (Drawable d : mIcons) d.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            mPaint.setColorFilter(filter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /**
     * Moves an app in Edit mode. A hold on it, or a mouse drag, picks it up; then it follows the
     * pointer, drawn over the apps' container, until it is let go.
     */
    abstract static class Drag {
        final ViewGroup mHost;
        private final float mSlop;
        private final Runnable mPickUp = this::pickUp;
        /** The app's view pressed, then picked up. */
        View mCell;
        /** The app picked up, while dragged. */
        AppInfo mApp;
        private float mDownX, mDownY;
        private boolean mMouse;
        private ViewGroup mLayer;
        private Drawable mGhost;
        private final int[] mOffset = new int[2];
        private final Rect mIcon = new Rect();

        Drag(ViewGroup host) {
            mHost = host;
            mSlop = ViewConfiguration.get(host.getContext()).getScaledTouchSlop();
        }

        /** The view of the app at x, y of the host, or null. */
        abstract View cellAt(float x, float y);

        abstract AppInfo appOf(View cell);

        abstract void onMove(float x, float y);

        abstract void onDrop(float x, float y);

        void onEnd() {}

        boolean dragging() {
            return mApp != null;
        }

        /** Returns whether the drag takes the touch from the views under it. */
        boolean intercept(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    end();
                    View cell = sEditing ? cellAt(e.getX(), e.getY()) : null;
                    if (cell == null || appOf(cell) == null) return false;
                    mCell = cell;
                    mDownX = e.getX();
                    mDownY = e.getY();
                    mMouse = e.isFromSource(InputDevice.SOURCE_MOUSE);
                    if (!mMouse) {
                        mHost.postDelayed(mPickUp, ViewConfiguration.getLongPressTimeout() / 2);
                    }
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (dragging()) {
                        // The views under it get this one as a cancel.
                        touch(e);
                        return true;
                    }
                    if (mCell != null
                            && Math.hypot(e.getX() - mDownX, e.getY() - mDownY) > mSlop) {
                        if (mMouse) {
                            pickUp();
                            touch(e);
                            return dragging();
                        }
                        // A scroll.
                        letGo();
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (dragging()) {
                        touch(e);
                        return true;
                    }
                    letGo();
                    return false;
                default:
                    return dragging();
            }
        }

        /** Moves or lets go of the app picked up. */
        void touch(MotionEvent e) {
            if (!dragging()) return;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    place(e.getX(), e.getY());
                    onMove(e.getX(), e.getY());
                    break;
                case MotionEvent.ACTION_UP:
                    place(e.getX(), e.getY());
                    onDrop(e.getX(), e.getY());
                    end();
                    break;
                case MotionEvent.ACTION_CANCEL:
                    end();
                    break;
                default:
                    break;
            }
        }

        /** Forgets a press that did not become a drag. */
        void letGo() {
            if (!dragging()) {
                mHost.removeCallbacks(mPickUp);
                mCell = null;
            }
        }

        private void pickUp() {
            mHost.removeCallbacks(mPickUp);
            AppInfo app = mCell == null || !sEditing ? null : appOf(mCell);
            ViewGroup layer = container(mHost);
            if (app == null || app.bitmap == null || layer == null
                    || !(mCell instanceof BubbleTextView)) {
                mCell = null;
                return;
            }
            mApp = app;
            mLayer = layer;
            // Neither a tap nor the launcher's own long press.
            mCell.cancelLongPress();
            MotionEvent cancel = MotionEvent.obtain(0, 0, MotionEvent.ACTION_CANCEL, 0, 0, 0);
            mCell.dispatchTouchEvent(cancel);
            cancel.recycle();
            ViewParent parent = mHost.getParent();
            if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
            mHost.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);

            int[] cell = new int[2];
            offsetIn(mCell, mHost, cell);
            ((BubbleTextView) mCell).getIconBounds(mIcon);
            mIcon.offset(cell[0], cell[1]);
            offsetIn(mHost, mLayer, mOffset);
            mGhost = app.newIcon(mHost.getContext(),
                    PcAppLibrary.iconFlags(mHost.getContext()));
            mLayer.getOverlay().add(mGhost);
            mCell.setAlpha(0.3f);
            place(mDownX, mDownY);
            onMove(mDownX, mDownY);
        }

        /** Draws the app under the pointer, a little bigger, held where it was picked up. */
        private void place(float x, float y) {
            if (mGhost == null) return;
            float scale = 1.1f;
            float w = mIcon.width() * scale, h = mIcon.height() * scale;
            float left = mOffset[0] + x - (mDownX - mIcon.left) * scale;
            float top = mOffset[1] + y - (mDownY - mIcon.top) * scale;
            mGhost.setBounds(Math.round(left), Math.round(top), Math.round(left + w),
                    Math.round(top + h));
            mLayer.invalidate();
        }

        void end() {
            mHost.removeCallbacks(mPickUp);
            if (mGhost != null) {
                mLayer.getOverlay().remove(mGhost);
                mLayer.invalidate();
            }
            if (mCell != null) mCell.setAlpha(1f);
            boolean dragged = mApp != null;
            mGhost = null;
            mApp = null;
            mCell = null;
            if (dragged) onEnd();
        }
    }

    /** Drags an app of the grid onto another, or onto a folder. */
    static final class GridDrag extends Drag implements RecyclerView.OnItemTouchListener {
        private final BaseAllAppsAdapter mAdapter;
        private final RecyclerView mRv;
        private final float mEdge, mStep;
        /** The app or folder the dragged app is over. */
        private View mTarget;
        private float mX, mY;
        private boolean mScrolling;
        private final Runnable mScroll = this::scroll;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Rect mBounds = new Rect();

        /** Draws a folder's shape behind the target, as the home screen does. */
        final RecyclerView.ItemDecoration mHover = new RecyclerView.ItemDecoration() {
            @Override
            public void onDraw(Canvas canvas, RecyclerView rv, RecyclerView.State state) {
                if (mTarget == null || mTarget.getParent() != rv) return;
                ((BubbleTextView) mTarget).getIconBounds(mBounds);
                float radius = mBounds.width() * 0.62f;
                float cx = mTarget.getX() + mBounds.exactCenterX();
                float cy = mTarget.getY() + mBounds.exactCenterY();
                folderShape(rv.getContext()).drawShape(canvas, cx - radius, cy - radius, radius,
                        mPaint);
            }
        };

        GridDrag(BaseAllAppsAdapter adapter, RecyclerView rv) {
            super(rv);
            mAdapter = adapter;
            mRv = rv;
            float dp = rv.getResources().getDisplayMetrics().density;
            mEdge = 56 * dp;
            mStep = 12 * dp;
            mPaint.setColor(themeColor(rv.getContext(), R.attr.folderPreviewColor,
                    PcAppLibrary.fillColor(rv.getContext())));
        }

        @Override
        View cellAt(float x, float y) {
            return mRv.findChildViewUnder(x, y);
        }

        @Override
        AppInfo appOf(View cell) {
            AdapterItem item = adapterItem(mAdapter, cell);
            return item != null && item.viewType == BaseAllAppsAdapter.VIEW_TYPE_ICON
                    && cell instanceof BubbleTextView ? item.itemInfo : null;
        }

        @Override
        void onMove(float x, float y) {
            mX = x;
            mY = y;
            View target = cellAt(x, y);
            if (target == mCell || (appOf(target) == null && itemOf(mAdapter, target) == null)) {
                target = null;
            }
            if (target != mTarget) {
                mTarget = target;
                mRv.invalidate();
            }
            if (!mScrolling && scrollStep() != 0) {
                mScrolling = true;
                mRv.postOnAnimation(mScroll);
            }
        }

        private int scrollStep() {
            if (mY < mEdge) return -Math.round(mStep);
            if (mY > mRv.getHeight() - mEdge) return Math.round(mStep);
            return 0;
        }

        /** Scrolls while the app is held at the top or the bottom. */
        private void scroll() {
            int dy = dragging() ? scrollStep() : 0;
            if (dy == 0) {
                mScrolling = false;
                return;
            }
            mRv.scrollBy(0, dy);
            onMove(mX, mY);
            mRv.postOnAnimation(mScroll);
        }

        @Override
        void onDrop(float x, float y) {
            onMove(x, y);
            if (mTarget == null) return;
            Context context = mRv.getContext();
            FolderItem folder = itemOf(mAdapter, mTarget);
            if (folder != null) {
                add(context, folder.folder, mApp);
                return;
            }
            AppInfo other = appOf(mTarget);
            if (other == null) return;
            final int width = mTarget.getWidth(), height = mTarget.getHeight();
            final Folder created = create(context, other, mApp);
            // Open, to show where the apps went and to name the folder.
            mRv.post(() -> {
                List<AdapterItem> items = mAdapter.mApps.getAdapterItems();
                for (AdapterItem item : items) {
                    if (item instanceof FolderItem && ((FolderItem) item).folder == created) {
                        ViewGroup container = container(mRv);
                        if (container == null) return;
                        container.addView(new FolderPanel(container.getContext(), mAdapter,
                                        (FolderItem) item, width, height),
                                new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT));
                        return;
                    }
                }
            });
        }

        @Override
        void onEnd() {
            mTarget = null;
            mRv.removeCallbacks(mScroll);
            mScrolling = false;
            mRv.invalidate();
        }

        @Override
        public boolean onInterceptTouchEvent(RecyclerView rv, MotionEvent e) {
            return intercept(e);
        }

        @Override
        public void onTouchEvent(RecyclerView rv, MotionEvent e) {
            touch(e);
        }

        @Override
        public void onRequestDisallowInterceptTouchEvent(boolean disallowIntercept) {
            if (disallowIntercept) letGo();
        }
    }

    /** An open folder, over the apps: its name, which a tap edits, and its apps. */
    static final class FolderPanel extends FrameLayout {
        private final BaseAllAppsAdapter mAdapter;
        private final Folder mFolder;
        private final ArrayList<AppInfo> mApps;
        private final LinearLayout mCard;
        private final EditText mName;
        private final TextView mHint;
        private final Grid mGrid;
        private final PanelDrag mDrag;
        private final OnBackInvokedCallback mBack = () -> close();
        private OnBackInvokedDispatcher mDispatcher;
        private boolean mClosed;

        FolderPanel(Context context, BaseAllAppsAdapter adapter, FolderItem item, int cellWidth,
                int cellHeight) {
            super(context);
            mAdapter = adapter;
            mFolder = item.folder;
            mApps = new ArrayList<>(item.apps);
            float dp = context.getResources().getDisplayMetrics().density;
            setBackgroundColor(0x33000000);
            // A tap around the folder closes it.
            setOnClickListener(v -> close());

            mCard = new LinearLayout(context);
            mCard.setOrientation(LinearLayout.VERTICAL);
            mCard.setClickable(true);
            GradientDrawable background = new GradientDrawable();
            background.setColor(themeColor(context, R.attr.folderBackgroundColor,
                    0xff303030));
            background.setCornerRadius(28 * dp);
            mCard.setBackground(background);
            mCard.setElevation(8 * dp);
            int pad = Math.round(16 * dp);
            mCard.setPadding(pad, pad, pad, pad);

            int textColor = themeColor(context, R.attr.folderTextColor,
                    PcAppLibrary.textColor(context));
            mName = new EditText(context);
            mName.setText(mFolder.name);
            mName.setHint(R.string.folder_hint_text);
            mName.setTextColor(textColor);
            mName.setHintTextColor(themeColor(context, R.attr.folderHintTextColor,
                    textColor & 0x99ffffff));
            mName.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            mName.setGravity(Gravity.CENTER);
            mName.setBackground(null);
            mName.setSingleLine(true);
            mName.setImeOptions(EditorInfo.IME_ACTION_DONE);
            mName.setSelectAllOnFocus(true);
            mName.setOnEditorActionListener((v, action, event) -> {
                if (action != EditorInfo.IME_ACTION_DONE) return false;
                rename();
                hideKeyboard();
                mName.clearFocus();
                return true;
            });
            mName.setOnFocusChangeListener((v, focused) -> {
                if (!focused) rename();
            });
            mCard.addView(mName, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mHint = new TextView(context);
            mHint.setText(R.string.all_apps_library_folder_hint);
            mHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            mHint.setTextColor(textColor);
            mHint.setAlpha(0.7f);
            mHint.setGravity(Gravity.CENTER);
            mHint.setPadding(0, 0, 0, Math.round(8 * dp));
            mHint.setVisibility(sEditing ? VISIBLE : GONE);
            mCard.addView(mHint, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            mGrid = new Grid(context, adapter, cellWidth, cellHeight);
            bind();
            ScrollView scroll = new ScrollView(context);
            scroll.setVerticalScrollBarEnabled(false);
            scroll.addView(mGrid);
            mCard.addView(scroll, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
            lp.setMargins(pad, pad, pad, pad);
            addView(mCard, lp);
            mDrag = new PanelDrag(this);

            setAlpha(0f);
            mCard.setScaleX(0.9f);
            mCard.setScaleY(0.9f);
            animate().alpha(1f).setDuration(150);
            mCard.animate().scaleX(1f).scaleY(1f).setDuration(150);
        }

        /** Shows the apps; the name and the hint as wide as they are, so that the hint wraps. */
        private void bind() {
            mGrid.bind(mApps);
            mName.getLayoutParams().width = mGrid.width();
            mHint.getLayoutParams().width = mGrid.width();
            mCard.requestLayout();
        }

        private void rename() {
            String name = mName.getText().toString().trim();
            if (name.isEmpty() || name.equals(mFolder.name)) return;
            mFolder.name = name;
            save(getContext());
        }

        private void hideKeyboard() {
            InputMethodManager imm = getContext().getSystemService(InputMethodManager.class);
            if (imm != null) imm.hideSoftInputFromWindow(getWindowToken(), 0);
        }

        /** Takes app out of the folder; a folder left with one app goes away. */
        void remove(AppInfo app) {
            mFolder.keys.remove(key(app));
            mApps.remove(app);
            if (mApps.size() < 2) {
                folders(getContext()).remove(mFolder);
                close();
            } else {
                bind();
            }
            save(getContext());
        }

        /** Stores the apps in the order shown; the keys of apps not installed keep their places. */
        private void saveOrder() {
            HashSet<String> shown = new HashSet<>();
            for (AppInfo app : mApps) shown.add(key(app));
            int next = 0;
            for (int i = 0; i < mFolder.keys.size() && next < mApps.size(); i++) {
                if (shown.contains(mFolder.keys.get(i))) {
                    mFolder.keys.set(i, key(mApps.get(next++)));
                }
            }
            save(getContext());
        }

        void close() {
            if (mClosed) return;
            mClosed = true;
            rename();
            hideKeyboard();
            mDrag.end();
            animate().alpha(0f).setDuration(100).withEndAction(this::removeSelf);
        }

        private void removeSelf() {
            if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            mDispatcher = findOnBackInvokedDispatcher();
            if (mDispatcher != null) {
                mDispatcher.registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_OVERLAY, mBack);
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (mDispatcher != null) mDispatcher.unregisterOnBackInvokedCallback(mBack);
            mDispatcher = null;
            if (!mClosed) {
                mClosed = true;
                rename();
            }
        }

        @Override
        public void onVisibilityAggregated(boolean isVisible) {
            super.onVisibilityAggregated(isVisible);
            // The drawer closed under it.
            if (!isVisible && !mClosed) {
                mClosed = true;
                rename();
                post(this::removeSelf);
            }
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            if (event.getKeyCode() == KeyEvent.KEYCODE_BACK && !mName.hasFocus()) {
                if (event.getAction() == KeyEvent.ACTION_UP) close();
                return true;
            }
            return super.dispatchKeyEvent(event);
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            return mDrag.intercept(e) || super.onInterceptTouchEvent(e);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (mDrag.dragging()) {
                mDrag.touch(e);
                return true;
            }
            return super.onTouchEvent(e);
        }

        @Override
        public void requestDisallowInterceptTouchEvent(boolean disallowIntercept) {
            super.requestDisallowInterceptTouchEvent(disallowIntercept);
            if (disallowIntercept) mDrag.letGo();
        }

        /** Drags an app out of the folder, which takes it out, or to another place in it. */
        final class PanelDrag extends Drag {
            private final int[] mAt = new int[2];
            /** Whether the apps were moved and their order is not stored yet. */
            private boolean mMoved;

            PanelDrag(ViewGroup host) {
                super(host);
            }

            @Override
            View cellAt(float x, float y) {
                for (int i = 0; i < mGrid.getChildCount(); i++) {
                    View cell = mGrid.getChildAt(i);
                    offsetIn(cell, FolderPanel.this, mAt);
                    if (x >= mAt[0] && x < mAt[0] + cell.getWidth() && y >= mAt[1]
                            && y < mAt[1] + cell.getHeight()) {
                        return cell;
                    }
                }
                return null;
            }

            @Override
            AppInfo appOf(View cell) {
                return cell != null && cell.getTag() instanceof AppInfo
                        ? (AppInfo) cell.getTag() : null;
            }

            private boolean outside(float x, float y) {
                return x < mCard.getLeft() || x >= mCard.getRight() || y < mCard.getTop()
                        || y >= mCard.getBottom();
            }

            @Override
            void onMove(float x, float y) {
                boolean out = outside(x, y);
                mCard.setAlpha(out ? 0.6f : 1f);
                if (!out) moveTo(cellAt(x, y));
            }

            /** Puts the app picked up in the place of target; the apps between move over. */
            private void moveTo(View target) {
                if (target == null || target == mCell || appOf(target) == null) return;
                int from = mGrid.indexOfChild(mCell);
                int to = mGrid.indexOfChild(target);
                if (from < 0 || to < 0) return;
                mGrid.removeViewAt(from);
                mGrid.addView(mCell, to);
                mApps.add(to, mApps.remove(from));
                mMoved = true;
            }

            @Override
            void onDrop(float x, float y) {
                if (!outside(x, y)) return;
                // Taken out after moving others: the order shown is the one kept.
                if (mMoved) saveOrder();
                mMoved = false;
                remove(mApp);
            }

            @Override
            void onEnd() {
                mCard.setAlpha(1f);
                if (!mMoved) return;
                mMoved = false;
                saveOrder();
            }
        }
    }

    /** An open folder's apps, in cells as big as the drawer's. */
    static final class Grid extends ViewGroup {
        private final BaseAllAppsAdapter mAdapter;
        private final int mCellWidth, mCellHeight;
        private int mColumns = 2;

        Grid(Context context, BaseAllAppsAdapter adapter, int cellWidth, int cellHeight) {
            super(context);
            mAdapter = adapter;
            mCellWidth = cellWidth;
            mCellHeight = cellHeight;
        }

        void bind(List<AppInfo> apps) {
            removeAllViews();
            mColumns = Math.min(MAX_COLUMNS,
                    Math.max(2, (int) Math.ceil(Math.sqrt(apps.size()))));
            for (AppInfo app : apps) {
                // The launcher's own icon: a tap opens the app, a long press drags it out.
                BubbleTextView icon = mAdapter.getIconOnCreateSetup(this);
                icon.applyFromApplicationInfo(app);
                addView(icon);
            }
            requestLayout();
        }

        int width() {
            return mColumns * mCellWidth;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int n = getChildCount();
            for (int i = 0; i < n; i++) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(mCellWidth, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(mCellHeight, MeasureSpec.EXACTLY));
            }
            int rows = (n + mColumns - 1) / mColumns;
            setMeasuredDimension(mColumns * mCellWidth, rows * mCellHeight);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            for (int i = 0; i < getChildCount(); i++) {
                int x = (i % mColumns) * mCellWidth, y = (i / mColumns) * mCellHeight;
                getChildAt(i).layout(x, y, x + mCellWidth, y + mCellHeight);
            }
        }
    }
}
