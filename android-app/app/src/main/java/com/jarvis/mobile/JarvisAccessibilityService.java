package com.jarvis.mobile;

import android.accessibilityservice.AccessibilityService;
import android.os.Build;
import android.view.accessibility.AccessibilityEvent;

public final class JarvisAccessibilityService extends AccessibilityService {
    private static volatile JarvisAccessibilityService activeService;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        activeService = this;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onDestroy() {
        if (activeService == this) activeService = null;
        super.onDestroy();
    }

    static boolean lockScreen() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false;
        JarvisAccessibilityService service = activeService;
        return service != null
                && service.performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN);
    }

    static boolean showPowerDialog() {
        JarvisAccessibilityService service = activeService;
        return service != null
                && service.performGlobalAction(GLOBAL_ACTION_POWER_DIALOG);
    }

    static boolean takeScreenshot() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return false;
        JarvisAccessibilityService service = activeService;
        return service != null
                && service.performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT);
    }
}
