package com.barberflow.app.ui;

import android.os.Looper;
import android.os.PowerManager;
import java.util.concurrent.atomic.AtomicInteger;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowPowerManager;

@Implements(PowerManager.class)
public class FaultyPowerManagerShadow extends ShadowPowerManager {
    public static volatile boolean throwOnBatteryCheck = false;
    public static final AtomicInteger batteryCheckMainThreadCalls = new AtomicInteger(0);
    public static final AtomicInteger batteryCheckOffMainCalls = new AtomicInteger(0);

    public static void resetState() {
        throwOnBatteryCheck = false;
        batteryCheckMainThreadCalls.set(0);
        batteryCheckOffMainCalls.set(0);
    }

    @Implementation
    @Override
    protected boolean isIgnoringBatteryOptimizations(String packageName) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            batteryCheckMainThreadCalls.incrementAndGet();
        } else {
            batteryCheckOffMainCalls.incrementAndGet();
        }
        if (throwOnBatteryCheck) {
            throw new SecurityException("OEM bloqueou PowerManager");
        }
        return super.isIgnoringBatteryOptimizations(packageName);
    }
}
