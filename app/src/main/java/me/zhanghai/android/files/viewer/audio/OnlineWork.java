/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio;

import android.content.Context;

import java.io.IOException;

/**
 * What a plugin of music does while nobody looks, like leaving songs on the phone: {@link OnlineJob}
 * starts it when Android sees fit, without a screen or a notification.
 */
public interface OnlineWork {
    /** Off the main thread. It ends soon after {@code stop} says so, and goes on where it was the next time. */
    void run(Context context, Stop stop) throws IOException;

    interface Stop {
        boolean isStopped();
    }
}
