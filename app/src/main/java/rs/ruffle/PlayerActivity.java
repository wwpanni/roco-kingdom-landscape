package rs.ruffle;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.androidgamesdk.GameActivity;

import com.luokewangguo.h5landscape.R;
import com.luokewangguo.h5landscape.UpdateManager;
import com.luokewangguo.h5landscape.UpdateSource;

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
    private native void nativeTouchDown(double x, double y);
    private native void nativeTouchMove(double x, double y);
    private native void nativeTouchUp(double x, double y);

    @SuppressWarnings("unused")
    private long eventLoopHandle;

    private int[] loc = new int[2];

    private String flashVars = "";
    private TextView statusView;
    private final StringBuilder statusLines = new StringBuilder();
    private Dialog menuDialog;
    private int renderLevel = 0;
    private boolean fitDisplay = false;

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
        int height = 560 * scale;
        int width = 960 * scale;
        if (fitDisplay) {
            DisplayMetrics metrics = getResources().getDisplayMetrics();
            float screenAspect = Math.max(metrics.widthPixels, metrics.heightPixels)
                    / (float) Math.min(metrics.widthPixels, metrics.heightPixels);
            width = (int) (height * screenAspect);
        }
        mSurfaceView.getHolder().setFixedSize(width, height);
    }

    /** GameActivity 的 onKeyDown 会消费返回键，必须在这里拦截。 */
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

    /** 直接接管 Surface 触摸，避免 GameActivity 的输入队列在 60FPS 循环下丢失事件。 */
    @Override
    public boolean dispatchTouchEvent(MotionEvent event) {
        if (mSurfaceView == null || menuDialog != null && menuDialog.isShowing()) {
            return super.dispatchTouchEvent(event);
        }
        mSurfaceView.getLocationInWindow(loc);
        int viewW = mSurfaceView.getWidth();
        int viewH = mSurfaceView.getHeight();
        if (viewW <= 0 || viewH <= 0) {
            return super.dispatchTouchEvent(event);
        }
        android.graphics.Rect frame = mSurfaceView.getHolder().getSurfaceFrame();
        int stageW = frame.width() > 0 ? frame.width() : viewW;
        int stageH = frame.height() > 0 ? frame.height() : viewH;
        float x = (event.getX() - loc[0]) * stageW / (float) viewW;
        float y = (event.getY() - loc[1]) * stageH / (float) viewH;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                nativeTouchDown(x, y);
                break;
            case MotionEvent.ACTION_MOVE:
                nativeTouchMove(x, y);
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                nativeTouchUp(x, y);
                break;
            default:
                break;
        }
        return true;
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

    private void dismissMenu() {
        if (menuDialog != null) {
            menuDialog.dismiss();
            menuDialog = null;
        }
    }

    private void showGameMenu() {
        if (menuDialog != null && menuDialog.isShowing()) {
            return;
        }
        View content = getLayoutInflater().inflate(R.layout.dialog_game_menu, null);
        Dialog dialog = new Dialog(this, R.style.Theme_RocoLandscape_GameMenu);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d -> {
            if (menuDialog == d) {
                menuDialog = null;
            }
        });

        TextView versionView = content.findViewById(R.id.game_menu_version);
        try {
            String version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            versionView.setText(getString(R.string.menu_version_badge, version));
        } catch (Exception ignored) {
        }
        content.findViewById(R.id.game_menu_close).setOnClickListener(v -> dialog.dismiss());
        ((TextView) content.findViewById(R.id.game_menu_primary_header))
                .setText(R.string.menu_section_update_display);
        ((TextView) content.findViewById(R.id.game_menu_note))
                .setText(R.string.menu_live_apply_note);

        LinearLayout primary = content.findViewById(R.id.game_menu_primary_rows);
        LinearLayout secondary = content.findViewById(R.id.game_menu_secondary_rows);

        addMenuRow(primary, getString(R.string.menu_check_update), null, false, () -> {
            dismissMenu();
            startActivity(new Intent(this, com.luokewangguo.h5landscape.MainActivity.class)
                    .putExtra("check_update", true));
        });

        String sourceLabel = getString(new UpdateManager(getApplication()).getPreferredSource().labelResId);
        addMenuRow(primary, getString(R.string.menu_update_source_title), sourceLabel, false,
                this::showUpdateSourceDialog);

        addMenuRow(primary, getString(R.string.menu_render_title), renderLabel(), false,
                this::showRenderDialog);
        addMenuRow(primary, getString(R.string.menu_display_title),
                getString(fitDisplay ? R.string.display_fit : R.string.display_stretch), false,
                this::showDisplayDialog);

        addMenuRow(secondary, getString(R.string.menu_reload_ruffle), null, false, () -> {
            dismissMenu();
            reloadGame();
        });
        addMenuRow(secondary, getString(R.string.menu_relogin), null, false, () -> {
            dismissMenu();
            getSharedPreferences("roco_classic_bridge", MODE_PRIVATE)
                    .edit().remove("session_tokens_v1").apply();
            startActivity(new Intent(this, com.luokewangguo.h5landscape.MainActivity.class));
            finishAffinity();
        });
        addMenuRow(secondary, getString(R.string.menu_exit), null, true, () -> {
            dismissMenu();
            finishAffinity();
        });

        menuDialog = dialog;
        showStyledDialog(dialog, content);
    }

    private String renderLabel() {
        return getString(renderLevel == 0 ? R.string.render_performance
                : (renderLevel == 1 ? R.string.render_balanced : R.string.render_high));
    }

    private void showStyledDialog(Dialog dialog, View content) {
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(0.68f);
        }
        dialog.show();
        window = dialog.getWindow();
        if (window == null) {
            return;
        }
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        int width = Math.min((int) (metrics.widthPixels * 0.9f), dp(720));
        int maxHeight = (int) (metrics.heightPixels * 0.86f);
        content.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.UNSPECIFIED);
        int height = Math.min(content.getMeasuredHeight(), maxHeight);
        window.setLayout(width, height);
    }

    private void addMenuRow(LinearLayout container, String title, String value,
                            boolean danger, Runnable action) {
        View row = getLayoutInflater().inflate(R.layout.item_game_menu_action, container, false);
        TextView titleView = row.findViewById(R.id.game_menu_action_title);
        TextView valueView = row.findViewById(R.id.game_menu_action_value);
        TextView chevronView = row.findViewById(R.id.game_menu_action_chevron);
        titleView.setText(title);
        if (danger) {
            titleView.setTextColor(getColor(R.color.menu_danger));
            chevronView.setTextColor(getColor(R.color.menu_danger));
        }
        if (value != null && !value.isEmpty()) {
            valueView.setText(value);
            valueView.setVisibility(View.VISIBLE);
        } else {
            valueView.setVisibility(View.GONE);
        }
        row.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        params.bottomMargin = dp(4);
        container.addView(row, params);
    }

    private void showUpdateSourceDialog() {
        final UpdateSource[] sources = UpdateSource.values();
        String[] labels = new String[sources.length];
        for (int i = 0; i < sources.length; i++) {
            labels[i] = getString(sources[i].labelResId);
        }
        final int[] current = {new UpdateManager(getApplication()).getPreferredSource().ordinal()};
        showStyledChoice(getString(R.string.menu_update_source_title), labels, current[0], which -> {
            new UpdateManager(getApplication()).setPreferredSource(sources[which]);
            showGameMenu();
        });
    }

    private void showRenderDialog() {
        final String[] options = {"流畅（1.0x）", "清晰（1.5x）", "高清（2.0x）"};
        showStyledChoice(getString(R.string.menu_render_title), options, renderLevel, which -> {
            renderLevel = which;
            applyRenderSize();
            showGameMenu();
        });
    }

    private void showDisplayDialog() {
        final String[] options = {
                getString(R.string.display_stretch), getString(R.string.display_fit)
        };
        showStyledChoice(getString(R.string.menu_display_title), options, fitDisplay ? 1 : 0, which -> {
            fitDisplay = which == 1;
            applyRenderSize();
            showGameMenu();
        });
    }

    private interface ChoiceListener {
        void onSelect(int index);
    }

    private void showStyledChoice(String title, String[] options, int selected, ChoiceListener listener) {
        dismissMenu();
        View content = getLayoutInflater().inflate(R.layout.dialog_game_menu, null);
        Dialog dialog = new Dialog(this, R.style.Theme_RocoLandscape_GameMenu);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d -> {
            if (menuDialog == d) {
                menuDialog = null;
            }
        });
        ((TextView) content.findViewById(R.id.game_menu_title)).setText(title);
        content.findViewById(R.id.game_menu_version).setVisibility(View.GONE);
        ((TextView) content.findViewById(R.id.game_menu_subtitle))
                .setText(R.string.choice_render_subtitle);
        content.findViewById(R.id.game_menu_close).setOnClickListener(v -> dialog.dismiss());
        LinearLayout primary = content.findViewById(R.id.game_menu_primary_rows);
        content.findViewById(R.id.game_menu_secondary_column).setVisibility(View.GONE);
        for (int i = 0; i < options.length; i++) {
            final int index = i;
            String value = i == selected ? "✓" : "";
            addMenuRow(primary, options[i], value, false, () -> {
                dialog.dismiss();
                listener.onSelect(index);
            });
        }
        menuDialog = dialog;
        showStyledDialog(dialog, content);
    }

    private void reloadGame() {
        Intent intent = getIntent();
        if (intent == null) {
            intent = new Intent(this, PlayerActivity.class);
        }
        finish();
        startActivity(intent);
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP,
                value, getResources().getDisplayMetrics());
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
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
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
            if (status.startsWith("FPS ")) {
                statusView.setText(status);
                statusView.setVisibility(View.VISIBLE);
                return;
            }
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
