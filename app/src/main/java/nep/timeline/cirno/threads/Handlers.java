package nep.timeline.cirno.threads;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.Process;

import nep.timeline.cirno.GlobalVars;
import nep.timeline.cirno.log.Log;

public class Handlers {
    public static final Handler alarms = makeHandler("Alarms");
    /**
     * wake lock 冻结 / 解冻.
     *
     * <p>必须与 {@code FreezerService} 的 LOCK 解耦: 解冻路径会在持有 Cirno LOCK 时调用,
     * 而这里要抢 PowerManagerService.mLock, 直接在 LOCK 内同步调用会形成 AB-BA 死锁.
     * 同一串行队列也保证同一应用的 suspend / restore 不会乱序.
     */
    public static final Handler wakelock = makeHandler("WakeLock");
    public static final Handler network = makeHandler("Network");
    public static final Handler audio = makeHandler("Audio");
    public static final Handler location = makeHandler("Location");
    /** 悬浮窗 addWindow / 可见性 / 移除事件: 与 Activity 事件解耦, 避免互相排队. */
    public static final Handler overlay = makeHandler("Overlay");
    public static final Handler rekernel = makeHandler("ReKernel");
    public static final Handler memory = makeHandlerBackground("Memory");
    public static final Handler log = makeHandlerBackground("Log");
    public static final Handler config = makeHandlerBackground("Config");
    /** 运行时状态服务 (冻结状态显示 / 手动进程冻结). */
    public static final Handler runtime = makeHandlerBackground("Runtime");

    public static Handler makeHandlerForeground(String str) {
        return makeHandlerForeground(str, false);
    }

    public static Handler makeHandlerForeground(String str, boolean async) {
        if (async)
            return Handler.createAsync(makeLooperForeground(str));
        else
            return new Handler(makeLooperForeground(str));
    }

    public static Handler makeHandler(String str) {
        return makeHandler(str, false);
    }

    public static Handler makeHandler(String str, boolean async) {
        if (async)
            return Handler.createAsync(makeLooper(str));
        else
            return new Handler(makeLooper(str));
    }

    public static Handler makeHandlerBackground(String str) {
        return makeHandlerBackground(str, false);
    }

    public static Handler makeHandlerBackground(String str, boolean async) {
        if (async)
            return Handler.createAsync(makeLooperBackground(str));
        else return new Handler(makeLooperBackground(str));
    }

    public static Looper makeLooperForeground(String str) {
        HandlerThread handlerThread = new HandlerThread(GlobalVars.TAG + "-" + str, Process.THREAD_PRIORITY_FOREGROUND);
        handlerThread.setUncaughtExceptionHandler((t, e) -> Log.e("线程 " + t.getName() + " 出现异常: " + e));
        handlerThread.start();
        return handlerThread.getLooper();
    }

    public static Looper makeLooperBackground(String str) {
        HandlerThread handlerThread = new HandlerThread(GlobalVars.TAG + "-" + str, Process.THREAD_PRIORITY_BACKGROUND);
        handlerThread.setUncaughtExceptionHandler((t, e) -> Log.e("线程 " + t.getName() + " 出现异常: " + e));
        handlerThread.start();
        return handlerThread.getLooper();
    }

    public static Looper makeLooper(String str) {
        HandlerThread handlerThread = new HandlerThread(GlobalVars.TAG + "-" + str);
        handlerThread.setUncaughtExceptionHandler((t, e) -> Log.e("线程 " + t.getName() + " 出现异常: " + e));
        handlerThread.start();
        return handlerThread.getLooper();
    }
}
