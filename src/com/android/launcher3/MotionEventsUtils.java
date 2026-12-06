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

package com.android.launcher3;

import static android.view.MotionEvent.CLASSIFICATION_TWO_FINGER_SWIPE;

import android.annotation.TargetApi;
import android.os.Build;
import android.view.MotionEvent;

/** Handles motion events from trackpad. */
public class MotionEventsUtils {

    /** {@link MotionEvent#CLASSIFICATION_MULTI_FINGER_SWIPE} is hidden. */
    public static final int CLASSIFICATION_MULTI_FINGER_SWIPE = 4;

    /** {@link MotionEvent#AXIS_GESTURE_SWIPE_FINGER_COUNT} is hidden. */
    private static final int AXIS_GESTURE_SWIPE_FINGER_COUNT = 53;

    /** {@link MotionEvent#AXIS_GESTURE_X_OFFSET} is hidden. */
    private static final int AXIS_GESTURE_X_OFFSET = 48;

    /** {@link MotionEvent#AXIS_GESTURE_Y_OFFSET} is hidden. */
    private static final int AXIS_GESTURE_Y_OFFSET = 49;

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    public static boolean isTrackpadScroll(MotionEvent event) {
        return event.getClassification() == CLASSIFICATION_TWO_FINGER_SWIPE;
    }

    @TargetApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    public static boolean isTrackpadMultiFingerSwipe(MotionEvent event) {
        return event.getClassification() == CLASSIFICATION_MULTI_FINGER_SWIPE;
    }

    public static boolean isTrackpadThreeFingerSwipe(MotionEvent event) {
        return isTrackpadMultiFingerSwipe(event) && event.getAxisValue(
                AXIS_GESTURE_SWIPE_FINGER_COUNT) == 3;
    }

    public static boolean isTrackpadFourFingerSwipe(MotionEvent event) {
        return isTrackpadMultiFingerSwipe(event) && event.getAxisValue(
                AXIS_GESTURE_SWIPE_FINGER_COUNT) == 4;
    }

    public static boolean isTrackpadMotionEvent(MotionEvent event) {
        return isTrackpadScroll(event) || isTrackpadMultiFingerSwipe(event);
    }

    /**
     * Distance the fingers of a trackpad multi-finger swipe moved since the previous event, along
     * X, as a fraction of the touchpad width (history included). Zero when the event has none.
     */
    public static float getTrackpadGestureOffsetX(MotionEvent event) {
        return sumGestureOffset(event, AXIS_GESTURE_X_OFFSET);
    }

    /** Same as {@link #getTrackpadGestureOffsetX}, along Y, as a fraction of the touchpad height. */
    public static float getTrackpadGestureOffsetY(MotionEvent event) {
        return sumGestureOffset(event, AXIS_GESTURE_Y_OFFSET);
    }

    private static float sumGestureOffset(MotionEvent event, int axis) {
        float sum = event.getAxisValue(axis);
        for (int i = 0; i < event.getHistorySize(); i++) {
            sum += event.getHistoricalAxisValue(axis, 0, i);
        }
        return sum;
    }
}
