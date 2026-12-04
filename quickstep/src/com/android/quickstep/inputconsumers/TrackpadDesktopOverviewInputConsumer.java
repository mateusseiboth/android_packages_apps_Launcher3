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

import static com.android.quickstep.OverviewCommandHelper.CommandType.TOGGLE;

import android.graphics.PointF;
import android.view.MotionEvent;

import com.android.quickstep.InputConsumer;
import com.android.quickstep.OverviewCommandHelper;
import com.android.systemui.shared.system.InputMonitorCompat;

/**
 * Turns a three finger swipe up on the trackpad into the Overview command while the desktop is
 * showing, the same command as the Overview key. The desktop then shows its windows spread out
 * (the exploded desktop view) instead of the recents animation, which drags the whole desktop
 * and the running app across the screen as a tablet carousel. Any other direction is left to the
 * delegate.
 */
public class TrackpadDesktopOverviewInputConsumer extends DelegateInputConsumer {

    private final OverviewCommandHelper mOverviewCommandHelper;
    private final float mTouchSlop;
    private final PointF mDown = new PointF();
    private boolean mIsDirectionDecided;

    public TrackpadDesktopOverviewInputConsumer(
            int displayId,
            InputConsumer delegate,
            InputMonitorCompat inputMonitor,
            OverviewCommandHelper overviewCommandHelper,
            float touchSlop) {
        super(displayId, delegate, inputMonitor);
        mOverviewCommandHelper = overviewCommandHelper;
        mTouchSlop = touchSlop;
    }

    @Override
    public int getType() {
        return TYPE_DESKTOP_OVERVIEW | mDelegate.getType();
    }

    @Override
    public void onMotionEvent(MotionEvent ev) {
        if (mState == STATE_ACTIVE) {
            // The command is already sent, the rest of the gesture has no other consumer.
            return;
        }

        switch (ev.getActionMasked()) {
            case ACTION_DOWN -> {
                mDown.set(ev.getX(), ev.getY());
                mIsDirectionDecided = false;
            }
            case ACTION_MOVE -> {
                if (!mIsDirectionDecided && isSwipeUp(ev)) {
                    setActive(ev);
                    mOverviewCommandHelper.addCommand(TOGGLE, getDisplayId());
                    return;
                }
            }
        }
        mDelegate.onMotionEvent(ev);
    }

    /** Decides the direction once, when the swipe passes the touch slop. */
    private boolean isSwipeUp(MotionEvent ev) {
        float dx = ev.getX() - mDown.x;
        float dy = ev.getY() - mDown.y;
        if (Math.hypot(dx, dy) <= mTouchSlop) {
            return false;
        }
        mIsDirectionDecided = true;
        return dy < 0 && Math.abs(dy) > Math.abs(dx);
    }

    @Override
    protected String getDelegatorName() {
        return "TrackpadDesktopOverviewInputConsumer";
    }
}
