package nep.timeline.cirno.utils;

import java.util.Set;

/**
 * 系统应用的「硬保护」名单.
 *
 * <p>允许用户冻结系统应用是高危功能: 冻结 SystemUI / Settings / telephony provider 这类进程会让
 * 整机不可用, 而且冻住之后没有任何安全路径能把它叫醒. 所以即使打开了「显示系统软件」并在
 * 应用面板里显式允许, 下面这些包也永远不允许冻结.
 *
 * <p>判断分两类:
 * <ul>
 *     <li>精确包名: 系统框架 / 桌面 / 设置 / 电话 / 权限控制器 / 输入法相关;</li>
 *     <li>按前缀: 所有 `com.android.providers.*` / `com.google.android.providers.*` ——
 *         ContentProvider 被冻住会让调用方一直等, 表现就是「打开文件选择器 / 相册卡死」.</li>
 * </ul>
 */
public final class SystemAppGuard {
    private static final Set<String> HARD_BLOCKED = Set.of(
            "android",
            "com.android.systemui",
            "com.android.settings",
            "com.android.phone",
            "com.android.shell",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.providers.settings",
            "com.android.providers.telephony",
            "com.android.providers.contacts",
            "com.android.providers.media",
            "com.android.launcher3",
            "com.google.android.apps.nexuslauncher"
    );

    private SystemAppGuard() {
    }

    /** 这个包是否属于「无论如何都不允许冻结」的系统关键组件. */
    public static boolean isHardBlocked(String packageName) {
        if (packageName == null || packageName.isEmpty())
            return true;
        if (HARD_BLOCKED.contains(packageName))
            return true;
        return packageName.startsWith("com.android.providers.")
                || packageName.startsWith("com.google.android.providers.");
    }
}
