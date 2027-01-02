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
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Build;
import android.os.SystemClock;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.magiii.televipnext.BuildConfig;
import com.magiii.televipnext.core.config.ConfigPreferences;
import com.magiii.televipnext.core.utils.HostApplicationContext;
import com.magiii.televipnext.core.i18n.Keys;
import com.magiii.televipnext.core.i18n.Translator;
import com.magiii.televipnext.core.logging.Logger;
import com.magiii.televipnext.core.net.CoreHttpClient;
import com.magiii.televipnext.design.custom.DesignConfig;
import com.magiii.televipnext.updater.ui.UpdateBanner;
import com.magiii.televipnext.updater.ui.UpdateReleaseDialog;
import com.magiii.televipnext.ui.RestartTrampolineActivity;
import com.magiii.televipnext.ui.UpdateInstallerActivity;
import com.magiii.televipnext.settings.NativeFeatureNavigator;
import com.magiii.televipnext.core.utils.Utils;
import com.magiii.televipnext.telegram.virtuals.actionbar.Theme;
import com.magiii.televipnext.xposed.XposedCompat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import com.magiii.televipnext.core.utils.ModuleStorage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import com.magiii.televipnext.core.utils.MainThread;
import com.magiii.televipnext.core.utils.AndroidHelpers;
/**
 * Handles rate-limit-safe GitHub Release checking, silent background APK pre-downloading,
 * SHA-256 & package verification, and 1-tap Liquid Glass notification banners.
 */
public final class UpdateManager {

    public static final String EMBEDDED_ASSETS_CHANNEL_URL = "https://t.me/televipnext_assets";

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
    static final String PREF_DISMISSED_TAG = "UpdateDismissedTag";

    private static final long RESUME_DEBOUNCE_MS = 20_000L;
    private static final long TELEVIPNEXT_OPEN_DEBOUNCE_MS = 15_000L;
    private static final long MIN_APK_BYTES = 100L * 1024L;
    private static final ExecutorService EXECUTOR = ModuleStorage.ioPool();
    private static final CopyOnWriteArrayList<WeakReference<Listener>> LISTENERS = new CopyOnWriteArrayList<>();

    private static final OkHttpClient API_CLIENT = CoreHttpClient.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build();

    private static final OkHttpClient HEAD_CLIENT = API_CLIENT.newBuilder()
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(false)
            .build();

    private static final OkHttpClient DOWNLOAD_CLIENT = API_CLIENT.newBuilder()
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
    private static WeakReference<Dialog> activeCreditsDialog = null;
    private static volatile long lastAutoCheckMs = 0L;
    private static final AtomicBoolean CHECK_RUNNING = new AtomicBoolean(false);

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

    static boolean isEmbeddedMode() {
        return XposedCompat.isEmbeddedMode();
    }

    static boolean isRestartDetectionDisabled() {
        return isRestartDetectionDisabled(isEmbeddedMode(), Utils.modulePath);
    }

    static boolean isRestartDetectionDisabled(boolean embeddedMode, String modulePath) {
        return embeddedMode || ModuleSnapshot.isHostPrivateCachedModulePath(modulePath);
    }

    private static void ensureBaselineCaptured(Context context) {
        if (isRestartDetectionDisabled()) return;
        if (startupBaseline != null || context == null) return;
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        EXECUTOR.execute(() -> {
            if (startupBaseline != null) return;
            synchronized (UpdateManager.class) {
                if (startupBaseline != null) return;
                startupBaseline = ModuleSnapshot.capture(appCtx, MODULE_PACKAGE, Utils.modulePath);
            }
        });
    }

    private static void ensureReceiversRegistered(Context appCtx) {
        if (isRestartDetectionDisabled()) return;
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
                        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
                        checkPendingRestartAsync(appCtx, restartNeeded -> {
                            if (restartNeeded) {
                                Activity cur = resolveForegroundActivity(null);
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

    private enum DownloadResult {
        SUCCESS,
        NETWORK_ERROR,
        VERIFICATION_FAILED
    }

    private static void onModuleUpdatedBroadcast(Context ctx, Intent intent) {
        if (isRestartDetectionDisabled()) return;
        if (ctx == null || intent == null || !ACTION_MODULE_UPDATED.equals(intent.getAction())) {
            return;
        }
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        final String rawSourceDir = intent.getStringExtra(EXTRA_MODULE_SOURCE_DIR);
        if (!ModuleSnapshot.isDataAppApkPath(rawSourceDir)) return;

        EXECUTOR.execute(() -> {
            try {
                ensureBaselineCaptured(appCtx);
                File newApkFile = new File(rawSourceDir).getCanonicalFile();
                String newSourceDir = newApkFile.getPath();
                if (!ModuleSnapshot.isDataAppApkPath(newSourceDir) || !newApkFile.isFile()) return;

                PackageManager pm = appCtx.getPackageManager();
                PackageInfo archiveInfo = pm.getPackageArchiveInfo(newSourceDir, 0);
                boolean archiveValid = archiveInfo != null && MODULE_PACKAGE.equals(archiveInfo.packageName);
                if (!archiveValid) return;
                if (!archiveMatchesLoadedSigningCerts(pm, newSourceDir, startupBaseline)) {
                    Logger.w("UpdateManager: ignoring module broadcast with mismatched signing certificate");
                    return;
                }

                long archiveVersionCode = archiveInfo.getLongVersionCode();
                String archiveVersionName = archiveInfo.versionName;

                if (!ModuleSnapshot.isVerifiedBroadcastReplacement(
                        startupBaseline,
                        newSourceDir,
                        0L,
                        archiveVersionCode,
                        archiveVersionName,
                        newApkFile.length(),
                        newApkFile.lastModified(),
                        true)) {
                    return;
                }

                String label = formatDetectedVersionLabel(archiveVersionName);
                markModuleInstalledNeedsRestart(appCtx, label, "broadcast", true);
            } catch (Throwable t) {
                Logger.e(t);
            }
        });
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

    static boolean isBannerDismissedForTag(String releaseTag, String dismissedTag) {
        return releaseTag != null && !releaseTag.isEmpty() && releaseTag.equals(dismissedTag);
    }

    private static String getDismissedBannerTag() {
        String cached = dismissedBannerTag;
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        if (ConfigPreferences.isInitialized()) {
            String persisted = ConfigPreferences.getString(PREF_DISMISSED_TAG);
            if (persisted != null && !persisted.isEmpty()) {
                dismissedBannerTag = persisted;
                return persisted;
            }
        }
        return null;
    }

    static boolean isBannerDismissed(String releaseTag) {
        return isBannerDismissedForTag(releaseTag, getDismissedBannerTag());
    }

    static void markBannerDismissed(String tag) {
        String normalized = (tag != null && !tag.isEmpty()) ? tag : null;
        dismissedBannerTag = normalized;
        if (ConfigPreferences.isInitialized()) {
            if (normalized != null) {
                ConfigPreferences.putString(PREF_DISMISSED_TAG, normalized);
            } else {
                ConfigPreferences.remove(PREF_DISMISSED_TAG);
            }
        }
    }

    static void clearDismissedBannerTag() {
        dismissedBannerTag = null;
        if (ConfigPreferences.isInitialized()) {
            ConfigPreferences.remove(PREF_DISMISSED_TAG);
        }
    }

    static void resetDismissedBannerCacheForTests() {
        dismissedBannerTag = null;
    }

    public static void onTelegramResumed(Activity activity) {
        if (activity == null) return;
        init(activity);
        if (currentState == State.INSTALLED_NEEDS_RESTART) {
            showRestartBanner(activity);
            return;
        }
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        checkPendingRestartAsync(activity, restartNeeded -> {
            Activity live = resolveForegroundActivity(actRef.get());
            if (live == null) return;
            if (restartNeeded) {
                showRestartBanner(live);
                return;
            }
            if (currentState == State.READY_TO_INSTALL && latestRelease != null) {
                if (!isBannerDismissed(latestRelease.tag)) {
                    showReadyBanner(live, latestRelease);
                }
            }
            if (!isAutoCheckEnabled()) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastAutoCheckMs >= RESUME_DEBOUNCE_MS) {
                lastAutoCheckMs = now;
                checkAndPreDownload(live, false);
            }
        });
    }

    public static void onTeleVipNextOpened(Activity activity) {
        if (activity == null) return;
        init(activity);
        if (currentState == State.INSTALLED_NEEDS_RESTART) {
            showRestartBanner(activity);
            UpdateBanner.bringToFrontIfShown(activity);
            return;
        }
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        checkPendingRestartAsync(activity, restartNeeded -> {
            Activity live = resolveForegroundActivity(actRef.get());
            if (live == null) return;
            if (restartNeeded) {
                showRestartBanner(live);
                UpdateBanner.bringToFrontIfShown(live);
                return;
            }
            if (currentState == State.READY_TO_INSTALL && latestRelease != null) {
                if (!isBannerDismissed(latestRelease.tag)) {
                    showReadyBanner(live, latestRelease);
                    UpdateBanner.bringToFrontIfShown(live);
                }
            }
            if (!isAutoCheckEnabled()) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastAutoCheckMs >= TELEVIPNEXT_OPEN_DEBOUNCE_MS) {
                lastAutoCheckMs = now;
                checkAndPreDownload(live, false);
            }
        });
    }

    public static void onCheckRowClicked(Context context) {
        Activity act = AndroidHelpers.resolveActivityOrCurrent(context);
        if (act == null) return;

        if (currentState == State.INSTALLED_NEEDS_RESTART) {
            RestartTrampolineActivity.restartHost(act);
            return;
        }
        final WeakReference<Activity> actRef = new WeakReference<>(act);
        checkPendingRestartAsync(act, restartNeeded -> {
            Activity live = resolveForegroundActivity(actRef.get());
            if (live == null) return;
            if (restartNeeded || currentState == State.INSTALLED_NEEDS_RESTART) {
                RestartTrampolineActivity.restartHost(live);
                return;
            }
            if (currentState == State.READY_TO_INSTALL && latestRelease != null) {
                showReleaseDialog(live, latestRelease);
                return;
            }
            checkManually(live);
        });
    }

    public static void checkManually(Activity activity) {
        if (activity == null) return;
        if (currentState == State.INSTALLED_NEEDS_RESTART) {
            showRestartBanner(activity);
            RestartTrampolineActivity.restartHost(activity);
            return;
        }
        if (CHECK_RUNNING.get()) {
            String msg = currentState == State.DOWNLOADING
                    ? Translator.get(Keys.UpdateDownloading)
                    : Translator.get(Keys.UpdateChecking);
            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show();
            return;
        }
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        checkPendingRestartAsync(activity, restartNeeded -> {
            Activity live = resolveForegroundActivity(actRef.get());
            if (live == null) return;
            if (restartNeeded || currentState == State.INSTALLED_NEEDS_RESTART) {
                showRestartBanner(live);
                RestartTrampolineActivity.restartHost(live);
                return;
            }
            if (CHECK_RUNNING.get()) {
                String msg = currentState == State.DOWNLOADING
                        ? Translator.get(Keys.UpdateDownloading)
                        : Translator.get(Keys.UpdateChecking);
                Toast.makeText(live, msg, Toast.LENGTH_SHORT).show();
                return;
            }
            lastAutoCheckMs = SystemClock.elapsedRealtime();
            checkAndPreDownload(live, true);
        });
    }

    public static void launchInstall(Activity activity) {
        if (activity == null || latestRelease == null) return;
        if (isEmbeddedMode()) {
            openEmbeddedAssetsChannel(activity);
            return;
        }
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
                            Translator.get(Keys.UpdatePrepareFailed))
                    .putExtra(UpdateInstallerActivity.EXTRA_MSG_RESTRICTED_HINT,
                            Translator.get(Keys.UpdateRestrictedSettingsHint))
                    .putExtra(UpdateInstallerActivity.EXTRA_UI_STYLE, DesignConfig.getCurrentMaterial().id)
                    .putExtra(UpdateInstallerActivity.EXTRA_LIGHT_THEME, Theme.isLight());

            if (!TextUtils.isEmpty(info.apkSha256)) {
                intent.putExtra(UpdateInstallerActivity.EXTRA_SHA256, info.apkSha256);
            }

            if (readyApkAuthority != null && readyApkFile != null && readyApkFile.isFile()) {
                try {
                    Uri contentUri = FileProvider.getUriForFile(activity, readyApkAuthority, readyApkFile);
                    intent.setDataAndType(contentUri, "application/vnd.android.package-archive");
                    intent.setClipData(ClipData.newRawUri("televipnext_update", contentUri));
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } catch (Throwable t) {
                    Logger.e(t);
                }
            }

            activity.startActivity(intent);
        } catch (Throwable t) {
            Logger.e(t);
            if (launchDirectHostApkInstall(activity, readyApkAuthority, readyApkFile)) {
                return;
            }
            if (latestRelease == null || !NativeFeatureNavigator.openUrl(activity, latestRelease.htmlUrl)) {
                Toast.makeText(activity, Translator.get(Keys.UpdateCheckFailed), Toast.LENGTH_SHORT).show();
            }
        }
    }

    private static boolean launchDirectHostApkInstall(
            Activity activity, String authority, File apkFile) {
        if (activity == null || TextUtils.isEmpty(authority) || apkFile == null || !apkFile.isFile()) {
            return false;
        }
        try {
            Uri uri = FileProvider.getUriForFile(activity, authority, apkFile);
            Intent install = new Intent(Intent.ACTION_VIEW);
            install.setDataAndType(uri, "application/vnd.android.package-archive");
            install.setClipData(ClipData.newRawUri("televipnext_update", uri));
            install.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(install);
            return true;
        } catch (Throwable t) {
            Logger.e(t);
            return false;
        }
    }

    public static void setActiveCreditsDialog(Dialog dialog) {
        activeCreditsDialog = dialog != null ? new WeakReference<>(dialog) : null;
    }

    private static void openEmbeddedAssetsChannel(Activity activity) {
        Dialog credits = activeCreditsDialog != null ? activeCreditsDialog.get() : null;
        if (credits != null && credits.isShowing()) {
            try {
                credits.dismiss();
            } catch (Throwable ignored) {}
        }
        activeCreditsDialog = null;
        NativeFeatureNavigator.openUrl(activity, EMBEDDED_ASSETS_CHANNEL_URL);
    }

    private static boolean isAutoCheckEnabled() {
        return isAutoCheckEnabled(
                ConfigPreferences.contains(Keys.AutoUpdateCheck),
                ConfigPreferences.getBoolean(Keys.AutoUpdateCheck));
    }

    static boolean isAutoCheckEnabled(boolean hasPreference, boolean preferenceValue) {
        return !hasPreference || preferenceValue;
    }

    private static void checkAndPreDownload(Activity activity, boolean manual) {
        Context appCtx = resolveAppContext(activity);
        if (appCtx == null) return;
        if (!CHECK_RUNNING.compareAndSet(false, true)) return;
        final WeakReference<Activity> actRef = new WeakReference<>(activity);
        if (currentState != State.READY_TO_INSTALL) {
            updateState(State.CHECKING, latestRelease);
        }

        EXECUTOR.execute(() -> {
            try {
                if (checkPendingRestart(appCtx)) {
                    MainThread.post(() -> {
                        Activity fg = resolveForegroundActivity(actRef.get());
                        if (fg != null) showRestartBanner(fg);
                    });
                    return;
                }
                ReleaseInfo release = fetchLatestRelease();
                if (release == null) {
                    if (currentState != State.READY_TO_INSTALL) {
                        updateState(State.ERROR, latestRelease);
                    }
                    if (manual) {
                        MainThread.post(() -> {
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
                    clearDismissedBannerTag();
                    updateState(State.UP_TO_DATE, release);
                    if (manual) {
                        MainThread.post(() -> {
                            Activity act = resolveForegroundActivity(actRef.get());
                            if (act != null) {
                                Toast.makeText(act, Translator.get(Keys.UpdateUpToDate), Toast.LENGTH_SHORT).show();
                            }
                        });
                    }
                    return;
                }

                if (TextUtils.isEmpty(release.apkUrl)) {
                    readyApkFile = null;
                    readyApkAuthority = null;
                    if (isEmbeddedMode() && !TextUtils.isEmpty(release.htmlUrl)) {
                        updateState(State.READY_TO_INSTALL, release);
                    } else {
                        updateState(State.IDLE, null);
                    }
                } else if (!UpdateVersion.isAllowedDownloadUrl(release.apkUrl)) {
                    readyApkFile = null;
                    readyApkAuthority = null;
                    Logger.w("UpdateManager: blocked non-allowlisted release URL");
                    updateState(State.IDLE, null);
                    return;
                }

                if (TextUtils.isEmpty(release.apkUrl)) {
                    final boolean pendingRestart = checkPendingRestart(appCtx);
                    MainThread.post(() -> {
                        Activity fg = resolveForegroundActivity(actRef.get());
                        if (fg == null) return;
                        if (pendingRestart) {
                            showRestartBanner(fg);
                            return;
                        }
                        if (manual) {
                            clearDismissedBannerTag();
                            if (!showReleaseDialog(fg, release)) {
                                showReadyBanner(fg, release);
                            }
                        } else if (!isBannerDismissed(release.tag)) {
                            showReadyBanner(fg, release);
                        }
                    });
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
                    if (cachedProviderAuthority != null) {
                        updateState(State.DOWNLOADING, release);
                        DownloadResult dlRes = downloadApk(release, targetApk, updateDir, appCtx);
                        if (dlRes == DownloadResult.VERIFICATION_FAILED) {
                            readyApkFile = null;
                            readyApkAuthority = null;
                            Logger.w("UpdateManager: downloaded APK failed verification");
                            updateState(State.IDLE, null);
                            return;
                        } else if (dlRes == DownloadResult.NETWORK_ERROR) {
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

                final boolean pendingRestart = checkPendingRestart(appCtx);
                MainThread.post(() -> {
                    Activity fg = resolveForegroundActivity(actRef.get());
                    if (fg == null) return;
                    if (pendingRestart) {
                        showRestartBanner(fg);
                        return;
                    }
                    if (manual) {
                        clearDismissedBannerTag();
                        if (!showReleaseDialog(fg, release)) {
                            showReadyBanner(fg, release);
                        }
                    } else if (!isBannerDismissed(release.tag)) {
                        showReadyBanner(fg, release);
                    }
                });
            } catch (Throwable t) {
                Logger.e(t);
                if (currentState != State.READY_TO_INSTALL) {
                    updateState(State.ERROR, latestRelease);
                }
                if (manual) {
                    MainThread.post(() -> {
                        Activity fg = resolveForegroundActivity(actRef.get());
                        if (fg != null) {
                            Toast.makeText(fg, Translator.get(Keys.UpdateCheckFailed), Toast.LENGTH_SHORT).show();
                        }
                    });
                }
            } finally {
                CHECK_RUNNING.set(false);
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
            if (code == 200) {
                if (resp.body() == null) return null;
                String raw = resp.body().string();
                ReleaseInfo parsed = parseReleaseJson(raw);
                if (parsed != null) {
                    saveReleaseCache(resp.header("ETag"), raw);
                }
                return parsed;
            }
            if (code == 403 || code == 429) {
                return fetchLatestViaHeadRedirect();
            }
            return null;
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

    /**
     * Returns the latest in-memory {@link ReleaseInfo} or falls back to the last cached GitHub
     * Release JSON stored in preferences so the Updates panel can show release notes offline (FR-046).
     */
    public static ReleaseInfo getCachedOrLatestRelease() {
        ReleaseInfo mem = latestRelease;
        if (mem != null && !TextUtils.isEmpty(mem.changelog)) {
            return mem;
        }
        try {
            if (ConfigPreferences.isInitialized()) {
                String cached = ConfigPreferences.getString(PREF_CACHED_JSON);
                ReleaseInfo parsed = parseReleaseJson(cached);
                if (parsed != null) return parsed;
            }
        } catch (Throwable ignored) {
        }
        return mem;
    }

    static ReleaseInfo parseReleaseJson(String raw) {
        return parseReleaseJson(raw, isEmbeddedMode());
    }

    static ReleaseInfo parseReleaseJson(String raw, boolean embeddedMode) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            JsonElement root = JsonParser.parseString(raw);
            if (!root.isJsonObject()) return null;
            JsonObject obj = root.getAsJsonObject();
            if (optBoolean(obj, "draft") || optBoolean(obj, "prerelease")) {
                return null;
            }
            String tag = optString(obj, "tag_name").trim();
            if (tag.isEmpty()) return null;
            String version = UpdateVersion.normalize(tag);
            String changelog = optString(obj, "body").trim();
            String htmlUrl = optString(obj, "html_url");

            String apkUrl = null;
            String apkName = null;
            long apkSize = 0L;
            String apkSha256 = null;

            if (embeddedMode) {
                // Patched embedded APKs are distributed exclusively on @televipnext_assets, never GitHub Releases.
                return new ReleaseInfo(tag, version, changelog, null, null, 0L, null, EMBEDDED_ASSETS_CHANNEL_URL);
            }

            JsonElement assetsEl = obj.get("assets");
            if (assetsEl != null && assetsEl.isJsonArray()) {
                JsonArray assets = assetsEl.getAsJsonArray();
                for (int i = 0; i < assets.size(); i++) {
                    JsonElement itemEl = assets.get(i);
                    if (itemEl == null || !itemEl.isJsonObject()) continue;
                    JsonObject asset = itemEl.getAsJsonObject();
                    String name = optString(asset, "name");
                    if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                    String url = optString(asset, "browser_download_url");
                    if (!UpdateVersion.isAllowedDownloadUrl(url)) continue;

                    boolean preferred = name.contains("TeleVip-Next");
                    if (apkUrl == null || preferred) {
                        apkUrl = url;
                        apkName = name;
                        apkSize = optLong(asset, "size");
                        apkSha256 = extractSha256Digest(optString(asset, "digest"));
                        if (preferred) break;
                    }
                }
            }

            if (apkUrl == null) {
                return null;
            }
            return new ReleaseInfo(tag, version, changelog, apkUrl, apkName, apkSize, apkSha256, htmlUrl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean optBoolean(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el != null && el.isJsonPrimitive() && el.getAsBoolean();
    }

    private static String optString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : "";
    }

    private static long optLong(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        try {
            return (el != null && el.isJsonPrimitive()) ? el.getAsLong() : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    static String extractSha256Digest(String digest) {
        if (digest == null || digest.isEmpty()) return null;
        String d = digest.trim();
        if (d.toLowerCase(Locale.ROOT).startsWith("sha256:")) {
            d = d.substring("sha256:".length()).trim();
        }
        return d.isEmpty() ? null : d;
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
            int hashIdx = tag.indexOf('#');
            if (hashIdx >= 0) tag = tag.substring(0, hashIdx);
            tag = tag.trim();
            if (tag.isEmpty() || tag.contains("/") || tag.contains("..")) return null;

            ReleaseInfo cached = parseReleaseJson(ConfigPreferences.getString(PREF_CACHED_JSON));
            if (cached != null && tag.equals(cached.tag)) {
                return cached;
            }

            String version = UpdateVersion.normalize(tag);
            if (isEmbeddedMode()) {
                return new ReleaseInfo(tag, version, "", null, null, 0L, null, EMBEDDED_ASSETS_CHANNEL_URL);
            }
            String apkName = "TeleVip-Next-" + tag + ".apk";
            String apkUrl = UpdateVersion.ALLOWED_DOWNLOAD_PREFIX + tag + "/" + apkName;
            if (!UpdateVersion.isAllowedDownloadUrl(apkUrl)) return null;
            return new ReleaseInfo(tag, version, "", apkUrl, apkName, 0L, null, location);
        } catch (Throwable t) {
            Logger.e(t);
            return null;
        }
    }

    private static DownloadResult downloadApk(ReleaseInfo release, File targetApk, File updateDir, Context appCtx) {
        if (release == null || !UpdateVersion.isAllowedDownloadUrl(release.apkUrl)) {
            return DownloadResult.VERIFICATION_FAILED;
        }
        // Keep the .apk suffix on the staging file so PackageManager.getPackageArchiveInfo() works on Android 11+.
        File staging = new File(updateDir, ".tmp-" + targetApk.getName());
        deleteQuietly(staging);
        Request req = new Request.Builder()
                .url(release.apkUrl)
                .header("User-Agent", "TeleVip-Next/" + BuildConfig.VERSION_NAME)
                .build();
        try (Response resp = DOWNLOAD_CLIENT.newCall(req).execute()) {
            if (!resp.isSuccessful()) return DownloadResult.NETWORK_ERROR;
            ResponseBody body = resp.body();
            if (body == null) return DownloadResult.NETWORK_ERROR;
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
                return DownloadResult.VERIFICATION_FAILED;
            }
            if (targetApk.exists() && !targetApk.delete()) {
                deleteQuietly(staging);
                return DownloadResult.NETWORK_ERROR;
            }
            return staging.renameTo(targetApk) ? DownloadResult.SUCCESS : DownloadResult.NETWORK_ERROR;
        } catch (Throwable t) {
            Logger.e(t);
            deleteQuietly(staging);
            return DownloadResult.NETWORK_ERROR;
        }
    }

    private static boolean verifyDownloadedApk(File file, long expectedSize, String expectedSha256, Context ctx) {
        if (file == null || !file.isFile() || file.length() < MIN_APK_BYTES) {
            return false;
        }
        if (expectedSize > 0 && file.length() != expectedSize) {
            return false;
        }
        if (expectedSha256 != null && !expectedSha256.trim().isEmpty()) {
            String trimmedSha = expectedSha256.trim();
            if (trimmedSha.length() != 64) {
                return false;
            }
            String actual = computeSha256(file);
            if (actual == null || !trimmedSha.equalsIgnoreCase(actual)) {
                return false;
            }
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo archiveInfo = pm.getPackageArchiveInfo(file.getAbsolutePath(), 0);
            if (archiveInfo == null || !MODULE_PACKAGE.equals(archiveInfo.packageName)) {
                return false;
            }
            if (TextUtils.isEmpty(archiveInfo.versionName)
                    || !UpdateVersion.isNewer(archiveInfo.versionName, BuildConfig.VERSION_NAME)) {
                return false;
            }
            ensureBaselineCaptured(ctx);
            return archiveMatchesLoadedSigningCerts(pm, file.getAbsolutePath(), startupBaseline);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean archiveMatchesLoadedSigningCerts(
            PackageManager pm, String candidateApkPath, ModuleSnapshot baseline) {
        if (pm == null || TextUtils.isEmpty(candidateApkPath)) return false;
        try {
            Set<String> baselineDigests = resolveBaselineCertDigests(pm, baseline);
            if (baselineDigests.isEmpty()) {
                return true;
            }
            PackageInfo candidateInfo = pm.getPackageArchiveInfo(
                    candidateApkPath, PackageManager.GET_SIGNING_CERTIFICATES);
            Set<String> candidateDigests = extractCertDigests(candidateInfo);
            return !candidateDigests.isEmpty() && baselineDigests.equals(candidateDigests);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Set<String> resolveBaselineCertDigests(PackageManager pm, ModuleSnapshot baseline) {
        if (baseline != null) {
            if (ModuleSnapshot.isDataAppApkPath(baseline.pmSourceDir)) {
                Set<String> s = extractCertDigests(pm.getPackageArchiveInfo(
                        baseline.pmSourceDir, PackageManager.GET_SIGNING_CERTIFICATES));
                if (!s.isEmpty()) return s;
            }
            if (ModuleSnapshot.isDataAppApkPath(baseline.modulePath)) {
                Set<String> s = extractCertDigests(pm.getPackageArchiveInfo(
                        baseline.modulePath, PackageManager.GET_SIGNING_CERTIFICATES));
                if (!s.isEmpty()) return s;
            }
        }
        try {
            PackageInfo installed = pm.getPackageInfo(MODULE_PACKAGE, PackageManager.GET_SIGNING_CERTIFICATES);
            return extractCertDigests(installed);
        } catch (Throwable ignored) {
            return new HashSet<>();
        }
    }

    private static Set<String> extractCertDigests(PackageInfo info) {
        Set<String> out = new HashSet<>();
        if (info == null) return out;
        SigningInfo si = info.signingInfo;
        if (si == null) return out;
        Signature[] signers = si.hasMultipleSigners()
                ? si.getApkContentsSigners()
                : si.getSigningCertificateHistory();
        if (signers == null) return out;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Signature sig : signers) {
                if (sig == null) continue;
                byte[] digest = md.digest(sig.toByteArray());
                md.reset();
                StringBuilder sb = new StringBuilder(digest.length * 2);
                for (byte b : digest) {
                    sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
                }
                out.add(sb.toString());
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static synchronized void ensureProviderResolved(Context appCtx) {
        if (providerProbed || appCtx == null) return;
        try {
            PackageInfo pi = appCtx.getPackageManager().getPackageInfo(
                    appCtx.getPackageName(), PackageManager.GET_PROVIDERS);
            if (pi == null || pi.providers == null) {
                providerProbed = true;
                return;
            }

            List<File> candidateRoots = new ArrayList<>();
            if (appCtx.getCacheDir() != null) candidateRoots.add(appCtx.getCacheDir());
            if (appCtx.getFilesDir() != null) candidateRoots.add(appCtx.getFilesDir());
            if (appCtx.getExternalCacheDir() != null) candidateRoots.add(appCtx.getExternalCacheDir());
            if (appCtx.getExternalFilesDir(null) != null) candidateRoots.add(appCtx.getExternalFilesDir(null));

            for (ProviderInfo provider : pi.providers) {
                if (provider == null || !provider.enabled || !provider.grantUriPermissions
                        || TextUtils.isEmpty(provider.authority)) {
                    continue;
                }
                for (File root : candidateRoots) {
                    File updateDir = new File(root, "televipnext_updates");
                    File probe = new File(updateDir, ".probe.apk");
                    try {
                        Uri uri = FileProvider.getUriForFile(appCtx, provider.authority, probe);
                        if (uri != null) {
                            cachedProviderAuthority = provider.authority;
                            cachedUpdateDir = updateDir;
                            providerProbed = true;
                            return;
                        }
                    } catch (Throwable ignored) {}
                }
            }
            providerProbed = true;
        } catch (Throwable t) {
            Logger.e(t);
        }
    }

    private static File resolveUpdateDir(Context appCtx) {
        if (cachedUpdateDir != null) return cachedUpdateDir;
        File cache = appCtx.getCacheDir();
        return new File(cache != null ? cache : appCtx.getFilesDir(), "televipnext_updates");
    }

    private static void checkPendingRestartAsync(Context context, java.util.function.Consumer<Boolean> callback) {
        if (currentState == State.INSTALLED_NEEDS_RESTART) {
            if (callback != null) callback.accept(true);
            return;
        }
        final Context appCtx = context != null && context.getApplicationContext() != null
                ? context.getApplicationContext()
                : context;
        EXECUTOR.execute(() -> {
            boolean result = checkPendingRestart(appCtx);
            if (callback != null) {
                MainThread.post(() -> callback.accept(result));
            }
        });
    }

    private static boolean checkPendingRestart(Context context) {
        if (isRestartDetectionDisabled()) return false;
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
        Logger.l("UpdateManager: detected module replacement (" + reason + ") label=" + installedNewVersionLabel);
        com.magiii.televipnext.core.logging.DiagnosticLogBuffer.recordBreadcrumbDefault(
                "Updater", "Module replaced (" + reason + ") -> " + installedNewVersionLabel);
        if (appCtx != null) {
            cleanUpdateDir(resolveUpdateDir(appCtx));
        }
        readyApkFile = null;
        readyApkAuthority = null;
        clearDismissedBannerTag();
        updateState(State.INSTALLED_NEEDS_RESTART, latestRelease);
        if (showBannerNow) {
            MainThread.post(() -> {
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
        String action = isEmbeddedMode()
                ? Translator.get(Keys.UpdateOpenAssetsChannelAction)
                : Translator.get(Keys.UpdateInstallAction);
        UpdateBanner.show(
                activity,
                false,
                title,
                subtitle,
                action,
                () -> showReleaseDialog(activity, info),
                () -> markBannerDismissed(info.tag)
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

        String positiveLabel = isEmbeddedMode()
                ? Translator.get(Keys.UpdateOpenAssetsChannelAction)
                : null;
        Dialog dialog = UpdateReleaseDialog.show(
                fg,
                info.tag,
                info.changelog,
                info.apkSize,
                positiveLabel,
                () -> {
                    activeReleaseDialog = null;
                    launchInstall(fg);
                },
                () -> {
                    activeReleaseDialog = null;
                    markBannerDismissed(info.tag);
                });
        if (dialog == null) return false;
        activeReleaseDialog = new WeakReference<>(dialog);
        return true;
    }

    private static void updateState(State newState, ReleaseInfo info) {
        currentState = newState;
        MainThread.post(() -> {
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

    private static Activity resolveForegroundActivity(Activity fallback) {
        Activity cur = Utils.getCurrentActivity();
        Activity chosen = (cur != null && !cur.isFinishing() && !cur.isDestroyed()) ? cur : fallback;
        if (chosen == null || chosen.isFinishing() || chosen.isDestroyed()) return null;
        return chosen;
    }

    private static Context resolveAppContext(Activity activity) {
        Context ctx = HostApplicationContext.getApplicationContext();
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

    static void pruneOtherFiles(File dir, File keep) {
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

    static String computeSha256(File file) {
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
