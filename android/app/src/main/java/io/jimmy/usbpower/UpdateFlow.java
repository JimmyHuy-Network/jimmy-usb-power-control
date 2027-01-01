package io.jimmy.usbpower;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.widget.Button;

import java.io.File;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class UpdateFlow {
    private static final ExecutorService NETWORK = Executors.newSingleThreadExecutor();
    private static final String CHECK = "Kiểm tra cập nhật APK";

    private final Activity activity;
    private final Button button;
    private final ApkUpdater updater;
    private File verified;

    UpdateFlow(Activity activity, Button button) {
        this.activity = activity;
        this.button = button;
        updater = new ApkUpdater(activity);
        button.setText(CHECK);
        button.setOnClickListener(view -> {
            if (verified == null) check();
            else offerInstall();
        });
    }

    private void check() {
        busy("Đang kiểm tra GitHub…");
        NETWORK.execute(() -> {
            try {
                ApkUpdater.Candidate candidate = updater.check();
                showResult(() -> {
                    if (candidate == null) {
                        message("Chưa có bản APK mới", "Ứng dụng đã ở phiên bản mới nhất trong kênh APK.");
                    } else {
                        new AlertDialog.Builder(activity)
                                .setTitle("Có bản APK " + candidate.release.version)
                                .setMessage("Tải từ GitHub để kiểm tra toàn vẹn, tên gói và chữ ký.")
                                .setNegativeButton("Hủy", null)
                                .setPositiveButton("Tải APK", (dialog, which) -> download(candidate))
                                .show();
                    }
                });
            } catch (Exception error) {
                showResult(() -> message("Không kiểm tra được cập nhật",
                        "Kiểm tra kết nối mạng hoặc thử lại khi GitHub có phản hồi hợp lệ."));
            }
        });
    }

    private void download(ApkUpdater.Candidate candidate) {
        busy("Đang tải và kiểm tra APK…");
        NETWORK.execute(() -> {
            try {
                File file = updater.download(candidate);
                showResult(() -> showVerified(file));
            } catch (ApkUpdater.InvalidApk error) {
                showResult(() -> message("APK không qua xác minh", error.getMessage()));
            } catch (Exception error) {
                showResult(() -> message("Không tải được APK", "Kiểm tra mạng và dung lượng rồi thử lại."));
            }
        });
    }

    void showVerified(File file) {
        verified = file;
        button.setText("Cài APK đã xác minh");
        offerInstall();
    }

    private void offerInstall() {
        new AlertDialog.Builder(activity)
                .setTitle("Cài APK đã xác minh?")
                .setMessage("Android sẽ mở trình cài đặt và yêu cầu bạn xác nhận.")
                .setNegativeButton("Hủy", null)
                .setPositiveButton("Mở trình cài đặt", (dialog, which) -> launchInstaller())
                .show();
    }

    private void launchInstaller() {
        if (verified == null || !verified.isFile()) {
            verified = null;
            button.setText(CHECK);
            message("Chưa có APK đã xác minh", "Kiểm tra và tải lại APK.");
            return;
        }
        try {
            if (!activity.getPackageManager().canRequestPackageInstalls()) {
                activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + activity.getPackageName())));
                return;
            }
            activity.startActivity(updater.installer(verified));
        } catch (ActivityNotFoundException | SecurityException error) {
            message("Không mở được trình cài đặt", "Kiểm tra quyền cài ứng dụng của Android.");
        }
    }

    private void busy(String label) {
        button.setText(label);
        button.setEnabled(false);
    }

    private void showResult(Runnable action) {
        activity.runOnUiThread(() -> {
            if (activity.isDestroyed() || activity.isFinishing()) return;
            button.setEnabled(true);
            button.setText(CHECK);
            action.run();
        });
    }

    private void message(String title, String detail) {
        new AlertDialog.Builder(activity).setTitle(title).setMessage(detail)
                .setPositiveButton("Đóng", null).show();
    }
}
