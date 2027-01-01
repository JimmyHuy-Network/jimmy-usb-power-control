package io.jimmy.usbpower;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;

public final class StartupTest extends Instrumentation {
    private boolean testUpdater;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        testUpdater = "true".equals(arguments.getString("updater"));
        start();
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        Activity activity = null;
        int code = Activity.RESULT_CANCELED;
        try {
            Context context = getTargetContext();
            Intent launcher = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
            require(launcher != null && launcher.getComponent() != null
                            && MainActivity.class.getName().equals(launcher.getComponent().getClassName()),
                    "The installed APK must expose MainActivity through its launcher");
            activity = startActivitySync(launcher);
            View decor = activity.getWindow().getDecorView();
            awaitAndAct(() -> {
                require(decor.isAttachedToWindow() && decor.isShown() && decor.getWidth() > 0,
                        "The launcher window must be attached and laid out");
                require(find(decor, "USB Power Control") != null, "Missing app title");
                require(find(decor, "Vai trò nguồn  Unknown\nVai trò dữ liệu  Unknown") != null,
                        "Missing unknown roles without root");
                require(findPrefix(decor, "Bấm Yêu cầu quyền root") != null, "Missing explicit root prompt");
                View root = find(decor, "Yêu cầu quyền root");
                require(root != null && root.isEnabled() && root.performClick(), "Could not request root");
                require(!root.isEnabled(), "Root request must be disabled while waiting");
            });
            awaitAndAct(() -> {
                require(findPrefix(decor, "Không có quyền root") != null
                                || findPrefix(decor, "Không tìm thấy hoặc không chạy được su") != null,
                        "Missing root failure feedback");
                View retry = find(decor, "Yêu cầu quyền root");
                require(retry != null && retry.isEnabled(), "Missing enabled root retry");
                require(find(decor, "Mở Magisk") == null, "Magisk launch cannot be offered when absent");
                View data = find(decor, "Đổi thiết bị điều khiển USB");
                require(data != null && !data.isEnabled(), "Unknown connection must not permit a native data swap");
                View settings = find(decor, "Mở cài đặt USB");
                require(settings != null && settings.isEnabled() && settings.performClick(),
                        "USB settings fallback was not available");
            });
            awaitAndAct(() -> {
                require(findWindowPrefix("Mở Thiết bị đã kết nối") != null, "Missing USB role warning");
                View cancel = findWindowPrefix("Hủy");
                require(cancel != null && cancel.performClick(), "Could not cancel role confirmation");
            });
            awaitAndAct(() -> {
                require(findWindowPrefix("Mở Thiết bị đã kết nối") == null, "Role dialog remained open");
                require(decor.isAttachedToWindow() && find(decor, "USB Power Control") != null,
                        "App left the screen after the role dialog was cancelled");
            });
            if (testUpdater) new UpdateInstallProbe(this, activity).run();
            result.putString("stream", testUpdater ? "\nOK (2 tests)\n" : "\nOK (1 test)\n");
            code = Activity.RESULT_OK;
        } catch (Throwable failure) {
            result.putString("stream", "\n" + android.util.Log.getStackTraceString(failure));
        } finally {
            if (activity != null) runOnMainSync(activity::finish);
            finish(code, result);
        }
    }

    void awaitAndAct(Runnable check) {
        long deadline = SystemClock.uptimeMillis() + 8000;
        AssertionError[] failure = new AssertionError[1];
        do {
            runOnMainSync(() -> {
                try {
                    check.run();
                    failure[0] = null;
                } catch (AssertionError pending) {
                    failure[0] = pending;
                }
            });
            if (failure[0] == null) return;
            SystemClock.sleep(150);
        } while (SystemClock.uptimeMillis() < deadline);
        throw failure[0];
    }

    static View findWindowPrefix(String prefix) {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            if (!window.isAttachedToWindow() || !window.isShown()) continue;
            View match = findPrefix(window, prefix);
            if (match != null) return match;
        }
        return null;
    }

    private static View find(View view, String text) {
        return locate(view, text, false);
    }

    private static View findPrefix(View view, String text) {
        return locate(view, text, true);
    }

    private static View locate(View view, String text, boolean prefix) {
        if (view instanceof TextView && view.isShown()) {
            String label = ((TextView) view).getText().toString();
            if (prefix ? label.startsWith(text) : label.equals(text)) return view;
        }
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = locate(group.getChildAt(i), text, prefix);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }
}
