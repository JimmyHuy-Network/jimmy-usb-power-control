package io.jimmy.usbpower;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.StatusBarManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.EnumMap;
import java.util.Map;

public final class MainActivity extends Activity {
    private final Map<RootClient.Mode, Button> modes = new EnumMap<>(RootClient.Mode.class);
    private RootClient.Mode current = RootClient.Mode.UNKNOWN;
    private TextView modeTitle;
    private TextView details;
    private TextView message;
    private Button refresh;
    private int background;
    private int surface;
    private int foreground;
    private int muted;
    private int accent;
    private int onAccent;
    private boolean busy;
    private boolean roleBusy;
    private boolean roleFallback;
    private UsbRoles.Port role = UsbRoles.Port.UNKNOWN;
    private TextView roleStatus;
    private Button roleButton;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        boolean dark = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
                == Configuration.UI_MODE_NIGHT_YES;
        background = dark ? 0xff101820 : 0xfff1f6f5;
        surface = dark ? 0xff1b2830 : 0xffffffff;
        foreground = dark ? 0xffedf5f4 : 0xff172a2b;
        muted = dark ? 0xffaec3c5 : 0xff496163;
        accent = dark ? 0xffa7ded2 : 0xff075a50;
        onAccent = dark ? 0xff082f29 : 0xffffffff;
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(background);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        padForBars(content, 0, 0, 0, 0);
        scroll.addView(content);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                padForBars(content, bars.left, bars.top, bars.right, bars.bottom);
            } else {
                padForBars(content, insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                        insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            }
            return insets;
        });

        TextView title = text("USB Power Control", 28, foreground, true);
        if (Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        content.addView(title);

        LinearLayout status = new LinearLayout(this);
        status.setOrientation(LinearLayout.VERTICAL);
        status.setPadding(dp(18), dp(16), dp(18), dp(16));
        status.setBackground(shape(surface, 20));
        content.addView(status, row(20));
        status.addView(text("Trạng thái driver", 14, muted, true));
        modeTitle = text(RootClient.Mode.UNKNOWN.label, 30, foreground, true);
        modeTitle.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.addView(modeTitle, row(4));
        details = text("", 14, muted, false);
        status.addView(details, row(8));

        roleStatus = text("", 14, muted, false);
        status.addView(roleStatus, row(8));
        roleButton = button("Đổi vai trò nguồn USB", 48);
        roleButton.setOnClickListener(view -> requestRole());
        content.addView(roleButton, row(10));
        renderRole(UsbRoles.Port.UNKNOWN);

        TextView modeHeading = text("Chọn chế độ", 18, foreground, true);
        if (Build.VERSION.SDK_INT >= 28) modeHeading.setAccessibilityHeading(true);
        content.addView(modeHeading, row(22));
        for (RootClient.Mode mode : RootClient.Mode.values()) {
            if (!mode.selectable()) continue;
            Button button = button(mode.label + "\n" + mode.description, 64);
            button.setOnClickListener(view -> perform(mode));
            modes.put(mode, button);
            content.addView(button, row(8));
        }

        message = text("", 14, muted, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(message, row(14));

        refresh = button("Đọc lại trạng thái", 48);
        refresh.setOnClickListener(view -> perform(null));
        content.addView(refresh, row(12));
        Button tile = button("Thêm nút Cài đặt nhanh", 48);
        tile.setOnClickListener(view -> requestTile());
        content.addView(tile, row(8));
        Button update = button("Kiểm tra cập nhật APK", 48);
        new UpdateFlow(this, update);
        content.addView(update, row(8));
        setControls();
        setContentView(scroll);
        configureWindow(dark);
    }

    @Override public void onResume() {
        super.onResume();
        perform(null);
    }

    private void perform(RootClient.Mode requested) {
        if (busy || roleBusy) return;
        busy = true;
        setControls();
        message.setText(requested == null ? "Đang đọc driver USB…" : "Đang áp dụng và kiểm tra lại…");
        if (requested == null) RootClient.status(this::render);
        else RootClient.set(requested, this::render);
    }

    private void render(RootClient.Result result) {
        if (isDestroyed() || isFinishing()) return;
        busy = false;
        RootClient.State state = result.state;
        showDriver(state);
        if (result.problem != RootClient.Problem.NONE) {
            message.setText(result.problem.message);
        } else if (result.confirmed) {
            message.setText("Đã xác nhận chế độ qua driver.");
        } else if (current == RootClient.Mode.CUSTOM) {
            message.setText("Android đang quản lý giới hạn USB. Kiểm tra cài đặt USB trên thiết bị.");
        } else {
            message.setText("");
        }
        setControls();
        if (result.problem == RootClient.Problem.ROOT || result.problem == RootClient.Problem.TIMEOUT) {
            renderRole(UsbRoles.Port.UNKNOWN);
        } else {
            refreshRole();
        }
    }

    private void showDriver(RootClient.State state) {
        current = state.mode;
        modeTitle.setText(current.label);
        boolean known = current != RootClient.Mode.UNKNOWN;
        details.setVisibility(known ? View.VISIBLE : View.GONE);
        if (known) {
            details.setText(getString(R.string.driver_values, state.sinkEnabled, state.sinkCurrent,
                    state.sourceEnabled));
        }
    }

    private void refreshRole() {
        roleFallback = false;
        roleBusy = true;
        setControls();
        RootClient.background(() -> {
            UsbRoles.Port port = UsbRoles.read(RootClient::executeShell);
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                roleBusy = false;
                renderRole(port);
                setControls();
            });
        });
    }

    private void renderRole(UsbRoles.Port port) {
        role = port;
        roleStatus.setText("Vai trò nguồn  " + port.power.label + "\nVai trò dữ liệu  " + port.data.label);
        roleButton.setText(port.canSwap && supportsNativeRoleSwitch() && !roleFallback
                ? "Đổi vai trò nguồn USB" : "Mở cài đặt USB");
    }

    private boolean supportsNativeRoleSwitch() {
        return Build.VERSION.SDK_INT == 37 && "cheetah".equals(Build.DEVICE);
    }

    private void requestRole() {
        if (busy || roleBusy) return;
        UsbRoles.Port shown = role;
        boolean nativeSwitch = shown.canSwap && supportsNativeRoleSwitch() && !roleFallback;
        if (!nativeSwitch) {
            new AlertDialog.Builder(this)
                    .setTitle("Cài đặt USB")
                    .setMessage("Mở Thiết bị đã kết nối → USB để xem tùy chọn của Android. "
                            + "Đổi vai trò có thể gián đoạn USB tethering hoặc truyền tệp (MTP).")
                    .setNegativeButton("Hủy", null)
                    .setPositiveButton("Mở Cài đặt", (dialog, which) -> openUsbSettings())
                    .show();
            return;
        }
        UsbRoles.Power target = shown.power.opposite();
        new AlertDialog.Builder(this)
                .setTitle("Chuyển sang " + target.label + "?")
                .setMessage("Yêu cầu giữ vai trò dữ liệu " + shown.data.label
                        + ". Kết nối USB tethering hoặc truyền tệp (MTP) có thể bị gián đoạn.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Xác nhận", (dialog, which) -> changeRole(shown, target))
                .show();
    }

    private void openUsbSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (ActivityNotFoundException e) {
            showToast("Mở Cài đặt → Thiết bị đã kết nối → USB");
        }
    }

    private void changeRole(UsbRoles.Port shown, UsbRoles.Power target) {
        if (busy || roleBusy || isFinishing() || isDestroyed()) return;
        roleBusy = true;
        setControls();
        message.setText("Đang yêu cầu đổi vai trò và kiểm tra lại…");
        boolean supported = supportsNativeRoleSwitch();
        RootClient.background(() -> {
            UsbRoles.Outcome result = UsbRoles.swap(RootClient::executeShell, shown, target, supported);
            UsbRoles.Port port = UsbRoles.read(RootClient::executeShell);
            RootClient.Result driver = RootClient.readStatus();
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                roleBusy = false;
                roleFallback = result == UsbRoles.Outcome.FAILED || result == UsbRoles.Outcome.UNSUPPORTED
                        || result == UsbRoles.Outcome.TIMEOUT;
                renderRole(port);
                showDriver(driver.state);
                setControls();
                switch (result) {
                    case CONFIRMED:
                        message.setText("Đã xác nhận vai trò mới và giữ vai trò dữ liệu.");
                        break;
                    case CONNECTION_CHANGED:
                        message.setText("Kết nối hoặc vai trò đã thay đổi. Kiểm tra lại trước khi xác nhận.");
                        break;
                    case UNSUPPORTED:
                        message.setText("Không có tổ hợp giữ nguyên vai trò dữ liệu. Xem Cài đặt USB.");
                        break;
                    case TIMEOUT:
                        message.setText("Hết thời gian xác minh vai trò USB.");
                        break;
                    case ROOT:
                        message.setText(RootClient.Problem.ROOT.message);
                        break;
                    default:
                        message.setText("Android chưa xác nhận vai trò mới. Kiểm tra trạng thái hiện tại.");
                }
            });
        });
    }

    private void setControls() {
        for (Map.Entry<RootClient.Mode, Button> entry : modes.entrySet()) {
            Button button = entry.getValue();
            boolean selected = current == entry.getKey();
            button.setSelected(selected);
            button.setEnabled(current.selectable() && !busy && !roleBusy);
            button.setAlpha(button.isEnabled() || selected ? 1f : 0.65f);
            styleButton(button, selected);
        }
        refresh.setEnabled(!busy && !roleBusy);
        refresh.setAlpha(refresh.isEnabled() ? 1f : 0.65f);
        roleButton.setEnabled(!busy && !roleBusy);
    }

    private void requestTile() {
        if (Build.VERSION.SDK_INT >= 33) {
            StatusBarManager manager = getSystemService(StatusBarManager.class);
            if (manager != null) {
                manager.requestAddTileService(new ComponentName(this, PowerTile.class),
                        getString(R.string.tile_name), Icon.createWithResource(this, R.drawable.ic_usb_power),
                        getMainExecutor(), result -> {
                            if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED
                                    || result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                                showToast("USB Power đã có trong Cài đặt nhanh.");
                            } else if (result != StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED) {
                                tileInstructions();
                            }
                        });
                return;
            }
        }
        tileInstructions();
    }

    private void tileInstructions() {
        showToast("Mở Cài đặt nhanh → Chỉnh sửa → USB Power");
    }

    private void showToast(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    private void configureWindow(boolean dark) {
        getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
        getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            View decor = getWindow().getDecorView();
            if (decor.isAttachedToWindow()) {
                updateSystemBars(decor, dark);
            } else {
                decor.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    @Override public void onViewAttachedToWindow(View view) {
                        view.removeOnAttachStateChangeListener(this);
                        updateSystemBars(view, dark);
                    }

                    @Override public void onViewDetachedFromWindow(View view) {}
                });
            }
        } else {
            int layout = View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION;
            int light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            getWindow().getDecorView().setSystemUiVisibility(layout | (dark ? 0 : light));
        }
    }

    private void updateSystemBars(View decor, boolean dark) {
        WindowInsetsController controller = decor.getWindowInsetsController();
        if (controller == null) return;
        int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        controller.setSystemBarsAppearance(dark ? 0 : mask, mask);
    }

    private void padForBars(LinearLayout content, int left, int top, int right, int bottom) {
        content.setPadding(dp(20) + left, dp(20) + top, dp(20) + right, dp(24) + bottom);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout.LayoutParams row(int top) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(top);
        return params;
    }

    private TextView text(String value, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private void styleButton(Button button, boolean selected) {
        int ink = selected ? onAccent : foreground;
        int ripple = (ink & 0x00ffffff) | 0x22000000;
        button.setTextColor(ink);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(ripple),
                shape(selected ? accent : surface, 14), null));
    }

    private Button button(String label, int height) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(16);
        button.setLetterSpacing(0f);
        button.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        button.setMinHeight(dp(height));
        button.setPadding(dp(16), dp(9), dp(16), dp(9));
        styleButton(button, false);
        return button;
    }
}
