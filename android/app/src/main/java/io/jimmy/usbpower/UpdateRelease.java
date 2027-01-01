package io.jimmy.usbpower;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class UpdateRelease {
    static final String REPO = "JimmyHuy-Network/jimmy-usb-power-control";
    static final String APK = "Jimmy-USB-Power-Control.apk";
    static final String MANIFEST = "apk-update.json";
    static final long MAX_APK_BYTES = 50_000_000;
    private static final Pattern TAG = Pattern.compile("apk-v(0|[1-9][0-9]{0,5})\\.(0|[1-9][0-9]{0,5})\\.(0|[1-9][0-9]{0,5})");
    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    final String tag;
    final String version;
    final String sha256;
    final long size;
    private final long order;

    private UpdateRelease(String tag, Matcher match, String sha256, long size) {
        this.tag = tag;
        this.version = tag.substring(5);
        this.sha256 = sha256;
        this.size = size;
        order = Long.parseLong(match.group(1)) * 1_000_000_000_000L
                + Long.parseLong(match.group(2)) * 1_000_000L + Long.parseLong(match.group(3));
    }

    static List<UpdateRelease> list(String response) throws JSONException {
        JSONArray json = new JSONArray(response);
        List<UpdateRelease> releases = new ArrayList<>();
        Set<String> tags = new HashSet<>();
        for (int i = 0; i < json.length(); i++) {
            JSONObject record = json.getJSONObject(i);
            String tag = record.optString("tag_name");
            Matcher match = TAG.matcher(tag);
            if (!match.matches() || record.optBoolean("draft", true) || record.optBoolean("prerelease", true)) {
                continue;
            }
            if (!tags.add(tag)) throw new JSONException("Duplicate APK release");
            JSONObject apk = asset(record, tag, APK);
            asset(record, tag, MANIFEST);
            String digest = apk.getString("digest");
            long size = apk.getLong("size");
            if (!digest.startsWith("sha256:") || !HASH.matcher(digest.substring(7)).matches()
                    || size <= 0 || size > MAX_APK_BYTES) {
                throw new JSONException("Invalid GitHub asset metadata");
            }
            releases.add(new UpdateRelease(tag, match, digest.substring(7), size));
        }
        releases.sort(Comparator.comparingLong((UpdateRelease r) -> r.order).reversed());
        return releases;
    }

    private static JSONObject asset(JSONObject release, String tag, String name) throws JSONException {
        JSONArray assets = release.getJSONArray("assets");
        JSONObject result = null;
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            if (!name.equals(asset.optString("name"))) continue;
            if (result != null || !downloadUri(tag, name).toString().equals(asset.getString("browser_download_url"))) {
                throw new JSONException("Invalid APK asset location");
            }
            result = asset;
        }
        if (result == null) throw new JSONException("Missing APK asset");
        return result;
    }

    int validateManifest(String json, String packageName) throws JSONException {
        JSONObject manifest = new JSONObject(json);
        Object versionCode = manifest.get("versionCode");
        if (!(versionCode instanceof Integer) || (int) versionCode <= 0
                || !version.equals(manifest.getString("versionName"))
                || !packageName.equals(manifest.getString("packageName"))
                || !sha256.equals(manifest.getString("sha256"))) {
            throw new JSONException("Invalid APK update manifest");
        }
        return (int) versionCode;
    }

    boolean matchesDownload(long bytes, String digest) {
        return size == bytes && sha256.equals(digest);
    }

    URI apkUri() {
        return downloadUri(tag, APK);
    }

    URI manifestUri() {
        return downloadUri(tag, MANIFEST);
    }

    private static URI downloadUri(String tag, String fileName) {
        return URI.create("https://github.com/" + REPO + "/releases/download/" + tag + "/" + fileName);
    }

    static boolean allowedEndpoint(URI uri) {
        String host = uri.getHost();
        return "https".equals(uri.getScheme()) && uri.getUserInfo() == null && uri.getFragment() == null
                && (uri.getPort() == -1 || uri.getPort() == 443)
                && ("api.github.com".equals(host) || "github.com".equals(host)
                || "release-assets.githubusercontent.com".equals(host) || "objects.githubusercontent.com".equals(host));
    }

    static boolean compatible(String expectedPackage, String archivePackage, long installedCode, long archiveCode,
                              int expectedCode, String expectedVersion, String archiveVersion,
                              Set<String> installedSigners, Set<String> archiveSigners) {
        return expectedPackage.equals(archivePackage) && archiveCode > installedCode && archiveCode == expectedCode
                && expectedVersion.equals(archiveVersion) && !installedSigners.isEmpty()
                && installedSigners.equals(archiveSigners);
    }
}
