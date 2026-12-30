package com.luokewangguo.h5landscape;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentCallbacks2;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 洛克王国经典 Flash 版（Ruffle）。
 *
 * <p>流程：</p>
 * <ol>
 *     <li>使用 PC 版 QQ 登录页完成 QQ 授权，从登录后的 17roco 页面/URL/Cookie 中提取
 *         angel_uin / angel_key / skey / pskey；</li>
 *     <li>把令牌交给本地 ruffle.html，由 Ruffle 运行官方 main.swf；</li>
 *     <li>Ruffle 对 17roco 域名的 HTTP 请求由 WebViewClient 拦截转发并补 CORS；</li>
 *     <li>经典版使用的原始 TCP Socket 由本地 WebSocket→TCP 桥接承载；遇到未配置的
 *         zone 服务器地址时自动学习并重连。</li>
 * </ol>
 */
public class MainActivity extends Activity {
    private static final String TAG = "RocoClassic";
    private static final String LOGIN_URL = "https://17roco.qq.com/login.html";
    private static final String DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final String JS_LOGIN_BRIDGE = "RocoClassic";
    private static final String JS_RUFFLE_BRIDGE = "RocoRuffleBridge";
    private static final int MODE_INIT = -1;
    private static final int MODE_LOGIN = 0;
    private static final int MODE_RUFFLE = 1;
    private static final long FALLBACK_SCAN_INTERVAL_MS = 1500L;
    private static final long COOKIE_SCAN_INTERVAL_MS = 2500L;
    private static final long LOGIN_RECOVERY_PROMPT_DELAY_MS = 3000L;
    private static final int LOGIN_RETRY_CONNECTIONS = 2;
    private static final int MAX_AUTO_RELOADS = 10;
    private static final int MAX_SESSION_RECOVERIES = 3;
    private static final int REQUEST_INSTALL_PERMISSION = 1002;
    private static final String[] TOKEN_KEYS = {"angel_uin", "angel_key", "skey", "pskey"};
    private static final Pattern MISSING_PROXY_PATTERN = Pattern.compile(
            "Missing WebSocket proxy for host ([^,\\s]+), port (\\d+)");

    private FrameLayout root;
    private BridgeState state;
    private StaticAssetServer assetServer;
    private SocketBridgeServer socketServer;
    private int httpPort;
    private int wsPort;
    private Handler mainHandler;

    private WebView loginWebView;
    private WebView ruffleWebView;
    private int mode = MODE_INIT;
    private boolean destroyed;
    private boolean switching;
    private boolean fallbackPolling;
    private String watcherScript;
    private int autoReloadCount;
    private int sessionRecoveryCount;
    private boolean pendingLearnReload;

    private Dialog menuDialog;
    private Dialog choiceDialog;
    private AlertDialog errorDialog;
    private AlertDialog loginRecoveryDialog;
    private AlertDialog diagnosticsDialog;
    private String diagnosticsJsText = "";
    private String diagnosticsFullText = "";
    private int livePixelBudget;
    private boolean gpuHighToastShown;
    private int loginDirConnections;
    private boolean loginZoneConnected;
    private boolean loginRecoveryCheckScheduled;
    private boolean loginRecoveryPrompted;
    private final Set<String> loggedExternalHosts = new HashSet<>();

    private UpdateManager updateManager;
    private String currentVersionName = "1.1.5";
    private AlertDialog updateAvailableDialog;
    private AlertDialog updateDownloadDialog;
    private UpdateInfo pendingUpdateInfo;
    private ProgressBar updateProgressBar;
    private TextView updateProgressText;
    private GpuMemoryWatchdog gpuWatchdog;
    private final GpuMemoryWatchdog.Listener gpuListener =
            new GpuMemoryWatchdog.Listener() {
                @Override
                public void onGpuHigh(int graphicsMb) {
                    if (mainHandler != null) {
                        mainHandler.post(() -> handleGpuHigh(graphicsMb));
                    }
                }

                @Override
                public void onGpuCritical(int graphicsMb) {
                    if (mainHandler != null) {
                        mainHandler.post(() -> handleGpuCritical(graphicsMb));
                    }
                }
            };

    private final Runnable fallbackScanRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !fallbackPolling || mode != MODE_LOGIN || loginWebView == null) {
                return;
            }
            if (watcherScript != null) {
                loginWebView.evaluateJavascript(watcherScript, null);
            }
            mainHandler.postDelayed(this, FALLBACK_SCAN_INTERVAL_MS);
        }
    };

    private final Runnable cookieScanRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || mode != MODE_LOGIN || switching) {
                return;
            }
            checkCookiesForTokens();
            if (!destroyed && mode == MODE_LOGIN) {
                mainHandler.postDelayed(this, COOKIE_SCAN_INTERVAL_MS);
            }
        }
    };

    private final Runnable loginRecoveryPromptRunnable = new Runnable() {
        @Override
        public void run() {
            loginRecoveryCheckScheduled = false;
            maybeShowLoginRecoveryDialog();
        }
    };

    private final Runnable diagnosticsRefreshRunnable = new Runnable() {
        @Override
        public void run() {
            if (diagnosticsDialog != null && diagnosticsDialog.isShowing()) {
                refreshDiagnostics();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();
        setContentView(R.layout.activity_main);
        root = findViewById(R.id.root_container);
        state = new BridgeState(this);
        mainHandler = new Handler(Looper.getMainLooper());
        CrashHistory.evaluateOnStart(this, state);
        gpuWatchdog = new GpuMemoryWatchdog(getApplicationContext(), gpuListener);
        watcherScript = readAsset("login_token_watcher.js");
        loadAppVersion();
        updateManager = new UpdateManager(this);
        applyImeInsets();
        applyImmersiveMode();

        if (!startBridgeServers()) {
            showErrorDialog(getString(R.string.error_title),
                    getString(R.string.server_start_failed), null);
            return;
        }
        if (state.hasTokens()) {
            state.log("使用已保存的登录会话，跳过 QQ 登录");
            mode = MODE_RUFFLE;
            autoReloadCount = 0;
            sessionRecoveryCount = 0;
            createRuffleWebView();
        } else {
            showLogin();
        }
        checkForUpdates(false);
    }

    private boolean startBridgeServers() {
        try {
            wsPort = findFreePort();
            if (wsPort <= 0) {
                throw new IOException("no free ws port");
            }
            state.setWsPort(wsPort);
            socketServer = new SocketBridgeServer(wsPort, state);
            socketServer.setConnectionListener(this::onBridgeTcpConnected);
            socketServer.start();

            assetServer = new StaticAssetServer(this, state);
            assetServer.start(5000, false);
            httpPort = assetServer.getHttpPort();
            if (httpPort <= 0) {
                throw new IOException("no http port");
            }
            state.log("本地服务已启动 http=127.0.0.1:" + httpPort + " ws=127.0.0.1:" + wsPort);
            return true;
        } catch (Exception exception) {
            state.log("本地服务启动失败: " + exception.getClass().getSimpleName()
                    + " " + exception.getMessage());
            Log.e(TAG, "Unable to start local bridge servers", exception);
            return false;
        }
    }

    private static int findFreePort() {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        } catch (IOException exception) {
            return -1;
        }
    }

    private void onBridgeTcpConnected(String host, int port) {
        if (destroyed || mainHandler == null) {
            return;
        }
        mainHandler.post(() -> handleBridgeTcpConnected(host, port));
    }

    private void handleBridgeTcpConnected(String host, int port) {
        if (destroyed || mode != MODE_RUFFLE || host == null) {
            return;
        }
        String lowerHost = host.trim().toLowerCase(Locale.US);
        if ("dir.17roco.qq.com".equals(lowerHost)) {
            loginZoneConnected = false;
            loginDirConnections++;
            if (!loginRecoveryPrompted && !loginRecoveryCheckScheduled
                    && loginDirConnections >= LOGIN_RETRY_CONNECTIONS) {
                loginRecoveryCheckScheduled = true;
                state.log("检测到目录服务器多次重连，等待后确认登录状态");
                mainHandler.postDelayed(loginRecoveryPromptRunnable,
                        LOGIN_RECOVERY_PROMPT_DELAY_MS);
            }
            return;
        }
        if (lowerHost.startsWith("zone") && lowerHost.endsWith(".17roco.qq.com")) {
            loginZoneConnected = true;
            loginDirConnections = 0;
            loginRecoveryPrompted = false;
            if (loginRecoveryCheckScheduled) {
                mainHandler.removeCallbacks(loginRecoveryPromptRunnable);
                loginRecoveryCheckScheduled = false;
            }
            dismissLoginRecoveryDialog();
        }
    }

    private void maybeShowLoginRecoveryDialog() {
        if (destroyed || isFinishing() || mode != MODE_RUFFLE || loginZoneConnected
                || loginRecoveryPrompted || loginRecoveryDialog != null) {
            return;
        }
        if (menuDialog != null || choiceDialog != null || errorDialog != null
                || updateAvailableDialog != null || updateDownloadDialog != null) {
            return;
        }
        loginRecoveryPrompted = true;
        state.log("服务器选择长时间重试，提示检查登录状态");
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.login_recovery_title)
                .setMessage(R.string.login_recovery_message)
                .setPositiveButton(R.string.login_recovery_relogin,
                        (d, which) -> showLogin())
                .setNegativeButton(R.string.login_recovery_wait, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (loginRecoveryDialog == d) {
                loginRecoveryDialog = null;
            }
        });
        loginRecoveryDialog = dialog;
        dialog.show();
    }

    private void dismissLoginRecoveryDialog() {
        AlertDialog dialog = loginRecoveryDialog;
        loginRecoveryDialog = null;
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    // ---------------------------------------------------------------- window / insets

    @SuppressWarnings("deprecation")
    private void configureWindow() {
        Window window = getWindow();
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        window.setStatusBarColor(Color.TRANSPARENT);
        window.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setStatusBarContrastEnforced(false);
            window.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            window.setAttributes(attrs);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
        }
    }

    private void applyImmersiveMode() {
        applyImmersiveMode(getWindow());
    }

    @SuppressWarnings("deprecation")
    private void applyImmersiveMode(Window window) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false);
            WindowInsetsController controller = window.getInsetsController();
            if (controller != null) {
                controller.setSystemBarsBehavior(
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsets.Type.statusBars()
                        | WindowInsets.Type.navigationBars());
            }
        } else {
            window.getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
    }

    @TargetApi(Build.VERSION_CODES.R)
    private void applyImeInsets() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return;
        }
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int bottom = insets.getInsets(WindowInsets.Type.ime()).bottom;
            if (view.getPaddingBottom() != bottom) {
                view.setPadding(view.getPaddingLeft(), view.getPaddingTop(),
                        view.getPaddingRight(), bottom);
            }
            return insets;
        });
        root.requestApplyInsets();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (loginWebView != null) {
            loginWebView.onResume();
        }
        if (ruffleWebView != null) {
            ruffleWebView.onResume();
            resumeRuffleGame();
            startGpuWatchdog();
        }
        applyImmersiveMode();
    }

    @Override
    protected void onPause() {
        if (loginWebView != null) {
            loginWebView.onPause();
        }
        if (ruffleWebView != null) {
            if (state.isBackgroundKeepAlive()) {
                // “保持连接”模式：游戏逻辑继续跑，只静音并停掉显存轮询，省一点电。
                muteRuffleForBackground();
            } else {
                pauseRuffleGame();
                ruffleWebView.onPause();
            }
        }
        stopGpuWatchdog();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
            RuffleRequestProxy.trimMemoryCache();
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            if (loginWebView != null) {
                loginWebView.clearCache(false);
            }
            if (ruffleWebView != null) {
                ruffleWebView.clearCache(false);
            }
        }
    }

    // ---------------------------------------------------------------- login

    private void showLogin() {
        if (destroyed) {
            return;
        }
        dismissDialogs();
        cancelLoginPolling();
        pendingLearnReload = false;
        autoReloadCount = 0;
        sessionRecoveryCount = 0;
        fallbackPolling = false;
        switching = true;
        stopGpuWatchdog();

        mode = MODE_LOGIN;
        state.clearTokens();

        WebView oldLogin = loginWebView;
        loginWebView = null;
        destroyWebView(oldLogin);
        WebView oldRuffle = ruffleWebView;
        ruffleWebView = null;
        destroyWebView(oldRuffle);

        WebView webView;
        try {
            webView = new WebView(this);
        } catch (Exception exception) {
            state.log("创建登录 WebView 失败: " + exception.getClass().getSimpleName());
            showErrorDialog(getString(R.string.error_title),
                    getString(R.string.login_load_failed), null);
            switching = false;
            return;
        }
        loginWebView = webView;
        configureLoginWebView(webView);
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView.requestFocus();
        state.log("打开经典版 PC 登录页: " + LOGIN_URL);
        webView.loadUrl(LOGIN_URL);
        Toast.makeText(this, R.string.login_starting, Toast.LENGTH_LONG).show();
        mainHandler.postDelayed(cookieScanRunnable, COOKIE_SCAN_INTERVAL_MS);
        if (fallbackPolling) {
            mainHandler.postDelayed(fallbackScanRunnable, FALLBACK_SCAN_INTERVAL_MS);
        }
        switching = false;
    }

    private void cancelLoginPolling() {
        if (mainHandler != null) {
            mainHandler.removeCallbacks(fallbackScanRunnable);
            mainHandler.removeCallbacks(cookieScanRunnable);
        }
    }

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    private void configureLoginWebView(WebView webView) {
        applyCommonWebSettings(webView.getSettings(), true);
        webView.setBackgroundColor(Color.BLACK);
        webView.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        webView.setWebViewClient(new LoginWebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new LoginTokenBridge(), JS_LOGIN_BRIDGE);
        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        // QQ OAuth 在 iframe 中完成，登录 WebView 必须允许第三方 Cookie。
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        boolean injected = false;
        if (watcherScript != null && WebViewFeature.isFeatureSupported(
                WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                Set<String> originRules = new HashSet<>();
                originRules.add("https://17roco.qq.com");
                originRules.add("https://*.17roco.qq.com");
                originRules.add("http://17roco.qq.com");
                originRules.add("http://*.17roco.qq.com");
                WebViewCompat.addDocumentStartJavaScript(webView, watcherScript, originRules);
                injected = true;
                state.log("已启用多 frame 登录令牌监听");
            } catch (Exception exception) {
                state.log("文档启动脚本注入失败: " + exception.getClass().getSimpleName());
            }
        }
        fallbackPolling = !injected;
        if (fallbackPolling) {
            state.log("使用主文档轮询提取登录令牌（WebView 不支持文档启动脚本）");
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void applyCommonWebSettings(WebSettings settings, boolean allowZoom) {
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(allowZoom);
        settings.setBuiltInZoomControls(allowZoom);
        settings.setDisplayZoomControls(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setUserAgentString(DESKTOP_USER_AGENT);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            settings.setAlgorithmicDarkeningAllowed(false);
        }
    }

    private final class LoginTokenBridge {
        @JavascriptInterface
        public void onLoginTokens(final String payload) {
            runOnUiThread(() -> handleTokenPayload(payload, "page"));
        }
    }

    private final class LoginWebViewClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            String scheme = uri == null ? null : uri.getScheme();
            if (scheme == null) {
                return false;
            }
            if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                    || "about".equalsIgnoreCase(scheme) || "data".equalsIgnoreCase(scheme)
                    || "blob".equalsIgnoreCase(scheme) || "javascript".equalsIgnoreCase(scheme)) {
                return false;
            }
            state.log("登录页忽略外部 scheme: " + scheme + " (" + safeUrl(uri) + ")");
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            if (view == loginWebView) {
                state.log("登录页导航: " + safeUrl(url));
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (view != loginWebView) {
                return;
            }
            if (fallbackPolling && watcherScript != null) {
                view.evaluateJavascript(watcherScript, null);
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                                    WebResourceError error) {
            if (view == loginWebView && request.isForMainFrame()
                    && mode == MODE_LOGIN && !destroyed) {
                state.log("登录页加载错误: " + error.getErrorCode() + " "
                        + error.getDescription() + " @ " + safeUrl(request.getUrl()));
                showErrorDialog(getString(R.string.error_title),
                        getString(R.string.login_load_failed), () -> {
                            if (loginWebView != null) {
                                loginWebView.loadUrl(LOGIN_URL);
                            }
                        });
            }
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler,
                                       android.net.http.SslError error) {
            handler.cancel();
            state.log("登录页 SSL 校验失败: " + error.getUrl());
        }

        @TargetApi(Build.VERSION_CODES.O)
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == loginWebView) {
                state.log("登录页 WebView 进程退出");
                showErrorDialog(getString(R.string.error_title),
                        getString(R.string.login_load_failed), () -> {
                            if (!destroyed) {
                                showLogin();
                            }
                        });
            }
            return true;
        }
    }

    private void handleTokenPayload(String payload, String source) {
        if (destroyed || mode != MODE_LOGIN || switching || payload == null) {
            return;
        }
        try {
            JSONObject object = new JSONObject(payload);
            JSONObject tokens = sanitizeTokens(object.optJSONObject("tokens"));
            if (tokens == null) {
                return;
            }
            String href = object.optString("href", "");
            state.log("从登录页提取到令牌(" + tokenPresence(tokens) + ") 来源=" + source
                    + " 页面=" + safeUrl(unescapeJsString(href)));
            completeLogin(tokens);
        } catch (Exception exception) {
            state.log("解析登录令牌失败: " + exception.getClass().getSimpleName());
        }
    }

    private void checkCookiesForTokens() {
        if (destroyed || mode != MODE_LOGIN || switching) {
            return;
        }
        try {
            JSONObject raw = new JSONObject();
            String[] urls = {
                    "https://17roco.qq.com/",
                    "https://17roco.qq.com/main.html",
                    "https://res.17roco.qq.com/",
                    "https://web2.17roco.qq.com/"
            };
            for (String url : urls) {
                String cookieHeader = CookieManager.getInstance().getCookie(url);
                if (cookieHeader == null || cookieHeader.isEmpty()) {
                    continue;
                }
                for (String pair : cookieHeader.split(";")) {
                    int eq = pair.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String name = pair.substring(0, eq).trim();
                    String value = pair.substring(eq + 1).trim();
                    if (isWantedCookieName(name) && !value.isEmpty()) {
                        raw.put(name, value);
                    }
                }
            }
            JSONObject tokens = sanitizeTokens(raw);
            if (tokens != null) {
                state.log("从 CookieManager 提取到令牌(" + tokenPresence(tokens) + ")");
                completeLogin(tokens);
            }
        } catch (Exception exception) {
            state.log("读取 Cookie 令牌失败: " + exception.getClass().getSimpleName());
        }
    }

    private static boolean isWantedCookieName(String name) {
        for (String key : TOKEN_KEYS) {
            if (key.equals(name)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 过滤模板占位符（{{angel_uin}}）、空白和非法字符；angel_uin/angel_key 必须存在。
     */
    private static JSONObject sanitizeTokens(JSONObject raw) {
        if (raw == null) {
            return null;
        }
        try {
            JSONObject cleaned = new JSONObject();
            for (String key : TOKEN_KEYS) {
                String value = raw.optString(key, "").trim();
                if (value.isEmpty()) {
                    continue;
                }
                if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                    value = value.substring(1, value.length() - 1);
                }
                if (value.indexOf('%') >= 0) {
                    value = Uri.decode(value);
                }
                if (!isValidToken(value)) {
                    continue;
                }
                cleaned.put(key, value);
            }
            if (cleaned.optString("angel_uin", "").isEmpty()
                    || cleaned.optString("angel_key", "").isEmpty()) {
                return null;
            }
            return cleaned;
        } catch (Exception exception) {
            return null;
        }
    }

    private static boolean isValidToken(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty() || trimmed.length() > 1024) {
            return false;
        }
        if (trimmed.contains("{{") || trimmed.contains("}}") || trimmed.contains("{")
                || trimmed.contains("}")) {
            return false;
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isWhitespace(c) || c == '<' || c == '>' || c == '"' || c == '\'') {
                return false;
            }
        }
        return true;
    }

    private static String tokenPresence(JSONObject tokens) {
        StringBuilder builder = new StringBuilder();
        for (String key : TOKEN_KEYS) {
            if (builder.length() > 0) {
                builder.append(' ');
            }
            builder.append(key).append('=').append(tokens.optString(key, "").isEmpty() ? "no" : "yes");
        }
        return builder.toString();
    }

    private void completeLogin(JSONObject tokens) {
        if (destroyed || switching || mode != MODE_LOGIN) {
            return;
        }
        switching = true;
        cancelLoginPolling();
        fallbackPolling = false;
        pendingLearnReload = false;
        autoReloadCount = 0;
        sessionRecoveryCount = 0;
        state.setTokens(tokens);
        mode = MODE_RUFFLE;
        dismissDialogs();
        WebView oldLogin = loginWebView;
        loginWebView = null;
        destroyWebView(oldLogin);
        Toast.makeText(this, R.string.login_success, Toast.LENGTH_LONG).show();
        createRuffleWebView();
        switching = false;
    }

    // ---------------------------------------------------------------- ruffle

    @SuppressLint({"SetJavaScriptEnabled", "JavascriptInterface"})
    private void configureRuffleWebView(WebView webView) {
        applyCommonWebSettings(webView.getSettings(), false);
        // 游戏资源与仓库补丁都由 shouldInterceptRequest 兜底（响应带 no-store），
        // 这里放开 WebView 缓存，让本地 ruffle.js / wasm 在重载时直接命中磁盘缓存。
        webView.getSettings().setCacheMode(WebSettings.LOAD_DEFAULT);
        webView.setBackgroundColor(Color.BLACK);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setWebViewClient(new RuffleWebViewClient());
        webView.addJavascriptInterface(new RuffleConsoleBridge(), JS_RUFFLE_BRIDGE);
        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);
    }

    private void createRuffleWebView() {
        if (destroyed || httpPort <= 0) {
            return;
        }
        if (mainHandler != null) {
            mainHandler.removeCallbacks(loginRecoveryPromptRunnable);
        }
        loginDirConnections = 0;
        loginZoneConnected = false;
        loginRecoveryCheckScheduled = false;
        loginRecoveryPrompted = false;
        dismissLoginRecoveryDialog();
        WebView webView;
        try {
            webView = new WebView(this);
        } catch (Exception exception) {
            state.log("创建 Ruffle WebView 失败: " + exception.getClass().getSimpleName());
            showErrorDialog(getString(R.string.error_title),
                    getString(R.string.ruffle_load_failed), null);
            return;
        }
        ruffleWebView = webView;
        livePixelBudget = state.getPixelBudget();
        configureRuffleWebView(webView);
        root.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView.requestFocus();
        String url = "http://127.0.0.1:" + httpPort + "/ruffle.html?t=" + System.currentTimeMillis();
        state.log("加载 Ruffle 页面: http://127.0.0.1:" + httpPort + "/ruffle.html");
        webView.loadUrl(url);
        startGpuWatchdog();
    }

    private void startGpuWatchdog() {
        if (gpuWatchdog != null && !destroyed && mode == MODE_RUFFLE
                && ruffleWebView != null) {
            gpuWatchdog.start();
        }
    }

    private void stopGpuWatchdog() {
        if (gpuWatchdog != null) {
            gpuWatchdog.stop();
        }
    }

    private void pauseRuffleGame() {
        if (ruffleWebView == null || destroyed) {
            return;
        }
        ruffleWebView.evaluateJavascript(
                "(function(){try{if(window.__rocoPauseGame)window.__rocoPauseGame();}catch(e){}})();",
                null);
    }

    private void resumeRuffleGame() {
        if (ruffleWebView == null || destroyed) {
            return;
        }
        ruffleWebView.evaluateJavascript(
                "(function(){try{if(window.__rocoUnmuteForBackground)"
                        + "window.__rocoUnmuteForBackground();"
                        + "if(window.__rocoResumeGame)window.__rocoResumeGame();"
                        + "}catch(e){}})();",
                null);
    }

    private void muteRuffleForBackground() {
        if (ruffleWebView == null || destroyed) {
            return;
        }
        ruffleWebView.evaluateJavascript(
                "(function(){try{if(window.__rocoMuteForBackground)"
                        + "window.__rocoMuteForBackground();}catch(e){}})();",
                null);
    }

    private void applyPixelBudgetLive() {
        if (ruffleWebView == null || destroyed) {
            return;
        }
        int budget = livePixelBudget;
        ruffleWebView.evaluateJavascript(
                "(function(){try{if(window.__rocoSetPixelBudget)"
                        + "window.__rocoSetPixelBudget(" + budget + ");}catch(e){}})();",
                null);
    }

    private void handleGpuHigh(int graphicsMb) {
        if (destroyed || mode != MODE_RUFFLE || ruffleWebView == null) {
            return;
        }
        if (!state.isAutoQualityEnabled()) {
            state.log("显存占用 " + graphicsMb + "MB 偏高，自动画质保护已关闭，保持当前画质");
            return;
        }
        if (!(livePixelBudget > 210000)) {
            state.log("显存占用 " + graphicsMb + "MB 偏高，本次会话画质已在最低保护档");
            return;
        }
        // 只在本次会话内临时降分辨率，不写入持久画质档位，避免误判把画质永久拉低。
        livePixelBudget = Math.max(210000, (int) (livePixelBudget * 0.8));
        applyPixelBudgetLive();
        state.log("显存占用 " + graphicsMb + "MB 偏高，本次会话临时降低分辨率到 "
                + livePixelBudget + " 像素");
        if (!gpuHighToastShown) {
            gpuHighToastShown = true;
            Toast.makeText(this, R.string.gpu_high_toast, Toast.LENGTH_LONG).show();
        }
    }

    private void handleGpuCritical(int graphicsMb) {
        if (destroyed || mode != MODE_RUFFLE || ruffleWebView == null) {
            return;
        }
        if (!state.isAutoQualityEnabled()) {
            state.log("显存占用 " + graphicsMb + "MB 过高，自动画质保护已关闭，跳过自动重载");
            return;
        }
        if (sessionRecoveryCount >= MAX_SESSION_RECOVERIES) {
            state.log("显存占用 " + graphicsMb + "MB 过高，但自动恢复次数已达上限");
            return;
        }
        sessionRecoveryCount++;
        state.recordGpuPressure();
        livePixelBudget = state.getPixelBudget();
        state.log("显存占用 " + graphicsMb + "MB 过高，自动降低画质并重载释放纹理（恢复 "
                + sessionRecoveryCount + "/" + MAX_SESSION_RECOVERIES + "）");
        Toast.makeText(this, R.string.gpu_recovery_toast, Toast.LENGTH_LONG).show();
        recreateRuffleWebView();
    }

    private void recreateRuffleWebView() {
        if (destroyed || mode != MODE_RUFFLE) {
            return;
        }
        if (!state.hasTokens()) {
            showLogin();
            return;
        }
        dismissDialogs();
        pendingLearnReload = false;
        WebView oldRuffle = ruffleWebView;
        ruffleWebView = null;
        destroyWebView(oldRuffle);
        createRuffleWebView();
    }

    private final class RuffleConsoleBridge {
        @JavascriptInterface
        public void onConsole(final String level, final String text) {
            runOnUiThread(() -> handleRuffleConsole(text));
        }

        @JavascriptInterface
        public void onRendererFailure(final String reason) {
            runOnUiThread(() -> handleRendererFailure(reason));
        }
    }

    private final class RuffleWebViewClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri == null) {
                return true;
            }
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if ("http".equalsIgnoreCase(scheme) && ("127.0.0.1".equals(host)
                    || "localhost".equals(host))) {
                return false;
            }
            if ("about".equalsIgnoreCase(scheme) || "data".equalsIgnoreCase(scheme)
                    || "blob".equalsIgnoreCase(scheme)) {
                return false;
            }
            state.log("Ruffle 拦截页面导航: " + safeUrl(uri));
            return true;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            WebResourceResponse response = RuffleRequestProxy.intercept(state, request);
            if (response == null && request != null && request.getUrl() != null) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme();
                String host = uri.getHost();
                if (host != null
                        && ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))
                        && !"127.0.0.1".equals(host) && !"localhost".equals(host)
                        && !RuffleRequestProxy.isGameHost(host.toLowerCase(Locale.US))) {
                    synchronized (loggedExternalHosts) {
                        if (loggedExternalHosts.add(host.toLowerCase(Locale.US))) {
                            state.log("Ruffle 请求未代理的外部主机(直连): " + host);
                        }
                    }
                }
            }
            return response;
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                                    WebResourceError error) {
            if (view == ruffleWebView && request.isForMainFrame()
                    && mode == MODE_RUFFLE && !destroyed) {
                state.log("Ruffle 主页面加载错误: " + error.getErrorCode() + " "
                        + error.getDescription() + " @ " + safeUrl(request.getUrl()));
                showErrorDialog(getString(R.string.error_title),
                        getString(R.string.ruffle_load_failed), () -> {
                            if (!destroyed && mode == MODE_RUFFLE) {
                                recreateRuffleWebView();
                            }
                        });
            }
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler,
                                       android.net.http.SslError error) {
            handler.cancel();
            state.log("SSL 校验失败: " + error.getUrl());
        }

        @TargetApi(Build.VERSION_CODES.O)
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == ruffleWebView) {
                if (mainHandler != null) {
                    mainHandler.post(() -> handleRuffleRenderProcessGone());
                }
            }
            return true;
        }
    }

    private void handleRuffleRenderProcessGone() {
        if (destroyed || mode != MODE_RUFFLE) {
            return;
        }
        state.log("Ruffle WebView 渲染进程退出");
        if (state.isAutoQualityEnabled()) {
            state.recordRendererProcessGone();
        }
        if (sessionRecoveryCount >= MAX_SESSION_RECOVERIES) {
            state.log("自动恢复次数已达上限(" + MAX_SESSION_RECOVERIES + ")，请手动重新加载");
            WebView dead = ruffleWebView;
            ruffleWebView = null;
            destroyWebView(dead);
            showErrorDialog(getString(R.string.error_title),
                    getString(R.string.ruffle_recovery_failed), () -> {
                        if (!destroyed && mode == MODE_RUFFLE) {
                            sessionRecoveryCount = 0;
                            recreateRuffleWebView();
                        }
                    });
            return;
        }
        sessionRecoveryCount++;
        Toast.makeText(this, R.string.renderer_recovery_toast, Toast.LENGTH_LONG).show();
        recreateRuffleWebView();
    }

    private void handleRendererFailure(String reason) {
        if (destroyed || mode != MODE_RUFFLE || ruffleWebView == null) {
            return;
        }
        if (reason == null || !reason.contains("context-lost")) {
            return;
        }
        state.log("WebGL 渲染上下文丢失且未恢复");
        if (state.isAutoQualityEnabled()) {
            state.recordContextLoss();
        }
        if (sessionRecoveryCount >= MAX_SESSION_RECOVERIES) {
            state.log("自动恢复次数已达上限(" + MAX_SESSION_RECOVERIES + ")，请手动重新加载");
            showErrorDialog(getString(R.string.error_title),
                    getString(R.string.ruffle_recovery_failed), () -> {
                        if (!destroyed && mode == MODE_RUFFLE) {
                            sessionRecoveryCount = 0;
                            recreateRuffleWebView();
                        }
                    });
            return;
        }
        sessionRecoveryCount++;
        Toast.makeText(this, R.string.renderer_recovery_toast, Toast.LENGTH_LONG).show();
        recreateRuffleWebView();
    }

    private void handleReportedRenderer(String name) {
        if (name == null || name.isEmpty()) {
            return;
        }
        state.setLastUsedRenderer(name);
        String lower = name.toLowerCase(Locale.US);
        int actualTier;
        if (lower.contains("canvas")) {
            actualTier = 2;
        } else if (lower.startsWith("wgpu") || lower.contains("webgpu")) {
            actualTier = 0;
        } else if (lower.contains("webgl")) {
            actualTier = 1;
        } else {
            return;
        }
        if (state.isAutoQualityEnabled() && actualTier > state.getRendererTier()) {
            state.setRendererTier(actualTier);
            state.log("实际渲染方式 " + name + "，下次启动使用兼容渲染档位 " + actualTier);
        }
        if (diagnosticsDialog != null && diagnosticsDialog.isShowing()) {
            refreshDiagnostics();
        }
    }

    private void handleRuffleConsole(String text) {
        if (destroyed || mode != MODE_RUFFLE || text == null) {
            return;
        }
        int perfIndex = text.indexOf("ROCO_PERF");
        if (perfIndex >= 0) {
            // 真机性能诊断：渲染后端、画布尺寸、帧耗时等。
            String perf = text.substring(perfIndex);
            for (int start = 0; start < perf.length(); start += 600) {
                state.log(perf.substring(start, Math.min(perf.length(), start + 600)));
            }
        }
        int rendererIndex = text.indexOf("ROCO_RENDERER ");
        if (rendererIndex >= 0) {
            String name = text.substring(rendererIndex + "ROCO_RENDERER ".length()).trim();
            int end = name.length();
            for (int i = 0; i < name.length(); i++) {
                char c = name.charAt(i);
                if (c == ' ' || c == '\n' || c == '\r') {
                    end = i;
                    break;
                }
            }
            handleReportedRenderer(name.substring(0, end));
        }
        Matcher matcher = MISSING_PROXY_PATTERN.matcher(text);
        if (matcher.find()) {
            String host = matcher.group(1);
            int port;
            try {
                port = Integer.parseInt(matcher.group(2));
            } catch (NumberFormatException exception) {
                port = -1;
            }
            handleMissingProxy(host, port);
        }
    }

    private void handleMissingProxy(String host, int port) {
        if (host == null) {
            return;
        }
        String normalized = host.trim().toLowerCase(Locale.US);
        if (!RuffleRequestProxy.isGameHost(normalized) || port < 1 || port > 65535) {
            state.log("忽略非游戏 Socket 目标: " + normalized + ":" + port);
            return;
        }
        boolean added = state.addMapping(normalized, port);
        if (!added) {
            return;
        }
        state.log("学习到服务器 Socket 地址: " + normalized + ":" + port);
        if (autoReloadCount >= MAX_AUTO_RELOADS) {
            state.log("自动重连次数已达上限(" + MAX_AUTO_RELOADS + ")，请手动重新加载");
            Toast.makeText(this, R.string.auto_reload_limit, Toast.LENGTH_LONG).show();
            return;
        }
        if (pendingLearnReload) {
            return;
        }
        pendingLearnReload = true;
        autoReloadCount++;
        Toast.makeText(this, getString(R.string.learned_server, normalized, port),
                Toast.LENGTH_SHORT).show();
        mainHandler.postDelayed(() -> {
            pendingLearnReload = false;
            if (!destroyed && mode == MODE_RUFFLE) {
                recreateRuffleWebView();
            }
        }, 500L);
    }

    // ---------------------------------------------------------------- menu

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        showMenu();
    }

    private static final int ACTION_CHECK_UPDATE = 1;
    private static final int ACTION_UPDATE_SOURCE = 2;
    private static final int ACTION_RELOAD_RUFFLE = 3;
    private static final int ACTION_RELOAD_LOGIN = 4;
    private static final int ACTION_RELOGIN = 5;
    private static final int ACTION_CHOOSE_DISPLAY = 6;
    private static final int ACTION_CHOOSE_RENDER = 7;
    private static final int ACTION_EXIT = 8;
    private static final int ACTION_DIAGNOSTICS = 9;
    private static final int ACTION_CHOOSE_BACKGROUND = 10;
    private static final int ACTION_CHOOSE_AUTO_QUALITY = 11;

    private void showMenu() {
        if (destroyed) {
            return;
        }
        dismissMenuDialog();
        dismissChoiceDialog();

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
        versionView.setText(getString(R.string.menu_version_badge, currentVersionName));
        content.findViewById(R.id.game_menu_close)
                .setOnClickListener(v -> dialog.dismiss());

        TextView primaryHeader = content.findViewById(R.id.game_menu_primary_header);
        primaryHeader.setText(mode == MODE_RUFFLE
                ? R.string.menu_section_update_display
                : R.string.menu_section_update);
        TextView noteView = content.findViewById(R.id.game_menu_note);
        noteView.setText(mode == MODE_RUFFLE
                ? R.string.menu_live_apply_note
                : R.string.menu_login_note);

        LinearLayout primaryRows = content.findViewById(R.id.game_menu_primary_rows);
        LinearLayout secondaryRows = content.findViewById(R.id.game_menu_secondary_rows);
        addMenuAction(primaryRows, getString(R.string.menu_check_update), null,
                ACTION_CHECK_UPDATE, false);
        String sourceLabel = getString(updateManager != null
                ? updateManager.getPreferredSource().labelResId
                : R.string.update_source_auto);
        addMenuAction(primaryRows, getString(R.string.menu_update_source_title), sourceLabel,
                ACTION_UPDATE_SOURCE, false);
        if (mode == MODE_RUFFLE) {
            addMenuAction(primaryRows, getString(R.string.menu_display_title),
                    getString(state.isFitDisplayMode()
                            ? R.string.display_fit : R.string.display_stretch),
                    ACTION_CHOOSE_DISPLAY, false);
            addMenuAction(primaryRows, getString(R.string.menu_render_title),
                    getString(renderLabelResId(state.getRenderLevel())),
                    ACTION_CHOOSE_RENDER, false);
            addMenuAction(primaryRows, getString(R.string.menu_auto_quality_title),
                    getString(state.isAutoQualityEnabled()
                            ? R.string.auto_quality_on : R.string.auto_quality_off),
                    ACTION_CHOOSE_AUTO_QUALITY, false);
            addMenuAction(primaryRows, getString(R.string.menu_background_title),
                    getString(state.isBackgroundKeepAlive()
                            ? R.string.background_keep : R.string.background_pause),
                    ACTION_CHOOSE_BACKGROUND, false);
            addMenuAction(secondaryRows, getString(R.string.menu_reload_ruffle), null,
                    ACTION_RELOAD_RUFFLE, false);
        } else {
            addMenuAction(secondaryRows, getString(R.string.menu_reload_login), null,
                    ACTION_RELOAD_LOGIN, false);
        }
        addMenuAction(secondaryRows, getString(R.string.menu_diagnostics), null,
                ACTION_DIAGNOSTICS, false);
        addMenuAction(secondaryRows, getString(R.string.menu_relogin), null,
                ACTION_RELOGIN, false);
        addMenuAction(secondaryRows, getString(R.string.menu_exit), null,
                ACTION_EXIT, true);

        menuDialog = dialog;
        showStyledDialog(dialog, content, 720);
    }

    private void showStyledDialog(Dialog dialog, View content, int maxWidthDp) {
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
        applyImmersiveMode(window);
        DisplayMetrics metrics = getResources().getDisplayMetrics();
        int width = Math.min((int) (metrics.widthPixels * 0.9f), dp(maxWidthDp));
        int maxHeight = (int) (metrics.heightPixels * 0.86f);
        content.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int height = Math.min(content.getMeasuredHeight(), maxHeight);
        window.setLayout(width, height);
    }

    private void addMenuAction(LinearLayout container, String title, String value,
                               int action, boolean danger) {
        View row = getLayoutInflater().inflate(R.layout.item_game_menu_action, container, false);
        TextView titleView = row.findViewById(R.id.game_menu_action_title);
        TextView valueView = row.findViewById(R.id.game_menu_action_value);
        TextView chevronView = row.findViewById(R.id.game_menu_action_chevron);
        titleView.setText(title);
        if (danger) {
            titleView.setTextColor(getColor(R.color.menu_danger));
        }
        if (value != null && !value.isEmpty()) {
            valueView.setText(value);
            valueView.setVisibility(View.VISIBLE);
        } else {
            valueView.setVisibility(View.GONE);
        }
        chevronView.setVisibility(View.VISIBLE);
        if (danger) {
            chevronView.setTextColor(getColor(R.color.menu_danger));
        }
        row.setContentDescription(value != null && !value.isEmpty()
                ? title + "，" + value
                : title);
        row.setOnClickListener(v -> {
            dismissMenuDialog();
            handleMenuAction(action);
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        params.bottomMargin = dp(4);
        container.addView(row, params);
    }

    private void handleMenuAction(int action) {
        switch (action) {
            case ACTION_CHECK_UPDATE:
                checkForUpdates(true);
                break;
            case ACTION_UPDATE_SOURCE:
                showUpdateSourceDialog();
                break;
            case ACTION_RELOAD_RUFFLE:
                autoReloadCount = 0;
                sessionRecoveryCount = 0;
                recreateRuffleWebView();
                break;
            case ACTION_RELOAD_LOGIN:
                if (loginWebView != null) {
                    loginWebView.loadUrl(LOGIN_URL);
                }
                break;
            case ACTION_RELOGIN:
                showLogin();
                break;
            case ACTION_CHOOSE_DISPLAY:
                showDisplayModeDialog();
                break;
            case ACTION_CHOOSE_RENDER:
                showRenderModeDialog();
                break;
            case ACTION_DIAGNOSTICS:
                showDiagnosticsDialog();
                break;
            case ACTION_CHOOSE_BACKGROUND:
                showBackgroundModeDialog();
                break;
            case ACTION_CHOOSE_AUTO_QUALITY:
                showAutoQualityDialog();
                break;
            case ACTION_EXIT:
                finish();
                break;
            default:
                break;
        }
    }

    private interface ChoiceCallback {
        void onSelected(int index);
    }

    private void showDisplayModeDialog() {
        boolean fit = state.isFitDisplayMode();
        showChoiceDialog(
                getString(R.string.menu_display_title),
                getString(R.string.choice_display_subtitle),
                new String[]{
                        getString(R.string.display_stretch),
                        getString(R.string.display_fit)
                },
                new String[]{
                        getString(R.string.choice_display_stretch_desc),
                        getString(R.string.choice_display_fit_desc)
                },
                fit ? 1 : 0,
                index -> {
                    boolean nextFit = index == 1;
                    if (nextFit == state.isFitDisplayMode()) {
                        return;
                    }
                    state.setFitDisplayMode(nextFit);
                    Toast.makeText(this,
                            getString(R.string.display_switched,
                                    getString(nextFit
                                            ? R.string.display_fit : R.string.display_stretch)),
                            Toast.LENGTH_SHORT).show();
                    applyDisplayModeLive(nextFit);
                });
    }

    private void showRenderModeDialog() {
        int checked = state.getRenderLevel();
        showChoiceDialog(
                getString(R.string.menu_render_title),
                getString(R.string.choice_render_subtitle),
                new String[]{
                        getString(R.string.render_performance),
                        getString(R.string.render_balanced),
                        getString(R.string.render_high)
                },
                new String[]{
                        getString(R.string.choice_render_performance_desc),
                        getString(R.string.choice_render_balanced_desc),
                        getString(R.string.choice_render_high_desc)
                },
                checked,
                index -> {
                    if (checked == index) {
                        return;
                    }
                    state.setRenderLevel(index);
                    Toast.makeText(this,
                            getString(R.string.render_switched,
                                    getString(renderLabelResId(index))),
                            Toast.LENGTH_SHORT).show();
                    applyDprCapLive(state.getDprCap());
                });
    }

    private void applyDisplayModeLive(boolean fit) {
        if (ruffleWebView == null || destroyed) {
            return;
        }
        ruffleWebView.evaluateJavascript(
                "(function(){if(window.__rocoSetDisplayMode){"
                        + "window.__rocoSetDisplayMode(" + (fit ? "true" : "false") + ");"
                        + "}})();",
                null);
    }

    private void applyDprCapLive(float dprCap) {
        if (ruffleWebView == null || destroyed) {
            return;
        }
        ruffleWebView.evaluateJavascript(
                "(function(){if(window.__rocoSetDprCap){"
                        + "window.__rocoSetDprCap(" + dprCap + ");"
                        + "}})();",
                null);
    }

    private int renderLabelResId(int level) {
        if (level <= 0) {
            return R.string.render_performance;
        }
        if (level >= 2) {
            return R.string.render_high;
        }
        return R.string.render_balanced;
    }

    private void showChoiceDialog(String title, String subtitle, String[] optionTitles,
                                  String[] optionDescriptions, int checkedIndex,
                                  ChoiceCallback callback) {
        dismissMenuDialog();
        dismissChoiceDialog();
        View content = getLayoutInflater().inflate(R.layout.dialog_game_menu_choice, null);
        Dialog dialog = new Dialog(this, R.style.Theme_RocoLandscape_GameMenu);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(content);
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d -> {
            if (choiceDialog == d) {
                choiceDialog = null;
            }
        });

        TextView titleView = content.findViewById(R.id.game_menu_choice_dialog_title);
        titleView.setText(title);
        TextView subtitleView = content.findViewById(R.id.game_menu_choice_dialog_subtitle);
        subtitleView.setText(subtitle);
        content.findViewById(R.id.game_menu_choice_close)
                .setOnClickListener(v -> dialog.dismiss());

        LinearLayout options = content.findViewById(R.id.game_menu_choice_options);
        for (int i = 0; i < optionTitles.length; i++) {
            View row = getLayoutInflater().inflate(
                    R.layout.item_game_menu_choice, options, false);
            TextView optionTitle = row.findViewById(R.id.game_menu_choice_title);
            TextView optionDescription = row.findViewById(R.id.game_menu_choice_description);
            View radio = row.findViewById(R.id.game_menu_choice_radio);
            optionTitle.setText(optionTitles[i]);
            String description = i < optionDescriptions.length ? optionDescriptions[i] : null;
            if (description != null && !description.isEmpty()) {
                optionDescription.setText(description);
                optionDescription.setVisibility(View.VISIBLE);
            } else {
                optionDescription.setVisibility(View.GONE);
            }
            boolean selected = i == checkedIndex;
            row.setBackgroundResource(selected
                    ? R.drawable.bg_game_menu_choice_selected
                    : R.drawable.bg_game_menu_action);
            radio.setBackgroundResource(selected
                    ? R.drawable.ic_game_menu_radio_on
                    : R.drawable.ic_game_menu_radio_off);
            row.setContentDescription(optionTitles[i]
                    + (description != null && !description.isEmpty() ? "，" + description : "")
                    + (selected ? "，当前选中" : ""));
            final int optionIndex = i;
            row.setOnClickListener(v -> {
                dismissChoiceDialog();
                callback.onSelected(optionIndex);
            });
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.bottomMargin = dp(8);
            options.addView(row, params);
        }

        choiceDialog = dialog;
        showStyledDialog(dialog, content, 620);
    }

    private void showBackgroundModeDialog() {
        boolean keep = state.isBackgroundKeepAlive();
        showChoiceDialog(
                getString(R.string.background_title),
                getString(R.string.choice_background_subtitle),
                new String[]{
                        getString(R.string.background_pause),
                        getString(R.string.background_keep)
                },
                new String[]{
                        getString(R.string.choice_background_pause_desc),
                        getString(R.string.choice_background_keep_desc)
                },
                keep ? 1 : 0,
                index -> {
                    boolean nextKeep = index == 1;
                    if (nextKeep == state.isBackgroundKeepAlive()) {
                        return;
                    }
                    state.setBackgroundKeepAlive(nextKeep);
                    Toast.makeText(this, getString(R.string.background_switched,
                            getString(nextKeep
                                    ? R.string.background_keep : R.string.background_pause)),
                            Toast.LENGTH_LONG).show();
                });
    }

    private void showAutoQualityDialog() {
        boolean enabled = state.isAutoQualityEnabled();
        showChoiceDialog(
                getString(R.string.auto_quality_title),
                getString(R.string.choice_auto_quality_subtitle),
                new String[]{
                        getString(R.string.auto_quality_on),
                        getString(R.string.auto_quality_off)
                },
                new String[]{
                        getString(R.string.choice_auto_quality_on_desc),
                        getString(R.string.choice_auto_quality_off_desc)
                },
                enabled ? 0 : 1,
                index -> {
                    boolean nextEnabled = index == 0;
                    if (nextEnabled == state.isAutoQualityEnabled()) {
                        return;
                    }
                    state.setAutoQualityEnabled(nextEnabled);
                    if (nextEnabled) {
                        gpuHighToastShown = false;
                        Toast.makeText(this, R.string.auto_quality_enabled_toast,
                                Toast.LENGTH_SHORT).show();
                    } else {
                        state.resetAutomaticQuality();
                        livePixelBudget = state.getPixelBudget();
                        applyPixelBudgetLive();
                        Toast.makeText(this, R.string.auto_quality_disabled_toast,
                                Toast.LENGTH_LONG).show();
                    }
                });
    }

    private void showDiagnosticsDialog() {
        dismissDiagnosticsDialog();
        diagnosticsJsText = "";
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.diagnostics_title)
                .setMessage(buildDiagnosticsText())
                .setPositiveButton(R.string.diagnostics_copy,
                        (d, which) -> copyDiagnosticsText())
                .setNeutralButton(R.string.diagnostics_reset_auto,
                        (d, which) -> resetAutomaticQualityFromDialog())
                .setNegativeButton(R.string.close, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (diagnosticsDialog == d) {
                diagnosticsDialog = null;
            }
            if (mainHandler != null) {
                mainHandler.removeCallbacks(diagnosticsRefreshRunnable);
            }
        });
        diagnosticsDialog = dialog;
        dialog.show();
        refreshDiagnostics();
    }

    private String buildDiagnosticsText() {
        StringBuilder builder = new StringBuilder();
        builder.append("版本：").append(currentVersionName).append('\n');
        builder.append("渲染方式：").append(state.getRendererName());
        String used = state.getLastUsedRenderer();
        if (used != null && !used.isEmpty()) {
            builder.append("（实际：").append(used).append("）");
        }
        builder.append('\n');
        builder.append("自动画质档位：").append(state.getPixelLevel())
                .append("/5（像素预算 ").append(state.getPixelBudget()).append("）\n");
        builder.append("清晰度：").append(getString(renderLabelResId(state.getRenderLevel())))
                .append("（DPR 上限 ")
                .append(String.format(Locale.US, "%.1f", state.getDprCap()))
                .append("）\n");
        builder.append("画面：").append(getString(state.isFitDisplayMode()
                ? R.string.display_fit : R.string.display_stretch)).append('\n');
        builder.append("后台运行：").append(getString(state.isBackgroundKeepAlive()
                ? R.string.background_keep : R.string.background_pause)).append('\n');
        int graphicsMb = GpuMemoryWatchdog.readGraphicsMb(this);
        builder.append("显存占用：")
                .append(graphicsMb > 0 ? graphicsMb + " MB" : "读取不到").append('\n');
        try {
            PackageInfo webViewPackage = WebViewCompat.getCurrentWebViewPackage(this);
            if (webViewPackage != null) {
                builder.append("WebView：").append(webViewPackage.versionName).append('\n');
            }
        } catch (Exception ignored) {
            // 诊断信息读取失败不影响游戏。
        }
        builder.append("自动恢复次数：").append(sessionRecoveryCount)
                .append('/').append(MAX_SESSION_RECOVERIES).append('\n');
        builder.append('\n').append(diagnosticsJsText.isEmpty()
                ? "实时数据读取中…" : diagnosticsJsText);
        return builder.toString();
    }

    private void refreshDiagnostics() {
        if (diagnosticsDialog == null || !diagnosticsDialog.isShowing()) {
            return;
        }
        diagnosticsFullText = buildDiagnosticsText();
        diagnosticsDialog.setMessage(diagnosticsFullText);
        if (ruffleWebView != null && !destroyed) {
            ruffleWebView.evaluateJavascript(
                    "(function(){try{return typeof window.__rocoDiagnostics==='function'"
                            + "?window.__rocoDiagnostics():'游戏页面尚未就绪';}"
                            + "catch(e){return '读取诊断失败: '+e;}})();",
                    value -> {
                        if (diagnosticsDialog == null || !diagnosticsDialog.isShowing()) {
                            return;
                        }
                        diagnosticsJsText = decodeJavascriptString(value,
                                "游戏页面尚未就绪");
                        diagnosticsFullText = buildDiagnosticsText();
                        diagnosticsDialog.setMessage(diagnosticsFullText);
                    });
        } else {
            diagnosticsJsText = "游戏页面未运行";
            diagnosticsFullText = buildDiagnosticsText();
            diagnosticsDialog.setMessage(diagnosticsFullText);
        }
        if (mainHandler != null) {
            mainHandler.removeCallbacks(diagnosticsRefreshRunnable);
            mainHandler.postDelayed(diagnosticsRefreshRunnable, 2000L);
        }
    }

    private static String decodeJavascriptString(String value, String fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            Object decoded = new JSONTokener(value).nextValue();
            if (decoded instanceof String) {
                return (String) decoded;
            }
            return value;
        } catch (Exception exception) {
            return fallback;
        }
    }

    private void copyDiagnosticsText() {
        diagnosticsFullText = buildDiagnosticsText();
        try {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(
                    Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText(
                        "洛克王国诊断信息", diagnosticsFullText));
                Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show();
            }
        } catch (Exception exception) {
            Toast.makeText(this, R.string.diagnostics_copy_failed, Toast.LENGTH_SHORT).show();
        }
    }

    private void resetAutomaticQualityFromDialog() {
        state.resetAutomaticQuality();
        livePixelBudget = state.getPixelBudget();
        applyPixelBudgetLive();
        diagnosticsJsText = "";
        refreshDiagnostics();
        Toast.makeText(this, R.string.diagnostics_reset_done, Toast.LENGTH_LONG).show();
    }

    private void dismissDiagnosticsDialog() {
        AlertDialog dialog = diagnosticsDialog;
        diagnosticsDialog = null;
        if (mainHandler != null) {
            mainHandler.removeCallbacks(diagnosticsRefreshRunnable);
        }
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    private void showErrorDialog(String title, String message, Runnable retry) {
        dismissErrorDialog();
        AlertDialog.Builder builder = new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton(R.string.close, null);
        if (retry != null) {
            builder.setPositiveButton(R.string.retry, (dialog, which) -> retry.run());
        }
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> {
            if (errorDialog == d) {
                errorDialog = null;
            }
        });
        errorDialog = dialog;
        dialog.show();
    }

    private void dismissMenuDialog() {
        Dialog dialog = menuDialog;
        menuDialog = null;
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    private void dismissChoiceDialog() {
        Dialog dialog = choiceDialog;
        choiceDialog = null;
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    private void dismissErrorDialog() {
        AlertDialog dialog = errorDialog;
        errorDialog = null;
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    private void dismissDialogs() {
        dismissMenuDialog();
        dismissChoiceDialog();
        dismissErrorDialog();
        dismissLoginRecoveryDialog();
        dismissDiagnosticsDialog();
    }

    // ---------------------------------------------------------------- updates

    @SuppressWarnings("deprecation")
    private void loadAppVersion() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (info.versionName != null && !info.versionName.trim().isEmpty()) {
                currentVersionName = info.versionName.trim();
            }
        } catch (PackageManager.NameNotFoundException exception) {
            Log.w(TAG, "Unable to read current version name", exception);
        }
    }

    private void checkForUpdates(boolean userInitiated) {
        if (updateManager == null) {
            return;
        }
        if (updateManager.isDownloading()) {
            if (userInitiated) {
                Toast.makeText(this, R.string.update_downloading, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        if (updateManager.isChecking()) {
            if (userInitiated) {
                Toast.makeText(this, R.string.update_checking, Toast.LENGTH_SHORT).show();
            }
            return;
        }
        boolean started = updateManager.checkForUpdates(result -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            if (result.update != null) {
                showUpdateAvailableDialog(result.update);
            } else if (userInitiated) {
                int message = result.upToDate ? R.string.update_latest
                        : R.string.update_check_failed;
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
            }
        });
        if (started && userInitiated) {
            Toast.makeText(this, R.string.update_checking, Toast.LENGTH_SHORT).show();
        }
    }

    private void showUpdateAvailableDialog(UpdateInfo info) {
        closeUpdateAvailableDialog();
        pendingUpdateInfo = info;
        String sourceLabel = getString(info.source.labelResId);
        String message = getString(R.string.update_available_message,
                currentVersionName, info.versionName, sourceLabel,
                formatSize(info.size), info.notes);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.update_available_title, info.versionName))
                .setMessage(message)
                .setPositiveButton(R.string.update_now, (d, which) -> startUpdateDownload(info))
                .setNegativeButton(R.string.update_later, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (updateAvailableDialog == d) {
                updateAvailableDialog = null;
            }
        });
        updateAvailableDialog = dialog;
        dialog.show();
    }

    private void closeUpdateAvailableDialog() {
        AlertDialog dialog = updateAvailableDialog;
        updateAvailableDialog = null;
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.US, "%d KB", Math.max(1L, Math.round(bytes / 1024.0)));
        }
        return bytes + " B";
    }

    private void startUpdateDownload(UpdateInfo info) {
        if (info == null || updateManager == null) {
            return;
        }
        if (updateManager.isDownloading()) {
            Toast.makeText(this, R.string.update_downloading, Toast.LENGTH_SHORT).show();
            return;
        }
        if (updateManager.isChecking()) {
            Toast.makeText(this, R.string.update_checking, Toast.LENGTH_SHORT).show();
            return;
        }

        pendingUpdateInfo = info;
        showUpdateDownloadDialog(info);
        boolean started = updateManager.downloadUpdate(info, new UpdateManager.DownloadCallback() {
            @Override
            public void onProgress(int percent, long downloaded, long total) {
                if (updateDownloadDialog != null) {
                    updateDownloadProgress(percent, total);
                }
            }

            @Override
            public void onSuccess(File apkFile) {
                // 如果用户已经在完成前取消并关闭了下载框，则不要继续安装。
                if (isFinishing() || isDestroyed() || updateDownloadDialog == null) {
                    return;
                }
                closeUpdateDownloadDialog();
                installUpdate(apkFile);
            }

            @Override
            public void onError(String message, boolean cancelled) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                closeUpdateDownloadDialog();
                if (!cancelled) {
                    showUpdateFailedDialog();
                }
            }
        });
        if (!started) {
            closeUpdateDownloadDialog();
            Toast.makeText(this, R.string.update_failed_message, Toast.LENGTH_SHORT).show();
        }
    }

    private void showUpdateDownloadDialog(UpdateInfo info) {
        closeUpdateDownloadDialog();
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        int horizontalPadding = dp(24);
        container.setPadding(horizontalPadding, dp(8), horizontalPadding, dp(4));

        TextView status = new TextView(this);
        status.setText(R.string.update_download_connecting);
        status.setTextColor(getColor(R.color.cream));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        container.addView(status, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ProgressBar progressBar = new ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setIndeterminate(true);
        progressBar.setMax(100);
        progressBar.setProgressTintList(ColorStateList.valueOf(getColor(R.color.gold)));
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        progressParams.topMargin = dp(16);
        container.addView(progressBar, progressParams);

        updateProgressBar = progressBar;
        updateProgressText = status;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.update_downloading_title, info.versionName))
                .setView(container)
                .setNegativeButton(R.string.cancel, (d, which) -> {
                    if (updateManager != null) {
                        updateManager.cancelDownload();
                    }
                })
                .setOnCancelListener(d -> {
                    if (updateManager != null) {
                        updateManager.cancelDownload();
                    }
                })
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnDismissListener(d -> {
            if (updateDownloadDialog == d) {
                updateDownloadDialog = null;
                updateProgressBar = null;
                updateProgressText = null;
            }
        });
        updateDownloadDialog = dialog;
        dialog.show();
    }

    private void updateDownloadProgress(int percent, long total) {
        if (updateProgressBar == null) {
            return;
        }
        if (total > 0 && percent >= 0) {
            updateProgressBar.setIndeterminate(false);
            updateProgressBar.setProgress(Math.max(0, Math.min(100, percent)));
            if (updateProgressText != null) {
                updateProgressText.setText(percent >= 100
                        ? getString(R.string.update_verifying)
                        : getString(R.string.update_download_progress, percent));
            }
        } else {
            updateProgressBar.setIndeterminate(true);
        }
    }

    private void closeUpdateDownloadDialog() {
        AlertDialog dialog = updateDownloadDialog;
        updateDownloadDialog = null;
        updateProgressBar = null;
        updateProgressText = null;
        if (dialog != null) {
            dialog.dismiss();
        }
    }

    private void showUpdateFailedDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.update_failed_title)
                .setMessage(R.string.update_failed_message)
                .setPositiveButton(R.string.update_retry, (d, which) -> {
                    if (pendingUpdateInfo != null) {
                        startUpdateDownload(pendingUpdateInfo);
                    }
                })
                .setNegativeButton(R.string.close, null)
                .show();
    }

    private void installUpdate(File apkFile) {
        if (apkFile == null || !apkFile.exists()) {
            Toast.makeText(this, R.string.update_file_missing, Toast.LENGTH_SHORT).show();
            return;
        }
        if (!getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, R.string.update_install_permission_hint, Toast.LENGTH_LONG).show();
            try {
                Intent intent = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                startActivityForResult(intent, REQUEST_INSTALL_PERMISSION);
            } catch (RuntimeException exception) {
                Log.w(TAG, "Unable to open install permission settings", exception);
                Toast.makeText(this, R.string.update_install_unavailable, Toast.LENGTH_LONG).show();
            }
            return;
        }
        launchPackageInstaller();
    }

    private void handleInstallPermissionResult() {
        if (getPackageManager().canRequestPackageInstalls()) {
            launchPackageInstaller();
        } else {
            Toast.makeText(this, R.string.update_install_permission_denied, Toast.LENGTH_LONG).show();
        }
    }

    private void launchPackageInstaller() {
        File apkFile = UpdateFileProvider.getApkFile(this);
        if (!apkFile.exists()) {
            Toast.makeText(this, R.string.update_file_missing, Toast.LENGTH_SHORT).show();
            return;
        }
        Uri apkUri = UpdateFileProvider.getApkUri(this);
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setDataAndType(apkUri, "application/vnd.android.package-archive");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.setClipData(ClipData.newRawUri("update.apk", apkUri));
        try {
            startActivity(intent);
        } catch (RuntimeException exception) {
            Log.w(TAG, "Unable to launch package installer", exception);
            Toast.makeText(this, R.string.update_install_unavailable, Toast.LENGTH_LONG).show();
        }
    }

    private void showUpdateSourceDialog() {
        if (updateManager == null) {
            return;
        }
        final UpdateSource[] options = {
                UpdateSource.AUTO, UpdateSource.GITHUB, UpdateSource.MIRROR
        };
        String[] titles = new String[options.length];
        String[] descriptions = new String[options.length];
        int checked = 0;
        UpdateSource preferred = updateManager.getPreferredSource();
        for (int i = 0; i < options.length; i++) {
            titles[i] = getString(options[i].labelResId);
            descriptions[i] = getString(updateSourceDescriptionResId(options[i]));
            if (options[i] == preferred) {
                checked = i;
            }
        }
        showChoiceDialog(
                getString(R.string.update_source_title),
                getString(R.string.choice_update_source_subtitle),
                titles,
                descriptions,
                checked,
                index -> {
                    UpdateSource selected = options[index];
                    if (selected == updateManager.getPreferredSource()) {
                        return;
                    }
                    updateManager.setPreferredSource(selected);
                    Toast.makeText(this,
                            getString(R.string.update_source_saved,
                                    getString(selected.labelResId)),
                            Toast.LENGTH_SHORT).show();
                });
    }

    private static int updateSourceDescriptionResId(UpdateSource source) {
        switch (source) {
            case GITHUB:
                return R.string.choice_update_source_github_desc;
            case MIRROR:
                return R.string.choice_update_source_mirror_desc;
            case AUTO:
            default:
                return R.string.choice_update_source_auto_desc;
        }
    }

    private void dismissUpdateDialogs() {
        closeUpdateAvailableDialog();
        closeUpdateDownloadDialog();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_INSTALL_PERMISSION) {
            handleInstallPermissionResult();
        }
    }

    // ---------------------------------------------------------------- helpers / lifecycle

    private void destroyWebView(WebView webView) {
        if (webView == null) {
            return;
        }
        if (webView.getParent() instanceof ViewGroup) {
            ((ViewGroup) webView.getParent()).removeView(webView);
        }
        try {
            webView.stopLoading();
            webView.setWebChromeClient(null);
            webView.setWebViewClient(null);
            webView.destroy();
        } catch (Exception exception) {
            state.log("销毁 WebView 异常: " + exception.getClass().getSimpleName());
        }
    }

    private String readAsset(String name) {
        try (InputStream input = getAssets().open(name)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) {
                output.write(buffer, 0, read);
            }
            return output.toString(StandardCharsets.UTF_8.name());
        } catch (IOException exception) {
            state.log("读取 asset 失败 " + name + ": " + exception.getClass().getSimpleName());
            return null;
        }
    }

    private static String unescapeJsString(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            try {
                Object decoded = new JSONTokener(trimmed).nextValue();
                if (decoded instanceof String) {
                    return (String) decoded;
                }
            } catch (Exception ignored) {
                // 使用原字符串。
            }
        }
        return value;
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return "";
        }
        String singleLine = text.replace('\n', ' ').replace('\r', ' ');
        return singleLine.length() > max ? singleLine.substring(0, max) + "…" : singleLine;
    }

    private static String safeUrl(String url) {
        if (url == null) {
            return "";
        }
        try {
            return safeUrl(Uri.parse(url));
        } catch (Exception exception) {
            return "(invalid-url)";
        }
    }

    private static String safeUrl(Uri uri) {
        if (uri == null) {
            return "";
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (host == null) {
            return "(no-host)";
        }
        String path = uri.getPath();
        return (scheme == null ? "" : scheme + "://") + host
                + (path == null ? "" : path);
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (mainHandler != null) {
            mainHandler.removeCallbacksAndMessages(null);
        }
        if (updateManager != null) {
            updateManager.shutdown();
            updateManager = null;
        }
        dismissUpdateDialogs();
        dismissDialogs();
        stopGpuWatchdog();
        if (state != null && isFinishing()) {
            state.setRunActive(false);
        }
        WebView oldLogin = loginWebView;
        loginWebView = null;
        destroyWebView(oldLogin);
        WebView oldRuffle = ruffleWebView;
        ruffleWebView = null;
        destroyWebView(oldRuffle);
        if (assetServer != null) {
            assetServer.stop();
            assetServer = null;
        }
        if (socketServer != null) {
            try {
                socketServer.stop(200);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
            socketServer = null;
        }
        super.onDestroy();
    }
}
