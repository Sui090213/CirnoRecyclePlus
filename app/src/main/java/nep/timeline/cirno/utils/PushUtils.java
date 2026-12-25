package nep.timeline.cirno.utils;

import android.content.ComponentName;
import android.content.Intent;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import nep.timeline.cirno.services.ActivityManagerService;
import nep.timeline.cirno.services.FreezerService;

/**
 * 推送相关 action 的识别.
 *
 * <p>为什么需要单独处理: 后台应用被冻结后，FCM 广播到达时如果系统直接投递，广播会停在
 * 冻结进程的 Binder 队列里，表现为「推送收不到 / 亮屏或打开应用后才收到」。所以收到推送
 * 广播时要先把目标应用解冻，并给它一个足够长的「投递窗口」拉取正文 / 重建连接，再重新冻结。
 *
 * <p>除了 Google FCM，这里也覆盖 UnifiedPush、魅族 / 华为 / 小米 / vivo / OPPO 厂商推送，
 * 这些通道的 action 各不相同，但都走「广播唤醒应用」同一条路。
 */
public final class PushUtils {
    /**
     * 推送唤醒后的保活窗口 (毫秒).
     *
     * <p>取 15 秒: 足够应用处理广播、启动 service、拉取消息正文；又不会让后台应用长期不冻结.
     */
    public static final long PUSH_HOLD_MS = 15_000L;

    private static final String[] PUSH_ACTIONS = {
            "com.google.android.c2dm.intent.RECEIVE",
            "com.google.android.c2dm.intent.REGISTRATION",
            "com.google.android.intent.action.GCM_RECONNECT",
            "com.google.android.gms.gcm.ACTION_TASK_READY",
            "org.unifiedpush.android.connector.MESSAGE",
            "com.meizu.flyme.push.intent.MESSAGE",
            "com.huawei.android.push.intent.RECEIVE",
            "com.huawei.intent.action.PUSH",
            "com.xiaomi.mipush.RECEIVE_MESSAGE",
            "com.xiaomi.mipush.MESSAGE_ARRIVED",
            "com.vivo.pushclient.action.RECEIVE",
            "com.oppo.push.intent.MESSAGE",
            "com.igexin.sdk.action.pushmanager",
    };

    private PushUtils() {
    }

    private static final int SENDER_CACHE_MAX = 128;
    private static final long SENDER_CACHE_MS = 300_000L;
    private static final java.util.Set<String> SYSTEM_PUSH_SENDERS = java.util.Set.of(
            "com.google.android.gms", "com.google.android.gsf", "com.huawei.hwid",
            "com.xiaomi.xmsf", "com.vivo.vms", "com.oppo.rom");
    private static final ExecutorService WARM_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "Cirno-PushWarmUp");
        thread.setDaemon(true);
        return thread;
    });
    private static final Map<String, Long> TRUSTED_SENDERS = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
            return size() > SENDER_CACHE_MAX;
        }
    };
    private static final Map<String, Integer> TRUSTED_SENDER_UIDS = new LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Integer> eldest) {
            return size() > SYSTEM_PUSH_SENDERS.size();
        }
    };

    /** Verify known push action sender identity before honoring a wakeup. */
    public static boolean isTrustedPush(Object source, Intent intent) {
        if (intent == null || !isPushAction(intent.getAction())) return false;
        String sender = stringField(source, "callerPackage");
        if (sender == null) sender = stringField(source, "callingPackage");
        if (sender == null) {
            try { sender = ActivityManagerService.getContext() == null ? null : ActivityManagerService.getContext().getPackageManager().getNameForUid(Binder.getCallingUid()); }
            catch (Throwable ignored) { }
        }
        if (sender == null) return false;
        // Only the known platform push packages can enter the trusted cache. This prevents an
        // arbitrary app that happens to share the platform signature from creating cache entries.
        if (!SYSTEM_PUSH_SENDERS.contains(sender)) return false;
        long now = android.os.SystemClock.elapsedRealtime();
        Object recordedUid = field(source, "callingUid");
        if (!(recordedUid instanceof Integer)) recordedUid = field(source, "callerUid");
        if (!(recordedUid instanceof Integer)) return false;
        int callerUid = (Integer) recordedUid;
        String cacheKey = sender + "#" + callerUid;
        synchronized (TRUSTED_SENDERS) { Long until = TRUSTED_SENDERS.get(cacheKey); if (until != null && until >= now) return true; }
        Integer warmedUid;
        synchronized (TRUSTED_SENDER_UIDS) { warmedUid = TRUSTED_SENDER_UIDS.get(sender); }
        if (warmedUid != null && warmedUid == callerUid) {
            synchronized (TRUSTED_SENDERS) { TRUSTED_SENDERS.put(cacheKey, now + SENDER_CACHE_MS); }
            return true;
        }
        Context context = ActivityManagerService.getContext();
        if (context == null) return false;
        boolean trusted = false;
        try {
            PackageManager pm = context.getPackageManager();
            int knownUid = pm.getApplicationInfo(sender, 0).uid;
            trusted = callerUid == knownUid;
            if (trusted) synchronized (TRUSTED_SENDER_UIDS) { TRUSTED_SENDER_UIDS.put(sender, knownUid); }
        } catch (Throwable ignored) { }
        if (trusted) synchronized (TRUSTED_SENDERS) { TRUSTED_SENDERS.put(cacheKey, now + SENDER_CACHE_MS); }
        return trusted;
    }

    private static String stringField(Object object, String field) {
        try { Object value = object == null ? null : nep.timeline.cirno.reflect.CakeReflection.getObjectField(object, field); return value instanceof String ? (String) value : null; }
        catch (Throwable ignored) { return null; }
    }

    private static Object field(Object object, String name) {
        try { return object == null ? null : nep.timeline.cirno.reflect.CakeReflection.getObjectField(object, name); }
        catch (Throwable ignored) { return null; }
    }

    public static boolean isTrustedPush(Object[] args, Intent intent) {
        if (args == null) return false;
        for (Object arg : args) if (arg != null && !(arg instanceof Intent)
                && arg.getClass().getName().endsWith("BroadcastRecord")) return isTrustedPush(arg, intent);
        return false;
    }

    /** Resolves only the fixed system push packages; never invokes thaw or freezer handling. */
    public static void warmUp() {
        WARM_EXECUTOR.execute(() -> {
            Context context = ActivityManagerService.getContext();
            if (context == null) return;
            PackageManager pm = context.getPackageManager();
            for (String sender : SYSTEM_PUSH_SENDERS) {
                try {
                    int uid = pm.getApplicationInfo(sender, 0).uid;
                    synchronized (TRUSTED_SENDER_UIDS) { TRUSTED_SENDER_UIDS.put(sender, uid); }
                } catch (Throwable ignored) { }
            }
        });
    }

    /** Asynchronous target-package wakeup. Call only after isTrustedPush succeeds. */
    public static void wakeTarget(String packageName) {
        if (packageName != null && !packageName.isEmpty())
            WARM_EXECUTOR.execute(() -> FreezerService.temporaryUnfreezeIfNeedByPackage(packageName, "MESSAGE PUSH", PUSH_HOLD_MS));
    }

    /** 是否是推送类 action. */
    public static boolean isPushAction(String action) {
        if (action == null || action.isEmpty())
            return false;

        // FCM / 旧版 GCM 的 action 以 ".android.c2dm.intent.RECEIVE" 结尾,
        // 不同应用前缀不一样 (com.google.android.c2dm / com.example.android.c2dm 等).
        if (action.endsWith(".android.c2dm.intent.RECEIVE"))
            return true;

        for (String pushAction : PUSH_ACTIONS) {
            if (pushAction.equals(action))
                return true;
        }

        return action.startsWith("com.google.android.c2dm.intent.")
                || action.startsWith("com.google.firebase.messaging.");
    }

    /** 取广播 / 服务的目标包名 (显式组件优先, 其次 setPackage). */
    public static String packageOf(Intent intent) {
        if (intent == null)
            return null;
        ComponentName component = intent.getComponent();
        if (component != null)
            return component.getPackageName();
        return intent.getPackage();
    }
}
