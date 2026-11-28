package nep.timeline.cirno.hooks.android.wakelock;

import nep.timeline.cirno.framework.MethodHook;
import nep.timeline.cirno.reflect.CakeHooker;
import nep.timeline.cirno.reflect.CakeReflection;
import nep.timeline.cirno.services.WakeLockManager;

/**
 * L1 策略的维持 hook.
 *
 * <p>Android 13–15 的 {@code PowerManagerService.setWakeLockDisabledStateLocked} 每次都会按
 * {@code NO_CACHED_WAKE_LOCKS} + {@code uidState.mProcState} 重新推算 disabled. Cirno 冻结
 * 进程时并未修改 AMS 的 procState(仍是 SERVICE), 推算结果会是 false, 把
 * {@link WakeLockManager} 手动设的 true 覆盖掉.
 *
 * <p>所以在原方法执行前拦一道: 如果这把锁的持有者正被 Cirno 冻结, 直接置为 disabled 并跳过
 * 原判定. 解冻时 {@link WakeLockManager} 会先把它从冻结集合移除, 之后再触发的重算就走原生
 * 逻辑, 自动恢复正常值.
 *
 * <p>只在 L1 策略下生效: {@link WakeLockManager#shouldForceDisable} 内部会检查当前策略,
 * L0 / L2 下恒为 false, 这个 hook 等于空转.
 */
public class WakeLockDisabledStateHook extends MethodHook {
    public WakeLockDisabledStateHook(ClassLoader classLoader) {
        super(classLoader);
    }

    @Override
    public String getTargetClass() {
        return "com.android.server.power.PowerManagerService";
    }

    @Override
    public String getTargetMethod() {
        return "setWakeLockDisabledStateLocked";
    }

    @Override
    public Object[] getTargetParam() {
        return new Object[]{"com.android.server.power.PowerManagerService$WakeLock"};
    }

    @Override
    public CakeHooker.Callback getTargetHook() {
        return new CakeHooker.Callback() {
            @Override
            public void call(CakeHooker.BeforeHookCallback callback) {
                Object wakeLock = callback.getArgs()[0];
                if (wakeLock == null)
                    return;

                int uid = CakeReflection.getIntField(wakeLock, "mOwnerUid");
                int pid = CakeReflection.getIntField(wakeLock, "mOwnerPid");
                if (!WakeLockManager.shouldForceDisable(uid, pid))
                    return;

                CakeReflection.callMethod(wakeLock, "setDisabled",
                        new Class<?>[]{boolean.class}, true);
                // 原方法是 boolean: 返回 true 表示状态发生了变化.
                callback.returnAndSkip(true);
            }
        };
    }
}
