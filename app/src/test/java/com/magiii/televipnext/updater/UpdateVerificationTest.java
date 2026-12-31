package com.magiii.televipnext.updater;

import android.content.BroadcastReceiver;

import com.magiii.televipnext.ui.UpdateInstallerActivity;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class UpdateVerificationTest {

    private static final String HELLO_SHA256 =
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824";

    @Test
    public void parseReleaseJsonRejectsDraftPrereleaseDisallowedUrlAndSelectsPreferredApk() {
        String draftJson = "{\"draft\":true,\"tag_name\":\"v2.0.0\",\"assets\":[{\"name\":\"TeleVip-Next-v2.0.0.apk\","
                + "\"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/download/v2.0.0/TeleVip-Next-v2.0.0.apk\"}]}";
        assertNull(UpdateManager.parseReleaseJson(draftJson));

        String prereleaseJson = "{\"prerelease\":true,\"tag_name\":\"v2.0.0\",\"assets\":[{\"name\":\"TeleVip-Next-v2.0.0.apk\","
                + "\"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/download/v2.0.0/TeleVip-Next-v2.0.0.apk\"}]}";
        assertNull(UpdateManager.parseReleaseJson(prereleaseJson));

        String evilUrlJson = "{\"tag_name\":\"v2.0.0\",\"assets\":[{\"name\":\"TeleVip-Next-v2.0.0.apk\","
                + "\"browser_download_url\":\"https://evil.example.com/TeleVip-Next-v2.0.0.apk\"}]}";
        assertNull(UpdateManager.parseReleaseJson(evilUrlJson));
        assertNull(UpdateManager.parseReleaseJson(""));
        assertNull(UpdateManager.parseReleaseJson("{invalid"));

        String validJson = "{"
                + "\"tag_name\":\"v2.1.0\","
                + "\"body\":\"Bug fixes\","
                + "\"html_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/tag/v2.1.0\","
                + "\"assets\":["
                + "  {\"name\":\"other-helper.apk\",\"size\":100,"
                + "   \"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/download/v2.1.0/other-helper.apk\","
                + "   \"digest\":\"sha256:0000\"},"
                + "  {\"name\":\"TeleVip-Next-v2.1.0.apk\",\"size\":204800,"
                + "   \"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/download/v2.1.0/TeleVip-Next-v2.1.0.apk\","
                + "   \"digest\":\"sha256:" + HELLO_SHA256 + "\"}"
                + "]}";

        UpdateManager.ReleaseInfo info = UpdateManager.parseReleaseJson(validJson);
        assertNotNull(info);
        assertEquals("v2.1.0", info.tag);
        assertEquals("2.1.0", info.version);
        assertEquals("Bug fixes", info.changelog);
        assertEquals("TeleVip-Next-v2.1.0.apk", info.apkName);
        assertEquals(204800L, info.apkSize);
        assertEquals(HELLO_SHA256, info.apkSha256);

        assertEquals(HELLO_SHA256, UpdateManager.extractSha256Digest("SHA256:" + HELLO_SHA256));
        assertEquals(HELLO_SHA256, UpdateManager.extractSha256Digest(HELLO_SHA256));
        assertNull(UpdateManager.extractSha256Digest("sha256:   "));
        assertNull(UpdateManager.extractSha256Digest(null));
    }

    @Test
    public void sha256PruneAndAtomicMoveVerifyCleanly() throws Exception {
        File tmpDir = Files.createTempDirectory("televip_update_verify_test").toFile();
        try {
            File part = new File(tmpDir, ".tmp-app.apk");
            try (FileOutputStream fos = new FileOutputStream(part)) {
                fos.write("hello".getBytes(StandardCharsets.UTF_8));
            }
            File existing = new File(tmpDir, "TeleVip-Next-v2.1.0.apk");
            try (FileOutputStream fos = new FileOutputStream(existing)) {
                fos.write("old-bytes".getBytes(StandardCharsets.UTF_8));
            }
            File extra = new File(tmpDir, "stale-v1.0.0.apk");
            try (FileOutputStream fos = new FileOutputStream(extra)) {
                fos.write("stale".getBytes(StandardCharsets.UTF_8));
            }

            assertEquals(HELLO_SHA256, UpdateManager.computeSha256(part));
            assertEquals(HELLO_SHA256, UpdateInstallerActivity.computeFileSha256(part));

            assertTrue(UpdateInstallerActivity.moveIntoPlace(part, existing));
            assertFalse(part.exists());
            assertTrue(existing.isFile());
            assertEquals(HELLO_SHA256, UpdateManager.computeSha256(existing));

            UpdateManager.pruneOtherFiles(tmpDir, existing);
            assertTrue(existing.exists());
            assertFalse(extra.exists());

            File extra2 = new File(tmpDir, "stale-v1.1.0.apk");
            assertTrue(extra2.createNewFile());
            UpdateInstallerActivity.pruneOtherApks(tmpDir, existing);
            assertTrue(existing.exists());
            assertFalse(extra2.exists());
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    @Test
    public void manifestDeclaresExplicitSessionReceiverAndInstallerQueries() throws Exception {
        assertTrue(BroadcastReceiver.class.isAssignableFrom(UpdateSessionStatusReceiver.class));
        assertTrue(Modifier.isPublic(UpdateSessionStatusReceiver.class.getModifiers()));
        UpdateInstallerActivity.onSessionStatusBroadcast(null);

        File manifest = Paths.get("src/main/AndroidManifest.xml").toFile();
        if (!manifest.isFile()) {
            manifest = Paths.get("app/src/main/AndroidManifest.xml").toFile();
        }
        assertTrue("AndroidManifest.xml missing", manifest.isFile());
        String xml = new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8);
        assertTrue(xml.contains("android:name=\".updater.UpdateSessionStatusReceiver\""));
        assertTrue(xml.contains("android.content.pm.action.CONFIRM_INSTALL"));
        assertTrue(xml.contains("application/vnd.android.package-archive"));
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursively(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
