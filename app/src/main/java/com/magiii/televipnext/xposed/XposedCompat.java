package com.magiii.televipnext.xposed;

import android.util.Log;


import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Locale;

/**
 * Framework hooking &amp; logging dispatcher backed by the Modern libxposed API 101+ backend
 * or the embedded standalone LSPlant backend.
 */
public final class XposedCompat {

    public interface Backend {
        void hookMethod(Method method, BaseMethodHook callback);

        default void hookConstructor(Constructor<?> constructor, BaseMethodHook callback) {}

        default boolean deoptimize(Executable executable) {
            return false;
        }

        default boolean isEmbeddedMode() {
            return false;
        }

        default Object newInstanceSpecial(Constructor<?> superCtor, Class<?> subClass, Object... args)
                throws Throwable {
            return null;
        }

        void log(int priority, String tag, String msg);

        default void log(int priority, String tag, String msg, Throwable tr) {
            log(priority, tag, msg + (tr != null ? "\\n" + Log.getStackTraceString(tr) : ""));
        }

        default String getFrameworkSummary() {
            return "Unknown";
        }

        default String getFrameworkBadgeLabel() {
            return getFrameworkSummary();
        }
    }

    private static volatile Backend backend;

    private XposedCompat() {}

    public static void setBackend(Backend b) {
        if (b != null) {
            backend = b;
        }
    }

    public static Backend getBackend() {
        return backend;
    }

    /**
     * Returns a human-readable identifier for the active Xposed framework implementation
     * (e.g. {@code "Vector v1.0.0 (100) · API 102"} or {@code "LSPosed v1.10.2 (7182) · API 101"}).
     */
    public static String getFrameworkSummary() {
        Backend b = backend;
        if (b == null) return "Unknown";
        try {
            String summary = b.getFrameworkSummary();
            if (summary != null && !summary.trim().isEmpty()) {
                return summary.trim();
            }
        } catch (Throwable ignored) {}
        return b.getClass().getSimpleName();
    }

    /**
     * Returns a concise {@code "Name vVersion"} label for compact UI pills (e.g. Credits header),
     * omitting {@code versionCode}, {@code API}, and {@code ABI} details.
     */
    public static String getFrameworkBadgeLabel() {
        Backend b = backend;
        if (b == null) return "Unknown";
        try {
            String label = b.getFrameworkBadgeLabel();
            if (label != null && !label.trim().isEmpty()) {
                return label.trim();
            }
        } catch (Throwable ignored) {}
        return b.getClass().getSimpleName();
    }

    /** Formats a concise framework badge label ({@code "Name vVersion"}) for libxposed backends. */
    public static String formatModernFrameworkBadgeLabel(
            String frameworkName,
            String frameworkVersion,
            String implClassName) {
        return buildModernFrameworkNameAndVersion(frameworkName, frameworkVersion, implClassName);
    }

    /** Formats framework metadata reported by libxposed API 100/101/102 backends. */
    public static String formatModernFrameworkSummary(
            String frameworkName,
            String frameworkVersion,
            long versionCode,
            int apiVersion,
            String implClassName) {
        StringBuilder sb = new StringBuilder(
                buildModernFrameworkNameAndVersion(frameworkName, frameworkVersion, implClassName));
        if (versionCode > 0L) {
            sb.append(" (").append(versionCode).append(')');
        }
        if (apiVersion > 0) {
            sb.append(" · API ").append(apiVersion);
        }
        return sb.toString();
    }

    private static String buildModernFrameworkNameAndVersion(
            String frameworkName,
            String frameworkVersion,
            String implClassName) {
        String name = frameworkName != null ? frameworkName.trim() : "";
        if (name.isEmpty()) {
            name = inferFrameworkFromToken(implClassName);
        }
        if (name.isEmpty()) {
            name = "Modern Xposed";
        }
        StringBuilder sb = new StringBuilder(name);
        String ver = frameworkVersion != null ? frameworkVersion.trim() : "";
        if (!ver.isEmpty()) {
            sb.append(' ');
            if (!(ver.startsWith("v") || ver.startsWith("V"))) {
                sb.append('v');
            }
            sb.append(ver);
        }
        return sb.toString();
    }

    /** Formats framework metadata reported by the Legacy Xposed API. */
    public static String formatLegacyFrameworkSummary(
            String bridgeTag,
            String classLoaderDesc,
            boolean hasLspatchMarker,
            int xposedApiVersion) {
        String name;
        if (hasLspatchMarker) {
            name = "LSPatch";
        } else {
            name = inferFrameworkFromToken(bridgeTag);
            if (name.isEmpty()) name = inferFrameworkFromToken(classLoaderDesc);
            if (name.isEmpty() && bridgeTag != null) {
                String cleaned = bridgeTag.trim();
                if (cleaned.endsWith("-Bridge")) {
                    cleaned = cleaned.substring(0, cleaned.length() - "-Bridge".length()).trim();
                }
                if (!cleaned.isEmpty() && !"Xposed".equalsIgnoreCase(cleaned)) name = cleaned;
            }
            if (name.isEmpty()) name = "Xposed";
        }
        return xposedApiVersion > 0
                ? name + " (Legacy API " + xposedApiVersion + ")"
                : name + " (Legacy)";
    }

    private static String inferFrameworkFromToken(String token) {
        if (token == null || token.isEmpty()) return "";
        String lower = token.toLowerCase(Locale.US);
        if (lower.contains("vector")) return "Vector";
        if (lower.contains("lspatch")) return "LSPatch";
        if (lower.contains("npatch")) return "NPatch";
        if (lower.contains("relsposed")) return "ReLSPosed";
        if (lower.contains("jingmatrix")) return "LSPosed (JingMatrix)";
        if (lower.contains("lsposed")) return "LSPosed";
        return "";
    }

    public static void hookMethod(Method method, BaseMethodHook callback) {
        Backend b = backend;
        if (b == null || method == null || callback == null) return;
        b.hookMethod(method, callback);
    }

    public static void hookConstructor(Constructor<?> constructor, BaseMethodHook callback) {
        Backend b = backend;
        if (b == null || constructor == null || callback == null) return;
        b.hookConstructor(constructor, callback);
    }

    public static boolean deoptimize(Executable executable) {
        Backend b = backend;
        if (b == null || executable == null) return false;
        return b.deoptimize(executable);
    }

    public static boolean isEmbeddedMode() {
        Backend b = backend;
        return b != null && b.isEmbeddedMode();
    }

    public static Object newInstanceSpecial(Constructor<?> superCtor, Class<?> subClass, Object... args)
            throws Throwable {
        Backend b = backend;
        if (b == null || superCtor == null || subClass == null) return null;
        return b.newInstanceSpecial(superCtor, subClass, args != null ? args : new Object[0]);
    }

    public static void hookAllMethods(Class<?> hookClass, String methodName, BaseMethodHook callback) {
        Backend b = backend;
        if (b == null || hookClass == null || methodName == null || callback == null) return;
        for (Method method : ReflectHelper.getDeclaredMethodsSafe(hookClass)) {
            if (method.getName().equals(methodName) && !Modifier.isAbstract(method.getModifiers())) {
                b.hookMethod(method, callback);
            }
        }
    }

    public static void findAndHookMethod(Class<?> clazz, String methodName, Object... parameterTypesAndCallback) {
        if (clazz == null || methodName == null || parameterTypesAndCallback == null || parameterTypesAndCallback.length == 0) {
            throw new IllegalArgumentException("Invalid arguments for findAndHookMethod");
        }
        Object last = parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
        if (!(last instanceof BaseMethodHook)) {
            throw new IllegalArgumentException("Last argument must be a BaseMethodHook");
        }
        BaseMethodHook callback = (BaseMethodHook) last;
        Object[] paramTypes = Arrays.copyOf(parameterTypesAndCallback, parameterTypesAndCallback.length - 1);
        Method method = ReflectHelper.findMethodExactIfExists(clazz, methodName, paramTypes);
        if (method == null) {
            throw new NoSuchMethodError(clazz.getName() + "#" + methodName);
        }
        hookMethod(method, callback);
    }

    public static void log(int priority, String tag, String msg) {
        Backend b = backend;
        if (b != null) {
            b.log(priority, tag, msg);
        } else {
            Log.println(priority, tag, msg);
        }
    }
}
