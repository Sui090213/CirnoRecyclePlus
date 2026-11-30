package nep.timeline.cirno.services;

import nep.timeline.cirno.GlobalVars;
import nep.timeline.cirno.configs.settings.GlobalSettings;
import nep.timeline.cirno.log.Log;
import nep.timeline.cirno.reflect.CakeReflection;

/**
 * {@code BINDER_FREEZE} 的封装: 让内核 binder 驱动真正"冻结"目标进程.
 *
 * <p><b>为什么需要它:</b> Cirno 原来只写 {@code cgroup.freeze}, 那只是让进程不再被 CPU 调度,
 * 但 binder 事务仍然可以投递进去. 更关键的是, AOSP 的 {@code PowerManagerService} 是靠 binder
 * driver 的 {@code FrozenStateChangeCallback} 得知进程被冻结的 —— 只写 cgroup 不会产生该通知,
 * 于是 {@code WakeLock.mIsFrozen} 永远是 false, 锁不会自动失效.
 *
 * <p>实测(A16/Infinity X, 关闭自定义 WakeLockManager 的干净条件下):
 * 调 {@code freezeBinder(pid, true, 100)} 再写 cgroup, PMS 里该锁自己变成
 * {@code isFrozen=true disabled=true} —— 所以 {@code WakeLockManager} 不必再手动
 * 驱动 PMS 的冻结状态机.
 *
 * <p><b>版本差异:</b>
 * <ul>
 *   <li>Android 16: {@code com.android.server.am.Freezer#freezeBinder(int, boolean, int)}, 实例方法,
 *       实例在 {@code CachedAppOptimizer.mFreezer} 上;</li>
 *   <li>Android 14–15: 可能在 {@code CachedAppOptimizer} 上的 static 3 参数方法;</li>
 *   <li>Android 11–13: static 2 参数方法.</li>
 * </ul>
 * 这里按"先实例 3 参 -> 再 static 3 参 -> 再 static 2 参"顺序探测, 全部失败即熔断.
 *
 * <p><b>失败不阻塞冻结:</b> 调用失败只记日志并继续写 cgroup —— 进程还是要冻的,
 * 少了 binder 冻结只是退化成原来的行为(锁不自动失效 + 事务不阻塞), 不至于让冻结失效.
 */
public final class FreezerBridge {
    /** Android 14+ 的 freezeBinder 等待进行中事务排空的超时, 0 会直接 -EAGAIN. */
    private static final int TIMEOUT_MS = 100;

    private static volatile Object freezerInstance;
    private static volatile boolean resolved;
    private static volatile boolean unusable;

    /** 已经探测成功的调用形态: 0 未定, 1 实例3参, 2 静态3参, 3 静态2参. */
    private static volatile int mode;

    private FreezerBridge() {
    }

    /**
     * 是否启用 binder freeze.
     *
     * <p>复用 {@code wakeLockManagementEnabled}: binder freeze 对用户最直观的效果就是
     * 「冻结时自动收回 wake lock」, 单独再开一个开关会让两个开关的语义纠缠不清.
     * 关掉它等于回到"只写 cgroup"的冻结方式.
     */
    public static boolean isEnabled() {
        GlobalSettings settings = GlobalVars.globalSettings;
        return settings == null || settings.wakeLockManagementEnabled;
    }

    /**
     * binder 通路是否已经不可依赖(探测失败 / 运行期异常).
     *
     * <p><b>只看探测结果, 不看配置</b>: 如果这里也判断 {@link #isEnabled()}, 那么用户关掉
     * 开关时 {@code isUnusable()} 会变成 true, 反而让 {@link WakeLockManager} 启用兜底 ——
     * 与"关闭"的意图正好相反.
     */
    public static boolean isUnusable() {
        return unusable;
    }

    /** 冻结或解冻某个 pid 的 binder. 失败只记日志, 不影响调用方的 cgroup 操作. */
    public static void setFrozen(int pid, boolean freeze) {
        if (pid <= 0 || !isEnabled())
            return;
        if (unusable)
            return;

        try {
            int current = mode;
            if (current == 0) {
                current = probe(pid, freeze);
                if (current == 0)
                    return;
                mode = current;
            }
            invoke(current, pid, freeze);
        } catch (Throwable t) {
            // 某次调用失败(例如 -EAGAIN 事务繁忙)不算熔断, 只记录; 结构性失败由 probe 处理.
            Log.w("FreezerBridge: freezeBinder(pid=" + pid + ", frozen=" + freeze + ") 失败: " + t);
        }
    }

    /**
     * 探测可用的调用形态, 成功后返回 mode; 全不可用则熔断并返回 0.
     */
    private static synchronized int probe(int pid, boolean freeze) {
        if (mode != 0)
            return mode;
        if (unusable)
            return 0;

        // 1) Android 16: Freezer 实例, 3 参数
        try {
            Object cao = CachedAppOptimizer.getInstance();
            if (cao != null) {
                Object f = CakeReflection.getObjectField(cao, "mFreezer");
                if (f != null) {
                    CakeReflection.callMethod(f, "freezeBinder",
                            new Class<?>[]{int.class, boolean.class, int.class}, pid, freeze, TIMEOUT_MS);
                    freezerInstance = f;
                    mode = 1;
                    Log.i("FreezerBridge: 使用 Freezer.freezeBinder(int,boolean,int)");
                    return mode;
                }
            }
        } catch (Throwable ignored) {
        }

        // 2) Android 14–15: CachedAppOptimizer 上的 static 3 参数
        try {
            Object cao = CachedAppOptimizer.getInstance();
            if (cao != null) {
                Class<?> clazz = cao.getClass();
                CakeReflection.callStaticMethod(clazz, "freezeBinder",
                        new Class<?>[]{int.class, boolean.class, int.class}, pid, freeze, TIMEOUT_MS);
                mode = 2;
                Log.i("FreezerBridge: 使用 CachedAppOptimizer.freezeBinder(int,boolean,int)");
                return mode;
            }
        } catch (Throwable ignored) {
        }

        // 3) Android 11–13: static 2 参数
        try {
            Object cao = CachedAppOptimizer.getInstance();
            if (cao != null) {
                CakeReflection.callStaticMethod(cao.getClass(), "freezeBinder",
                        new Class<?>[]{int.class, boolean.class}, pid, freeze);
                mode = 3;
                Log.i("FreezerBridge: 使用 CachedAppOptimizer.freezeBinder(int,boolean)");
                return mode;
            }
        } catch (Throwable ignored) {
        }

        unusable = true;
        Log.e("FreezerBridge: 没有可用的 freezeBinder, 已停用 binder 冻结");
        return 0;
    }

    private static void invoke(int mode, int pid, boolean freeze) {
        switch (mode) {
            case 1:
                CakeReflection.callMethod(freezerInstance, "freezeBinder",
                        new Class<?>[]{int.class, boolean.class, int.class}, pid, freeze, TIMEOUT_MS);
                break;
            case 2:
                CakeReflection.callStaticMethod(CachedAppOptimizer.getInstance().getClass(), "freezeBinder",
                        new Class<?>[]{int.class, boolean.class, int.class}, pid, freeze, TIMEOUT_MS);
                break;
            case 3:
                CakeReflection.callStaticMethod(CachedAppOptimizer.getInstance().getClass(), "freezeBinder",
                        new Class<?>[]{int.class, boolean.class}, pid, freeze);
                break;
            default:
                break;
        }
    }
}
