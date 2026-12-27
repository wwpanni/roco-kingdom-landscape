package com.luokewangguo.h5landscape;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.json.JSONObject;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.Locale;

/**
 * 云玩模式：连接 Linux Docker 中的原版 Flash 容器，显示画面并回传触摸。
 */
public class CloudActivity extends Activity {
    private static final String TAG = "RocoCloud";
    private static final String PREFS = "roco_cloud";
    private static final String KEY_URL = "server_url";
    private static final String KEY_TOKEN = "server_token";
    private static final String DEFAULT_TOKEN = "roco";

    private SharedPreferences prefs;
    private ImageView screen;
    private TextView statusView;
    private WebSocketClient client;
    private final Handler main = new Handler(Looper.getMainLooper());
    private int stageW = 960;
    private int stageH = 560;
    private boolean connected = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN,
                WindowManager.LayoutParams.FLAG_FULLSCREEN);
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);
        screen = new ImageView(this);
        screen.setScaleType(ImageView.ScaleType.FIT_XY);
        root.addView(screen, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        statusView = new TextView(this);
        statusView.setTextColor(0xFFFFFFFF);
        statusView.setTextSize(12);
        statusView.setBackgroundColor(0xAA000000);
        statusView.setPadding(10, 10, 10, 10);
        root.addView(statusView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        setContentView(root);

        screen.setOnTouchListener(this::onTouch);
        if (prefs.getString(KEY_URL, "").isEmpty()) {
            showSettings(true);
        } else {
            connect();
        }
    }

    private void status(String text) {
        main.post(() -> statusView.setText(text));
    }

    private void connect() {
        String url = prefs.getString(KEY_URL, "").trim();
        String token = prefs.getString(KEY_TOKEN, DEFAULT_TOKEN).trim();
        if (token.isEmpty()) {
            token = DEFAULT_TOKEN;
        }
        final String authToken = token;
        if (url.isEmpty()) {
            showSettings(true);
            return;
        }
        disconnect();
        String savedTokens = readSavedTokens();
        status("连接中… " + url);
        try {
            client = new WebSocketClient(new URI(url)) {
                @Override
                public void onOpen(ServerHandshake handshake) {
                    send("AUTH " + authToken);
                    if (!savedTokens.isEmpty()) {
                        send("LOGIN " + savedTokens);
                    }
                    main.post(() -> connected = true);
                }

                @Override
                public void onMessage(String message) {
                    if (message.startsWith("READY")) {
                        String[] parts = message.split(" ");
                        if (parts.length >= 3) {
                            stageW = Integer.parseInt(parts[1]);
                            stageH = Integer.parseInt(parts[2]);
                        }
                        status("已连接 " + stageW + "x" + stageH);
                    } else if (message.equals("BAD_TOKEN")) {
                        status("令牌错误");
                        Toast.makeText(CloudActivity.this, "访问令牌错误", Toast.LENGTH_SHORT).show();
                    } else if (message.equals("LOGIN_OK")) {
                        status("已登录，正在载入游戏…");
                    }
                }

                @Override
                public void onMessage(ByteBuffer bytes) {
                    byte[] data = new byte[bytes.remaining()];
                    bytes.get(data);
                    Bitmap bitmap = BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (bitmap != null) {
                        main.post(() -> screen.setImageBitmap(bitmap));
                    }
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    main.post(() -> {
                        connected = false;
                        status("已断开，点返回键重连");
                    });
                }

                @Override
                public void onError(Exception ex) {
                    Log.w(TAG, "ws error", ex);
                    main.post(() -> status("连接失败：" + ex.getMessage()));
                }
            };
            client.connect();
        } catch (Exception e) {
            status("地址无效：" + e.getMessage());
        }
    }

    private void disconnect() {
        if (client != null) {
            try {
                client.closeBlocking();
            } catch (Exception ignored) {
            }
            client = null;
        }
        connected = false;
    }

    private String readSavedTokens() {
        try {
            JSONObject root = new JSONObject(new BridgeState(getApplication()).buildRuntimeJson());
            return root.optJSONObject("tokens").toString();
        } catch (Exception e) {
            return "";
        }
    }

    private boolean onTouch(View v, MotionEvent event) {
        if (!connected || client == null) {
            return false;
        }
        int w = screen.getWidth();
        int h = screen.getHeight();
        if (w <= 0 || h <= 0) {
            return false;
        }
        float x = event.getX() * stageW / w;
        float y = event.getY() * stageH / h;
        String action;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                action = "down";
                break;
            case MotionEvent.ACTION_MOVE:
                action = "move";
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                action = "up";
                break;
            default:
                return false;
        }
        client.send(String.format(Locale.US, "TOUCH %s %.0f %.0f", action, x, y));
        return true;
    }

    @Override
    public void onBackPressed() {
        new AlertDialog.Builder(this)
                .setTitle("洛克王国云玩")
                .setItems(new String[]{"重新连接", "服务器设置", "返回主界面"}, (d, which) -> {
                    if (which == 0) {
                        connect();
                    } else if (which == 1) {
                        showSettings(false);
                    } else {
                        finish();
                    }
                })
                .setNegativeButton("继续游戏", null)
                .show();
    }

    private void showSettings(boolean firstRun) {
        FrameLayout layout = new FrameLayout(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        layout.setPadding(pad, pad, pad, pad);
        EditText urlInput = new EditText(this);
        urlInput.setHint("ws://飞牛NAS的IP:8765 或 wss://你的域名");
        urlInput.setText(prefs.getString(KEY_URL, ""));
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.addView(urlInput);
        layout.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("云玩服务器地址")
                .setMessage("只需填写飞牛 NAS 的地址，登录信息会自动同步")
                .setView(layout)
                .setPositiveButton("保存并连接", (d, w) -> {
                    String url = urlInput.getText().toString().trim();
                    prefs.edit().putString(KEY_URL, url).putString(KEY_TOKEN, DEFAULT_TOKEN).apply();
                    connect();
                })
                .setNegativeButton(firstRun ? "稍后" : "取消", null)
                .show();
    }

    @Override
    protected void onDestroy() {
        disconnect();
        super.onDestroy();
    }
}
