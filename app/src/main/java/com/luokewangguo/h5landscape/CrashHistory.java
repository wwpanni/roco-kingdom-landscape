package com.luokewangguo.h5landscape;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;

import java.util.List;

/**
 * 根据上一次运行是否异常退出，维护自动画质/渲染方式的降档与恢复。
 *
 * <p>Android 11+ 读取系统记录的进程退出原因；更老的系统退回使用
 * “上次运行是否写了正常退出标记”的粗略判断。</p>
 */
final class CrashHistory {
    private CrashHistory() {
    }

    static void evaluateOnStart(Context context, BridgeState state) {
        boolean evaluated = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                ActivityManager manager = (ActivityManager) context
                        .getApplicationContext()
                        .getSystemService(Context.ACTIVITY_SERVICE);
                if (manager != null) {
                    List<ApplicationExitInfo> entries = manager
                            .getHistoricalProcessExitReasons(context.getPackageName(), 0, 10);
                    long lastProcessed = state.getLastExitTimestamp();
                    ApplicationExitInfo latest = null;
                    for (ApplicationExitInfo info : entries) {
                        if (info == null || info.getTimestamp() <= lastProcessed) {
                            continue;
                        }
                        if (latest == null || info.getTimestamp() > latest.getTimestamp()) {
                            latest = info;
                        }
                    }
                    if (latest != null) {
                        state.setLastExitTimestamp(latest.getTimestamp());
                        int reason = latest.getReason();
                        boolean crashed = reason == ApplicationExitInfo.REASON_CRASH
                                || reason == ApplicationExitInfo.REASON_CRASH_NATIVE
                                || reason == ApplicationExitInfo.REASON_SIGNALED
                                || reason == ApplicationExitInfo.REASON_ANR;
                        if (crashed) {
                            if (state.isAutoQualityEnabled()) {
                                state.recordCrash();
                                state.log("检测到上次异常退出(reason=" + reason
                                        + ")，自动画质档位=" + state.getPixelLevel()
                                        + "，渲染档位=" + state.getRendererTier());
                            } else {
                                state.log("检测到上次异常退出(reason=" + reason
                                        + ")，自动画质保护已关闭，不调整画质");
                            }
                        } else {
                            if (state.isAutoQualityEnabled()) {
                                state.recordCleanRun();
                            }
                        }
                    }
                    evaluated = true;
                }
            } catch (Exception exception) {
                state.log("读取历史退出原因失败: " + exception.getClass().getSimpleName());
            }
        }
        if (!evaluated) {
            if (state.isRunActive()) {
                if (state.isAutoQualityEnabled()) {
                    state.recordCrash();
                    state.log("上次运行未正常退出，自动画质档位=" + state.getPixelLevel());
                } else {
                    state.log("上次运行未正常退出，自动画质保护已关闭，不调整画质");
                }
            } else {
                if (state.isAutoQualityEnabled()) {
                    state.recordCleanRun();
                }
            }
        }
        state.setRunActive(true);
    }
}
