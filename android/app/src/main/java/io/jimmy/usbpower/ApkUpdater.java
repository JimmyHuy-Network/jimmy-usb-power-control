package io.jimmy.usbpower;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import androidx.core.content.FileProvider;

import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

final class ApkUpdater {
    private static final int RELEASE_LIST_LIMIT = 2_000_000;
    private static final int MANIFEST_LIMIT = 8_192;
    private static final int TIMEOUT_MS = 8_000;
    private static final URI RELEASES = URI.create(
            "https://api.github.com/repos/" + UpdateRelease.REPO + "/releases?per_page=100");

    static final class Candidate {
        final UpdateRelease release;
        final int versionCode;

        Candidate(UpdateRelease release, int versionCode) {
            this.release = release;
            this.versionCode = versionCode;
        }
    }

    static final class InvalidApk extends IOException {
        InvalidApk(String message) {
            super(message);
        }
    }

    interface MetadataReader {
        String read(URI uri, int limit) throws IOException;
    }

    private final Context context;

    ApkUpdater(Context context) {
        this.context = context.getApplicationContext();
    }

    Candidate check() throws IOException, JSONException, PackageManager.NameNotFoundException {
        return check(versionCode(currentPackage()), context.getPackageName(), ApkUpdater::text);
    }

    static Candidate check(long installedCode, String packageName, MetadataReader source)
            throws IOException, JSONException {
        List<UpdateRelease> releases = UpdateRelease.list(source.read(RELEASES, RELEASE_LIST_LIMIT));
        if (releases.isEmpty()) return null;
        UpdateRelease release = releases.get(0);
        int code = release.validateManifest(source.read(release.manifestUri(), MANIFEST_LIMIT), packageName);
        return code > installedCode ? new Candidate(release, code) : null;
    }

    File download(Candidate candidate) throws IOException, PackageManager.NameNotFoundException {
        File directory = new File(context.getCacheDir(), "apk-updates");
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Update cache unavailable");
        File temporary = File.createTempFile("download-", ".apk", directory);
        File verified = new File(directory, "verified.apk");

        try {
            MessageDigest digest = sha256();
            long bytes;
            try (OutputStream file = new FileOutputStream(temporary)) {
                bytes = fetch(candidate.release.apkUri(), file, candidate.release.size, digest);
            }
            verifyDownload(candidate, temporary, bytes, hex(digest.digest()));

            Files.move(temporary.toPath(), verified.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            return verified;
        } finally {
            temporary.delete();
        }
    }

    void verifyDownload(Candidate candidate, File file, long bytes, String digest)
            throws IOException, PackageManager.NameNotFoundException {
        if (!candidate.release.matchesDownload(bytes, digest)) {
            throw new InvalidApk("SHA-256 hoặc kích thước APK không khớp.");
        }

        PackageManager manager = context.getPackageManager();
        PackageInfo current = currentPackage();
        PackageInfo archive = manager.getPackageArchiveInfo(file.getAbsolutePath(), signingFlags());
        if (archive == null) throw new InvalidApk("Không đọc được APK cập nhật.");
        if (!context.getPackageName().equals(archive.packageName)
                || versionCode(archive) <= versionCode(current)
                || versionCode(archive) != candidate.versionCode
                || !candidate.release.version.equals(archive.versionName)) {
            throw new InvalidApk("Tên gói hoặc phiên bản APK không khớp.");
        }
        if (!UpdateRelease.compatible(context.getPackageName(), archive.packageName, versionCode(current),
                versionCode(archive), candidate.versionCode, candidate.release.version, archive.versionName,
                signers(current), signers(archive))) {
            throw new InvalidApk("Chữ ký APK khác bản đang cài. Bản debug cần chuyển sang bản ký phát hành.");
        }
    }

    Intent installer(File file) {
        return new Intent(Intent.ACTION_VIEW).setDataAndType(
                FileProvider.getUriForFile(context, context.getPackageName() + ".updates", file),
                "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    }

    private PackageInfo currentPackage() throws PackageManager.NameNotFoundException {
        return context.getPackageManager().getPackageInfo(context.getPackageName(), signingFlags());
    }

    private static int signingFlags() {
        return Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
    }

    private static long versionCode(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    private static Set<String> signers(PackageInfo info) {
        Signature[] signatures;
        if (Build.VERSION.SDK_INT >= 28) {
            signatures = info.signingInfo == null ? null : info.signingInfo.getApkContentsSigners();
        } else {
            signatures = info.signatures;
        }
        Set<String> hashes = new HashSet<>();
        if (signatures == null) return hashes;
        for (Signature signature : signatures) {
            hashes.add(hex(sha256().digest(signature.toByteArray())));
        }
        return hashes;
    }

    private static String text(URI uri, int limit) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        fetch(uri, output, limit, null);
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static long fetch(URI uri, OutputStream output, long limit, MessageDigest digest) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(35);
        for (int redirects = 0; redirects <= 4; redirects++) {
            if (!UpdateRelease.allowedEndpoint(uri) || System.nanoTime() > deadline) {
                throw new IOException("GitHub update location unavailable");
            }
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(TIMEOUT_MS);
                connection.setReadTimeout(TIMEOUT_MS);
                connection.setRequestProperty("User-Agent", "Jimmy-USB-Power-Control");
                if ("api.github.com".equals(uri.getHost())) {
                    connection.setRequestProperty("Accept", "application/vnd.github+json");
                }
                int response = connection.getResponseCode();
                if (response == 301 || response == 302 || response == 303 || response == 307 || response == 308) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new IOException("Redirect did not include a location");
                    try {
                        uri = uri.resolve(location);
                    } catch (IllegalArgumentException e) {
                        throw new IOException("Invalid update location", e);
                    }
                    continue;
                }
                if (response != HttpURLConnection.HTTP_OK || connection.getContentLengthLong() > limit) {
                    throw new IOException("GitHub update response unavailable");
                }
                try (InputStream input = connection.getInputStream()) {
                    return copy(input, output, limit, digest, deadline);
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new IOException("Too many update redirects");
    }

    private static long copy(InputStream input, OutputStream output, long limit, MessageDigest digest,
                             long deadline) throws IOException {
        byte[] buffer = new byte[16_384];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > limit || System.nanoTime() > deadline) throw new IOException("Update response exceeded limits");
            if (digest != null) digest.update(buffer, 0, count);
            output.write(buffer, 0, count);
        }
        return total;
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static String hex(byte[] data) {
        char[] digits = "0123456789abcdef".toCharArray();
        char[] result = new char[data.length * 2];
        for (int i = 0; i < data.length; i++) {
            result[i * 2] = digits[(data[i] & 0xff) >> 4];
            result[i * 2 + 1] = digits[data[i] & 0x0f];
        }
        return new String(result);
    }
}
