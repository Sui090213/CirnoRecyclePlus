package nep.timeline.cirno.services;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import nep.timeline.cirno.log.Log;
import nep.timeline.cirno.reflect.CakeReflection;

/**
 * 冻结时把目标 uid 的 WiFi 多播锁切到 inactive, 解冻时切回.
 *
 * <p><b>为什么需要它:</b> {@code WifiManager.MulticastLock} 登记在 WiFi APEX 的
 * {@code WifiMulticastLockManager} 上, 进程被**冻结(不是死亡)**时 binder 连接还在, 锁不会自动
 * 释放; 而 {@code isMulticastEnabled()} 只看 {@code mNumLocksPerActiveOwner}, 于是 WiFi 会一直
 * 关闭多播过滤, 收 mDNS 帧, 芯片进不了 PS 省电. 实测待机 557mAh/5h37m ≈ 99 mAh/h, 其中 KDE
 * Connect 一把锁占了 92%.
 *
 * <p><b>为什么 binder freeze 救不了它:</b> services.jar 里实现 {@code FrozenStateChangeCallback}
 * 的只有 PowerManagerService 和 DisplayManagerService; {@code WifiMulticastLockManager} 走的是
 * {@code addOnUidImportanceListener}, 冻结不会改变 uid importance, 所以要主动替系统补一次通知.
 *
 * <p><b>做法:</b> 调 {@code handleImportanceChanged(uid, importance)} —— 它内部自己
 * {@code mHandler.post} 到 WiFi 线程, 所以不需要我们碰它的锁或 handler; 传
 * {@code IMPORTANCE_CACHED(400)} 让锁进 inactive, 解冻时传 {@code IMPORTANCE_FOREGROUND(100)}
 * 切回 active(阈值判定是 {@code importance < 400} 即活跃).
 *
 * <p><b>APEX 类加载:</b> WifiServiceImpl 在独立的 PathClassLoader 里, 必须用它的 ClassLoader
 * 去加载 WifiMulticastLockManager. 实例通过
 * {@code ServiceManager.getService("wifi") + IWifiManager$Stub.asInterface} 取得 ——
 * system_server 内同进程, asInterface 直接返回实现类本体而不是 Proxy(已实测).
 */
public final class WifiMulticastBridge {
    /** RunningAppProcessInfo.IMPORTANCE_CACHED */
    private static final int IMPORTANCE_CACHED = 400;
    /** RunningAppProcessInfo.IMPORTANCE_FOREGROUND */
    private static final int IMPORTANCE_FOREGROUND = 100;

    /** 已被我们切到 inactive 的 uid, 用于解冻时切回 + 去重. */
    private static final Set<Integer> SUSPENDED = ConcurrentHashMap.newKeySet();

    private static volatile Object multicastLockManager;
    private static volatile Method handleImportanceChanged;
    private static volatile boolean resolved;
    private static volatile boolean unusable;

    private static volatile ClassLoader hostClassLoader;

    private WifiMulticastBridge() {
    }

    /** 由 AndroidHooks 注入 system_server 的 ClassLoader, 用于加载 framework 侧的 IWifiManager. */
    public static void setClassLoader(ClassLoader classLoader) {
        hostClassLoader = classLoader;
    }

    public static void suspend(int uid) {
        if (uid < 10000)
            return;
        if (SUSPENDED.contains(uid))
            return;   // 已处理过, 避免冻结/解冻抖动反复切换过滤开关
        // 只有真的调用成功才记为已处理: 开机早期 wifi 服务可能还没注册, 此时不能占用标记,
        // 否则这次的冻结永远不会再补上多播锁处理.
        if (applyImportance(uid, IMPORTANCE_CACHED, true))
            SUSPENDED.add(uid);
    }

    public static void restore(int uid) {
        if (!SUSPENDED.remove(uid))
            return;
        applyImportance(uid, IMPORTANCE_FOREGROUND, false);
    }

    public static boolean isManaged(int uid) {
        return SUSPENDED.contains(uid);
    }

    private static boolean applyImportance(int uid, int importance, boolean suspend) {
        if (!ensureResolved())
            return false;
        // 只有该 uid 真的持有多播锁时才值得处理: 否则 handleImportanceChanged 内部会直接早退,
        // 我们却会对每个被冻结的应用都打一条日志, 把日志刷满.
        if (!ownsMulticastLock(uid))
            return true;
        try {
            handleImportanceChanged.invoke(multicastLockManager, uid, importance);
            Log.d("WifiMulticastBridge: uid=" + uid + (suspend ? " 多播锁切到 inactive" : " 多播锁切回 active"));
            return true;
        } catch (Throwable t) {
            // 单次失败不熔断: 可能是该 uid 当前没有多播锁(handleImportanceChanged 内部会早退).
            Log.w("WifiMulticastBridge: uid=" + uid + " 调用 handleImportanceChanged 失败: " + t);
            return false;
        }
    }

    /** 该 uid 当前是否在 mMulticasters 里持有锁. */
    private static boolean ownsMulticastLock(int uid) {
        try {
            Object raw = CakeReflection.getObjectField(multicastLockManager, "mMulticasters");
            if (!(raw instanceof java.util.List))
                return false;
            for (Object multicaster : (java.util.List<?>) raw) {
                if (multicaster == null)
                    continue;
                if (CakeReflection.getIntField(multicaster, "mUid") == uid)
                    return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean ensureResolved() {
        if (unusable)
            return false;
        if (resolved && multicastLockManager != null && handleImportanceChanged != null)
            return true;

        synchronized (WifiMulticastBridge.class) {
            if (resolved && multicastLockManager != null && handleImportanceChanged != null)
                return true;
            if (unusable)
                return false;

            ClassLoader host = hostClassLoader;
            if (host == null) {
                Log.w("WifiMulticastBridge: 未注入 ClassLoader, 暂不处理");
                return false;
            }

            try {
                Class<?> serviceManager = Class.forName("android.os.ServiceManager", false, host);
                Object binder = CakeReflection.callStaticMethod(serviceManager, "getService",
                        new Class<?>[]{String.class}, "wifi");
                if (binder == null) {
                    // 开机早期 wifi 服务可能还没注册, 不熔断, 下次再试.
                    return false;
                }

                Class<?> stub = Class.forName("android.net.wifi.IWifiManager$Stub", false, host);
                Object wifiService = CakeReflection.callStaticMethod(stub, "asInterface",
                        new Class<?>[]{android.os.IBinder.class}, binder);
                if (wifiService == null)
                    return false;

                // APEX 的独立 PathClassLoader 才能加载 service-wifi.jar 里的类.
                ClassLoader apex = wifiService.getClass().getClassLoader();
                if (apex == null)
                    apex = host;

                Object manager = null;
                // WiFiServiceImpl 上直接有 mWifiMulticastLockManager 字段, 不必绕 WifiInjector.
                for (java.lang.reflect.Field field : wifiService.getClass().getDeclaredFields()) {
                    if (field.getType().getName().endsWith("WifiMulticastLockManager")) {
                        field.setAccessible(true);
                        manager = field.get(wifiService);
                        break;
                    }
                }
                if (manager == null) {
                    Log.e("WifiMulticastBridge: 未找到 WifiMulticastLockManager 字段, 已停用");
                    unusable = true;
                    return false;
                }

                Method method = manager.getClass().getDeclaredMethod(
                        "handleImportanceChanged", int.class, int.class);
                method.setAccessible(true);

                multicastLockManager = manager;
                handleImportanceChanged = method;
                resolved = true;
                Log.i("WifiMulticastBridge: 已就绪 (manager=" + manager.getClass().getName() + ")");
                return true;
            } catch (Throwable t) {
                Log.e("WifiMulticastBridge: 初始化失败, 已停用", t);
                unusable = true;
                return false;
            }
        }
    }
}
