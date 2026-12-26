package com.barberflow.app.ui;

import android.content.ContentResolver;
import android.os.Looper;
import android.provider.Settings;
import java.util.concurrent.atomic.AtomicInteger;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowSettings;

@Implements(Settings.Secure.class)
public class FaultySettingsSecureShadow extends ShadowSettings.ShadowSecure {
    public static volatile boolean throwOnListenerPackages = false;
    public static final AtomicInteger listenerCheckMainThreadCalls = new AtomicInteger(0);
    public static final AtomicInteger listenerCheckOffMainCalls = new AtomicInteger(0);

    public static void resetState() {
        throwOnListenerPackages = false;
        listenerCheckMainThreadCalls.set(0);
        listenerCheckOffMainCalls.set(0);
    }

    @Implementation
    protected static String getString(ContentResolver resolver, String name) {
        if ("enabled_notification_listeners".equals(name)) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                listenerCheckMainThreadCalls.incrementAndGet();
            } else {
                listenerCheckOffMainCalls.incrementAndGet();
            }
            if (throwOnListenerPackages) {
                throw new SecurityException("OEM bloqueou enabled_notification_listeners");
            }
        }
        return ShadowSettings.ShadowSecure.getString(resolver, name);
    }
}
