package com.magiii.televipnext.xposed;

import com.magiii.televipnext.base.BaseMethodHook;

import java.util.function.Consumer;

/**
 * Applies LSPosed LegacyApiSupport callback-failure semantics to shared callbacks.
 */
final class LegacyCallbackInvoker {

    private LegacyCallbackInvoker() {}

    static void invokeBefore(
            BaseMethodHook callback,
            BaseMethodHook.MethodHookParam param,
            Consumer<Throwable> errorLogger) {
        try {
            callback.invokeBeforeOrThrow(param);
        } catch (Throwable callbackError) {
            errorLogger.accept(callbackError);
            // A failed before callback must not leave a partial result/throwable behind.
            param.setResultInternal(null);
            param.setThrowableInternal(null);
            param.clearReturnEarly();
        }
    }

    static void invokeAfter(
            BaseMethodHook callback,
            BaseMethodHook.MethodHookParam param,
            Consumer<Throwable> errorLogger) {
        Object previousResult = param.getResult();
        Throwable previousThrowable = param.getThrowable();

        try {
            callback.invokeAfterOrThrow(param);
        } catch (Throwable callbackError) {
            errorLogger.accept(callbackError);
            // Restore the state that existed before this after callback.
            if (previousThrowable != null) {
                param.setThrowableInternal(previousThrowable);
            } else {
                param.setResultInternal(previousResult);
            }
            param.clearReturnEarly();
        }
    }
}
