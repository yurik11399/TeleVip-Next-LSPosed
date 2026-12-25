package com.magiii.televipnext.xposed;

import com.magiii.televipnext.base.BaseMethodHook;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicLong;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * Legacy Xposed backend (API 93). Isolated from Modern entry to preserve API 102 compliance.
 */
public final class LegacyXposedBackend implements XposedCompat.Backend {

    private static final String EXTRA_PARAM_KEY_PREFIX = "__televip_compat_param_";
    private static final AtomicLong NEXT_HOOK_ID = new AtomicLong(0L);

    @Override
    public void hookMethod(Method method, BaseMethodHook callback) {
        hookMember(method, callback);
    }

    @Override
    public void hookConstructor(Constructor<?> constructor, BaseMethodHook callback) {
        hookMember(constructor, callback);
    }

    @Override
    public Object newInstanceSpecial(Constructor<?> superCtor, Class<?> subClass, Object... args) throws Throwable {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Object instance = unsafeClass.getMethod("allocateInstance", Class.class).invoke(unsafe, subClass);
        if (instance == null) return null;
        superCtor.setAccessible(true);
        XposedBridge.invokeOriginalMethod(superCtor, instance, args != null ? args : new Object[0]);
        return instance;
    }

    private void hookMember(Member member, BaseMethodHook callback) {
        final String extraKey = EXTRA_PARAM_KEY_PREFIX + NEXT_HOOK_ID.incrementAndGet();
        XposedBridge.hookMethod(member, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam legacyParam) {
                BaseMethodHook.MethodHookParam compatParam = new BaseMethodHook.MethodHookParam(
                        legacyParam.method,
                        legacyParam.thisObject,
                        legacyParam.args
                );
                legacyParam.setObjectExtra(extraKey, compatParam);

                try {
                    callback.invokeBeforeOrThrow(compatParam);
                } catch (Throwable callbackError) {
                    XposedBridge.log(callbackError);
                    // Match LSPosed LegacyApiSupport: discard partial callback state
                    // and let the original method continue after a before-callback error.
                    compatParam.setResultInternal(null);
                    compatParam.setThrowableInternal(null);
                    compatParam.clearReturnEarly();
                }
                if (compatParam.isReturnEarly()) {
                    if (compatParam.hasThrowable()) {
                        legacyParam.setThrowable(compatParam.getThrowable());
                    } else {
                        legacyParam.setResult(compatParam.getResult());
                    }
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam legacyParam) {
                Object saved = legacyParam.getObjectExtra(extraKey);
                BaseMethodHook.MethodHookParam compatParam = saved instanceof BaseMethodHook.MethodHookParam
                        ? (BaseMethodHook.MethodHookParam) saved
                        : new BaseMethodHook.MethodHookParam(legacyParam.method, legacyParam.thisObject, legacyParam.args);

                if (legacyParam.hasThrowable()) {
                    compatParam.setThrowableInternal(legacyParam.getThrowable());
                } else {
                    compatParam.setResultInternal(legacyParam.getResult());
                }

                compatParam.clearReturnEarly();
                Object previousResult = compatParam.getResult();
                Throwable previousThrowable = compatParam.getThrowable();
                try {
                    callback.invokeAfterOrThrow(compatParam);
                } catch (Throwable callbackError) {
                    XposedBridge.log(callbackError);
                    // LSPosed restores the result/throwable that existed before
                    // the failing after-callback, ignoring its partial changes.
                    if (previousThrowable != null) {
                        compatParam.setThrowableInternal(previousThrowable);
                    } else {
                        compatParam.setResultInternal(previousResult);
                    }
                    compatParam.clearReturnEarly();
                }

                if (compatParam.isReturnEarly()) {
                    if (compatParam.hasThrowable()) {
                        legacyParam.setThrowable(compatParam.getThrowable());
                    } else {
                        legacyParam.setResult(compatParam.getResult());
                    }
                }
            }
        });
    }

    @Override
    public void log(int priority, String tag, String msg) {
        XposedBridge.log("[" + tag + "] " + msg);
    }

    @Override
    public void log(int priority, String tag, String msg, Throwable tr) {
        XposedBridge.log("[" + tag + "] " + msg);
        if (tr != null) {
            XposedBridge.log(tr);
        }
    }

    @Override
    public String getFrameworkSummary() {
        String tag = "";
        try {
            Field tagField = XposedBridge.class.getDeclaredField("TAG");
            tagField.setAccessible(true);
            Object v = tagField.get(null);
            if (v instanceof String) tag = (String) v;
        } catch (Throwable ignored) {}

        String loaderDesc = "";
        boolean hasLspatch = false;
        try {
            ClassLoader cl = XposedBridge.class.getClassLoader();
            if (cl != null) {
                loaderDesc = cl.toString();
                try {
                    cl.loadClass("org.lsposed.lspatch.loader.LSPApplication");
                    hasLspatch = true;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}

        int apiVer = 0;
        try {
            apiVer = XposedBridge.getXposedVersion();
        } catch (Throwable ignored) {}

        return XposedCompat.formatLegacyFrameworkSummary(tag, loaderDesc, hasLspatch, apiVer);
    }
}
