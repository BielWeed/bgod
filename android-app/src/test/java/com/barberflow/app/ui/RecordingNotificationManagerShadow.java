package com.barberflow.app.ui;

import android.app.NotificationManager;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicInteger;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowNotificationManager;

@Implements(NotificationManager.class)
public class RecordingNotificationManagerShadow extends ShadowNotificationManager {
    public static final AtomicInteger areNotificationsEnabledMainThreadCalls = new AtomicInteger(0);
    public static final AtomicInteger areNotificationsEnabledOffMainCalls = new AtomicInteger(0);

    public static void resetState() {
        areNotificationsEnabledMainThreadCalls.set(0);
        areNotificationsEnabledOffMainCalls.set(0);
    }

    @Implementation
    @Override
    protected boolean areNotificationsEnabled() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            areNotificationsEnabledMainThreadCalls.incrementAndGet();
        } else {
            areNotificationsEnabledOffMainCalls.incrementAndGet();
        }
        return super.areNotificationsEnabled();
    }
}
