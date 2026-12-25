package nep.timeline.cirno.utils;

import android.os.Process;

import java.nio.file.Files;
import java.nio.file.Paths;

import nep.timeline.cirno.services.FreezerBridge;

public class FrozenRW {
    public static final String cgroupV2 = "/sys/fs/cgroup";
    private static final boolean cgroupV2SysAppIsolated;

    static {
        String path = "/sys/fs/cgroup/uid_1000/cgroup.freeze";
        cgroupV2SysAppIsolated = !Files.exists(Paths.get(path));
    }

    private static boolean writeFrozen(int uid, int pid, int frozenState) {
        if (!cgroupV2SysAppIsolated)
            return RWUtils.writeFrozen(cgroupV2 + "/uid_" + uid + "/pid_" + pid + "/cgroup.freeze", frozenState);

        if (uid < Process.FIRST_APPLICATION_UID)
            return RWUtils.writeFrozen(cgroupV2 + "/system/uid_" + uid + "/pid_" + pid + "/cgroup.freeze", frozenState);
        return RWUtils.writeFrozen(cgroupV2 + "/apps/uid_" + uid + "/pid_" + pid + "/cgroup.freeze", frozenState);
    }

    /**
     * 冻结进程.
     *
     * @return true 表示写 cgroup.freeze 成功 (进程可能已退出时会返回 false)
     */
    public static boolean frozen(int uid, int pid) {
        // 先通知 binder driver，再冻结 cgroup，令系统服务（尤其 PowerManagerService）
        // 得知进程冻结并禁用其 wakelock。bridge 不可用时仍退化为原 cgroup 路径。
        boolean binderFrozen = FreezerBridge.setFrozen(pid, true);
        if (!binderFrozen && FreezerBridge.isRequired())
            return false;
        boolean ok = writeFrozen(uid, pid, 1);
        if (!ok)
            FreezerBridge.setFrozen(pid, false);
        return ok;
    }

    /**
     * 解冻进程.
     *
     * @return true 表示写 cgroup.freeze 成功
     */
    public static boolean thaw(int uid, int pid) {
        // 先恢复调度，再放行 binder 队列。
        boolean ok = writeFrozen(uid, pid, 0);
        FreezerBridge.setFrozen(pid, false);
        return ok;
    }
}
