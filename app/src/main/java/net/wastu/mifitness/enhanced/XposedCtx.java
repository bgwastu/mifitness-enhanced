package net.wastu.mifitness.enhanced;

import android.util.Log;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;

/** Thin wrapper over libxposed API 102 so hook classes stay concise and readable. */
final class XposedCtx {

    interface Action {
        Object run(XposedInterface.Chain chain) throws Throwable;
    }

    private static volatile XposedModule module;

    private XposedCtx() {
    }

    static void attach(XposedModule m) {
        module = m;
    }

    static XposedModule module() {
        return module;
    }

    static void log(String tag, String msg) {
        XposedModule m = module;
        if (m != null) {
            m.log(Log.INFO, tag, msg);
        } else {
            Log.i(tag, msg);
        }
    }

    static void logErr(String tag, String msg, Throwable t) {
        XposedModule m = module;
        if (m != null) {
            m.log(Log.ERROR, tag, msg, t);
        } else {
            Log.e(tag, msg, t);
        }
    }

    static Class<?> findClass(String name, ClassLoader cl) {
        if (cl == null) {
            return null;
        }
        try {
            return Class.forName(name, false, cl);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static XposedInterface.HookHandle hook(Executable target, Action action) {
        XposedModule m = module;
        if (m == null || target == null) {
            return null;
        }
        return m.hook(target).intercept(chain -> {
            try {
                return action.run(chain);
            } catch (Throwable t) {
                throw t;
            }
        });
    }

    static boolean hookMethod(Class<?> clazz, String name, Class<?>[] params, Action action) {
        try {
            Method m = clazz.getDeclaredMethod(name, params);
            hook(m, action);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
