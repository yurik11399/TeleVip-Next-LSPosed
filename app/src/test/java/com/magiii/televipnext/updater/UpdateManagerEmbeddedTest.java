package com.magiii.televipnext.updater;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.SharedPreferences;

import com.magiii.televipnext.core.config.ConfigPreferences;

import org.junit.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

public class UpdateManagerEmbeddedTest {

    @Test
    public void standaloneModeIgnoresAllGithubReleaseApksAndRoutesToAssetsChannel() {
        String json = "{"
                + "\"tag_name\":\"v2.0.0\","
                + "\"body\":\"notes\","
                + "\"html_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosed/releases/tag/v2.0.0\","
                + "\"assets\":["
                + "{\"name\":\"TeleVip-Next-v2.0.0.apk\",\"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosed/releases/download/v2.0.0/TeleVip-Next-v2.0.0.apk\",\"size\":5000000},"
                + "{\"name\":\"TelegramWeb-TeleVipNext-v2.0.0.apk\",\"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosed/releases/download/v2.0.0/TelegramWeb-TeleVipNext-v2.0.0.apk\",\"size\":99000000}"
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
                + "\"html_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosed/releases/tag/v2.0.0\","
                + "\"assets\":["
                + "{\"name\":\"TeleVip-Next-v2.0.0.apk\",\"browser_download_url\":\"https://github.com/yurik11399/TeleVip-Next-LSPosed/releases/download/v2.0.0/TeleVip-Next-v2.0.0.apk\",\"size\":5000000}"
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

    @Test
    public void bannerDismissalMatchesExactTagOnly() {
        assertTrue(UpdateManager.isBannerDismissedForTag("v2.0.2", "v2.0.2"));
        assertFalse(UpdateManager.isBannerDismissedForTag("v2.0.3", "v2.0.2"));
        assertFalse(UpdateManager.isBannerDismissedForTag(null, "v2.0.2"));
        assertFalse(UpdateManager.isBannerDismissedForTag("", ""));
        assertFalse(UpdateManager.isBannerDismissedForTag("v2.0.2", null));
    }

    @Test
    public void dismissedBannerTagPersistsAcrossSimulatedRestartAndClears() throws Exception {
        Method setter = ConfigPreferences.class.getDeclaredMethod(
                "setSharedPreferencesForTests", SharedPreferences.class);
        setter.setAccessible(true);
        SharedPreferences prefs = createInMemorySharedPreferences();
        try {
            setter.invoke(null, prefs);
            UpdateManager.clearDismissedBannerTag();
            assertFalse(UpdateManager.isBannerDismissed("v2.0.2"));

            UpdateManager.markBannerDismissed("v2.0.2");
            assertTrue(UpdateManager.isBannerDismissed("v2.0.2"));
            assertFalse(UpdateManager.isBannerDismissed("v2.0.3"));

            // Simulate process restart clearing static volatile cache
            UpdateManager.resetDismissedBannerCacheForTests();
            assertTrue(UpdateManager.isBannerDismissed("v2.0.2"));
            assertFalse(UpdateManager.isBannerDismissed("v2.0.3"));

            // Clearing removes both memory cache and persisted key
            UpdateManager.clearDismissedBannerTag();
            UpdateManager.resetDismissedBannerCacheForTests();
            assertFalse(UpdateManager.isBannerDismissed("v2.0.2"));
        } finally {
            UpdateManager.resetDismissedBannerCacheForTests();
            setter.invoke(null, new Object[]{null});
        }
    }

    private static SharedPreferences createInMemorySharedPreferences() {
        final Map<String, Object> data = new HashMap<>();
        final SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("putString".equals(name)) {
                        data.put((String) args[0], args[1]);
                        return proxy;
                    }
                    if ("remove".equals(name)) {
                        data.remove(args[0]);
                        return proxy;
                    }
                    if ("clear".equals(name)) {
                        data.clear();
                        return proxy;
                    }
                    if ("commit".equals(name)) {
                        return Boolean.TRUE;
                    }
                    if ("apply".equals(name)) {
                        return null;
                    }
                    return proxy;
                });
        return (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getString".equals(name)) {
                        Object v = data.get(args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("contains".equals(name)) {
                        return data.containsKey(args[0]);
                    }
                    if ("edit".equals(name)) {
                        return editor;
                    }
                    if ("getAll".equals(name)) {
                        return new HashMap<>(data);
                    }
                    return null;
                });
    }
}
