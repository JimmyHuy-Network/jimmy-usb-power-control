package io.jimmy.usbpower;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.view.View;
import android.widget.Button;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;

final class UpdateInstallProbe {
    private final StartupTest instrumentation;
    private final Activity activity;
    private final ApkUpdater updater;
    private final String packageName;
    private final File directory;

    UpdateInstallProbe(StartupTest instrumentation, Activity activity) {
        this.instrumentation = instrumentation;
        this.activity = activity;
        updater = new ApkUpdater(activity);
        packageName = activity.getPackageName();
        directory = new File(activity.getCacheDir(), "apk-updates");
    }

    void run() throws Exception {
        File newer = new File(directory, "same-signer.apk");
        File wrongSigner = new File(directory, "wrong-signer.apk");
        File wrongPackage = new File(directory, "wrong-package.apk");
        File original = new File(directory, "current.apk");
        File downgrade = new File(directory, "downgrade.apk");
        require(installedCode() == 109, "Unexpected installed APK version");
        verify(newer, "1.0.10", 110, digest(newer));
        reject(newer, "1.0.10", 110, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "SHA-256");
        reject(wrongSigner, "1.0.10", 110, digest(wrongSigner), "Chữ ký");
        reject(wrongPackage, "1.0.10", 110, digest(wrongPackage), "Tên gói");
        reject(original, "1.0.9", 109, digest(original), "phiên bản");
        reject(downgrade, "1.0.4", 104, digest(downgrade), "phiên bản");

        Intent installer = updater.installer(newer);
        require(Intent.ACTION_VIEW.equals(installer.getAction())
                && "application/vnd.android.package-archive".equals(installer.getType())
                && "content".equals(installer.getData().getScheme())
                && (installer.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0, "Invalid installer intent");
        require(activity.getPackageManager().canRequestPackageInstalls(), "Emulator installer permission is missing");
        IntentFilter packageInstaller = new IntentFilter(Intent.ACTION_VIEW);
        packageInstaller.addDataType("application/vnd.android.package-archive");
        Instrumentation.ActivityMonitor monitor = instrumentation.addMonitor(packageInstaller, null, true);
        try {
            UpdateFlow[] flow = new UpdateFlow[1];
            instrumentation.runOnMainSync(() -> {
                flow[0] = new UpdateFlow(activity, new Button(activity));
                flow[0].showVerified(newer);
            });
            tapDialog("Hủy");
            instrumentation.awaitAndAct(() ->
                    require(StartupTest.findWindowPrefix("Cài APK đã xác minh?") == null, "Cancel left the dialog open"));
            require(monitor.getHits() == 0 && installedCode() == 109, "Cancel launched the installer");

            instrumentation.runOnMainSync(() -> flow[0].showVerified(newer));
            tapDialog("Mở trình cài đặt");
            instrumentation.awaitAndAct(() -> require(monitor.getHits() == 1, "Missing opt-in installer intent"));
            require(installedCode() == 109, "Opt-in replaced the app without Android confirmation");
        } finally {
            instrumentation.removeMonitor(monitor);
        }
        Files.write(new File(activity.getFilesDir(), "updater-ci-state").toPath(),
                "keep-after-update\n".getBytes(StandardCharsets.UTF_8));
    }

    private void tapDialog(String title) {
        instrumentation.awaitAndAct(() -> {
            View button = StartupTest.findWindowPrefix(title);
            require(button != null && button.performClick(), "Missing dialog button " + title);
        });
    }

    private void verify(File file, String versionName, int code, String expectedDigest) throws Exception {
        String tag = "apk-v" + versionName;
        String url = "https://github.com/" + UpdateRelease.REPO + "/releases/download/" + tag + "/";
        JSONObject apk = new JSONObject().put("name", UpdateRelease.APK).put("size", file.length())
                .put("digest", "sha256:" + expectedDigest).put("browser_download_url", url + UpdateRelease.APK);
        JSONObject metadata = new JSONObject().put("name", UpdateRelease.MANIFEST)
                .put("browser_download_url", url + UpdateRelease.MANIFEST);
        JSONObject release = new JSONObject().put("tag_name", tag).put("draft", false).put("prerelease", false)
                .put("assets", new JSONArray().put(apk).put(metadata));
        UpdateRelease selected = UpdateRelease.list(new JSONArray().put(release).toString()).get(0);
        updater.verifyDownload(new ApkUpdater.Candidate(selected, code), file, file.length(), digest(file));
    }

    private void reject(File file, String versionName, int code, String expectedDigest, String message) throws Exception {
        try {
            verify(file, versionName, code, expectedDigest);
            throw new AssertionError("Invalid fixture was accepted: " + file.getName());
        } catch (ApkUpdater.InvalidApk rejected) {
            require(rejected.getMessage().contains(message), "Wrong failure reason: " + rejected.getMessage());
        }
    }

    private long installedCode() throws Exception {
        PackageInfo info = activity.getPackageManager().getPackageInfo(packageName, 0);
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static String digest(File file) throws Exception {
        MessageDigest hash = MessageDigest.getInstance("SHA-256");
        try (InputStream stream = Files.newInputStream(file.toPath())) {
            byte[] bytes = new byte[8192];
            int count;
            while ((count = stream.read(bytes)) != -1) hash.update(bytes, 0, count);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : hash.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", b & 255));
        return hex.toString();
    }

    private static void require(boolean value, String reason) {
        if (!value) throw new AssertionError(reason);
    }
}
