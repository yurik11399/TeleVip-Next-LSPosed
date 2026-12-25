package com.magiii.televipnext.updater;

import android.app.Activity;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.magiii.televipnext.BuildConfig;
import com.magiii.televipnext.Configs.ConfigPreferences;
import com.magiii.televipnext.application.ApplicationLoaderHook;
import com.magiii.televipnext.language.Keys;
import com.magiii.televipnext.language.Translator;
import com.magiii.televipnext.logging.Logger;
import com.magiii.televipnext.settings.ui.UiStyle;
import com.magiii.televipnext.settings.ui.UpdateBanner;
import com.magiii.televipnext.settings.ui.UpdateReleaseDialog;
import com.magiii.televipnext.ui.RestartTrampolineActivity;
import com.magiii.televipnext.ui.UpdateInstallerActivity;
import com.magiii.televipnext.utils.Utils;
import com.magiii.televipnext.virtuals.ActionBar.Theme;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Handles rate-limit-safe GitHub Release checking, silent background APK pre-downloading,
 * SHA-256 & package verification, and 1-tap Liquid Glass notification banners.
 */
public final class UpdateManager {

    public enum State {
        IDLE,
        CHECKING,
        DOWNLOADING,
        READY_TO_INSTALL,
        UP_TO_DATE,
        ERROR,
        INSTALLED_NEEDS_RESTART
    }

    public static final class ReleaseInfo {
        public final String tag;
        public final String version;
        public final String changelog;
        public final String apkUrl;
        public final String apkName;
        public final long apkSize;
        public final String apkSha256;
        public final String htmlUrl;

        ReleaseInfo(
                String tag,
                String version,
                String changelog,
                String apkUrl,
                String apkName,
                long apkSize,
                String apkSha256,
                String htmlUrl) {
            this.tag = tag;
            this.version = version;
            this.changelog = changelog;
            this.apkUrl = apkUrl;
            this.apkName = apkName;
            this.apkSize = apkSize;
            this.apkSha256 = apkSha256;
            this.htmlUrl = htmlUrl;
        }
    }

    public interface Listener {
        void onUpdateStateChanged(State state, ReleaseInfo release);
    }

    private static final String MODULE_PACKAGE = "com.magiii.televipnext";
    public static final String ACTION_MODULE_UPDATED = "com.magiii.televipnext.ACTION_MODULE_UPDATED";
    public static final String EXTRA_MODULE_SOURCE_DIR = "module_source_dir";
    public static final String EXTRA_MODULE_LAST_UPDATE_TIME = "module_last_update_time";
    public static final String EXTRA_MODULE_DISPLAY_TAG = "module_display_tag";

    private static final String RELEASES_API_URL =
            "https://api.github.com/repos/yurik11399/TeleVip-Next-LSPosed/releases/latest";
    private static final String RELEASES_LATEST_URL =
            "https://github.com/yurik11399/TeleVip-Next-LSPosed/releases/latest";

    private static final String PREF_ETAG = "UpdateETag";
    private static final String PREF_CACHED_JSON = "UpdateCachedReleaseJson";

    private static final long RESUME_DEBOUNCE_MS = 20_000L;
    private static final long TELEVIP_OPEN_DEBOUNCE_MS = 15_000L;
    private static final long MIN_APK_BYTES = 100L * 1024L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final CopyOnWriteArrayList<WeakReference<Listener>> LISTENERS = new CopyOnWriteArrayList<>();

    private static final OkHttpClient API_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build();

    private static final OkHttpClient HEAD_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .build();

    private static final OkHttpClient DOWNLOAD_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .build();

    private static volatile State currentState = State.IDLE;
    private static volatile ReleaseInfo latestRelease = null;
    private static volatile File readyApkFile = null;
    private static volatile String readyApkAuthority = null;
    private static volatile String cachedProviderAuthority = null;
    private static volatile File cachedUpdateDir = null;
    private static volatile boolean providerProbed = false;
    private static volatile String dismissedBannerTag = null;
    private static volatile String installedNewVersionLabel = null;
    private static volatile ModuleSnapshot startupBaseline = null;
    private static volatile boolean receiversRegistered = false;
    private static WeakReference<Dialog> activeReleaseDialog = null;
    private static volatile long lastAutoCheckMs = 0L;
    private static volatile boolean checkRunning = false;

    private UpdateManager() {}

    /**
     * Captures the startup module APK baseline and registers live replacement listeners
     * so both in-app updates and {@code adb install -r} dev rebuilds are detected reliably.
     */
    public static void init(Context context) {
        if (context == null) return;
        Context appCtx = context.getApplicationContext();
        if (appCtx == null) appCtx = context;
        ensureBaselineCaptured(appCtx);
        ensureReceiversRegistered(appCtx);
    }

    private static void ensureBaselineCaptured(Context context) {
        if (startupBaseline != null || context == null) return;
        synchronized (UpdateManager.class) {
            if (startupBaseline != null) return;
            startupBaseline = ModuleSnapshot.capture(context, MODULE_PACKAGE, Utils.modulePath);
        }
    }

    private static void ensureReceiversRegistered(Context appCtx) {
        if (receiversRegistered || appCtx == null) return;
        synchronized (UpdateManager.class) {
            if (receiversRegistered) return;
            try {
                BroadcastReceiver moduleUpdatedReceiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context ctx, Intent intent) {
                        onModuleUpdatedBroadcast(ctx, intent);
                    }
                };
                IntentFilter moduleFilter = new IntentFilter(ACTION_MODULE_UPDATED);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(moduleUpdatedReceiver, moduleFilter, Context.RECEIVER_EXPORTED);
                } else {
                    appCtx.registerReceiver(moduleUpdatedReceiver, moduleFilter);
                }

                BroadcastReceiver pkgReplacedReceiver = new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context ctx, Intent intent) {
                        if (intent == null || intent.getData() == null) return;
                        if (!MODULE_PACKAGE.equals(intent.getData().getSchemeSpecificPart())) return;
                        MAIN.post(() -> {
                            Activity fg = resolveForegroundActivity(null);
                            if (checkPendingRestart(fg != null ? fg : ctx)) {
                                Activity cur = fg != null ? fg : resolveForegroundActivity(null);
                                if (cur != null) showRestartBanner(cur);
                            }
                        });
                    }
                };
                IntentFilter pkgFilter = new IntentFilter(Intent.ACTION_PACKAGE_REPLACED);
                pkgFilter.addDataScheme("package");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    appCtx.registerReceiver(pkgReplacedReceiver, pkgFilter, Context.RECEIVER_EXPORTED);
                } else {
                    appCtx.registerReceiver(pkgReplacedReceiver, pkgFilter);
                }
                receiversRegistered = true;
            } catch (Throwable t) {
                Logger.e(t);
            }
        }
    }

    private static void onModuleUpdatedBroadcast(Context ctx, Intent intent) {
        if (ctx == null || intent == null || !ACTION_MODULE_UPDATED.equals(intent.getAction())) {
            return;
        }
        try {
            ensureBaselineCaptured(ctx);
            String newSourceDir = intent.getStringExtra(EXTRA_MODULE_SOURCE_DIR);
            if (!ModuleSnapshot.isDataAppApkPath(newSourceDir)) return;

            File newApkFile = new File(newSourceDir);
            if (!newApkFile.isFile()) return;
            PackageInfo archiveInfo = ctx.getPackageManager().getPackageArchiveInfo(newSourceDir, 0);
            boolean archiveValid = archiveInfo != null && MODULE_PACKAGE.equals(archiveInfo.packageName);
            if (!archiveValid) return;

            long archiveVersionCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                    ? archiveInfo.getLongVersionCode()
                    : archiveInfo.versionCode;
            String archiveVersionName = archiveInfo.versionName;
            long newLastUpdateTime = intent.getLongExtra(EXTRA_MODULE_LAST_UPDATE_TIME, 0L);

            if (!ModuleSnapshot.isVerifiedBroadcastReplacement(
                    startupBaseline,
                    newSourceDir,
                    newLastUpdateTime,
                    archiveVersionCode,
                    archiveVersionName,
                    newApkFile.length(),
                    newApkFile.lastModified(),
                    true)) {
                return;
            }

            String displayTag = intent.getStringExtra(EXTRA_MODULE_DISPLAY_TAG);
            String label = !TextUtils.isEmpty(displayTag)
                    ? displayTag.trim()
                    : formatDetectedVersionLabel(archiveVersionName);

            markModuleInstalledNeedsRestart(ctx.getApplicationContext(), label, "broadcast", true);
        } catch (Throwable t) {
            Logger.e(t);
        }
    }

    public static State getState() {
        return currentState;
    }

    public static ReleaseInfo getLatestRelease() {
        return latestRelease;
    }

    public static void addListener(Listener listener) {
        if (listener == null) return;
        for (WeakReference<Listener> ref : LISTENERS) {
            if (ref.get() == listener) return;
        }
        LISTENERS.add(new WeakReference<>(listener));
    }

    public static void removeListener(Listener listener) {
        if (listener == null) return;
        for (WeakReference<Listener> ref : LISTENERS) {
            Listener l = ref.get();
            if (l == null || l == listener) {
                LISTENERS.remove(ref);
            }
        }
    }

    public static void onTelegramResumed(Activity activity) {
        if (activity == null) return;
        init(activity);
        if (checkPendingRestart(activity)) {
            showRestartBanner(activity);
            return;
        }
        if (currentState == State.READY_TO_INSTALL && latestRelease != null) {
            if (!latestRelease.tag.equals(dismissedBannerTag)) {
                showReadyBanner(activity, latestRelease);
            }
        }
        if (!isAutoCheckEnabled()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastAutoCheckMs >= RESUME_DEBOUNCE_MS) {
            lastAutoCheckMs = now;
            checkAndPreDownload(activity, false);
        }
    }

    public static void onTeleVipOpened(Activity activity) {
        if (activity == null) return;
        init(activity);
        if (checkPendingRestart(activity)) {
            showRestartBanner(activity);
            UpdateBanner.bringToFrontIfShown(activity);
            return;
        }
        if (currentState == State.READY_TO_INSTALL && latestRelease != null) {
            dismissedBannerTag = null;
            showReadyBanner(activity, latestRelease);
            UpdateBanner.bringToFrontIfShown(activity);
        }
        if (!isAutoCheckEnabled()) return;
        long now = SystemClock.elapsedRealtime();
        if (now - lastAutoCheckMs >= TELEVIP_OPEN_DEBOUNCE_MS) {
            lastAutoCheckMs = now;
            checkAndPreDownload(activity, false);
        }
    }

    public static void onCheckRowClicked(Context context) {
        Activity act = resolveActivity(context);
        if (act == null) return;

        if (checkPendingRestart(act) || currentState == State.INSTALLED_NEEDS_RESTART) {
            RestartTrampolineActivity.restartHost(act);
            return;
        }
        if (currentState == State.READY_TO_INSTALL && latestRelease != null) {
            showReleaseDialog(act, latestRelease);
            return;
        }
        checkManually(act);
    }

    public static void checkManually(Activity activity) {
        if (activity == null) return;
        if (checkPendingRestart(activity) || currentState == State.INSTALLED_NEEDS_RESTART) {
            showRestartBanner(activity);
            RestartTrampolineActivity.restartHost(activity);
            return;
        }
        if (checkRunning) {
            String msg = currentState == State.DOWNLOADING
                    ? Translator.get(Keys.UpdateDownloading)
                    : Translator.get(Keys.UpdateChecking);
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
            return;
        }
        lastAutoCheckMs = SystemClock.elapsedRealtime();
        checkAndPreDownload(activity, true);
    }

    public static void launchInstall(Activity activity) {
        if (activity == null || latestRelease == null) return;
        try {
            ReleaseInfo info = latestRelease;
            Intent intent = new Intent()
                    .setClassName(MODULE_PACKAGE, UpdateInstallerActivity.class.getName())
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    .putExtra(UpdateInstallerActivity.EXTRA_VERSION, info.tag)
                    .putExtra(UpdateInstallerActivity.EXTRA_DOWNLOAD_URL, info.apkUrl)
                    .putExtra(UpdateInstallerActivity.EXTRA_MSG_SIGN_MISMATCH,
                            Translator.get(Keys.UpdateSignatureMismatch))
                    .putExtra(UpdateInstallerActivity.EXTRA_MSG_ALLOW_UNKNOWN,
                            Translator.get(Keys.UpdateAllowUnknownSources))
                    .putExtra(UpdateInstallerActivity.EXTRA_MSG_DOWNLOADING,
                            Translator.get(Keys.UpdateDownloading))
                    .putExtra(UpdateInstallerActivity.EXTRA_MSG_FAILED,
                            Translator.get(Keys.UpdateCheckFailed))
                    .putExtra(UpdateInstallerActivity.EXTRA_UI_STYLE, UiStyle.current().id)
                    .putExtra(UpdateInstallerActivity.EXTRA_LIGHT_THEME, Theme.isLight());

            if (!TextUtils.isEmpty(info.apkSha256)) {
                intent.putExtra(UpdateInstallerActivity.EXTRA_SHA256, info.apkSha256);
            }

            if (readyApkAuthority != null && readyApkFile != null && readyApkFile.isFile()) {
                try {
                    Uri contentUri = FileProvider.getUriForFile(activity, readyApkAuthority, readyApkFile);
                    intent.setDataAndType(contentUri, "application/vnd.android.package-archive");
                    intent.setClipData(ClipData.newRawUri("televip_update", contentUri));
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable t) {
                    Logger.e(t);
                }
            }

            activity.startActivity(intent);
        } catch (Throwable t) {
            Logger.e(t);
            if (!openReleaseFallbackInBrowser(activity, latestRelease)) {
                Toast.makeText(activity, Translator.get(Keys.UpdateCheckFailed), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private static boolean openReleaseFallbackInBrowser(Activity activity, ReleaseInfo info) {
        if (activity == null || info == null || TextUtils.isEmpty(info.htmlUrl)) return false;
        try {
            Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(info.htmlUrl));
            view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(view);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isAutoCheckEnabled() {
        return !ConfigPreferences.contains(Keys.AutoUpdateCheck)
                || ConfigPreferences.getBoolean(Keys.AutoUpdateCheck);
    }

    private static void checkAndPreDownload(Activity activity, boolean manual) {
        if (checkRunning) return;
        Context appCtx = resolveAppContext(activity);
        if (appCtx == null) return;

        checkRunning = true;
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        if (currentState != State.READY_TO_INSTALL) {
            updateState(State.CHECKING, latestRelease);
        }

        EXECUTOR.execute(() -> {
            try {
                ReleaseInfo release = fetchLatestRelease();
                if (release == null) {
                    if (currentState != State.READY_TO_INSTALL) {
                        updateState(State.ERROR, latestRelease);
                    }
                    if (manual) {
                        MAIN.post(() -> {
                            Activity act = resolveForegroundActivity(actRef.get());
                            if (act != null) {
                                Toast.makeText(act, Translator.get(Keys.UpdateCheckFailed), Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                    return;
                }

                latestRelease = release;

                if (!UpdateVersion.isNewer(release.version, BuildConfig.VERSION_NAME)) {
                    cleanUpdateDir(resolveUpdateDir(appCtx));
                    readyApkFile = null;
                    readyApkAuthority = null;
                    updateState(State.UP_TO_DATE, release);
                    if (manual) {
                        MAIN.post(() -> {
                            Activity act = resolveForegroundActivity(actRef.get());
                            if (act != null) {
                                Toast.makeText(act, Translator.get(Keys.UpdateUpToDate), Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                    return;
                }

                ensureProviderResolved(appCtx);
                File updateDir = resolveUpdateDir(appCtx);
                if (!updateDir.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    updateDir.mkdirs();
                }

                File targetApk = new File(updateDir,
                        "TeleVip-Next-" + UpdateVersion.sanitizeVersionToken(release.tag) + ".apk");

                if (!verifyDownloadedApk(targetApk, release.apkSize, release.apkSha256, appCtx)) {
                    if (cachedProviderAuthority != null && UpdateVersion.isAllowedDownloadUrl(release.apkUrl)) {
                        updateState(State.DOWNLOADING, release);
                        boolean ok = downloadApk(release, targetApk, updateDir, appCtx);
                        if (!ok) {
                            readyApkFile = null;
                            readyApkAuthority = null;
                            // Still allow manual/1-tap handoff to UpdateInstallerActivity fallback downloader
                            updateState(State.READY_TO_INSTALL, release);
                        } else {
                            pruneOtherFiles(updateDir, targetApk);
                            readyApkFile = targetApk;
                            readyApkAuthority = cachedProviderAuthority;
                            updateState(State.READY_TO_INSTALL, release);
                        }
                    } else {
                        // Host does not expose a compatible FileProvider; installer will download directly on tap
                        readyApkFile = null;
                        readyApkAuthority = null;
                        updateState(State.READY_TO_INSTALL, release);
                    }
                } else {
                    pruneOtherFiles(updateDir, targetApk);
                    readyApkFile = targetApk;
                    readyApkAuthority = cachedProviderAuthority;
                    updateState(State.READY_TO_INSTALL, release);
                }

                MAIN.post(() -> {
                    Activity fg = resolveForegroundActivity(actRef.get());
                    if (fg == null) return;
                    if (checkPendingRestart(fg)) {
                        showRestartBanner(fg);
                        return;
                    }
                    if (manual) {
                        dismissedBannerTag = null;
                        if (!showReleaseDialog(fg, release)) {
                            showReadyBanner(fg, release);
                        }
                    } else if (!release.tag.equals(dismissedBannerTag)) {
                        showReadyBanner(fg, release);
                    }
                });
            } catch (Throwable t) {
                Logger.e(t);
                if (currentState != State.READY_TO_INSTALL) {
                    updateState(State.ERROR, latestRelease);
                }
                if (manual) {
                    MAIN.post(() -> {
                        Activity fg = resolveForegroundActivity(actRef.get());
                        if (fg != null) {
                            Toast.makeText(fg, Translator.get(Keys.UpdateCheckFailed), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            } finally {
                checkRunning = false;
            }
        });
    }

    private static ReleaseInfo fetchLatestRelease() {
        String savedEtag = ConfigPreferences.getString(PREF_ETAG);
        Request.Builder rb = new Request.Builder()
                .url(RELEASES_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "TeleVip-Next/" + BuildConfig.VERSION_NAME);
        if (!TextUtils.isEmpty(savedEtag)) {
            rb.header("If-None-Match", savedEtag);
        }

        try (Response resp = API_CLIENT.newCall(rb.build()).execute()) {
            int code = resp.code();
            if (code == 304) {
                String cachedJson = ConfigPreferences.getString(PREF_CACHED_JSON);
                ReleaseInfo cached = parseReleaseJson(cachedJson);
                if (cached != null) return cached;
                // Cache missing despite ETag; re-fetch without If-None-Match once
                Request retry = new Request.Builder()
                        .url(RELEASES_API_URL)
                        .header("Accept", "application/vnd.github+json")
                        .header("User-Agent", "TeleVip-Next/" + BuildConfig.VERSION_NAME)
                        .build();
                try (Response r2 = API_CLIENT.newCall(retry).execute()) {
                    if (r2.isSuccessful() && r2.body() != null) {
                        String raw = r2.body().string();
                        ReleaseInfo parsed = parseReleaseJson(raw);
                        if (parsed != null) {
                            saveReleaseCache(r2.header("ETag"), raw);
                            return parsed;
                        }
                    }
                }
                return null;
            }
            if (code == 200 && resp.body() != null) {
                String raw = resp.body().string();
                ReleaseInfo parsed = parseReleaseJson(raw);
                if (parsed != null) {
                    saveReleaseCache(resp.header("ETag"), raw);
                    return parsed;
                }
            }
            if (code == 403 || code == 429) {
                return fetchLatestViaHeadRedirect();
            }
        } catch (Throwable t) {
            Logger.e(t);
        }
        return fetchLatestViaHeadRedirect();
    }

    private static void saveReleaseCache(String etag, String rawJson) {
        if (!TextUtils.isEmpty(etag)) {
            ConfigPreferences.putString(PREF_ETAG, etag);
        }
        if (!TextUtils.isEmpty(rawJson)) {
            ConfigPreferences.putString(PREF_CACHED_JSON, rawJson);
        }
    }

    private static ReleaseInfo parseReleaseJson(String raw) {
        if (TextUtils.isEmpty(raw)) return null;
        try {
            JSONObject obj = new JSONObject(raw);
            if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) {
                return null;
            }
            String tag = obj.optString("tag_name", "").trim();
            if (tag.isEmpty()) return null;
            String version = UpdateVersion.normalize(tag);
            String changelog = obj.optString("body", "").trim();
            String htmlUrl = obj.optString("html_url", "");

            String apkUrl = null;
            String apkName = null;
            long apkSize = 0L;
            String apkSha256 = null;

            JSONArray assets = obj.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject asset = assets.optJSONObject(i);
                    if (asset == null) continue;
                    String name = asset.optString("name", "");
                    if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                    String url = asset.optString("browser_download_url", "");
                    if (!UpdateVersion.isAllowedDownloadUrl(url)) continue;

                    boolean preferred = name.contains("TeleVip-Next");
                    if (apkUrl == null || preferred) {
                        apkUrl = url;
                        apkName = name;
                        apkSize = asset.optLong("size", 0L);
                        apkSha256 = extractSha256Digest(asset.optString("digest", ""));
                        if (preferred) break;
                    }
                }
            }

            if (apkUrl == null) return null;
            return new ReleaseInfo(tag, version, changelog, apkUrl, apkName, apkSize, apkSha256, htmlUrl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String extractSha256Digest(String digest) {
        if (TextUtils.isEmpty(digest)) return null;
        String d = digest.trim();
        if (d.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
            d = d.substring("sha256:".length()).trim();
        }
        return d.length() == 64 ? d : null;
    }

    private static ReleaseInfo fetchLatestViaHeadRedirect() {
        Request req = new Request.Builder()
                .url(RELEASES_LATEST_URL)
                .head()
                .header("User-Agent", "TeleVip-Next/" + BuildConfig.VERSION_NAME)
                .build();
        try (Response resp = HEAD_CLIENT.newCall(req).execute()) {
            String location = resp.header("Location");
            if (TextUtils.isEmpty(location)) return null;
            int idx = location.lastIndexOf("/releases/tag/");
            if (idx < 0) return null;
            String tag = location.substring(idx + "/releases/tag/".length()).trim();
            int queryIdx = tag.indexOf('?');
            if (queryIdx >= 0) tag = tag.substring(0, queryIdx);
            if (tag.isEmpty()) return null;

            ReleaseInfo cached = parseReleaseJson(ConfigPreferences.getString(PREF_CACHED_JSON));
            if (cached != null && tag.equals(cached.tag)) {
                return cached;
            }

            String version = UpdateVersion.normalize(tag);
            String[] candidateNames = new String[]{
                    "TeleVip-Next-" + tag + ".apk",
                    "TeleVip-Next-" + tag + "-debug.apk"
            };
            for (String apkName : candidateNames) {
                String apkUrl = UpdateVersion.ALLOWED_DOWNLOAD_PREFIX + tag + "/" + apkName;
                if (isReleaseAssetAvailable(apkUrl)) {
                    return new ReleaseInfo(tag, version, "", apkUrl, apkName, 0L, null, location);
                }
            }
            return null;
        } catch (Throwable t) {
            Logger.e(t);
            return null;
        }
    }

    private static boolean isReleaseAssetAvailable(String url) {
        if (!UpdateVersion.isAllowedDownloadUrl(url)) return false;
        Request req = new Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", "TeleVip-Next/" + BuildConfig.VERSION_NAME)
                .build();
        try (Response resp = HEAD_CLIENT.newCall(req).execute()) {
            return resp.code() >= 200 && resp.code() < 400;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean downloadApk(ReleaseInfo release, File targetApk, File updateDir, Context appCtx) {
        // Keep the .apk suffix on the staging file so PackageManager.getPackageArchiveInfo() works on Android 11+.
        File staging = new File(updateDir, ".tmp-" + targetApk.getName());
        deleteQuietly(staging);
        Request req = new Request.Builder()
                .url(release.apkUrl)
                .header("User-Agent", "TeleVip-Next/" + BuildConfig.VERSION_NAME)
                .build();
        try (Response resp = DOWNLOAD_CLIENT.newCall(req).execute()) {
            if (!resp.isSuccessful()) return false;
            ResponseBody body = resp.body();
            if (body == null) return false;
            try (InputStream in = body.byteStream(); FileOutputStream out = new FileOutputStream(staging)) {
                byte[] buf = new byte[16 * 1024];
                int read;
                while ((read = in.read(buf)) != -1) {
                    out.write(buf, 0, read);
                }
                out.flush();
            }
            if (!verifyDownloadedApk(staging, release.apkSize, release.apkSha256, appCtx)) {
                deleteQuietly(staging);
                return false;
            }
            if (targetApk.exists() && !targetApk.delete()) {
                deleteQuietly(staging);
                return false;
            }
            return staging.renameTo(targetApk);
        } catch (Throwable t) {
            Logger.e(t);
            deleteQuietly(staging);
            return false;
        }
    }

    private static boolean verifyDownloadedApk(File file, long expectedSize, String expectedSha256, Context ctx) {
        if (file == null || !file.isFile() || file.length() < MIN_APK_BYTES) {
            return false;
        }
        if (expectedSize > 0 && file.length() != expectedSize) {
            return false;
        }
        if (!TextUtils.isEmpty(expectedSha256) && expectedSha256.length() == 64) {
            String actual = computeSha256(file);
            if (actual == null || !expectedSha256.equalsIgnoreCase(actual)) {
                return false;
            }
        }
        try {
            PackageInfo archiveInfo = ctx.getPackageManager().getPackageArchiveInfo(file.getAbsolutePath(), 0);
            if (archiveInfo == null || !MODULE_PACKAGE.equals(archiveInfo.packageName)) {
                return false;
            }
            if (!TextUtils.isEmpty(archiveInfo.versionName)
                    && !UpdateVersion.isNewer(archiveInfo.versionName, BuildConfig.VERSION_NAME)) {
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static synchronized void ensureProviderResolved(Context appCtx) {
        if (providerProbed) return;
        providerProbed = true;
        try {
            PackageInfo pi = appCtx.getPackageManager().getPackageInfo(
                    appCtx.getPackageName(), PackageManager.GET_PROVIDERS);
            if (pi == null || pi.providers == null) return;

            List<File> candidateRoots = new ArrayList<>();
            if (appCtx.getCacheDir() != null) candidateRoots.add(appCtx.getCacheDir());
            if (appCtx.getFilesDir() != null) candidateRoots.add(appCtx.getFilesDir());
            if (appCtx.getExternalCacheDir() != null) candidateRoots.add(appCtx.getExternalCacheDir());
            if (appCtx.getExternalFilesDir(null) != null) candidateRoots.add(appCtx.getExternalFilesDir(null));

            for (ProviderInfo provider : pi.providers) {
                if (provider == null || !provider.grantUriPermissions || TextUtils.isEmpty(provider.authority)) {
                    continue;
                }
                for (File root : candidateRoots) {
                    File updateDir = new File(root, "televip_updates");
                    File probe = new File(updateDir, ".probe.apk");
                    try {
                        Uri uri = FileProvider.getUriForFile(appCtx, provider.authority, probe);
                        if (uri != null) {
                            cachedProviderAuthority = provider.authority;
                            cachedUpdateDir = updateDir;
                            return;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable t) {
            Logger.e(t);
        }
    }

    private static File resolveUpdateDir(Context appCtx) {
        if (cachedUpdateDir != null) return cachedUpdateDir;
        File cache = appCtx.getCacheDir();
        return new File(cache != null ? cache : appCtx.getFilesDir(), "televip_updates");
    }

    private static boolean checkPendingRestart(Context context) {
        if (currentState == State.INSTALLED_NEEDS_RESTART) return true;
        if (context == null) return false;
        try {
            ensureBaselineCaptured(context);
            ModuleSnapshot baseline = startupBaseline;
            ModuleSnapshot current = ModuleSnapshot.capture(context, MODULE_PACKAGE, Utils.modulePath);
            ModuleSnapshot.ChangeResult res = ModuleSnapshot.detectChange(baseline, current);

            if (!res.changed) {
                if (baseline != null && !baseline.pmVisible && current.pmVisible) {
                    startupBaseline = baseline.withAdoptedPmInfo(current);
                }
                return false;
            }

            String label = !TextUtils.isEmpty(installedNewVersionLabel)
                    ? installedNewVersionLabel
                    : formatDetectedVersionLabel(res.detectedVersionName);
            markModuleInstalledNeedsRestart(context.getApplicationContext(), label, res.reason, false);
            return true;
        } catch (Throwable ignored) {}
        return false;
    }

    private static void markModuleInstalledNeedsRestart(
            Context appCtx, String label, String reason, boolean showBannerNow) {
        if (!TextUtils.isEmpty(label)) {
            installedNewVersionLabel = label;
        }
        Logger.w("UpdateManager: detected module replacement (" + reason + ") label=" + installedNewVersionLabel);
        if (appCtx != null) {
            cleanUpdateDir(resolveUpdateDir(appCtx));
        }
        readyApkFile = null;
        readyApkAuthority = null;
        updateState(State.INSTALLED_NEEDS_RESTART, latestRelease);
        if (showBannerNow) {
            MAIN.post(() -> {
                Activity fg = resolveForegroundActivity(null);
                if (fg != null) {
                    showRestartBanner(fg);
                }
            });
        }
    }

    private static String formatDetectedVersionLabel(String detectedVersionName) {
        if (!TextUtils.isEmpty(detectedVersionName)) {
            if (detectedVersionName.equals(BuildConfig.VERSION_NAME) && BuildIdentity.isDevBuild()) {
                return BuildIdentity.formatTag(detectedVersionName) + "-dev";
            }
            return BuildIdentity.formatTag(detectedVersionName);
        }
        if (BuildIdentity.isDevBuild()) {
            return "DEV";
        }
        return "";
    }

    private static void showReadyBanner(Activity activity, ReleaseInfo info) {
        if (activity == null || info == null) return;
        String title = Translator.get(Keys.UpdateReadyTitle, info.tag);
        String subtitle = Translator.get(Keys.UpdateReadySubtitle);
        String action = Translator.get(Keys.UpdateInstallAction);
        UpdateBanner.show(
                activity,
                false,
                title,
                subtitle,
                action,
                () -> showReleaseDialog(activity, info),
                () -> dismissedBannerTag = info.tag
        );
    }

    private static void showRestartBanner(Activity activity) {
        if (activity == null) return;
        String ver = !TextUtils.isEmpty(installedNewVersionLabel)
                ? installedNewVersionLabel
                : "";
        String title = Translator.get(Keys.UpdateInstalledTitle, ver)
                .replaceAll("\\s{2,}", " ")
                .trim();
        String subtitle = Translator.get(Keys.UpdateInstalledSubtitle);
        String action = Translator.get(Keys.UpdateRestartAction);
        UpdateBanner.show(
                activity,
                true,
                title,
                subtitle,
                action,
                () -> RestartTrampolineActivity.restartHost(activity),
                null
        );
    }

    private static boolean showReleaseDialog(Activity activity, ReleaseInfo info) {
        Activity fg = resolveForegroundActivity(activity);
        if (fg == null || info == null) return false;

        Dialog existing = activeReleaseDialog != null ? activeReleaseDialog.get() : null;
        if (existing != null && existing.isShowing()) return true;

        Dialog dialog = UpdateReleaseDialog.show(
                fg,
                info.tag,
                info.changelog,
                info.apkSize,
                () -> {
                    activeReleaseDialog = null;
                    launchInstall(fg);
                },
                () -> {
                    activeReleaseDialog = null;
                    dismissedBannerTag = info.tag;
                });
        if (dialog == null) return false;
        activeReleaseDialog = new WeakReference<>(dialog);
        return true;
    }

    private static void updateState(State newState, ReleaseInfo info) {
        currentState = newState;
        MAIN.post(() -> {
            for (WeakReference<Listener> ref : LISTENERS) {
                Listener l = ref.get();
                if (l == null) {
                    LISTENERS.remove(ref);
                } else {
                    try {
                        l.onUpdateStateChanged(newState, info);
                    } catch (Throwable t) {
                        Logger.e(t);
                    }
                }
            }
        });
    }

    private static Activity resolveActivity(Context ctx) {
        return ctx instanceof Activity ? (Activity) ctx : Utils.getCurrentActivity();
    }

    private static Activity resolveForegroundActivity(Activity fallback) {
        Activity cur = Utils.getCurrentActivity();
        Activity chosen = (cur != null && !cur.isFinishing() && !cur.isDestroyed()) ? cur : fallback;
        if (chosen == null || chosen.isFinishing() || chosen.isDestroyed()) return null;
        return chosen;
    }

    private static Context resolveAppContext(Activity activity) {
        Context ctx = ApplicationLoaderHook.getApplicationContext();
        if (ctx != null) return ctx;
        return activity != null ? activity.getApplicationContext() : null;
    }

    private static void cleanUpdateDir(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            deleteQuietly(f);
        }
    }

    private static void pruneOtherFiles(File dir, File keep) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.equals(keep)) {
                deleteQuietly(f);
            }
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static String computeSha256(File file) {
        try (InputStream in = new FileInputStream(file)) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[16 * 1024];
            int read;
            while ((read = in.read(buf)) != -1) {
                md.update(buf, 0, read);
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String getCurrentVersionTag() {
        return BuildIdentity.getDisplayVersionTag();
    }
}
