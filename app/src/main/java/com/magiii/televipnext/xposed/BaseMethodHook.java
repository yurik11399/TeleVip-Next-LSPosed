package com.magiii.televipnext.xposed;

import com.magiii.televipnext.core.logging.Logger;

import java.lang.reflect.Member;
import java.util.HashMap;
import java.util.Map;

/**
 * Framework-agnostic method hook callback for Modern Xposed (libxposed).
 */
public abstract class BaseMethodHook {

    private static final Object[] EMPTY_ARGS = new Object[0];

    public static final class MethodHookParam {
        public final Member method;
        public final Object thisObject;
        public final Object[] args;

        private Object result;
        private Throwable throwable;
        private boolean returnEarly;
        private String extraKey0;
        private Object extraVal0;
        private String extraKey1;
        private Object extraVal1;
        private Map<String, Object> extra;

        public MethodHookParam(Member method, Object thisObject, Object[] args) {
            this.method = method;
            this.thisObject = thisObject;
            this.args = args != null ? args : EMPTY_ARGS;
        }

        public Object getResult() {
            return result;
        }

        public void setResult(Object result) {
            this.result = result;
            this.throwable = null;
            this.returnEarly = true;
        }

        public Throwable getThrowable() {
            return throwable;
        }

        public boolean hasThrowable() {
            return throwable != null;
        }

        public void setThrowable(Throwable throwable) {
            this.throwable = throwable;
            this.result = null;
            this.returnEarly = true;
        }

        public void setResultInternal(Object result) {
            this.result = result;
            this.throwable = null;
        }

        public void setThrowableInternal(Throwable throwable) {
            this.throwable = throwable;
            this.result = null;
        }

        public boolean isReturnEarly() {
            return returnEarly;
        }

        public void clearReturnEarly() {
            this.returnEarly = false;
        }

        public Object getObjectExtra(String key) {
            if (key == null) return null;
            if (key.equals(extraKey0)) return extraVal0;
            if (key.equals(extraKey1)) return extraVal1;
            return extra != null ? extra.get(key) : null;
        }

        public void setObjectExtra(String key, Object value) {
            if (key == null) return;
            if (extraKey0 == null || key.equals(extraKey0)) {
                extraKey0 = key;
                extraVal0 = value;
                return;
            }
            if (extraKey1 == null || key.equals(extraKey1)) {
                extraKey1 = key;
                extraVal1 = value;
                return;
            }
            if (extra == null) {
                extra = new HashMap<>(4);
            }
            extra.put(key, value);
        }
    }

    protected void beforeMethod(MethodHookParam param) throws Throwable {}

    protected void afterMethod(MethodHookParam param) throws Throwable {}

    public final void invokeBeforeOrThrow(MethodHookParam param) throws Throwable {
        beforeMethod(param);
    }

    public final void invokeAfterOrThrow(MethodHookParam param) throws Throwable {
        afterMethod(param);
    }

    public final void invokeBefore(MethodHookParam param) {
        try {
            invokeBeforeOrThrow(param);
        } catch (Throwable e) {
            onError(e);
        }
    }

    public final void invokeAfter(MethodHookParam param) {
        try {
            invokeAfterOrThrow(param);
        } catch (Throwable e) {
            onError(e);
        }
    }

    protected void onError(Throwable throwable) {
        Logger.e(throwable);
    }
}
