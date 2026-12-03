/*
 * Copyright (C) 2023 The Android Open Source Project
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
package com.android.launcher3.taskbar;

import static android.view.MotionEvent.ACTION_HOVER_ENTER;
import static android.view.MotionEvent.ACTION_HOVER_EXIT;
import static android.view.View.ALPHA;

import static com.android.launcher3.AbstractFloatingView.TYPE_ACTION_POPUP;
import static com.android.launcher3.AbstractFloatingView.TYPE_FOLDER;
import static com.android.launcher3.taskbar.TaskbarAutohideSuspendController.FLAG_AUTOHIDE_SUSPEND_HOVERING_ICONS;
import static com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR;

import android.animation.AnimatorSet;
import android.animation.ObjectAnimator;
import android.graphics.Bitmap;
import android.graphics.Outline;
import android.graphics.Rect;
import android.text.TextUtils;
import android.view.ContextThemeWrapper;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;

import com.android.launcher3.AbstractFloatingView;
import com.android.launcher3.BubbleTextView;
import com.android.launcher3.R;
import com.android.launcher3.Utilities;
import com.android.launcher3.apppairs.AppPairIcon;
import com.android.launcher3.folder.FolderIcon;
import com.android.launcher3.model.data.ItemInfo;
import com.android.launcher3.views.ArrowTipView;
import com.android.systemui.shared.recents.model.ThumbnailData;
import com.android.systemui.shared.system.ActivityManagerWrapper;

import java.util.ArrayList;
import java.util.List;

/**
 * Controls showing a tooltip in the taskbar above each icon when it is hovered.
 */
public class TaskbarHoverToolTipController implements View.OnHoverListener {
    // Short duration to reveal tooltip, as it is positioned in the x/y via a post() call in
    // parallel with the open animation. An instant animation could show in the wrong location.
    private static final int HOVER_TOOL_TIP_REVEAL_DURATION = 15;

    private final TaskbarActivityContext mActivity;
    private final ViewGroup mContainer;
    private final View mHoverView;
    private final ArrowTipView mHoverToolTipView;
    private final ArrowTipView mHoverPreviewView;
    private final int mYOffset;
    // Bumped on every hover enter and exit, so a late thumbnail load can tell it is stale.
    private int mHoverGeneration;

    public TaskbarHoverToolTipController(TaskbarActivityContext activity, ViewGroup container,
            View hoverView) {
        mActivity = activity;
        mContainer = container;
        mHoverView = hoverView;

        ContextThemeWrapper arrowContextWrapper = new ContextThemeWrapper(mActivity,
                R.style.ArrowTipTaskbarStyle);
        mHoverToolTipView = new ArrowTipView(arrowContextWrapper, /* isPointingUp = */ false,
                R.layout.arrow_toast);
        int verticalPadding = arrowContextWrapper.getResources().getDimensionPixelSize(
                R.dimen.taskbar_tooltip_vertical_padding);
        int horizontalPadding = arrowContextWrapper.getResources().getDimensionPixelSize(
                R.dimen.taskbar_tooltip_horizontal_padding);
        mHoverToolTipView.findViewById(R.id.text).setPadding(horizontalPadding, verticalPadding,
                horizontalPadding, verticalPadding);
        mHoverToolTipView.setAlpha(0);
        mYOffset = arrowContextWrapper.getResources().getDimensionPixelSize(
                R.dimen.taskbar_tooltip_y_offset);

        AnimatorSet hoverOpenAnimator = new AnimatorSet();
        ObjectAnimator alphaOpenAnimator = ObjectAnimator.ofFloat(mHoverToolTipView, ALPHA, 0f, 1f);
        hoverOpenAnimator.play(alphaOpenAnimator);
        hoverOpenAnimator.setDuration(HOVER_TOOL_TIP_REVEAL_DURATION);
        mHoverToolTipView.setCustomOpenAnimation(hoverOpenAnimator);

        mHoverToolTipView.addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    mHoverToolTipView.setPivotY(bottom);
                    mHoverToolTipView.setY(mContainer.getTop() - mYOffset - (bottom - top));
                });

        mHoverPreviewView = new ArrowTipView(arrowContextWrapper, /* isPointingUp = */ false,
                R.layout.taskbar_hover_preview);
        mHoverPreviewView.setAlpha(0);
        AnimatorSet previewOpenAnimator = new AnimatorSet();
        previewOpenAnimator.play(ObjectAnimator.ofFloat(mHoverPreviewView, ALPHA, 0f, 1f));
        previewOpenAnimator.setDuration(HOVER_TOOL_TIP_REVEAL_DURATION);
        mHoverPreviewView.setCustomOpenAnimation(previewOpenAnimator);
        mHoverPreviewView.addOnLayoutChangeListener(
                (v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                    mHoverPreviewView.setPivotY(bottom);
                    mHoverPreviewView.setY(mContainer.getTop() - mYOffset - (bottom - top));
                });
    }

    @Override
    public boolean onHover(View v, MotionEvent event) {
        // If hover leaves a taskbar icon animate the tooltip closed.
        if (event.getAction() == ACTION_HOVER_EXIT) {
            mHoverGeneration++;
            mHoverToolTipView.close(/* animate= */ false);
            mHoverPreviewView.close(/* animate= */ false);
            mActivity.setAutohideSuspendFlag(FLAG_AUTOHIDE_SUSPEND_HOVERING_ICONS, false);
        } else if (event.getAction() == ACTION_HOVER_ENTER) {
            mHoverGeneration++;
            maybeRevealHoverToolTip();
            maybeRevealHoverPreview();
            mActivity.setAutohideSuspendFlag(FLAG_AUTOHIDE_SUSPEND_HOVERING_ICONS, true);
        }
        return false;
    }

    private void maybeRevealHoverToolTip() {
        if (mHoverView == null) {
            return;
        }

        final String toolTipText = getToolTipText();
        if (TextUtils.isEmpty(toolTipText)) {
            return;
        }

        // Do not show tooltip if taskbar icons are transitioning to hotseat.
        if (mActivity.isIconAlignedWithHotseat()) {
            return;
        }
        if (mHoverView instanceof FolderIcon && !((FolderIcon) mHoverView).getIconVisible()) {
            return;
        }
        // Do not reveal if floating views such as folders or app pop-ups are open,
        // as these views will overlap and not look great.
        if (AbstractFloatingView.hasOpenView(mActivity, TYPE_FOLDER | TYPE_ACTION_POPUP)) {
            return;
        }

        Rect iconViewBounds = Utilities.getViewBounds(mHoverView);
        mHoverToolTipView.showAtLocation(toolTipText, iconViewBounds.centerX(),
                mContainer.getTop() - mYOffset, /* shouldAutoClose= */ false);
    }

    /**
     * Swaps the text tooltip for a preview with a thumbnail of each window of the hovered running
     * app, once the thumbnails are loaded.
     */
    private void maybeRevealHoverPreview() {
        if (!(mHoverView instanceof BubbleTextView btv)
                || !(btv.getTag() instanceof ItemInfo item)) {
            return;
        }
        final List<Integer> taskIds = mActivity.getControllers().taskbarRecentAppsController
                .getTaskIdsOfItem(item);
        if (taskIds.isEmpty()) {
            return;
        }
        final int generation = mHoverGeneration;
        UI_HELPER_EXECUTOR.execute(() -> {
            List<Bitmap> thumbnails = loadThumbnails(taskIds);
            mHoverView.post(() -> {
                if (generation == mHoverGeneration && !thumbnails.isEmpty()) {
                    showHoverPreview(btv.getText().toString(), thumbnails);
                }
            });
        });
    }

    private List<Bitmap> loadThumbnails(List<Integer> taskIds) {
        ActivityManagerWrapper am = ActivityManagerWrapper.getInstance();
        List<Bitmap> thumbnails = new ArrayList<>();
        for (int taskId : taskIds) {
            // A fresh snapshot of a visible window; the cached one when it cannot be taken
            // (a minimized window).
            ThumbnailData data = am.takeTaskThumbnail(taskId, /* lowResolution= */ true);
            if (data.getThumbnail() == null) {
                data = am.getTaskThumbnail(taskId, /* isLowResolution= */ true);
            }
            if (data.getThumbnail() != null) {
                thumbnails.add(data.getThumbnail());
            }
        }
        return thumbnails;
    }

    private void showHoverPreview(String title, List<Bitmap> thumbnails) {
        if (AbstractFloatingView.hasOpenView(mActivity, TYPE_FOLDER | TYPE_ACTION_POPUP)) {
            return;
        }
        LinearLayout previews = mHoverPreviewView.findViewById(R.id.previews);
        previews.removeAllViews();
        for (int i = 0; i < thumbnails.size(); i++) {
            previews.addView(createPreviewImage(thumbnails.get(i), i < thumbnails.size() - 1));
        }
        mHoverToolTipView.close(/* animate= */ false);
        Rect iconViewBounds = Utilities.getViewBounds(mHoverView);
        mHoverPreviewView.showAtLocation(title, iconViewBounds.centerX(),
                mContainer.getTop() - mYOffset, /* shouldAutoClose= */ false);
    }

    private ImageView createPreviewImage(Bitmap thumbnail, boolean hasNext) {
        int width = mActivity.getResources().getDimensionPixelSize(
                R.dimen.taskbar_hover_preview_width);
        int maxHeight = mActivity.getResources().getDimensionPixelSize(
                R.dimen.taskbar_hover_preview_max_height);
        int spacing = mActivity.getResources().getDimensionPixelSize(
                R.dimen.taskbar_hover_preview_spacing);
        float radius = mActivity.getResources().getDimension(
                R.dimen.taskbar_hover_preview_corner_radius);
        // Fit the thumbnail in the box without distorting it.
        float scale = Math.min((float) width / thumbnail.getWidth(),
                (float) maxHeight / thumbnail.getHeight());
        int w = Math.round(thumbnail.getWidth() * scale);
        int h = Math.round(thumbnail.getHeight() * scale);

        ImageView image = new ImageView(mActivity);
        image.setImageBitmap(thumbnail);
        image.setScaleType(ImageView.ScaleType.FIT_XY);
        image.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        image.setClipToOutline(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(w, h);
        params.setMarginEnd(hasNext ? spacing : 0);
        image.setLayoutParams(params);
        return image;
    }

    private String getToolTipText() {
        if (mHoverView instanceof BubbleTextView btv) {
            return btv.getText().toString();
        } else if (mHoverView instanceof FolderIcon icon && icon.mInfo.title != null) {
            return icon.mInfo.title.toString();
        } else if (mHoverView instanceof AppPairIcon icon) {
            return icon.getTitleTextView().getText().toString();
        } else if (mHoverView instanceof TaskbarOverflowView icon) {
            return icon.getIsActive() ? null : icon.getTextForTooltipPopup();
        } else {
            return null;
        }
    }
}
