package nep.timeline.cirno.services;

import android.os.PowerManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import nep.timeline.cirno.GlobalVars;
import nep.timeline.cirno.configs.settings.GlobalSettings;
import nep.timeline.cirno.entity.AppRecord;
import nep.timeline.cirno.log.Log;
import nep.timeline.cirno.reflect.CakeReflection;
import nep.timeline.cirno.virtuals.ProcessRecord;

/**
 * 冻结时禁用目标进程持有的 wake lock, 解冻时恢复.
 *
 * <p><b>为什么需要它:</b> Cirno 冻结进程的做法是直接写 {@code cgroup.freeze}, 绕过了 AMS 的冻结
 * 通道. 而 AOSP 的 {@code PowerManagerService} 本来是靠 binder driver 的
 * {@code IBinder.FrozenStateChangeCallback} 得知进程被冻结的, 回调没送达时
 * {@code WakeLock.mIsFrozen} 会一直是 false, 于是
 * {@code setWakeLockDisabledStateLocked} 走不到「已冻结就禁用」的短路分支, 进程手里的
 * PARTIAL_WAKE_LOCK 继续让内核持有 {@code PowerManagerService.WakeLocks}, CPU 无法 suspend.
 *
 * <p><b>做法:</b> 不去拆锁 / 重建锁 (那样要维护 IBinder token 快照与 DeathRecipient 生命周期,
 * 且 App 侧 {@code WakeLock.mHeld} 会与实际状态错位), 而是直接驱动 AOSP 自己的能力:
 * {@code setFrozenLocked(0/1)} + {@code updateWakeLockDisabledStatesLocked(List)}.
 * 锁对象原地保留, App 完全无感, 解冻后状态机自己恢复.
 *
 * <p><b>只处理 PARTIAL_WAKE_LOCK:</b> 目标是让 CPU 能睡; 屏幕锁与前台交互 / 传感器强绑定,
 * 冻结状态下 WindowManager 已经回收了它的亮屏权限, 不必也不该由这里介入.
 *
 * <p><b>失败即熔断:</b> 任一反射步骤抛异常或字段缺失, 立即整体停用, 不再尝试. 这个方法跑在
 * system_server 里, 宁可不生效也不能把系统服务搞崩.
 */
public final class WakeLockManager {
    /** Wake lock 级别位掩码; PowerManager 里同名常量是 hidden 的, 这里自带一份避免编译期依赖. */
    private static final int WAKE_LOCK_LEVEL_MASK = 0x0000ffff;

    /**
     * 冻结期间被我们置成 frozen 的 pid, 按 uid 分组.
     *
     * <p>用「合并」而不是「覆盖」: 一个应用可能分多次冻结不同进程 (部分冻结 -> 再冻其余),
     * 后一次若直接 put 会丢掉前一次记下的 pid, 解冻时就还原不全.
     */
    private static final Map<Integer, Set<Integer>> SUSPENDED = new ConcurrentHashMap<>();

    /** PowerManagerService 实例: 优先由 WakeLockHook 在 acquireWakeLockInternal 上捕获. */
    private static volatile Object powerManagerService;

    /** 探测失败 / 运行期异常后永久停用, 避免每 2 秒刷一次异常. */
    private static volatile boolean unusable;

    private WakeLockManager() {
    }

    public static void setPowerManagerService(Object instance) {
        if (instance != null)
            powerManagerService = instance;
    }

    /** 进程被冻结后调用: 禁用其持有的 PARTIAL wake lock. */
    public static void suspend(AppRecord appRecord) {
        if (appRecord == null)
            return;
        apply(appRecord, true);
    }

    /** 该 uid 是否有被我们禁用过的锁 (解冻路径据此避免无谓的 handler 排队). */
    public static boolean isManaged(int uid) {
        return SUSPENDED.containsKey(uid);
    }

    /** 进程被解冻后调用: 还原被禁用的状态. */
    public static void restore(AppRecord appRecord) {
        if (appRecord == null)
            return;
        apply(appRecord, false);
    }

    /**
     * 取 PowerManagerService 实例.
     *
     * <p>主路径是 WakeLockHook 在 {@code acquireWakeLockInternal} 上捕获; 但那次 hook 一旦
     * 因为签名变化 / 时序原因没跑到, 实例会一直是 null, 表现就是「静默不生效」. 所以这里
     * 再留一条兜底: 从 {@code LocalServices} 拿 {@code PowerManagerInternal} 的实现
     * ({@code PowerManagerService.LocalService}), 它通过 {@code this$0} 持有外部实例.
     */
    private static Object resolveService() {
        Object service = powerManagerService;
        if (service != null)
            return service;

        try {
            Class<?> localServices = Class.forName("android.util.LocalServices");
            Class<?> powerManagerInternal = Class.forName("android.os.PowerManagerInternal");
            Object localService = CakeReflection.callStaticMethod(localServices, "getService",
                    new Class<?>[]{Class.class}, powerManagerInternal);
            if (localService == null)
                return null;

            service = CakeReflection.getSurroundingThis(localService);
            if (service != null) {
                powerManagerService = service;
                Log.d("WakeLockManager: 已通过 LocalServices 取得 PowerManagerService 实例");
            }
        } catch (Throwable t) {
            Log.e("WakeLockManager: 无法获取 PowerManagerService 实例", t);
        }
        return service;
    }

    private static void apply(AppRecord appRecord, boolean freeze) {
        if (unusable)
            return;

        // 功能级熔断只管「新的禁用」, 不能拦「归还」:
        // 用户关掉开关时, 已经 disabled 的锁仍在 SUSPENDED 里, 必须让解冻路径
        // 照常把它们还原. 否则应用解冻后锁停在 disabled —— 它在前台跑, 却不再
        // 阻止 CPU 休眠, 反而会卡播放 / 断下载, 比不生效更糟.
        if (freeze) {
            GlobalSettings settings = GlobalVars.globalSettings;
            if (settings != null && !settings.wakeLockManagementEnabled)
                return;
        }

        Object service = resolveService();
        if (service == null)
            return;

        final int uid = appRecord.getUid();

        try {
            Object wakeLocksRaw = CakeReflection.getObjectField(service, "mWakeLocks");
            Object serviceLock = CakeReflection.getObjectField(service, "mLock");
            if (!(wakeLocksRaw instanceof List) || serviceLock == null) {
                unusable = true;
                Log.e("WakeLockManager: PowerManagerService.mWakeLocks / mLock 不可用, 已停用 wake lock 管理");
                return;
            }

            final List<?> wakeLocks = (List<?>) wakeLocksRaw;
            final Set<Integer> pids;

            if (freeze) {
                Set<Integer> now = frozenPidsOf(appRecord);
                if (now.isEmpty())
                    return;
                Set<Integer> merged = SUSPENDED.computeIfAbsent(uid, k -> ConcurrentHashMap.newKeySet());
                merged.addAll(now);
                pids = merged;
            } else {
                pids = SUSPENDED.remove(uid);
                if (pids == null || pids.isEmpty())
                    return;
            }

            List<Object> affected = new ArrayList<>();
            // 持 PowerManagerService.mLock 操作: mWakeLocks 与 mIsFrozen 都由它保护,
            // updateWakeLockDisabledStatesLocked 也标注了 @GuardedBy("mLock");
            // 它内部会再调 updatePowerStateLocked(), 同线程重入 synchronized 是允许的.
            synchronized (serviceLock) {
                for (Object wakeLock : new ArrayList<>(wakeLocks)) {
                    if (wakeLock == null)
                        continue;
                    if (CakeReflection.getIntField(wakeLock, "mOwnerUid") != uid)
                        continue;
                    if (!pids.contains(CakeReflection.getIntField(wakeLock, "mOwnerPid")))
                        continue;

                    int flags = CakeReflection.getIntField(wakeLock, "mFlags");
                    if ((flags & WAKE_LOCK_LEVEL_MASK) != PowerManager.PARTIAL_WAKE_LOCK)
                        continue;

                    // i == 0 表示 frozen (见 PowerManagerService$WakeLock.setFrozenLocked).
                    CakeReflection.callMethod(wakeLock, "setFrozenLocked",
                            new Class<?>[]{int.class}, freeze ? 0 : 1);
                    affected.add(wakeLock);
                }

                if (affected.isEmpty())
                    return;

                CakeReflection.callMethod(service, "updateWakeLockDisabledStatesLocked",
                        new Class<?>[]{List.class}, affected);
            }

            Log.d(appRecord.getPackageNameWithUser() + (freeze ? " 禁用 " : " 恢复 ")
                    + affected.size() + " 个 wake lock");
        } catch (Throwable t) {
            unusable = true;
            SUSPENDED.remove(uid);
            Log.e("WakeLockManager 不可用, 已停用 wake lock 管理", t);
        }
    }

    /** 收集该应用当前确实处于冻结态的进程 pid. */
    private static Set<Integer> frozenPidsOf(AppRecord appRecord) {
        Set<Integer> pids = ConcurrentHashMap.newKeySet();
        for (ProcessRecord processRecord : appRecord.getProcessRecords()) {
            if (processRecord == null || processRecord.isDeathProcess())
                continue;
            if (processRecord.isFrozen())
                pids.add(processRecord.getPid());
        }
        return pids;
    }
}
