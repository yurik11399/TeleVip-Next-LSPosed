package com.magiii.televipnext.updater;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UpdateManagerEmbeddedTest {

    @Test
    public void standaloneModeIgnoresAllGithubReleaseApksAndRoutesToAssetsChannel() {
        String json = "{"
                + "\"tag_name\":\"v2.0.0\","
                + "\"body\":\"notes\","
                + "\"html_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/tag/v2.0.0\","
                + "\"assets\":["
                + "{\"name\":\"TeleVip-Next-v2.0.0.apk\",\"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/download/v2.0.0/TeleVip-Next-v2.0.0.apk\",\"size\":5000000},"
                + "{\"name\":\"TelegramWeb-TeleVipNext-v2.0.0.apk\",\"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/download/v2.0.0/TelegramWeb-TeleVipNext-v2.0.0.apk\",\"size\":99000000}"
                + "]}";

        UpdateManager.ReleaseInfo info = UpdateManager.parseReleaseJson(json, true);
        assertNotNull(info);
        assertEquals("v2.0.0", info.tag);
        assertEquals("notes", info.changelog);
        assertNull(info.apkUrl);
        assertNull(info.apkName);
        assertEquals(0L, info.apkSize);
        assertNull(info.apkSha256);
        assertEquals(UpdateManager.EMBEDDED_ASSETS_CHANNEL_URL, info.htmlUrl);

        UpdateManager.ReleaseInfo lsposed = UpdateManager.parseReleaseJson(json, false);
        assertNotNull(lsposed);
        assertEquals("TeleVip-Next-v2.0.0.apk", lsposed.apkName);
    }

    @Test
    public void standaloneModeRoutesToAssetsChannelEvenWithOnlyLsposedAsset() {
        String json = "{"
                + "\"tag_name\":\"v2.0.0\","
                + "\"body\":\"notes\","
                + "\"html_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/tag/v2.0.0\","
                + "\"assets\":["
                + "{\"name\":\"TeleVip-Next-v2.0.0.apk\",\"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosPosed/releases/download/v2.0.0/TeleVip-Next-v2.0.0.apk\",\"size\":5000000}"
                + "]}";

        UpdateManager.ReleaseInfo info = UpdateManager.parseReleaseJson(json, true);
        assertNotNull(info);
        assertNull(info.apkUrl);
        assertNull(info.apkName);
        assertEquals(UpdateManager.EMBEDDED_ASSETS_CHANNEL_URL, info.htmlUrl);
    }

    @Test
    public void standaloneAssetsChannelUrlAndAutoCheckDefaultsOn() {
        assertEquals("https://t.me/televipnext_assets", UpdateManager.EMBEDDED_ASSETS_CHANNEL_URL);
        assertTrue(UpdateManager.isAutoCheckEnabled(false, false));
        assertTrue(UpdateManager.isAutoCheckEnabled(true, true));
        assertFalse(UpdateManager.isAutoCheckEnabled(true, false));
    }

    @Test
    public void restartDetectionDisabledForEmbeddedAndLspatchIntegratedOnly() {
        assertTrue(UpdateManager.isRestartDetectionDisabled(true, null));
        assertTrue(UpdateManager.isRestartDetectionDisabled(
                false, "/data/user/0/org.telegram.messenger/cache/lspatch/base.apk"));
        assertFalse(UpdateManager.isRestartDetectionDisabled(
                false, "/data/app/~~abc==/com.magiii.televipnext-xyz==/base.apk"));
    }
}
