package io.jimmy.usbpower;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

final class MagiskManager {
    private static final String PACKAGE = "com.topjohnwu.magisk";
    private static final long MANUAL_GRANT_VERSION = 31100L;

    enum GrantFlow { LEGACY, MANUAL, UNKNOWN }

    private MagiskManager() {}

    static GrantFlow grantFlow(long versionCode) {
        if (versionCode <= 0) return GrantFlow.UNKNOWN;
        return versionCode >= MANUAL_GRANT_VERSION ? GrantFlow.MANUAL : GrantFlow.LEGACY;
    }

    static GrantFlow detect(PackageManager manager) {
        try {
            PackageInfo info = manager.getPackageInfo(PACKAGE, 0);
            long versionCode = Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
            return grantFlow(versionCode);
        } catch (PackageManager.NameNotFoundException | SecurityException e) {
            return GrantFlow.UNKNOWN;
        }
    }

    static boolean offerManualGrant(GrantFlow flow, RootClient.Problem problem) {
        return flow == GrantFlow.MANUAL && problem == RootClient.Problem.ROOT;
    }

    static Intent launcher(PackageManager manager) {
        try {
            Intent launch = manager.getLaunchIntentForPackage(PACKAGE);
            if (launch == null) return null;
            ComponentName component = launch.getComponent();
            return component != null && PACKAGE.equals(component.getPackageName()) ? launch : null;
        } catch (SecurityException e) {
            return null;
        }
    }
}
