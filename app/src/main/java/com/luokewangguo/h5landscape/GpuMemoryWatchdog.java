package com.luokewangguo.h5landscape;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Debug;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 轮询本应用的图形内存占用：
 * <ul>
 *     <li>超过软阈值：通知界面降低渲染分辨率；</li>
 *     <li>超过硬阈值：通知界面重载 WebView 释放纹理。</li>
 * </ul>
 */
final class GpuMemoryWatchdog {
    interface Listener {
        void onGpuHigh(int graphicsMb);

        void onGpuCritical(int graphicsMb);
    }

    private static final long FIRST_DELAY_MS = 12000L;
    private static final long MIN_INTERVAL_MS = 8000L;
    private static final long MAX_INTERVAL_MS = 60000L;
    private static final int SOFT_MB = 400;
    private static final int CRITICAL_MB = 460;
    private static final int HITS_NEEDED = 2;
    private static final long HIGH_COOLDOWN_MS = 20000L;
    private static final long CRITICAL_COOLDOWN_MS = 30000L;

    private final Context appContext;
    private final Listener listener;
    private HandlerThread thread;
    private Handler handler;
    private volatile boolean running;
    private long intervalMs = MIN_INTERVAL_MS;
    private int highHits;
    private int criticalHits;
    private long lastHighAt;
    private long lastCriticalAt;
    private int baselineMb = -1;

    GpuMemoryWatchdog(Context context, Listener listener) {
        this.appContext = context.getApplicationContext();
        this.listener = listener;
    }

    void start() {
        if (running) {
            return;
        }
        running = true;
        intervalMs = MIN_INTERVAL_MS;
        highHits = 0;
        criticalHits = 0;
        baselineMb = -1;
        thread = new HandlerThread("roco-gpu-watch");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.postDelayed(poll, FIRST_DELAY_MS);
    }

    void stop() {
        if (!running) {
            return;
        }
        running = false;
        Handler current = handler;
        handler = null;
        if (current != null) {
            current.removeCallbacksAndMessages(null);
        }
        HandlerThread currentThread = thread;
        thread = null;
        if (currentThread != null) {
            currentThread.quitSafely();
        }
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!running) {
                return;
            }
            int graphicsMb = readGraphicsMb(appContext);
            long now = android.os.SystemClock.elapsedRealtime();
            if (baselineMb < 0) {
                baselineMb = graphicsMb;
            } else if (graphicsMb > 0 && graphicsMb < baselineMb) {
                baselineMb = graphicsMb;
            }
            int softThreshold = Math.max(SOFT_MB, baselineMb + 100);
            int criticalThreshold = Math.max(CRITICAL_MB, baselineMb + 180);
            if (graphicsMb >= criticalThreshold) {
                criticalHits++;
                highHits = 0;
                intervalMs = MIN_INTERVAL_MS;
                if (criticalHits >= HITS_NEEDED
                        && now - lastCriticalAt >= CRITICAL_COOLDOWN_MS) {
                    criticalHits = 0;
                    lastCriticalAt = now;
                    listener.onGpuCritical(graphicsMb);
                }
            } else if (graphicsMb >= softThreshold) {
                highHits++;
                criticalHits = 0;
                intervalMs = MIN_INTERVAL_MS;
                if (highHits >= HITS_NEEDED && now - lastHighAt >= HIGH_COOLDOWN_MS) {
                    highHits = 0;
                    lastHighAt = now;
                    listener.onGpuHigh(graphicsMb);
                }
            } else {
                highHits = 0;
                criticalHits = 0;
                intervalMs = Math.min(MAX_INTERVAL_MS, intervalMs + MIN_INTERVAL_MS);
            }
            Handler current = handler;
            if (running && current != null) {
                current.postDelayed(this, intervalMs);
            }
        }
    };

    /**
     * 读取本应用（含可见的同 UID 子进程）的 summary.graphics，单位 MB。
     * 部分设备/内核读不到时返回 0，不影响正常游戏。
     */
    static int readGraphicsMb(Context context) {
        try {
            ActivityManager manager = (ActivityManager) context
                    .getApplicationContext()
                    .getSystemService(Context.ACTIVITY_SERVICE);
            if (manager == null) {
                return 0;
            }
            List<Integer> pids = new ArrayList<>();
            String packageName = context.getPackageName();
            List<ActivityManager.RunningAppProcessInfo> processes =
                    manager.getRunningAppProcesses();
            if (processes != null) {
                for (ActivityManager.RunningAppProcessInfo process : processes) {
                    if (process.processName != null
                            && (process.processName.equals(packageName)
                            || process.processName.startsWith(packageName + ":"))) {
                        pids.add(process.pid);
                    }
                }
            }
            if (pids.isEmpty()) {
                pids.add(Process.myPid());
            }
            int[] pidArray = new int[pids.size()];
            for (int i = 0; i < pids.size(); i++) {
                pidArray[i] = pids.get(i);
            }
            Debug.MemoryInfo[] infos = manager.getProcessMemoryInfo(pidArray);
            long graphicsKb = 0L;
            if (infos != null) {
                for (Debug.MemoryInfo info : infos) {
                    if (info == null) {
                        continue;
                    }
                    Map<String, String> stats = info.getMemoryStats();
                    if (stats == null) {
                        continue;
                    }
                    String graphics = stats.get("summary.graphics");
                    if (graphics != null) {
                        try {
                            graphicsKb += Long.parseLong(graphics);
                        } catch (NumberFormatException ignored) {
                            // 该设备统计值异常，忽略。
                        }
                    }
                }
            }
            return (int) (graphicsKb / 1024L);
        } catch (Exception exception) {
            return 0;
        }
    }
}
