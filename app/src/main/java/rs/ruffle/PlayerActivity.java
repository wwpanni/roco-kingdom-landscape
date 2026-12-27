package rs.ruffle;

import android.content.Intent;
import android.graphics.Color;
import android.content.res.AssetManager;
import android.os.Bundle;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import android.util.Log;
import android.util.TypedValue;
import android.view.SurfaceView;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.app.AlertDialog;

import com.google.androidgamesdk.GameActivity;

/**
 * Android 原生 Ruffle 播放器 Activity。
 * 类名与包名保持 rs.ruffle.PlayerActivity，以直接匹配 libruffle_android.so 的 JNI 符号。
 */
public class PlayerActivity extends GameActivity {
    static {
        System.loadLibrary("ruffle_android");
    }

    public interface CrashCallback {
        void onCrash(String message);
    }

    private static native void nativeInit(CrashCallback callback);

    private native void keydown(String keyTag);
    private native void keyup(String keyTag);
    private native void requestContextMenu();
    private native void runContextMenuCallback(int index);
    private native void clearContextMenu();

    @SuppressWarnings("unused")
    private long eventLoopHandle;

    private int[] loc = new int[2];

    private String flashVars = "";
    private TextView statusView;
    private final StringBuilder statusLines = new StringBuilder();

    @Override
    protected void onCreateSurfaceView() {
        super.onCreateSurfaceView();
        // 固定渲染分辨率为 960x560（与官方舞台一致），由系统缩放到全屏。
        // 避免按手机 3x 像素密度渲染 2600x1200 导致帧率暴跌。
        if (mSurfaceView != null) {
            mSurfaceView.getHolder().setFixedSize(960, 560);
        }
    }

    @Override
    public void onBackPressed() {
        new AlertDialog.Builder(this)
                .setTitle("退出游戏")
                .setMessage("返回主界面？游戏进度可能不会保存。")
                .setPositiveButton("退出游戏", (dialog, which) -> finishAffinity())
                .setNegativeButton("继续游戏", null)
                .show();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Intent intent = getIntent();
        if (intent != null) {
            flashVars = intent.getStringExtra("flash_vars");
            if (flashVars == null) {
                flashVars = "";
            }
        }
        nativeInit(message -> Log.e("RocoRuffle", "Ruffle panic: " + message));
        super.onCreate(savedInstanceState);
        statusView = new TextView(this);
        statusView.setTextColor(Color.WHITE);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusView.setBackgroundColor(Color.parseColor("#AA000000"));
        statusView.setPadding(8, 8, 8, 8);
        FrameLayout overlay = new FrameLayout(this);
        overlay.addView(statusView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        addContentView(overlay, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        statusView.postDelayed(() -> statusView.setVisibility(android.view.View.GONE), 8000);
    }

    @SuppressWarnings("unused")
    private void onNativeStatus(String status) {
        Log.i("RocoRuffle", "status: " + status);
        runOnUiThread(() -> {
            if (statusLines.length() > 0) {
                statusLines.append('\n');
            }
            statusLines.append(status);
            if (statusView != null) {
                statusView.setText(statusLines.toString());
                statusView.setVisibility(android.view.View.VISIBLE);
            }
        });
    }

    @SuppressWarnings("unused")
    private int getSurfaceWidth() {
        return mSurfaceView != null ? mSurfaceView.getWidth() : 0;
    }

    @SuppressWarnings("unused")
    private int getSurfaceHeight() {
        return mSurfaceView != null ? mSurfaceView.getHeight() : 0;
    }

    @SuppressWarnings("unused")
    private int[] getLocInWindow() {
        if (mSurfaceView != null) {
            mSurfaceView.getLocationInWindow(loc);
        }
        return loc;
    }

    @SuppressWarnings("unused")
    private String getSwfUri() {
        Intent intent = getIntent();
        String uri = intent != null ? intent.getStringExtra("swf_uri") : null;
        return uri != null && !uri.isEmpty()
                ? uri : "https://res.17roco.qq.com/main.swf?" + System.currentTimeMillis();
    }

    @SuppressWarnings("unused")
    private byte[] getSwfBytes() {
        return null;
    }

    @SuppressWarnings("unused")
    private byte[] getStoragePatch() {
        try (InputStream in = getAssets().open("roco/SpiritStorageApp.swf")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Exception e) {
            Log.w("RocoRuffle", "read storage patch failed: " + e);
            return null;
        }
    }

    @SuppressWarnings("unused")
    private String getTraceOutput() {
        return null;
    }

    @SuppressWarnings("unused")
    private String getAndroidDataStorageDir() {
        return getApplicationInfo().dataDir;
    }

    @SuppressWarnings("unused")
    private String getFlashVars() {
        return flashVars;
    }

    @SuppressWarnings("unused")
    private String getCookie(String name) {
        Intent intent = getIntent();
        if (intent == null) {
            return null;
        }
        return intent.getStringExtra("cookie_" + name);
    }

    @SuppressWarnings("unused")
    private void showContextMenu(String[] items) {
        Log.d("RocoRuffle", "context menu items=" + items.length);
    }
}
