package nep.timeline.cirno.utils;

import android.os.Process;

import nep.timeline.cirno.services.FreezerBridge;

import java.nio.file.Files;
import java.nio.file.Paths;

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
        // 先冻 binder, 后写 cgroup. 顺序反过来时目标进程已被挂起, BINDER_FREEZE 无法排空
        // 在途同步事务, 内核会返回 -EAGAIN; 而且 binder 冻结是进 cgroup 之前必须完成的.
        FreezerBridge.setFrozen(pid, true);
        return writeFrozen(uid, pid, 1);
    }

    /**
     * 解冻进程.
     *
     * @return true 表示写 cgroup.freeze 成功
     */
    public static boolean thaw(int uid, int pid) {
        // 先解 cgroup, 后解 binder: 让进程恢复调度能力再放行积压的异步事务, 否则唤醒瞬间
        // 会把冻结期间积压的 oneway 事务一次性灌进尚未被调度的进程里.
        boolean ok = writeFrozen(uid, pid, 0);
        FreezerBridge.setFrozen(pid, false);
        return ok;
    }
}
