package io.jimmy.usbpower;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.StatusBarManager;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.hardware.usb.UsbManager;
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
import java.util.function.Supplier;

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
    private Button rootAccess;
    private Button openMagisk;
    private boolean showMagiskHelp;
    private boolean rootGranted;
    private Button roleButton;
    private Button dataButton;
    private TextView dataAvailability;
    private Button usbSettings;
    private TextView roleMessage;
    private boolean dataFallback;
    private AlertDialog roleDialog;
    private final BroadcastReceiver usbChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (!isInitialStickyBroadcast() && (role.data != UsbRoles.Data.UNKNOWN
                    || current != RootClient.Mode.UNKNOWN)) {
                if (roleDialog != null) roleDialog.dismiss();
                invalidateStatus();
            }
        }
    };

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
        message = text("", 14, muted, false);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        message.setText("Bấm Yêu cầu quyền root để mở yêu cầu Superuser.");
        content.addView(message, row(14));
        rootAccess = button("Yêu cầu quyền root", 48);
        rootAccess.setOnClickListener(view -> requestRoot());
        content.addView(rootAccess, row(12));
        openMagisk = button("Mở Magisk", 48);
        openMagisk.setOnClickListener(view -> openMagisk());
        content.addView(openMagisk, row(8));
        roleButton = button("Đổi vai trò nguồn USB", 48);
        roleButton.setOnClickListener(view -> requestRole());
        content.addView(roleButton, row(10));
        dataButton = button("Đổi thiết bị điều khiển USB", 48);
        dataButton.setOnClickListener(view -> requestDataRole());
        content.addView(dataButton, row(8));
        dataAvailability = text("", 14, muted, false);
        content.addView(dataAvailability, row(6));
        usbSettings = button("Mở cài đặt USB", 48);
        usbSettings.setOnClickListener(view -> offerUsbSettings());
        content.addView(usbSettings, row(8));
        roleMessage = text("", 14, muted, false);
        roleMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(roleMessage, row(6));
        renderRole(UsbRoles.Port.UNKNOWN);

        TextView modeHeading = text("Chọn chế độ", 18, foreground, true);
        if (Build.VERSION.SDK_INT >= 28) modeHeading.setAccessibilityHeading(true);
        content.addView(modeHeading, row(22));
        for (RootClient.Mode mode : RootClient.Mode.values()) {
            if (!mode.selectable()) continue;
            Button button = button(mode.label + "\n" + mode.description, 64);
            button.setOnClickListener(view -> {
                if (mode == RootClient.Mode.BLOCK_IN || mode == RootClient.Mode.BLOCK_OUT) {
                    requestPowerDirection(mode);
                } else {
                    perform(mode);
                }
            });
            modes.put(mode, button);
            content.addView(button, row(8));
        }

        refresh = button("Đọc lại trạng thái", 48);
        refresh.setOnClickListener(view -> requestRoot());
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

    @Override public void onStart() {
        super.onStart();
        IntentFilter events = new IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        events.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        events.addAction("android.hardware.usb.action.USB_STATE");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbChanges, events, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbChanges, events);
    }

    @Override public void onStop() {
        unregisterReceiver(usbChanges);
        if (roleDialog != null) roleDialog.dismiss();
        if (!busy && !roleBusy) invalidateStatus();
        super.onStop();
    }

    private void invalidateStatus() {
        if (busy || roleBusy) return;
        showDriver(RootClient.State.UNKNOWN);
        renderRole(UsbRoles.Port.UNKNOWN);
        roleMessage.setText("");
        if (rootGranted) message.setText("Bấm Đọc lại trạng thái để kiểm tra kết nối USB.");
        setControls();
    }

    private void requestRoot() {
        if (busy || roleBusy) return;
        busy = true;
        setControls();
        message.setText("Đang kiểm tra quyền root và trạng thái USB…");
        RootClient.requestAccess(access -> {
            if (isDestroyed() || isFinishing()) return;
            busy = false;
            rootGranted = access.granted;
            roleFallback = false;
            dataFallback = false;
            showDriver(access.driver.state);
            renderRole(access.port);
            roleMessage.setText("");
            showMagiskHelp = false;
            if (access.driver.problem == RootClient.Problem.NONE) {
                message.setText("Đã xác nhận quyền root và đọc trạng thái USB.");
            } else {
                showRootResult(access.driver.problem);
            }
            setControls();
        });
    }

    private void requestPowerDirection(RootClient.Mode mode) {
        if (!rootGranted || busy || roleBusy || roleDialog != null) return;
        roleBusy = true;
        setControls();
        roleMessage.setText("Đang kiểm tra chiều cấp nguồn và kết nối…");
        boolean supportedDevice = supportsNativeDataRoleSwitch();
        RootClient.background(() -> {
            PowerDirection.Plan plan = PowerDirection.prepare(PowerDirection.NATIVE, mode, supportedDevice);
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                roleBusy = false;
                renderRole(plan.port);
                setControls();
                if (plan.canProceed()) {
                    String detail = mode.label + " sẽ yêu cầu " + plan.target.label
                            + " rồi xác minh vai trò trước khi áp dụng giới hạn. ";
                    if (plan.kind == PowerDirection.Kind.COUPLED) {
                        detail += "Android chỉ hỗ trợ đổi kèm vai trò dữ liệu sang " + plan.data.label
                                + ". Kết nối, USB tethering hoặc MTP có thể bị ngắt.";
                    } else {
                        detail += "Vai trò dữ liệu " + plan.data.label + " được giữ nguyên.";
                        if (plan.kind == PowerDirection.Kind.INDEPENDENT) {
                            detail += " Kết nối USB có thể bị gián đoạn.";
                        }
                    }
                    roleMessage.setText("");
                    showDirectionDialog("Xác nhận chiều cấp nguồn USB", detail, mode, plan, true);
                } else {
                    String detail = plan.kind == PowerDirection.Kind.BATTERY
                            ? "Block IN cần pin trên 15% và phải đọc được mức pin."
                            : plan.kind == PowerDirection.Kind.UNSUPPORTED
                                ? "Android không báo tổ hợp vai trò hỗ trợ cho chiều nguồn đã chọn."
                                : "Chưa xác minh được kết nối, vai trò hoặc chế độ từ module.";
                    roleMessage.setText(detail);
                    showDirectionDialog("Chưa thể chuyển chiều nguồn", detail, mode, null,
                            plan.kind != PowerDirection.Kind.BATTERY);
                }
            });
        });
    }

    private void showDirectionDialog(String title, String detail, RootClient.Mode mode,
                                     PowerDirection.Plan plan, boolean allowLimitOnly) {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(detail + (allowLimitOnly
                        ? "\n\nChỉ chặn nguồn áp dụng giới hạn qua module và không gửi lệnh đổi vai trò." : ""))
                .setNegativeButton("Hủy", null);
        if (plan != null) dialog.setPositiveButton("Xác nhận", (view, which) -> applyPowerDirection(plan));
        if (allowLimitOnly) dialog.setNeutralButton("Chỉ chặn nguồn", (view, which) -> perform(mode));
        roleDialog = dialog.create();
        roleDialog.setOnDismissListener(view -> roleDialog = null);
        roleDialog.show();
    }

    private void applyPowerDirection(PowerDirection.Plan plan) {
        if (busy || roleBusy || !rootGranted) return;
        roleBusy = true;
        setControls();
        roleMessage.setText("Đang xác minh vai trò nguồn và áp dụng giới hạn…");
        RootClient.background(() -> {
            PowerDirection.Result result = PowerDirection.apply(PowerDirection.NATIVE, plan);
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                roleBusy = false;
                if (lostAccess(result.driver.problem)) {
                    rootGranted = false;
                    showRootResult(result.driver.problem);
                }
                renderRole(result.port);
                showDriver(result.driver.state);
                setControls();
                String feedback = directionFeedback(plan, result);
                roleMessage.setText(feedback);
                if (rootGranted && result.outcome != PowerDirection.Outcome.CONFIRMED
                        && result.outcome != PowerDirection.Outcome.BATTERY) {
                    showDirectionDialog("Chưa xác nhận đổi nguồn và áp dụng giới hạn", feedback,
                            plan.requested, null, true);
                }
            });
        });
    }

    private String directionFeedback(PowerDirection.Plan plan, PowerDirection.Result result) {
        switch (result.outcome) {
            case CONFIRMED:
                return "Driver đã xác nhận " + plan.requested.label + ". Vai trò nguồn " + result.port.power.label
                        + " · dữ liệu " + result.port.data.label + ".";
            case CONNECTION_CHANGED:
                return "Kết nối hoặc vai trò đã thay đổi. Xem trạng thái đọc lại trước khi thao tác.";
            case DRIVER_CHANGED:
                return "Module báo chế độ khác hoặc chưa đọc được trạng thái. Chưa yêu cầu đổi nguồn.";
            case BATTERY:
                return "Block IN cần pin trên 15% và phải đọc được mức pin.";
            case UNSUPPORTED:
                return "Android không hỗ trợ tổ hợp vai trò đã xác nhận.";
            case LIMIT_FAILED:
                return "Đã đọc được vai trò nguồn " + result.port.power.label + " nhưng module chưa xác nhận giới hạn. "
                        + result.driver.problem.message;
            case ROLE_FAILED:
            default:
                if (result.roleFailure == UsbRoles.Outcome.TIMEOUT) return "Hết thời gian xác minh đổi nguồn.";
                if (result.roleFailure == UsbRoles.Outcome.CONNECTION_CHANGED) {
                    return "Cáp hoặc vai trò đã đổi trong lúc yêu cầu. Chưa áp dụng giới hạn mới.";
                }
                return "Android không xác nhận vai trò " + plan.target.label + ". Chưa áp dụng giới hạn mới.";
        }
    }

    private void perform(RootClient.Mode requested) {
        if (busy || roleBusy || !rootGranted) return;
        busy = true;
        setControls();
        message.setText("Đang áp dụng và kiểm tra lại…");
        RootClient.set(requested, this::render);
    }

    private void render(RootClient.Result result) {
        if (isDestroyed() || isFinishing()) return;
        busy = false;
        RootClient.State state = result.state;
        showDriver(state);
        if (result.problem != RootClient.Problem.NONE) {
            showRootResult(result.problem);
        } else if (result.confirmed) {
            message.setText("Đã xác nhận chế độ qua driver.");
        } else if (current == RootClient.Mode.CUSTOM) {
            message.setText("Android đang quản lý giới hạn USB. Kiểm tra cài đặt USB trên thiết bị.");
        } else {
            message.setText("");
        }
        setControls();
        if (lostAccess(result.problem)) {
            rootGranted = false;
            renderRole(UsbRoles.Port.UNKNOWN);
            setControls();
        } else {
            refreshRole();
        }
    }

    private void showRootResult(RootClient.Problem problem) {
        showMagiskHelp = problem == RootClient.Problem.ROOT
                && MagiskManager.offerManualGrant(MagiskManager.detect(getPackageManager()), problem);
        if (showMagiskHelp) {
            boolean canOpen = MagiskManager.launcher(getPackageManager()) != null;
            message.setText((canOpen ? "Magisk 31.1 trở lên cần cấp quyền trước." : "Hãy mở Magisk thủ công.")
                    + " Vào Superuser → Thêm (+) → USB Power Control, cấp quyền rồi quay lại bấm Kiểm tra lại quyền root.");
        } else if (problem == RootClient.Problem.ROOT) {
            message.setText(problem.message + " Nếu dùng Magisk 31.1 trở lên, hãy cấp quyền trong Superuser rồi bấm lại.");
        } else {
            message.setText(problem.message);
        }
    }

    private void openMagisk() {
        Intent launch = MagiskManager.launcher(getPackageManager());
        if (launch != null) {
            try {
                startActivity(launch);
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // The manager may have been disabled or replaced since the last check.
            }
        }
        showRootResult(RootClient.Problem.ROOT);
        setControls();
        showToast("Mở Magisk thủ công và vào Superuser để cấp quyền.");
    }

    private boolean lostAccess(RootClient.Problem problem) {
        return problem == RootClient.Problem.ROOT || problem == RootClient.Problem.NO_SU
                || problem == RootClient.Problem.TIMEOUT;
    }

    private void showDriver(RootClient.State state) {
        current = state.mode;
        RootClient.setVisibleMode(current);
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
        dataFallback = false;
        roleMessage.setText("");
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
        roleStatus.setText("Vai trò nguồn  " + port.power.label + "\nVai trò dữ liệu  " + port.data.label
                + (port.data == UsbRoles.Data.UNKNOWN ? "" : " · " + controller(port.data)));
        boolean powerAvailable = port.canSwap && supportsNativeRoleSwitch() && !roleFallback;
        boolean dataAvailable = port.canSwapData && supportsNativeDataRoleSwitch() && !dataFallback;
        dataAvailability.setVisibility(port.data != UsbRoles.Data.UNKNOWN && !dataAvailable ? View.VISIBLE : View.GONE);
        if (port.data != UsbRoles.Data.UNKNOWN && !dataAvailable) {
            if (port.capabilitiesKnown && !port.canSwapData) {
                dataAvailability.setText("Kết nối này không hỗ trợ đổi quyền điều khiển mà vẫn giữ vai trò nguồn.");
            } else {
                dataAvailability.setText("Chưa xác minh được khả năng đổi quyền điều khiển trực tiếp. Xem Cài đặt USB.");
            }
        }
        roleButton.setVisibility(powerAvailable ? View.VISIBLE : View.GONE);
        dataButton.setText(port.data == UsbRoles.Data.UNKNOWN
                ? "Đổi thiết bị điều khiển USB" : "Chuyển quyền điều khiển sang " + controller(port.data.opposite()));
        dataButton.setEnabled(dataAvailable && !busy && !roleBusy);
        usbSettings.setVisibility(powerAvailable && dataAvailable ? View.GONE : View.VISIBLE);
    }

    private boolean supportsNativeRoleSwitch() {
        return Build.VERSION.SDK_INT == 37 && "cheetah".equals(Build.DEVICE);
    }

    private boolean supportsNativeDataRoleSwitch() {
        int sdk = Build.VERSION.SDK_INT;
        return (sdk == 36 || sdk == 37) && "cheetah".equals(Build.DEVICE);
    }

    private String controller(UsbRoles.Data data) {
        return data == UsbRoles.Data.HOST ? "điện thoại này" : "thiết bị kia";
    }

    private void offerUsbSettings() {
        new AlertDialog.Builder(this)
                .setTitle("Cài đặt USB")
                .setMessage("Mở Thiết bị đã kết nối → USB để xem mục USB do thiết bị nào điều khiển. "
                        + "Android chưa xác nhận có thể đổi vai trò trực tiếp với kết nối hiện tại.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Mở Cài đặt", (dialog, which) -> openUsbSettings())
                .show();
    }

    private void requestRole() {
        UsbRoles.Port shown = role;
        if (busy || roleBusy || roleDialog != null || !shown.canSwap || !supportsNativeRoleSwitch()) return;
        UsbRoles.Power target = shown.power.opposite();
        confirmRole("Chuyển nguồn sang " + target.label + "?", "Yêu cầu giữ vai trò dữ liệu " + shown.data.label,
                () -> UsbRoles.swap(RootClient::executeShell, shown, target, supportsNativeRoleSwitch()), false);
    }

    private void requestDataRole() {
        UsbRoles.Port shown = role;
        if (busy || roleBusy || roleDialog != null || !shown.canSwapData || !supportsNativeDataRoleSwitch()) return;
        UsbRoles.Data target = shown.data.opposite();
        confirmRole("Để " + controller(target) + " điều khiển USB?", "Yêu cầu giữ vai trò nguồn " + shown.power.label,
                () -> UsbRoles.swapData(RootClient::executeShell, shown, target, supportsNativeDataRoleSwitch()), true);
    }

    private void confirmRole(String title, String detail, Supplier<UsbRoles.Outcome> request, boolean dataChange) {
        roleDialog = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(detail + ". USB tethering hoặc truyền tệp (MTP) có thể bị gián đoạn.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Xác nhận", (dialog, which) -> changeRole(request, dataChange))
                .create();
        roleDialog.setOnDismissListener(dialog -> roleDialog = null);
        roleDialog.show();
    }

    private void openUsbSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_SETTINGS));
        } catch (ActivityNotFoundException e) {
            showToast("Mở Cài đặt → Thiết bị đã kết nối → USB");
        }
    }

    private void changeRole(Supplier<UsbRoles.Outcome> request, boolean dataChange) {
        if (busy || roleBusy || isFinishing() || isDestroyed()) return;
        roleBusy = true;
        setControls();
        roleMessage.setText(dataChange ? "Đang đổi thiết bị điều khiển USB…" : "Đang đổi vai trò nguồn…");
        RootClient.background(() -> {
            UsbRoles.Outcome result = request.get();
            UsbRoles.Port port = UsbRoles.read(RootClient::executeShell);
            RootClient.Result driver = RootClient.readStatus();
            runOnUiThread(() -> {
                if (isDestroyed() || isFinishing()) return;
                roleBusy = false;
                boolean fallback = result != UsbRoles.Outcome.CONFIRMED;
                if (dataChange) dataFallback = fallback;
                else roleFallback = fallback;
                if (lostAccess(driver.problem)) {
                    rootGranted = false;
                    showRootResult(driver.problem);
                }
                renderRole(rootGranted ? port : UsbRoles.Port.UNKNOWN);
                showDriver(driver.state);
                setControls();
                switch (result) {
                    case CONFIRMED:
                        roleMessage.setText(dataChange ? "Đã xác nhận quyền điều khiển và giữ vai trò nguồn."
                                : "Đã xác nhận vai trò nguồn và giữ vai trò dữ liệu.");
                        break;
                    case CONNECTION_CHANGED:
                        roleMessage.setText("Kết nối hoặc vai trò đã thay đổi. Kiểm tra lại trước khi xác nhận.");
                        break;
                    case UNSUPPORTED:
                        roleMessage.setText("Android không hỗ trợ tổ hợp này. Xem Cài đặt USB.");
                        break;
                    case TIMEOUT:
                        roleMessage.setText("Hết thời gian xác minh vai trò USB.");
                        break;
                    case ROOT:
                        roleMessage.setText(RootClient.Problem.ROOT.message);
                        break;
                    default:
                        roleMessage.setText("Android chưa xác nhận vai trò mới. Kiểm tra trạng thái hiện tại.");
                }
            });
        });
    }

    private void setControls() {
        for (Map.Entry<RootClient.Mode, Button> entry : modes.entrySet()) {
            Button button = entry.getValue();
            boolean selected = current == entry.getKey();
            button.setSelected(selected);
            button.setEnabled(rootGranted && current.selectable() && !busy && !roleBusy);
            button.setAlpha(button.isEnabled() || selected ? 1f : 0.65f);
            styleButton(button, selected);
        }
        rootAccess.setVisibility(rootGranted ? View.GONE : View.VISIBLE);
        rootAccess.setText(showMagiskHelp ? "Kiểm tra lại quyền root" : "Yêu cầu quyền root");
        openMagisk.setVisibility(!rootGranted && showMagiskHelp
                && MagiskManager.launcher(getPackageManager()) != null ? View.VISIBLE : View.GONE);
        openMagisk.setEnabled(!busy && !roleBusy);
        rootAccess.setEnabled(!busy && !roleBusy);
        refresh.setVisibility(rootGranted ? View.VISIBLE : View.GONE);
        refresh.setEnabled(!busy && !roleBusy);
        refresh.setAlpha(refresh.isEnabled() ? 1f : 0.65f);
        roleButton.setEnabled(!busy && !roleBusy);
        dataButton.setEnabled(role.canSwapData && supportsNativeDataRoleSwitch() && !dataFallback && !busy && !roleBusy);
        usbSettings.setEnabled(!busy && !roleBusy);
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
