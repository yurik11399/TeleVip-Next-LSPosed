package com.magiii.televipnext.base;

import static org.junit.Assert.*;

import java.lang.reflect.Method;

import org.junit.Test;

public class BaseMethodHookTest {

    static class Target {
        String echo(String value) { return value; }
    }

    @Test
    public void beforeCanReplaceResultAndMarkEarlyReturn() throws Exception {
        Method method = Target.class.getDeclaredMethod("echo", String.class);
        BaseMethodHook.MethodHookParam param =
                new BaseMethodHook.MethodHookParam(method, new Target(), new Object[]{"original"});

        new BaseMethodHook() {
            @Override
            protected void beforeMethod(MethodHookParam p) {
                p.args[0] = "changed";
                p.setResult("replacement");
            }
        }.invokeBefore(param);

        assertEquals("changed", param.args[0]);
        assertEquals("replacement", param.getResult());
        assertTrue(param.isReturnEarly());
        assertFalse(param.hasThrowable());
    }

    @Test
    public void throwableAndResultAreMutuallyExclusive() throws Exception {
        Method method = Target.class.getDeclaredMethod("echo", String.class);
        BaseMethodHook.MethodHookParam param =
                new BaseMethodHook.MethodHookParam(method, new Target(), new Object[]{"value"});
        IllegalStateException failure = new IllegalStateException("expected");

        param.setThrowable(failure);
        assertTrue(param.isReturnEarly());
        assertTrue(param.hasThrowable());
        assertSame(failure, param.getThrowable());
        assertNull(param.getResult());

        param.setResult("recovered");
        assertFalse(param.hasThrowable());
        assertNull(param.getThrowable());
        assertEquals("recovered", param.getResult());
    }

    @Test
    public void afterCanReplaceOriginalResult() throws Exception {
        Method method = Target.class.getDeclaredMethod("echo", String.class);
        BaseMethodHook.MethodHookParam param =
                new BaseMethodHook.MethodHookParam(method, new Target(), new Object[]{"value"});
        param.setResultInternal("original");
        param.clearReturnEarly();

        new BaseMethodHook() {
            @Override
            protected void afterMethod(MethodHookParam p) {
                p.setResult("after");
            }
        }.invokeAfter(param);

        assertEquals("after", param.getResult());
        assertTrue(param.isReturnEarly());
    }

    @Test
    public void extraValuesAreRetainedOnHookParam() throws Exception {
        Method method = Target.class.getDeclaredMethod("echo", String.class);
        BaseMethodHook.MethodHookParam param =
                new BaseMethodHook.MethodHookParam(method, new Target(), new Object[]{"value"});
        Object marker = new Object();

        param.setObjectExtra("marker", marker);

        assertSame(marker, param.getObjectExtra("marker"));
        assertNull(param.getObjectExtra("missing"));
    }
}
