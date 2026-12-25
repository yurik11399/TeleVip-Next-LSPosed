package com.magiii.televipnext.xposed;

import static org.junit.Assert.*;

import com.magiii.televipnext.base.BaseMethodHook;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import org.junit.Test;

public class LegacyCallbackInvokerTest {

    static class Target {
        String echo() { return "original"; }
    }

    private BaseMethodHook.MethodHookParam newParam() throws Exception {
        Method method = Target.class.getDeclaredMethod("echo");
        return new BaseMethodHook.MethodHookParam(method, new Target(), new Object[0]);
    }

    @Test
    public void beforeFailureDiscardsPartialResultAndAllowsOriginalCall() throws Exception {
        BaseMethodHook.MethodHookParam param = newParam();
        List<Throwable> logged = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("before failed");

        LegacyCallbackInvoker.invokeBefore(new BaseMethodHook() {
            @Override
            protected void beforeMethod(MethodHookParam p) {
                p.setResult("partial");
                throw failure;
            }
        }, param, logged::add);

        assertNull(param.getResult());
        assertNull(param.getThrowable());
        assertFalse(param.hasThrowable());
        assertFalse(param.isReturnEarly());
        assertEquals(1, logged.size());
        assertSame(failure, logged.get(0));
    }

    @Test
    public void beforeFailureDiscardsPartialThrowable() throws Exception {
        BaseMethodHook.MethodHookParam param = newParam();
        List<Throwable> logged = new ArrayList<>();
        IllegalArgumentException failure = new IllegalArgumentException("callback failed");

        LegacyCallbackInvoker.invokeBefore(new BaseMethodHook() {
            @Override
            protected void beforeMethod(MethodHookParam p) {
                p.setThrowable(new UnsupportedOperationException("partial"));
                throw failure;
            }
        }, param, logged::add);

        assertNull(param.getResult());
        assertNull(param.getThrowable());
        assertFalse(param.isReturnEarly());
        assertSame(failure, logged.get(0));
    }

    @Test
    public void afterFailureRestoresPreviousResult() throws Exception {
        BaseMethodHook.MethodHookParam param = newParam();
        param.setResultInternal("original result");
        List<Throwable> logged = new ArrayList<>();
        IllegalStateException failure = new IllegalStateException("after failed");

        LegacyCallbackInvoker.invokeAfter(new BaseMethodHook() {
            @Override
            protected void afterMethod(MethodHookParam p) {
                p.setResult("partial result");
                throw failure;
            }
        }, param, logged::add);

        assertEquals("original result", param.getResult());
        assertNull(param.getThrowable());
        assertFalse(param.isReturnEarly());
        assertEquals(1, logged.size());
        assertSame(failure, logged.get(0));
    }

    @Test
    public void afterFailureRestoresPreviousThrowable() throws Exception {
        BaseMethodHook.MethodHookParam param = newParam();
        IllegalStateException original = new IllegalStateException("original method failed");
        param.setThrowableInternal(original);
        List<Throwable> logged = new ArrayList<>();
        IllegalArgumentException failure = new IllegalArgumentException("after callback failed");

        LegacyCallbackInvoker.invokeAfter(new BaseMethodHook() {
            @Override
            protected void afterMethod(MethodHookParam p) {
                p.setResult("partial recovery");
                throw failure;
            }
        }, param, logged::add);

        assertSame(original, param.getThrowable());
        assertNull(param.getResult());
        assertFalse(param.isReturnEarly());
        assertSame(failure, logged.get(0));
    }

    @Test
    public void successfulAfterCallbackCanReplaceResult() throws Exception {
        BaseMethodHook.MethodHookParam param = newParam();
        param.setResultInternal("original result");
        param.clearReturnEarly();

        LegacyCallbackInvoker.invokeAfter(new BaseMethodHook() {
            @Override
            protected void afterMethod(MethodHookParam p) {
                p.setResult("replacement");
            }
        }, param, error -> fail("Unexpected callback error: " + error));

        assertEquals("replacement", param.getResult());
        assertTrue(param.isReturnEarly());
    }
}
