package io.jimmy.usbpower;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import androidx.test.core.app.ActivityScenario;
import androidx.test.espresso.NoMatchingViewException;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.doesNotExist;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

@RunWith(AndroidJUnit4.class)
public final class StartupTest {
    @Test public void launcherShowsUsbStateWithoutRootAndSettingsConfirmationCanBeCancelled() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Intent launcher = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        assertNotNull("The installed APK must expose a launcher activity", launcher);
        assertNotNull(launcher.getComponent());
        assertEquals(MainActivity.class.getName(), launcher.getComponent().getClassName());

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(launcher)) {
            onView(withText("USB Power Control")).check(matches(isDisplayed()));
            onView(withText("Vai trò nguồn  Unknown\nVai trò dữ liệu  Unknown")).check(matches(isDisplayed()));
            awaitNoRoot();
            onView(withText("Mở cài đặt USB")).perform(click());
            onView(withText(startsWith("Mở Thiết bị đã kết nối"))).check(matches(isDisplayed()));
            onView(withText("Hủy")).perform(click());
            onView(withText(startsWith("Mở Thiết bị đã kết nối"))).check(doesNotExist());
            onView(withText("USB Power Control")).check(matches(isDisplayed()));
        }
    }

    private static void awaitNoRoot() {
        long deadline = SystemClock.uptimeMillis() + 5000;
        Throwable pending = null;
        do {
            try {
                onView(withText(startsWith("Không có quyền root"))).check(matches(isDisplayed()));
                return;
            } catch (AssertionError | NoMatchingViewException failure) {
                pending = failure;
                SystemClock.sleep(200);
            }
        } while (SystemClock.uptimeMillis() < deadline);
        throw new AssertionError("Startup did not display the root-denied state", pending);
    }
}
