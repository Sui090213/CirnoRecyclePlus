package nep.timeline.cirno.services;

import android.os.IBinder;
import android.os.PowerManager;
import android.os.WorkSource;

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
 * <p><b>为什么不拆锁/重建锁(纯 L2):</b> 那样要维护 IBinder token 快照与 DeathRecipient 生命周期,
 * 且 App 侧 {@code WakeLock.mHeld} 会与实际状态错位. L0 直接驱动 AOSP 自己的状态机, 锁对象原地
 * 保留, App 完全无感, 解冻后自动恢复. L1/L2 作为旧版本 / 异常 ROM 的兜底.
 *
 * <p><b>三档策略</b>(见 {@link GlobalSettings#wakeLockStrategy}):
 * <ul>
 *   <li>L0: {@code setFrozenLocked(0/1)} + {@code updateWakeLockDisabledStatesLocked(List)},
 *       需要 {@code WakeLock.mIsFrozen}(Android 16+);</li>
 *   <li>L1: {@code setDisabled(true)} + hook {@code setWakeLockDisabledStateLocked} 维持决定,
 *       面向没有 {@code mIsFrozen} 的 Android 13–15;</li>
 *   <li>L2: 从 {@code mWakeLocks} 摘除并快照, 解冻时用原 IBinder token 重建, 兜底任何版本.</li>
 * </ul>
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
     * 冻结期间被置为 disabled 的 pid, 按 uid 分组 (L0 / L1 用).
     *
     * <p>用「合并」而不是「覆盖」: 一个应用可能分多次冻结不同进程 (部分冻结 -> 再冻其余),
     * 后一次若直接 put 会丢掉前一次记下的 pid, 解冻时就还原不全.
     */
    private static final Map<Integer, Set<Integer>> SUSPENDED = new ConcurrentHashMap<>();

    /** L2: 被摘除的锁快照, 按 uid 分组. 每项见 {@link #snapshotOf(Object)} 的字段顺序. */
    private static final Map<Integer, List<Object[]>> SNAPSHOTS = new ConcurrentHashMap<>();

    /** PowerManagerService 实例: 优先由 WakeLockHook 在 acquireWakeLockInternal 上捕获. */
    private static volatile Object powerManagerService;

    /** 探测失败 / 运行期异常后永久停用, 避免每 2 秒刷一次异常. */
    private static volatile boolean unusable;

    /** 探测出的策略, -1 表示尚未探测. */
    private static volatile int effectiveStrategy = -1;

    /** {@code android.os.IWakeLockCallback} 的 Class, 反射 acquireWakeLockInternal 时需要. */
    private static volatile Class<?> iWakeLockCallbackClass;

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

    /** 该 uid 是否有被我们处理过的锁 (解冻路径据此避免无谓的 handler 排队). */
    public static boolean isManaged(int uid) {
        return SUSPENDED.containsKey(uid) || SNAPSHOTS.containsKey(uid);
    }

    /** 进程被解冻后调用: 还原被处理的状态. */
    public static void restore(AppRecord appRecord) {
        if (appRecord == null)
            return;
        apply(appRecord, false);
    }

    /**
     * 供 L1 的 {@code setWakeLockDisabledStateLocked} hook 查询:
     * 这把锁的持有者是不是当前被 Cirno 冻结、且应当强制禁用的进程.
     *
     * <p>只在该进程确实还在冻结集合里时返回 true; 解冻时我们会先把它从集合移除,
     * 之后再触发的重算就会走 PMS 原本的判定, 从而自动恢复正常值.
     */
    public static boolean shouldForceDisable(int uid, int pid) {
        if (effectiveStrategy != GlobalSettings.WAKE_LOCK_STRATEGY_L1)
            return false;
        Set<Integer> pids = SUSPENDED.get(uid);
        return pids != null && pids.contains(pid);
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
        // 用户关掉开关时, 已经 disabled 的锁仍在 SUSPENDED / SNAPSHOTS 里, 必须让解冻路径
        // 照常把它们还原. 否则应用解冻后锁停在 disabled —— 它在前台跑, 却不再阻止 CPU
        // 休眠, 反而会卡播放 / 断下载, 比不生效更糟.
        if (freeze) {
            GlobalSettings settings = GlobalVars.globalSettings;
            if (settings != null && !settings.wakeLockManagementEnabled)
                return;
        }

        Object service = resolveService();
        if (service == null)
            return;

        try {
            switch (resolveStrategy(service)) {
                case GlobalSettings.WAKE_LOCK_STRATEGY_L1:
                    applyL1(service, appRecord, freeze);
                    break;
                case GlobalSettings.WAKE_LOCK_STRATEGY_L2:
                    applyL2(service, appRecord, freeze);
                    break;
                default:
                    applyL0(service, appRecord, freeze);
                    break;
            }
        } catch (Throwable t) {
            unusable = true;
            SUSPENDED.remove(appRecord.getUid());
            SNAPSHOTS.remove(appRecord.getUid());
            Log.e("WakeLockManager 不可用, 已停用 wake lock 管理", t);
        }
    }

    /**
     * 决定用哪一档.
     *
     * <p>配置里强制指定 1 / 2 时直接用; 否则按 L0 -> L1 -> L2 探测第一个可用的.
     * 结果缓存, 之后不再重复探测.
     */
    private static int resolveStrategy(Object service) {
        int cached = effectiveStrategy;
        if (cached >= 0)
            return cached;

        GlobalSettings settings = GlobalVars.globalSettings;
        int forced = settings == null ? GlobalSettings.WAKE_LOCK_STRATEGY_AUTO : settings.wakeLockStrategy;
        if (forced == GlobalSettings.WAKE_LOCK_STRATEGY_L1 || forced == GlobalSettings.WAKE_LOCK_STRATEGY_L2) {
            effectiveStrategy = forced;
            Log.i("WakeLockManager: 按配置强制使用策略 L" + forced);
            return forced;
        }

        int probed = probeStrategy(service);
        effectiveStrategy = probed;
        Log.i("WakeLockManager: 自动探测使用策略 L" + probed);
        return probed;
    }

    private static int probeStrategy(Object service) {
        Class<?> wakeLockClass = null;
        try {
            Object raw = CakeReflection.getObjectField(service, "mWakeLocks");
            if (raw instanceof List && !((List<?>) raw).isEmpty()) {
                wakeLockClass = ((List<?>) raw).get(0).getClass();
            } else {
                wakeLockClass = Class.forName("com.android.server.power.PowerManagerService$WakeLock",
                        false, service.getClass().getClassLoader());
            }
        } catch (Throwable ignored) {
            // 拿不到类就保守地走 L2 (最不依赖 PMS 内部结构的一档).
        }
        if (wakeLockClass == null)
            return GlobalSettings.WAKE_LOCK_STRATEGY_L2;

        // L0: 需要 mIsFrozen + setFrozenLocked (Android 16+).
        try {
            wakeLockClass.getDeclaredField("mIsFrozen");
            wakeLockClass.getDeclaredMethod("setFrozenLocked", int.class);
            return GlobalSettings.WAKE_LOCK_STRATEGY_AUTO;
        } catch (Throwable ignored) {
        }

        // L1: 需要 mDisabled + setDisabled (Android 13+).
        try {
            wakeLockClass.getDeclaredField("mDisabled");
            wakeLockClass.getDeclaredMethod("setDisabled", boolean.class);
            return GlobalSettings.WAKE_LOCK_STRATEGY_L1;
        } catch (Throwable ignored) {
        }

        return GlobalSettings.WAKE_LOCK_STRATEGY_L2;
    }

    // ---------------------------------------------------------------- L0

    /**
     * L0: 直接驱动 AOSP 的冻结状态机.
     *
     * <p>{@code setFrozenLocked(0)} 让 {@code isFrozenLocked()} 返回 true, 于是
     * {@code setWakeLockDisabledStateLocked} 命中首行短路把锁置为 disabled;
     * {@code getWakeLockSummaryFlags} 对 disabled 返回 0, 锁不再贡献 CPU 唤醒位.
     */
    private static void applyL0(Object service, AppRecord appRecord, boolean freeze) {
        Object serviceLock = CakeReflection.getObjectField(service, "mLock");
        Object rawWakeLocks = CakeReflection.getObjectField(service, "mWakeLocks");
        if (serviceLock == null || !(rawWakeLocks instanceof List)) {
            unusable = true;
            Log.e("WakeLockManager: PowerManagerService.mWakeLocks / mLock 不可用, 已停用 wake lock 管理");
            return;
        }

        final List<?> wakeLocks = (List<?>) rawWakeLocks;
        final int uid = appRecord.getUid();
        final Set<Integer> pids = freeze ? registerPids(appRecord) : SUSPENDED.remove(uid);
        if (pids == null || pids.isEmpty())
            return;

        List<Object> affected = new ArrayList<>();
        // 持 PowerManagerService.mLock 操作: mWakeLocks 与 mIsFrozen 都由它保护,
        // updateWakeLockDisabledStatesLocked 也标注了 @GuardedBy("mLock");
        // 它内部会再调 updatePowerStateLocked(), 同线程重入 synchronized 是允许的.
        synchronized (serviceLock) {
            for (Object wakeLock : new ArrayList<>(wakeLocks)) {
                if (!matches(wakeLock, uid, pids))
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
        logApplied(appRecord, freeze, affected.size());
    }

    // ---------------------------------------------------------------- L1

    /**
     * L1: 手动 {@code setDisabled} + 由 hook 维持.
     *
     * <p>Android 13–15 没有 {@code mIsFrozen} 短路, 每次 {@code updateWakeLockDisabledStatesLocked}
     * 都会按 {@code NO_CACHED_WAKE_LOCKS} + {@code uidState.mProcState} 重新推算. Cirno 冻结时
     * 并未修改 AMS 的 procState(仍是 SERVICE), 推算结果是 false, 会把我们设的 true 覆盖掉.
     * 所以要靠 {@code WakeLockDisabledStateHook} 在这条重算路径上维持决定.
     */
    private static void applyL1(Object service, AppRecord appRecord, boolean freeze) {
        Object serviceLock = CakeReflection.getObjectField(service, "mLock");
        Object rawWakeLocks = CakeReflection.getObjectField(service, "mWakeLocks");
        if (serviceLock == null || !(rawWakeLocks instanceof List)) {
            unusable = true;
            Log.e("WakeLockManager: PowerManagerService.mWakeLocks / mLock 不可用, 已停用 wake lock 管理");
            return;
        }

        final List<?> wakeLocks = (List<?>) rawWakeLocks;
        final int uid = appRecord.getUid();

        if (freeze) {
            // 先登记 pid, 再触发全量重算: hook 会在重算时把命中的锁强制置为 disabled.
            Set<Integer> pids = registerPids(appRecord);
            if (pids == null || pids.isEmpty())
                return;
        } else {
            Set<Integer> pids = SUSPENDED.remove(uid);
            if (pids == null || pids.isEmpty())
                return;
        }

        synchronized (serviceLock) {
            // 主动设置一次, 不必等下一次 PMS 自己重算.
            Set<Integer> pids = freeze ? SUSPENDED.get(uid) : null;
            if (freeze && pids != null) {
                for (Object wakeLock : new ArrayList<>(wakeLocks)) {
                    if (!matches(wakeLock, uid, pids))
                        continue;
                    CakeReflection.callMethod(wakeLock, "setDisabled",
                            new Class<?>[]{boolean.class}, true);
                }
            }
            // 全量重算: 解冻时这一步会让 PMS 按原本的判定把锁恢复回去.
            CakeReflection.callMethod(service, "updateWakeLockDisabledStatesLocked", new Class<?>[]{});
        }
        logApplied(appRecord, freeze, freeze ? sizeOf(SUSPENDED.get(uid)) : 1);
    }

    // ---------------------------------------------------------------- L2

    /**
     * L2: 从 {@code mWakeLocks} 摘除并快照, 解冻时用原 IBinder token 重建.
     *
     * <p>必须复用原 token: 新建锁的话 App 手里的 {@code WakeLock.mToken} 匹配不上, 它调
     * {@code release()} 时释放不掉我们代持的那把, 等于凭空造出一个永不释放的锁.
     */
    private static void applyL2(Object service, AppRecord appRecord, boolean freeze) {
        Object serviceLock = CakeReflection.getObjectField(service, "mLock");
        Object rawWakeLocks = CakeReflection.getObjectField(service, "mWakeLocks");
        if (serviceLock == null || !(rawWakeLocks instanceof List)) {
            unusable = true;
            Log.e("WakeLockManager: PowerManagerService.mWakeLocks / mLock 不可用, 已停用 wake lock 管理");
            return;
        }

        final List<?> wakeLocks = (List<?>) rawWakeLocks;
        final int uid = appRecord.getUid();

        if (freeze) {
            Set<Integer> pids = registerPids(appRecord);
            if (pids == null || pids.isEmpty())
                return;

            List<Object[]> snapshots = new ArrayList<>();
            synchronized (serviceLock) {
                for (Object wakeLock : new ArrayList<>(wakeLocks)) {
                    if (!matches(wakeLock, uid, pids))
                        continue;
                    Object[] snap = snapshotOf(wakeLock);
                    CakeReflection.callMethod(service, "releaseWakeLockInternal",
                            new Class<?>[]{IBinder.class, int.class}, snap[0], snap[2]);
                    snapshots.add(snap);
                }
            }
            if (snapshots.isEmpty()) {
                SUSPENDED.remove(uid);
                return;
            }
            SNAPSHOTS.put(uid, snapshots);
            logApplied(appRecord, true, snapshots.size());
            return;
        }

        List<Object[]> snapshots = SNAPSHOTS.remove(uid);
        SUSPENDED.remove(uid);
        if (snapshots == null || snapshots.isEmpty())
            return;

        Class<?> callbackClass = iWakeLockCallbackClass();
        synchronized (serviceLock) {
            for (Object[] snap : snapshots) {
                CakeReflection.callMethod(service, "acquireWakeLockInternal",
                        new Class<?>[]{IBinder.class, int.class, int.class, String.class, String.class,
                                WorkSource.class, String.class, int.class, int.class, callbackClass},
                        snap[0], snap[1], snap[2], snap[3], snap[4], snap[5], snap[6], snap[7], snap[8], snap[9]);
            }
        }
        logApplied(appRecord, false, snapshots.size());
    }

    /** L2 快照字段顺序必须与 {@code acquireWakeLockInternal} 的参数顺序一致. */
    private static Object[] snapshotOf(Object wakeLock) {
        return new Object[]{
                CakeReflection.getObjectField(wakeLock, "mLock"),        // IBinder token
                CakeReflection.getIntField(wakeLock, "mDisplayId"),
                CakeReflection.getIntField(wakeLock, "mFlags"),
                CakeReflection.getObjectField(wakeLock, "mTag"),
                CakeReflection.getObjectField(wakeLock, "mPackageName"),
                CakeReflection.getObjectField(wakeLock, "mWorkSource"),
                CakeReflection.getObjectField(wakeLock, "mHistoryTag"),
                CakeReflection.getIntField(wakeLock, "mOwnerUid"),
                CakeReflection.getIntField(wakeLock, "mOwnerPid"),
                CakeReflection.getObjectField(wakeLock, "mCallback"),
        };
    }

    private static Class<?> iWakeLockCallbackClass() {
        Class<?> cached = iWakeLockCallbackClass;
        if (cached != null)
            return cached;
        try {
            Class<?> clazz = Class.forName("android.os.IWakeLockCallback");
            iWakeLockCallbackClass = clazz;
            return clazz;
        } catch (Throwable t) {
            // 拿不到就退化为 Object, findMethodBestMatch 仍可能按运行时类型匹配成功.
            return Object.class;
        }
    }

    // ---------------------------------------------------------------- 公共辅助

    /** 收集该应用当前确实处于冻结态的进程 pid, 并合并进 SUSPENDED. */
    private static Set<Integer> registerPids(AppRecord appRecord) {
        Set<Integer> now = frozenPidsOf(appRecord);
        if (now.isEmpty())
            return null;
        Set<Integer> merged = SUSPENDED.computeIfAbsent(appRecord.getUid(),
                k -> ConcurrentHashMap.newKeySet());
        merged.addAll(now);
        return merged;
    }

    /** 该锁是否属于目标 uid 下、已在冻结集合中的进程, 且是 PARTIAL 级别. */
    private static boolean matches(Object wakeLock, int uid, Set<Integer> pids) {
        if (wakeLock == null)
            return false;
        if (CakeReflection.getIntField(wakeLock, "mOwnerUid") != uid)
            return false;
        if (!pids.contains(CakeReflection.getIntField(wakeLock, "mOwnerPid")))
            return false;
        int flags = CakeReflection.getIntField(wakeLock, "mFlags");
        return (flags & WAKE_LOCK_LEVEL_MASK) == PowerManager.PARTIAL_WAKE_LOCK;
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

    private static int sizeOf(Set<Integer> set) {
        return set == null ? 0 : set.size();
    }

    private static void logApplied(AppRecord appRecord, boolean freeze, int count) {
        Log.d(appRecord.getPackageNameWithUser() + (freeze ? " 禁用 " : " 恢复 ")
                + count + " 个 wake lock");
    }
}
