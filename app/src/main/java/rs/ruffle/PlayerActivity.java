package rs.ruffle;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.util.Log;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;

import com.google.androidgamesdk.GameActivity;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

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
    private int renderLevel = 0;

    @Override
    protected void onCreateSurfaceView() {
        super.onCreateSurfaceView();
        applyRenderSize();
    }

    private void applyRenderSize() {
        if (mSurfaceView == null) {
            return;
        }
        // 以 960x560 为基准，按清晰度档位放大渲染分辨率，由系统缩放到全屏。
        int scale = renderLevel == 0 ? 1 : (renderLevel == 1 ? 3 : 4);
        mSurfaceView.getHolder().setFixedSize(960 * scale, 560 * scale);
    }

    /**
     * GameActivity 的 onKeyDown 会把返回键交给 native 并消费掉，导致 onBackPressed 不触发。
     * 这里直接拦截返回键，弹出游戏菜单。
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                showGameMenu();
            }
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        showGameMenu();
    }

    private void showGameMenu() {
        final String[] labels = {
                "检查更新",
                "清晰度：" + (renderLevel == 0 ? "流畅（1.0x）"
                        : (renderLevel == 1 ? "清晰（1.5x）" : "高清（2.0x）")),
                "清理内存并重新加载",
                "重新登录",
                "退出游戏"
        };
        new AlertDialog.Builder(this)
                .setTitle("洛克王国经典版")
                .setItems(labels, (dialog, which) -> {
                    switch (which) {
                        case 0:
                            startActivity(new Intent(this, com.luokewangguo.h5landscape.MainActivity.class)
                                    .putExtra("check_update", true));
                            break;
                        case 1:
                            showRenderDialog();
                            break;
                        case 2:
                            reloadGame();
                            break;
                        case 3:
                            getSharedPreferences("roco_classic_bridge", MODE_PRIVATE)
                                    .edit().remove("session_tokens_v1").apply();
                            startActivity(new Intent(this, com.luokewangguo.h5landscape.MainActivity.class));
                            finishAffinity();
                            break;
                        case 4:
                            finishAffinity();
                            break;
                    }
                })
                .setNegativeButton("继续游戏", null)
                .show();
    }

    private void showRenderDialog() {
        final String[] options = {"流畅（1.0x）", "清晰（1.5x）", "高清（2.0x）"};
        new AlertDialog.Builder(this)
                .setTitle("清晰度")
                .setSingleChoiceItems(options, renderLevel, (dialog, which) -> {
                    renderLevel = which;
                    applyRenderSize();
                    dialog.dismiss();
                })
                .show();
    }

    private void reloadGame() {
        Intent intent = getIntent();
        if (intent == null) {
            intent = new Intent(this, PlayerActivity.class);
        }
        finish();
        startActivity(intent);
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
        statusView.postDelayed(() -> statusView.setVisibility(View.GONE), 8000);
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
                statusView.setVisibility(View.VISIBLE);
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
