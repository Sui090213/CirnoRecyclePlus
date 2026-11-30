package nep.timeline.cirno.configs.settings;

import nep.timeline.cirno.memory.MemorySettings;

/**
 * 全局配置 (对应 {@code /data/misc/CirnoRecycle/GlobalSettings.json}).
 *
 * <p>新增字段时必须给合理默认值: 旧配置文件里缺字段时 Gson 会保留字段初始值, 所以默认值
 * 就是「老用户升级后的行为」.
 */
public class GlobalSettings {
    /** 默认的网速豁免阈值 (KB/s). 与 {@link AppOptions#allowNetworkSpeedExemption} 配合使用. */
    public static final int DEFAULT_NETWORK_SPEED_THRESHOLD_KBPS = 100;

    public int netlinkUnit;
    public MemorySettings memory = new MemorySettings();

    /**
     * 网速豁免的全局阈值 (KB/s).
     *
     * <p>这里没有「每个应用单独设一个阈值」的选项: 只有这一个全局值, 配合
     * {@link AppOptions#allowNetworkSpeedExemption} 决定「这个应用现在是不是在高速传输」.
     * 采样到的速率大于等于该值 (KB/s) 时跳过本次冻结.
     *
     * <p>{@code <= 0} 表示关闭网速豁免 (相当于对全部应用关掉这个功能).
     * 手改 JSON 写成负数时, 读取方会按 0 处理 (用 {@link #effectiveNetworkSpeedThresholdKbps()}),
     * 不会被当成「负数阈值」实现成永远豁免.
     */
    public int networkSpeedThresholdKbps = DEFAULT_NETWORK_SPEED_THRESHOLD_KBPS;

    /**
     * 冻结时是否禁用目标进程的 PARTIAL wake lock (默认开启).
     *
     * <p>关掉之后 [nep.timeline.cirno.services.WakeLockManager] 整体停用, 冻结不再碰 wake lock.
     * 这是一个功能级熔断开关: 万一发现某个应用因为锁被禁用而行为异常, 可以一键关掉全部,
     * 不必逐个应用去改配置.
     */
    public boolean wakeLockManagementEnabled = true;

    /**
     * 冻结时是否把目标应用的 WiFi 多播锁切到 inactive (默认开启).
     *
     * <p>被冻结的进程仍持有 MulticastLock 会让 WiFi 一直收 mDNS 帧、无法进 PS 省电
     * (实测待机 99 mAh/h). 这里通过 {@code WifiMulticastLockManager.handleImportanceChanged}
     * 替系统补一次 uid importance 通知, 把锁移进 inactive; 解冻时再切回.
     * 与 {@link #wakeLockManagementEnabled} 分开, 因为 WiFi 这条依赖 APEX 反射, 失败概率更高.
     */
    public boolean wifiMulticastManagementEnabled = true;

    /**
     * wake lock 管理的实现策略, 仅用于跨版本验证, 正常运行保持 {@link #WAKE_LOCK_STRATEGY_AUTO}.
     *
     * <ul>
     *   <li>0 (自动): 按 L1 -> L2 顺序探测, 用第一个可用的 (binder 通路可用时不会走到这里);</li>
     *   <li>1 (强制 L1): {@code setDisabled} + hook {@code setWakeLockDisabledStateLocked},
     *       面向没有 {@code mIsFrozen} 的 Android 13–15;</li>
     *   <li>2 (强制 L2): 从 {@code mWakeLocks} 摘除并用原 IBinder token 重建, 兜底任何版本.</li>
     * </ul>
     *
     * <p>手改 JSON 测试时配合 {@code wakeLockManagementEnabled=true} 使用. 写成非法值按 0 处理.
     */
    public int wakeLockStrategy = WAKE_LOCK_STRATEGY_AUTO;

    public static final int WAKE_LOCK_STRATEGY_AUTO = 0;
    public static final int WAKE_LOCK_STRATEGY_L1 = 1;
    public static final int WAKE_LOCK_STRATEGY_L2 = 2;

    /**
     * 校正后的网速豁免阈值 (KB/s); {@code <= 0} 表示关闭网速豁免.
     *
     * <p>为什么在读取处 clamp 而不是在反序列化时改字段: 配置对象是 App 与 system_server
     * 共享的可写快照, 顺手改字段会掩盖用户的错误输入; 而读取方每 2 秒都会读一次,
     * 在读取处统一校正最省事, 也不会让「负数」这种非法值漏进冻结判断.
     */
    public int effectiveNetworkSpeedThresholdKbps() {
        if (networkSpeedThresholdKbps < 0)
            return 0;
        return networkSpeedThresholdKbps;
    }
}
