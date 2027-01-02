package com.magiii.televipnext.xposed;

import java.util.function.Consumer;

/** Preserves Legacy API callback-failure semantics for shared 2.0.2 hooks. */
final class LegacyCallbackInvoker {
    private LegacyCallbackInvoker() {}

    static void invokeBefore(BaseMethodHook callback, BaseMethodHook.MethodHookParam param,
                             Consumer<Throwable> errorLogger) {
        try {
            callback.invokeBeforeOrThrow(param);
        } catch (Throwable error) {
            errorLogger.accept(error);
            param.setResultInternal(null);
            param.setThrowableInternal(null);
            param.clearReturnEarly();
        }
    }

    static void invokeAfter(BaseMethodHook callback, BaseMethodHook.MethodHookParam param,
                            Consumer<Throwable> errorLogger) {
        Object previousResult = param.getResult();
        Throwable previousThrowable = param.getThrowable();
        try {
            callback.invokeAfterOrThrow(param);
        } catch (Throwable error) {
            errorLogger.accept(error);
            if (previousThrowable != null) param.setThrowableInternal(previousThrowable);
            else param.setResultInternal(previousResult);
            param.clearReturnEarly();
        }
    }
}
