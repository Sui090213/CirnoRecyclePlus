package nep.timeline.cirno.services;

import nep.timeline.cirno.log.Log;
import nep.timeline.cirno.reflect.CakeReflection;

import java.lang.reflect.Method;

/**
 * Binder driver 冻结通知的兼容桥。成功时由 binder driver 通知系统服务进程冻结状态，
 * 使 PowerManagerService 等能正确处理被冻结进程持有的 wakelock。
 * 反射签名不兼容时只降级，不影响 cgroup.freeze 本身。
 */
public final class FreezerBridge {
    private static final int TIMEOUT_MS = 100;
    private static final int MODE_UNKNOWN = 0;
    private static final int MODE_INSTANCE_THREE_ARGS = 1;
    private static final int MODE_STATIC_THREE_ARGS = 2;
    private static final int MODE_STATIC_TWO_ARGS = 3;

    private static volatile int mode = MODE_UNKNOWN;
    private static volatile Object freezerInstance;
    private static volatile boolean unavailable;
    private static volatile boolean failureLogged;

    private FreezerBridge() {
    }

    /**
     * 通知 binder driver 进程冻结/解冻。返回 false 表示 bridge 未启用或本次反射调用失败。
     */
    public static boolean setFrozen(int pid, boolean frozen) {
        if (pid <= 0 || !isEnabled() || unavailable)
            return false;

        try {
            int currentMode = mode;
            if (currentMode == MODE_UNKNOWN) {
                currentMode = probe(pid, frozen);
                // probe 通过一次真实调用验证签名；该调用已经应用本次状态变化。
                if (currentMode != MODE_UNKNOWN)
                    return true;
            }
            if (currentMode == MODE_UNKNOWN)
                return false;

            invoke(currentMode, pid, frozen);
            return true;
        } catch (Throwable throwable) {
            unavailable = true;
            if (!failureLogged) {
                failureLogged = true;
                Log.w("FreezerBridge freezeBinder 调用失败，停止使用 binder freezer: " + throwable);
            }
            return false;
        }
    }

    /** 是否在当前配置下仍要求 binder freezer；接口探测失败时由 FrozenRW 安全降级。 */
    public static boolean isRequired() {
        return isEnabled() && !unavailable;
    }

    private static boolean isEnabled() {
        nep.timeline.cirno.configs.settings.GlobalSettings settings =
                nep.timeline.cirno.GlobalVars.globalSettings;
        return settings == null || settings.wakeLockManagementEnabled;
    }

    private static synchronized int probe(int pid, boolean frozen) {
        if (mode != MODE_UNKNOWN)
            return mode;
        if (unavailable)
            return MODE_UNKNOWN;

        Object optimizer = CachedAppOptimizer.getInstance();
        if (optimizer == null)
            return MODE_UNKNOWN;

        try {
            Object freezer = CakeReflection.getObjectField(optimizer, "mFreezer");
            if (freezer != null) {
                Object result = CakeReflection.callMethod(freezer, "freezeBinder",
                        new Class<?>[]{int.class, boolean.class, int.class}, pid, frozen, TIMEOUT_MS);
                if (result instanceof Integer && (Integer) result != 0)
                    throw new IllegalStateException("freezeBinder returned " + result);
                freezerInstance = freezer;
                mode = MODE_INSTANCE_THREE_ARGS;
                Log.i("FreezerBridge 使用 Freezer.freezeBinder(int,boolean,int)");
                return mode;
            }
        } catch (Throwable ignored) {
            // Android 14/15 或 OEM 可能把实现放在 CachedAppOptimizer 上。
        }

        Method staticThree = findStaticMethod(optimizer.getClass(), int.class, boolean.class, int.class);
        if (staticThree != null) {
            try {
                Object result = staticThree.invoke(null, pid, frozen, TIMEOUT_MS);
                if (result instanceof Integer && (Integer) result != 0)
                    throw new IllegalStateException("freezeBinder returned " + result);
                mode = MODE_STATIC_THREE_ARGS;
                Log.i("FreezerBridge 使用 CachedAppOptimizer.freezeBinder(int,boolean,int)");
                return mode;
            } catch (Throwable throwable) {
                unavailable = true;
                Log.w("FreezerBridge 静态三参数调用失败，使用 cgroup.freeze 降级路径: " + throwable);
                return MODE_UNKNOWN;
            }
        }

        Method staticTwo = findStaticMethod(optimizer.getClass(), int.class, boolean.class);
        if (staticTwo != null) {
            try {
                staticTwo.invoke(null, pid, frozen);
                mode = MODE_STATIC_TWO_ARGS;
                Log.i("FreezerBridge 使用 CachedAppOptimizer.freezeBinder(int,boolean)");
                return mode;
            } catch (Throwable throwable) {
                unavailable = true;
                Log.w("FreezerBridge 静态两参数调用失败，使用 cgroup.freeze 降级路径: " + throwable);
                return MODE_UNKNOWN;
            }
        }
        unavailable = true;
        Log.w("FreezerBridge 找不到可用的 freezeBinder，使用 cgroup.freeze 降级路径");
        return MODE_UNKNOWN;
    }

    private static Method findStaticMethod(Class<?> clazz, Class<?>... parameters) {
        try {
            Method method = clazz.getDeclaredMethod("freezeBinder", parameters);
            if (!java.lang.reflect.Modifier.isStatic(method.getModifiers()))
                return null;
            method.setAccessible(true);
            return method;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void invoke(int currentMode, int pid, boolean frozen) {
        Object optimizer = CachedAppOptimizer.getInstance();
        Object result = null;
        switch (currentMode) {
            case MODE_INSTANCE_THREE_ARGS:
                result = CakeReflection.callMethod(freezerInstance, "freezeBinder",
                        new Class<?>[]{int.class, boolean.class, int.class}, pid, frozen, TIMEOUT_MS);
                break;
            case MODE_STATIC_THREE_ARGS:
                result = CakeReflection.callStaticMethod(optimizer.getClass(), "freezeBinder",
                        new Class<?>[]{int.class, boolean.class, int.class}, pid, frozen, TIMEOUT_MS);
                break;
            case MODE_STATIC_TWO_ARGS:
                result = CakeReflection.callStaticMethod(optimizer.getClass(), "freezeBinder",
                        new Class<?>[]{int.class, boolean.class}, pid, frozen);
                break;
            default:
                break;
        }
        if (result instanceof Integer && (Integer) result != 0)
            throw new IllegalStateException("freezeBinder returned " + result);
    }
}
