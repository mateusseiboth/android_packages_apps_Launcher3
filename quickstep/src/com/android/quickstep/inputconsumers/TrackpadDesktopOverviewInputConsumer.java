/*
 * Copyright (C) 2026 The Android Open Source Project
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
package com.android.quickstep.inputconsumers;

import static android.view.MotionEvent.ACTION_DOWN;
import static android.view.MotionEvent.ACTION_MOVE;

import static com.android.launcher3.MotionEventsUtils.getTrackpadGestureOffsetX;
import static com.android.launcher3.MotionEventsUtils.getTrackpadGestureOffsetY;

import android.content.Context;
import android.graphics.PointF;
import android.view.MotionEvent;

import com.android.quickstep.InputConsumer;
import com.android.systemui.shared.system.InputMonitorCompat;

/**
 * Measures a three finger swipe on the touchpad against the touchpad itself, not against pixels,
 * while the desktop is showing. The fingers have to travel {@link #DEAD_ZONE} of the touchpad
 * before the direction is decided, so a brush of the pad does nothing. A swipe up then goes to the
 * delegate (the swipe up handler of the Overview, the one of the navigation bar gesture) with its
 * travel scaled so that {@link #FULL_TRAVEL} of the touchpad takes the screen all the way to the
 * Overview. The windows follow the fingers, and the release finishes or cancels by distance and
 * speed. Any other direction reaches the delegate untouched.
 */
public class TrackpadDesktopOverviewInputConsumer extends DelegateInputConsumer {

    /** Fraction of the touchpad the fingers travel before the direction is decided. */
    static final float DEAD_ZONE = 0.04f;

    /** Fraction of the touchpad height that takes the swipe from the desktop to the Overview. */
    static final float FULL_TRAVEL = 0.45f;

    /**
     * Touchpad size in pixels, for a device that does not report the gesture offsets: the
     * movement of the fingers is then measured in the pixels the input stack reports for it.
     */
    private static final float FALLBACK_PAD_PX = 450f;

    private final float mScreenHeightPx;
    private final PointF mDown = new PointF();
    private final PointF mLastPos = new PointF();
    private float mTravelX;
    private float mTravelY;
    private boolean mIsDirectionDecided;
    private boolean mIsSwipeUp;

    public TrackpadDesktopOverviewInputConsumer(
            Context context,
            int displayId,
            InputConsumer delegate,
            InputMonitorCompat inputMonitor) {
        super(displayId, delegate, inputMonitor);
        mScreenHeightPx = context.getResources().getDisplayMetrics().heightPixels;
    }

    @Override
    public int getType() {
        return TYPE_DESKTOP_OVERVIEW | mDelegate.getType();
    }

    @Override
    public void onMotionEvent(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case ACTION_DOWN -> startTracking(ev);
            case ACTION_MOVE -> {
                addTravel(ev);
                decideDirection();
                if (!mIsDirectionDecided) {
                    // Not enough travel to tell what this is yet.
                    return;
                }
            }
        }
        if (!mIsSwipeUp) {
            mDelegate.onMotionEvent(ev);
            return;
        }
        forwardScaled(ev);
    }

    private void startTracking(MotionEvent ev) {
        mDown.set(ev.getX(), ev.getY());
        mLastPos.set(ev.getX(), ev.getY());
        mTravelX = 0;
        mTravelY = 0;
        mIsDirectionDecided = false;
        mIsSwipeUp = false;
    }

    /** Adds the movement of this event, as a fraction of the touchpad. */
    private void addTravel(MotionEvent ev) {
        float offsetX = getTrackpadGestureOffsetX(ev);
        float offsetY = getTrackpadGestureOffsetY(ev);
        if (offsetX == 0 && offsetY == 0) {
            offsetX = (ev.getX() - mLastPos.x) / FALLBACK_PAD_PX;
            offsetY = (ev.getY() - mLastPos.y) / FALLBACK_PAD_PX;
        }
        mLastPos.set(ev.getX(), ev.getY());
        mTravelX += offsetX;
        mTravelY += offsetY;
    }

    /** Decides the direction once, when the fingers have left the dead zone. */
    private void decideDirection() {
        if (mIsDirectionDecided || Math.hypot(mTravelX, mTravelY) < DEAD_ZONE) {
            return;
        }
        mIsDirectionDecided = true;
        mIsSwipeUp = mTravelY < 0 && Math.abs(mTravelY) > Math.abs(mTravelX);
    }

    /**
     * Moves the event to where the fingers would be if the touchpad were as tall as the screen
     * travel it stands for, and hands it to the delegate.
     */
    private void forwardScaled(MotionEvent ev) {
        float pxPerPad = mScreenHeightPx / FULL_TRAVEL;
        float shiftX = mDown.x + mTravelX * pxPerPad - ev.getX();
        float shiftY = mDown.y + mTravelY * pxPerPad - ev.getY();
        ev.offsetLocation(shiftX, shiftY);
        mDelegate.onMotionEvent(ev);
        ev.offsetLocation(-shiftX, -shiftY);
    }

    @Override
    protected String getDelegatorName() {
        return "TrackpadDesktopOverviewInputConsumer";
    }
}
