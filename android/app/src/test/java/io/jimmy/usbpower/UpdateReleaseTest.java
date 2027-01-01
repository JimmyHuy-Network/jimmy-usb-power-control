package io.jimmy.usbpower;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public final class UpdateReleaseTest {
    private static final String TAG = "apk-v1.0.5";
    private static final String PACKAGE = "io.jimmy.usbpower";
    private static final String HASH = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
    private static final long SIZE = 21_012;

    @Test public void findsOnlyStableApkChannelAndOrdersNumerically() throws Exception {
        JSONArray releases = new JSONArray()
                .put(new JSONObject().put("tag_name", "v2.0.0"))
                .put(release("apk-v1.2.0").put("draft", true))
                .put(release("apk-v9.0.0").put("prerelease", true))
                .put(release(TAG))
                .put(release("apk-v1.0.10"));
        List<UpdateRelease> result = UpdateRelease.list(releases.toString());
        assertEquals(2, result.size());
        assertEquals("1.0.10", result.get(0).version);
        assertEquals("1.0.5", result.get(1).version);
    }

    @Test public void rejectsMalformedAndUntrustedGithubMetadata() throws Exception {
        assertThrows(JSONException.class, () -> UpdateRelease.list("offline or malformed"));
        JSONObject changed = release(TAG);
        changed.getJSONArray("assets").getJSONObject(0).put("browser_download_url", "https://example.com/app.apk");
        assertThrows(JSONException.class, () -> UpdateRelease.list(new JSONArray().put(changed).toString()));
        JSONObject invalidDigest = release(TAG);
        invalidDigest.getJSONArray("assets").getJSONObject(0).put("digest", "sha256:invalid");
        assertThrows(JSONException.class, () -> UpdateRelease.list(new JSONArray().put(invalidDigest).toString()));
    }

    @Test public void validatesReleaseManifestAndDetectsCorruptDownloads() throws Exception {
        UpdateRelease release = UpdateRelease.list(new JSONArray().put(release(TAG)).toString()).get(0);
        JSONObject manifest = new JSONObject().put("versionName", "1.0.5").put("versionCode", 105)
                .put("packageName", PACKAGE).put("sha256", HASH);
        assertEquals(105, release.validateManifest(manifest.toString(), PACKAGE));
        assertTrue(release.matchesDownload(SIZE, HASH));
        assertFalse(release.matchesDownload(SIZE - 1, HASH));
        assertFalse(release.matchesDownload(SIZE, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"));
        assertThrows(JSONException.class,
                () -> release.validateManifest(manifest.put("versionCode", "105").toString(), PACKAGE));
        assertThrows(JSONException.class,
                () -> release.validateManifest(manifest.put("versionCode", 105).put("packageName", "other.app")
                        .toString(), PACKAGE));
        assertThrows(JSONException.class,
                () -> release.validateManifest(manifest.put("packageName", PACKAGE).put("sha256", "bad")
                        .toString(), PACKAGE));
    }

    @Test public void requiresTheSameSignersAndStrictlyNewerVersion() {
        Set<String> signer = Collections.singleton("stable-certificate");
        Set<String> mismatched = Collections.singleton("debug-certificate");
        assertTrue(compatible(PACKAGE, 105, 105, "1.0.5", signer, signer));
        assertFalse(compatible(PACKAGE, 104, 104, "1.0.5", signer, signer));
        assertFalse(compatible(PACKAGE, 102, 102, "1.0.5", signer, signer));
        assertFalse(compatible(PACKAGE, 106, 105, "1.0.5", signer, signer));
        assertFalse(compatible(PACKAGE, 105, 105, "1.0.6", signer, signer));
        assertFalse(compatible(PACKAGE, 105, 105, "1.0.5", signer, mismatched));
        assertFalse(compatible("other.app", 105, 105, "1.0.5", signer, signer));
        assertFalse(compatible(PACKAGE, 105, 105, "1.0.5", Collections.emptySet(), Collections.emptySet()));
    }

    @Test public void offlineAndDowngradeDoNotReturnADownloadCandidate() throws Exception {
        assertThrows(IOException.class, () -> ApkUpdater.check(104, PACKAGE, (uri, limit) -> {
            throw new IOException("offline");
        }));
        String list = new JSONArray().put(release(TAG)).toString();
        String manifest = new JSONObject().put("versionCode", 105).put("versionName", "1.0.5")
                .put("packageName", PACKAGE).put("sha256", HASH).toString();
        assertNull(ApkUpdater.check(106, PACKAGE, (uri, limit) ->
                "api.github.com".equals(uri.getHost()) ? list : manifest));
    }

    @Test public void redirectsStayOnAllowedHttpsHosts() {
        for (String url : new String[]{"http://github.com", "https://github.com.example.com",
                "https://github.com@example.com", "https://github.com:80", "https://github.com/a#fragment"}) {
            assertFalse(UpdateRelease.allowedEndpoint(URI.create(url)));
        }
        assertTrue(UpdateRelease.allowedEndpoint(URI.create("https://release-assets.githubusercontent.com/file")));
        assertTrue(UpdateRelease.allowedEndpoint(URI.create("https://api.github.com/repos")));
    }

    private static boolean compatible(String pkg, long archiveCode, int expectedCode, String archiveVersion,
                                      Set<String> installed, Set<String> archive) {
        return UpdateRelease.compatible(PACKAGE, pkg, 104, archiveCode, expectedCode, "1.0.5", archiveVersion,
                installed, archive);
    }

    private static JSONObject release(String tag) throws JSONException {
        String url = "https://github.com/" + UpdateRelease.REPO + "/releases/download/" + tag + "/";
        JSONObject apk = new JSONObject().put("name", UpdateRelease.APK)
                .put("browser_download_url", url + UpdateRelease.APK).put("digest", "sha256:" + HASH).put("size", SIZE);
        JSONObject manifest = new JSONObject().put("name", UpdateRelease.MANIFEST)
                .put("browser_download_url", url + UpdateRelease.MANIFEST);
        return new JSONObject().put("tag_name", tag).put("draft", false).put("prerelease", false)
                .put("assets", new JSONArray().put(apk).put(manifest));
    }
}
