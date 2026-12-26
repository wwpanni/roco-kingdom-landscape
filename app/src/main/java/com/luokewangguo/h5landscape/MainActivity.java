package com.luokewangguo.h5landscape;

import android.annotation.SuppressLint;
import android.annotation.TargetApi;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.Message;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Locale;

/**
 * 洛克王国 H5 Lite 的横屏 WebView 套壳。
 *
 * <p>只加载腾讯官方页面，不注入脚本、不读取账号密码。经典 Flash 版无法在手机 WebView 中运行，
 * 因此入口固定为官方 H5 Lite：https://17roco.qq.com/h5/ 。</p>
 */
public class MainActivity extends Activity {

    private static final String TAG = "RocoLandscape";
    private static final String START_URL = "https://17roco.qq.com/h5/";
    private static final int FILE_CHOOSER_REQUEST = 1001;
    private static final int REQUEST_INSTALL_PERMISSION = 1002;
    private static final String DEFAULT_VERSION_NAME = "1.1.0";
    private static final long LOADING_TIMEOUT_MS = 12000L;
    private static final long WEB_LOGIN_LOADING_TIMEOUT_MS = 5000L;
    private static final String WEB_LOGIN_URL = "https://17roco.qq.com/h5/login.html?fromH5=1";
    private static final String DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final String[] QQ_APP_PACKAGES = {
            "com.tencent.mobileqq",
            "com.tencent.mobileqqi",
            "com.tencent.qqlite",
            "com.tencent.minihd.qq",
            "com.tencent.tim"
    };
    private static final String[] WECHAT_APP_PACKAGES = {"com.tencent.mm"};
    private static final String[] QQ_SCHEMES = {
            "wtloginmqq", "wtloginmqq3", "wtlogin", "mqq", "mqqapi",
            "mqqopensdkapi", "mqqopensdk", "mqqwpa"
    };
    private static final String QQ_LOGIN_PREFS = "qq_login_prefs";
    private static final String QQ_PENDING_URL = "pending_inner_url";
    private static final String QQ_PENDING_AT = "pending_saved_at";
    private static final long QQ_PENDING_TTL_MS = 10 * 60 * 1000L;

    private FrameLayout root;
    private WebView webView;
    private View loadingOverlay;
    private View errorOverlay;
    private TextView errorTitleView;
    private TextView errorMessageView;

    private boolean pageFailed;
    private boolean retryNeedsRecreate;

    private ValueCallback<Uri[]> filePathCallback;
    private FrameLayout popupLayer;
    private WebView popupWebView;

    private UpdateManager updateManager;
    private String currentVersionName = DEFAULT_VERSION_NAME;
    private AlertDialog appMenuDialog;
    private AlertDialog updateAvailableDialog;
    private AlertDialog updateDownloadDialog;
    private UpdateInfo pendingUpdateInfo;
    private ProgressBar updateProgressBar;
    private TextView updateProgressText;
    private String mobileUserAgent;
    private boolean webLoginInProgress;
    private final Handler loadingHandler = new Handler(Looper.getMainLooper());
    private final Runnable loadingTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (!pageFailed && loadingOverlay != null
                    && loadingOverlay.getVisibility() == View.VISIBLE) {
                hideLoading();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();
        setContentView(R.layout.activity_main);

        root = findViewById(R.id.root);
        webView = findViewById(R.id.web_view);
        loadingOverlay = findViewById(R.id.loading_overlay);
        errorOverlay = findViewById(R.id.error_overlay);
        errorTitleView = findViewById(R.id.error_title);
        errorMessageView = findViewById(R.id.error_message);

        loadAppVersion();
        updateManager = new UpdateManager(this);
        applyImeInsets();
        setupWebView();
        setupOverlays();

        String qqCompletionUrl = consumeQqCallbackUrl(getIntent());
        webView.loadUrl(qqCompletionUrl != null ? qqCompletionUrl : START_URL);
        applyImmersiveMode();
        checkForUpdates(false);
    }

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

    @SuppressWarnings("deprecation")
    private void applyImmersiveMode() {
        Window window = getWindow();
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

    /**
     * 让 WebView 在软键盘弹出时缩小到键盘上方，避免输入框被遮挡。
     * Android 11 以下交给 adjustResize 处理。
     */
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

    private void setupOverlays() {
        Button retryButton = findViewById(R.id.retry_button);
        retryButton.setOnClickListener(view -> onRetryClicked());
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void applyCommonWebSettings(WebSettings settings, boolean supportMultipleWindows) {
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadsImagesAutomatically(true);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(supportMultipleWindows);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            settings.setAlgorithmicDarkeningAllowed(false);
        }

        // 去掉 WebView 标记，让腾讯登录页按普通手机 Chrome 处理。
        String userAgent = settings.getUserAgentString();
        if (userAgent != null) {
            settings.setUserAgentString(userAgent
                    .replace("; wv", "")
                    .replace(" Version/4.0", ""));
        }
    }

    private void setupWebView() {
        applyCommonWebSettings(webView.getSettings(), true);
        mobileUserAgent = webView.getSettings().getUserAgentString();

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        webView.setBackgroundColor(Color.BLACK);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        webView.setVerticalScrollBarEnabled(false);
        webView.setHorizontalScrollBarEnabled(false);
        webView.setWebViewClient(new GameWebViewClient());
        webView.setWebChromeClient(new GameChromeClient());
        webView.setDownloadListener(new GameDownloadListener());
        webView.requestFocus();
    }

    private void showLoading() {
        showLoading(LOADING_TIMEOUT_MS);
    }

    /**
     * 显示加载遮罩；即使页面因慢资源一直不触发 onPageFinished，也会在超时后自动露出页面，
     * 避免原生遮罩把已经渲染好的登录页/游戏页一直挡住。
     */
    private void showLoading(long timeoutMs) {
        loadingHandler.removeCallbacks(loadingTimeoutRunnable);
        loadingHandler.postDelayed(loadingTimeoutRunnable, timeoutMs);
        loadingOverlay.animate().cancel();
        loadingOverlay.setAlpha(1f);
        loadingOverlay.setVisibility(View.VISIBLE);
    }

    private void hideLoading() {
        loadingHandler.removeCallbacks(loadingTimeoutRunnable);
        if (loadingOverlay.getVisibility() != View.VISIBLE) {
            return;
        }
        loadingOverlay.animate()
                .alpha(0f)
                .setDuration(220L)
                .withEndAction(() -> {
                    loadingOverlay.setVisibility(View.GONE);
                    loadingOverlay.setAlpha(1f);
                })
                .start();
    }

    private void showError(String title, String message, boolean recreateOnRetry) {
        loadingHandler.removeCallbacks(loadingTimeoutRunnable);
        loadingOverlay.animate().cancel();
        loadingOverlay.setVisibility(View.GONE);
        loadingOverlay.setAlpha(1f);
        retryNeedsRecreate = recreateOnRetry;
        errorTitleView.setText(title);
        errorMessageView.setText(message);
        errorOverlay.setVisibility(View.VISIBLE);
    }

    private void onRetryClicked() {
        if (retryNeedsRecreate) {
            retryNeedsRecreate = false;
            recreate();
            return;
        }
        pageFailed = false;
        errorOverlay.setVisibility(View.GONE);
        showLoading();
        webView.loadUrl(START_URL);
    }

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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !getPackageManager().canRequestPackageInstalls()) {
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && getPackageManager().canRequestPackageInstalls()) {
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

    private void showAppMenu() {
        if (isFinishing() || isDestroyed() || updateManager == null) {
            return;
        }
        String sourceLabel = getString(updateManager.getPreferredSource().labelResId);
        String[] items = new String[]{
                getString(R.string.menu_check_update),
                getString(R.string.menu_update_source, sourceLabel),
                getString(R.string.menu_web_login),
                getString(R.string.menu_qq_login),
                getString(R.string.menu_refresh),
                getString(R.string.menu_exit)
        };
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.menu_title,
                        getString(R.string.app_name), currentVersionName))
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            checkForUpdates(true);
                            break;
                        case 1:
                            showUpdateSourceDialog();
                            break;
                        case 2:
                            startWebLogin();
                            break;
                        case 3:
                            startMobileQqLogin();
                            break;
                        case 4:
                            reloadGame();
                            break;
                        case 5:
                            finish();
                            break;
                        default:
                            break;
                    }
                })
                .setNegativeButton(R.string.menu_continue, null)
                .create();
        dialog.setOnDismissListener(d -> {
            if (appMenuDialog == d) {
                appMenuDialog = null;
            }
        });
        appMenuDialog = dialog;
        dialog.show();
    }

    private void showUpdateSourceDialog() {
        if (updateManager == null) {
            return;
        }
        final UpdateSource[] options = {
                UpdateSource.AUTO, UpdateSource.GITHUB, UpdateSource.MIRROR
        };
        String[] labels = new String[options.length];
        int checked = 0;
        UpdateSource preferred = updateManager.getPreferredSource();
        for (int i = 0; i < options.length; i++) {
            labels[i] = getString(options[i].labelResId);
            if (options[i] == preferred) {
                checked = i;
            }
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.update_source_title)
                .setSingleChoiceItems(labels, checked, (dialog, which) -> {
                    UpdateSource selected = options[which];
                    updateManager.setPreferredSource(selected);
                    dialog.dismiss();
                    Toast.makeText(MainActivity.this,
                            getString(R.string.update_source_saved,
                                    getString(selected.labelResId)),
                            Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void reloadGame() {
        if (webView == null) {
            return;
        }
        if (retryNeedsRecreate) {
            retryNeedsRecreate = false;
            recreate();
            return;
        }
        pageFailed = false;
        errorOverlay.setVisibility(View.GONE);
        showLoading();
        String currentUrl = webView.getUrl();
        if (currentUrl != null
                && (currentUrl.startsWith("http://") || currentUrl.startsWith("https://"))) {
            webView.reload();
        } else {
            webView.loadUrl(START_URL);
        }
    }

    private void dismissUpdateDialogs() {
        AlertDialog menu = appMenuDialog;
        appMenuDialog = null;
        if (menu != null) {
            menu.dismiss();
        }
        closeUpdateAvailableDialog();
        closeUpdateDownloadDialog();
    }

    private boolean handleUrl(WebView source, Uri uri) {
        if (uri == null) {
            return false;
        }
        String scheme = uri.getScheme();
        if (scheme == null) {
            return false;
        }
        if ("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)) {
            return false;
        }
        if ("javascript".equalsIgnoreCase(scheme) || "about".equalsIgnoreCase(scheme)
                || "data".equalsIgnoreCase(scheme) || "blob".equalsIgnoreCase(scheme)) {
            return false;
        }
        if ("file".equalsIgnoreCase(scheme) || "content".equalsIgnoreCase(scheme)) {
            return true;
        }
        if ("intent".equalsIgnoreCase(scheme)) {
            return handleIntentUrl(source, uri);
        }
        if (handleKnownAppScheme(source, uri, scheme, null)) {
            return true;
        }
        launchExternal(source, uri, null);
        return true;
    }

    /**
     * 处理 intent:// 链接。网页链接一律留在 WebView 内，避免被外部浏览器接管；
     * QQ / 微信 scheme 只显式拉起对应 App。
     */
    private boolean handleIntentUrl(WebView source, Uri uri) {
        Intent intent;
        try {
            intent = Intent.parseUri(uri.toString(), Intent.URI_INTENT_SCHEME);
        } catch (Exception exception) {
            Log.w(TAG, "Unable to parse intent uri: " + uri, exception);
            return true;
        }
        if (intent == null) {
            return true;
        }
        Uri data = intent.getData();
        String fallback = intent.getStringExtra("browser_fallback_url");
        if (data != null && QqLoginUrl.isQqLoginUrl(data.toString())) {
            launchQqOneKeyLogin(data.toString());
            return true;
        }
        if (data != null && QqLoginUrl.isWebUrl(data.toString())) {
            if (source != null) {
                source.loadUrl(data.toString());
            }
            return true;
        }
        String dataScheme = data != null ? data.getScheme() : null;
        if (dataScheme != null && handleKnownAppScheme(source, data, dataScheme, fallback)) {
            return true;
        }
        intent.addCategory(Intent.CATEGORY_BROWSABLE);
        intent.setComponent(null);
        intent.setSelector(null);
        try {
            startActivity(intent);
        } catch (Exception exception) {
            Log.w(TAG, "Unable to launch intent uri: " + uri, exception);
            loadFallbackOrToast(source, fallback);
        }
        return true;
    }

    /**
     * 已知 App scheme 的显式分发。返回 false 表示不是这里负责的 scheme。
     */
    private boolean handleKnownAppScheme(WebView source, Uri uri, String scheme,
                                         String fallbackUrl) {
        if (uri == null) {
            return false;
        }
        if (QqLoginUrl.isQqLoginUrl(uri.toString())) {
            launchQqOneKeyLogin(uri.toString());
            return true;
        }
        if (isQqScheme(scheme)) {
            if (!launchAppWithPackages(uri, QQ_APP_PACKAGES)) {
                loadFallbackOrToast(source, fallbackUrl);
            }
            return true;
        }
        if ("weixin".equalsIgnoreCase(scheme)) {
            if (!launchAppWithPackages(uri, WECHAT_APP_PACKAGES)) {
                loadFallbackOrToast(source, fallbackUrl);
            }
            return true;
        }
        return false;
    }

    private boolean isQqScheme(String scheme) {
        if (scheme == null) {
            return false;
        }
        for (String candidate : QQ_SCHEMES) {
            if (candidate.equalsIgnoreCase(scheme)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 只用于 tel:、mailto:、market: 等非登录类外部链接。
     */
    private void launchExternal(WebView source, Uri uri, String fallbackUrl) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, uri);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            startActivity(intent);
        } catch (Exception exception) {
            Log.w(TAG, "Unable to launch external uri: " + uri, exception);
            loadFallbackOrToast(source, fallbackUrl);
        }
    }

    private void loadFallbackOrToast(WebView source, String fallbackUrl) {
        if (source != null && QqLoginUrl.isWebUrl(fallbackUrl)) {
            source.loadUrl(fallbackUrl);
        } else {
            Toast.makeText(this, R.string.external_app_not_found, Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 显式指定包名拉起外部 App，绝不交给系统隐式选择浏览器。按优先级尝试 QQ 系列包名。
     */
    private boolean launchAppWithPackages(Uri data, String[] packages) {
        if (data == null) {
            return false;
        }
        for (String packageName : packages) {
            Intent intent = new Intent(Intent.ACTION_VIEW, data);
            intent.setPackage(packageName);
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            try {
                startActivity(intent);
                return true;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // 再试一次不带 BROWSABLE 的写法，兼容部分 QQ/TIM 版本。
            }
            Intent plainIntent = new Intent(Intent.ACTION_VIEW, data);
            plainIntent.setPackage(packageName);
            try {
                startActivity(plainIntent);
                return true;
            } catch (ActivityNotFoundException | SecurityException ignored) {
                // 继续尝试下一个包名。
            }
        }
        return false;
    }

    /**
     * 拦截 wtloginmqq:// 一键登录：保存 jump URL，把 schemacallback 换成 rocoqq:// 后只拉起手机 QQ。
     */
    private void launchQqOneKeyLogin(String url) {
        QqLoginUrl.Request request = QqLoginUrl.parse(url);
        if (request == null) {
            if (!launchAppWithPackages(Uri.parse(url), QQ_APP_PACKAGES)) {
                showQqNotInstalledDialog();
            }
            return;
        }
        savePendingQqLogin(request.innerLoginUrl);
        if (launchAppWithPackages(Uri.parse(request.qqLaunchUrl), QQ_APP_PACKAGES)) {
            Toast.makeText(this, R.string.qq_opening, Toast.LENGTH_SHORT).show();
        } else {
            clearPendingQqLogin();
            showQqNotInstalledDialog();
        }
    }

    private void savePendingQqLogin(String innerLoginUrl) {
        getSharedPreferences(QQ_LOGIN_PREFS, MODE_PRIVATE).edit()
                .putString(QQ_PENDING_URL, innerLoginUrl)
                .putLong(QQ_PENDING_AT, System.currentTimeMillis())
                .apply();
    }

    private String takePendingQqLogin() {
        SharedPreferences preferences = getSharedPreferences(QQ_LOGIN_PREFS, MODE_PRIVATE);
        String url = preferences.getString(QQ_PENDING_URL, null);
        long savedAt = preferences.getLong(QQ_PENDING_AT, 0L);
        preferences.edit().remove(QQ_PENDING_URL).remove(QQ_PENDING_AT).apply();
        if (url == null || url.isEmpty() || savedAt <= 0L
                || System.currentTimeMillis() - savedAt > QQ_PENDING_TTL_MS) {
            return null;
        }
        return url;
    }

    private void clearPendingQqLogin() {
        getSharedPreferences(QQ_LOGIN_PREFS, MODE_PRIVATE).edit()
                .remove(QQ_PENDING_URL).remove(QQ_PENDING_AT).apply();
    }

    /**
     * QQ 通过 rocoqq:// 回调时，还原出应在 WebView 中加载的登录完成 URL。
     */
    private String consumeQqCallbackUrl(Intent intent) {
        if (intent == null || intent.getData() == null) {
            return null;
        }
        Uri data = intent.getData();
        if (data.getScheme() == null
                || !QqLoginUrl.CALLBACK_SCHEME.equalsIgnoreCase(data.getScheme())) {
            return null;
        }
        String innerLoginUrl = takePendingQqLogin();
        return QqLoginUrl.buildCompletionUrl(innerLoginUrl, data.toString());
    }

    private void handleQqCallbackIntent(Intent intent) {
        String completionUrl = consumeQqCallbackUrl(intent);
        if (completionUrl == null || webView == null) {
            return;
        }
        if (popupLayer != null) {
            closePopup();
        }
        pageFailed = false;
        errorOverlay.setVisibility(View.GONE);
        showLoading();
        webView.clearHistory();
        webView.loadUrl(completionUrl);
    }

    private void showQqNotInstalledDialog() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.qq_not_installed_title)
                .setMessage(R.string.qq_not_installed_message)
                .setPositiveButton(R.string.qq_not_installed_web_login,
                        (dialog, which) -> startWebLogin())
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /**
     * 不依赖手机 QQ 的兜底登录：用桌面 UA 打开官方 QQ 登录页，
     * 支持“扫码登录”或点页面里的“密码登录”输入 QQ 账号密码，全程留在 App 内。
     */
    private void startWebLogin() {
        if (webView == null) {
            return;
        }
        if (popupLayer != null) {
            closePopup();
        }
        webLoginInProgress = true;
        webView.getSettings().setUserAgentString(DESKTOP_USER_AGENT);
        pageFailed = false;
        errorOverlay.setVisibility(View.GONE);
        showLoading(WEB_LOGIN_LOADING_TIMEOUT_MS);
        webView.clearHistory();
        webView.loadUrl(WEB_LOGIN_URL);
        Toast.makeText(this, R.string.web_login_hint, Toast.LENGTH_LONG).show();
    }

    private void startMobileQqLogin() {
        if (webView == null) {
            return;
        }
        if (popupLayer != null) {
            closePopup();
        }
        webLoginInProgress = false;
        restoreMobileUserAgent();
        pageFailed = false;
        errorOverlay.setVisibility(View.GONE);
        showLoading();
        webView.clearHistory();
        webView.loadUrl(START_URL);
    }

    private void restoreMobileUserAgent() {
        if (webView != null && mobileUserAgent != null) {
            webView.getSettings().setUserAgentString(mobileUserAgent);
        }
    }

    private boolean isGamePage(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.US);
        int cut = lower.length();
        int queryIndex = lower.indexOf('?');
        if (queryIndex >= 0) {
            cut = Math.min(cut, queryIndex);
        }
        int hashIndex = lower.indexOf('#');
        if (hashIndex >= 0) {
            cut = Math.min(cut, hashIndex);
        }
        String base = lower.substring(0, cut);
        return base.equals("https://17roco.qq.com/h5/")
                || base.equals("https://17roco.qq.com/h5")
                || base.equals("https://res.17roco.qq.com/h5/index.html")
                || base.equals("https://17roco.qq.com/h5/index.html");
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleQqCallbackIntent(intent);
    }

    private final class GameWebViewClient extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return handleUrl(view, request.getUrl());
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return handleUrl(view, Uri.parse(url));
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap favicon) {
            if (view == webView && !pageFailed) {
                showLoading(webLoginInProgress
                        ? WEB_LOGIN_LOADING_TIMEOUT_MS : LOADING_TIMEOUT_MS);
            }
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            // 网页登录页有较慢的子资源，主文档一旦可见就先撤掉原生遮罩，让二维码/密码登录框露出来。
            if (view == webView && webLoginInProgress && !pageFailed) {
                hideLoading();
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            if (view == webView && !pageFailed) {
                hideLoading();
                if (webLoginInProgress && isGamePage(url)) {
                    webLoginInProgress = false;
                    restoreMobileUserAgent();
                }
            }
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                                    WebResourceError error) {
            if (view == webView && request.isForMainFrame() && !pageFailed) {
                Log.w(TAG, "Main frame load error " + error.getErrorCode() + ": "
                        + error.getDescription());
                pageFailed = true;
                showError(getString(R.string.error_title),
                        getString(R.string.error_message_network), false);
            }
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler,
                                       android.net.http.SslError error) {
            handler.cancel();
            Toast.makeText(MainActivity.this, R.string.ssl_error, Toast.LENGTH_SHORT).show();
        }

        @TargetApi(Build.VERSION_CODES.O)
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            if (view == popupWebView) {
                final WebView crashedPopup = view;
                if (root != null) {
                    root.post(() -> dismissPopup(crashedPopup));
                } else {
                    dismissPopup(crashedPopup);
                }
                return true;
            }
            if (view == webView) {
                Log.w(TAG, "WebView renderer process gone");
                pageFailed = true;
                showError(getString(R.string.error_title_crashed),
                        getString(R.string.error_message_crashed), true);
            }
            return true;
        }
    }

    private final class GameChromeClient extends WebChromeClient {

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture,
                                      Message resultMsg) {
            if (resultMsg == null
                    || !(resultMsg.obj instanceof WebView.WebViewTransport)) {
                return false;
            }
            return openPopup(resultMsg);
        }

        @Override
        public void onCloseWindow(WebView window) {
            final WebView closing = window;
            if (root != null) {
                root.post(() -> dismissPopup(closing));
            } else {
                dismissPopup(closing);
            }
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            return openFileChooser(callback, params);
        }
    }

    private final class PopupWebViewClient extends WebViewClient {

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            return handleUrl(view, request.getUrl());
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return handleUrl(view, Uri.parse(url));
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                                    WebResourceError error) {
            if (request.isForMainFrame()) {
                Log.w(TAG, "Popup load error " + error.getErrorCode() + ": "
                        + error.getDescription());
                Toast.makeText(MainActivity.this, R.string.popup_page_failed,
                        Toast.LENGTH_SHORT).show();
            }
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler,
                                       android.net.http.SslError error) {
            handler.cancel();
            Toast.makeText(MainActivity.this, R.string.ssl_error, Toast.LENGTH_SHORT).show();
        }

        @TargetApi(Build.VERSION_CODES.O)
        @Override
        public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            final WebView crashed = view;
            if (root != null) {
                root.post(() -> dismissPopup(crashed));
            } else {
                dismissPopup(crashed);
            }
            Toast.makeText(MainActivity.this, R.string.popup_crashed, Toast.LENGTH_SHORT).show();
            return true;
        }
    }

    private final class PopupChromeClient extends WebChromeClient {

        @Override
        public void onCloseWindow(WebView window) {
            final WebView closing = window;
            if (root != null) {
                root.post(() -> dismissPopup(closing));
            } else {
                dismissPopup(closing);
            }
        }

        @Override
        public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            return openFileChooser(callback, params);
        }
    }

    /**
     * 处理 window.open / target="_blank"：用一层全屏 WebView 覆盖在游戏上方，
     * 这样官方公告、客服、支付页等弹窗链接也能正常打开。
     */
    private boolean openPopup(Message resultMsg) {
        closePopup();
        if (root == null) {
            return false;
        }

        WebView popup;
        try {
            popup = new WebView(this);
        } catch (Exception exception) {
            Log.e(TAG, "Unable to create popup WebView", exception);
            return false;
        }

        applyCommonWebSettings(popup.getSettings(), false);
        CookieManager.getInstance().setAcceptThirdPartyCookies(popup, true);
        popup.setBackgroundColor(Color.WHITE);
        popup.setOverScrollMode(View.OVER_SCROLL_NEVER);
        popup.setVerticalScrollBarEnabled(false);
        popup.setHorizontalScrollBarEnabled(false);
        popup.setWebViewClient(new PopupWebViewClient());
        popup.setWebChromeClient(new PopupChromeClient());
        popup.setDownloadListener(new GameDownloadListener());

        FrameLayout layer = new FrameLayout(this);
        layer.setBackgroundColor(0xF2070A22);
        layer.setClickable(true);
        layer.setFocusable(true);
        layer.addView(popup, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView close = new TextView(this);
        close.setText(R.string.popup_close);
        close.setTextColor(Color.WHITE);
        close.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        close.setGravity(Gravity.CENTER);
        close.setPadding(dp(18), dp(8), dp(18), dp(8));
        close.setContentDescription(getString(R.string.popup_close));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0xCC0B0E2A);
        pill.setCornerRadius(dp(22));
        pill.setStroke(dp(1), 0x80FFD45A);
        close.setBackground(pill);
        close.setElevation(dp(6));
        close.setOnClickListener(view -> closePopup());
        FrameLayout.LayoutParams closeParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.END);
        closeParams.setMargins(0, dp(10), dp(14), 0);
        layer.addView(close, closeParams);

        popupLayer = layer;
        popupWebView = popup;
        root.addView(layer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        popup.requestFocus();

        WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
        transport.setWebView(popup);
        resultMsg.sendToTarget();
        return true;
    }

    private void dismissPopup(WebView expected) {
        if (expected != null && popupWebView != expected) {
            return;
        }
        closePopup();
    }

    private void closePopup() {
        WebView popup = popupWebView;
        FrameLayout layer = popupLayer;
        popupWebView = null;
        popupLayer = null;
        if (popup != null) {
            popup.stopLoading();
            if (layer != null) {
                layer.removeView(popup);
            }
            popup.destroy();
        }
        if (layer != null && root != null) {
            root.removeView(layer);
        }
        if (webView != null && !isFinishing()) {
            webView.requestFocus();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private boolean openFileChooser(ValueCallback<Uri[]> callback,
                                    WebChromeClient.FileChooserParams params) {
        if (callback == null) {
            return false;
        }
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        filePathCallback = callback;

        Intent intent = null;
        try {
            if (params != null) {
                intent = params.createIntent();
            }
        } catch (Exception exception) {
            Log.w(TAG, "Unable to create file chooser intent", exception);
        }
        if (intent == null) {
            intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.setType("*/*");
        }

        try {
            startActivityForResult(
                    Intent.createChooser(intent, getString(R.string.file_chooser_title)),
                    FILE_CHOOSER_REQUEST);
        } catch (ActivityNotFoundException exception) {
            filePathCallback = null;
            callback.onReceiveValue(null);
            Toast.makeText(this, R.string.external_app_not_found, Toast.LENGTH_SHORT).show();
            return false;
        }
        return true;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_INSTALL_PERMISSION) {
            handleInstallPermissionResult();
            return;
        }
        if (requestCode != FILE_CHOOSER_REQUEST) {
            return;
        }
        if (filePathCallback == null) {
            return;
        }
        ValueCallback<Uri[]> callback = filePathCallback;
        filePathCallback = null;
        Uri[] results = null;
        try {
            results = WebChromeClient.FileChooserParams.parseResult(resultCode, data);
        } catch (Exception exception) {
            Log.w(TAG, "Unable to parse file chooser result", exception);
        }
        callback.onReceiveValue(results);
    }

    private final class GameDownloadListener implements DownloadListener {

        @Override
        public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                    String mimetype, long contentLength) {
            if (url == null
                    || !(url.startsWith("http://") || url.startsWith("https://"))) {
                Toast.makeText(MainActivity.this, R.string.download_not_supported,
                        Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                String fileName = URLUtil.guessFileName(url, contentDisposition, mimetype);
                if (fileName == null || fileName.trim().isEmpty()) {
                    fileName = "download.bin";
                }
                fileName = fileName.replace('/', '_').replace('\\', '_');

                DownloadManager.Request request = new DownloadManager.Request(Uri.parse(url));
                if (mimetype != null && !mimetype.isEmpty()) {
                    request.setMimeType(mimetype);
                }
                String cookies = CookieManager.getInstance().getCookie(url);
                if (cookies != null) {
                    request.addRequestHeader("Cookie", cookies);
                }
                if (userAgent != null) {
                    request.addRequestHeader("User-Agent", userAgent);
                }
                request.setTitle(fileName);
                request.setDescription(getString(R.string.app_name));
                request.setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                request.setAllowedOverMetered(true);
                request.setAllowedOverRoaming(true);

                // Android 10+ 可直接写入公共“下载”目录；旧系统写入应用专属目录，无需存储权限。
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    request.setDestinationInExternalPublicDir(
                            Environment.DIRECTORY_DOWNLOADS, fileName);
                } else {
                    request.setDestinationInExternalFilesDir(
                            MainActivity.this, Environment.DIRECTORY_DOWNLOADS, fileName);
                }

                DownloadManager manager =
                        (DownloadManager) getSystemService(DOWNLOAD_SERVICE);
                if (manager == null) {
                    throw new IllegalStateException("DownloadManager is unavailable");
                }
                manager.enqueue(request);
                Toast.makeText(MainActivity.this, R.string.download_started,
                        Toast.LENGTH_SHORT).show();
            } catch (Exception exception) {
                Log.w(TAG, "Unable to start download", exception);
                Toast.makeText(MainActivity.this, R.string.download_failed,
                        Toast.LENGTH_SHORT).show();
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) {
            webView.onResume();
        }
        if (popupWebView != null) {
            popupWebView.onResume();
        }
        applyImmersiveMode();
    }

    @Override
    protected void onPause() {
        if (popupWebView != null) {
            popupWebView.onPause();
        }
        if (webView != null) {
            webView.onPause();
        }
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applyImmersiveMode();
        }
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (popupLayer != null) {
            closePopup();
            return;
        }
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        showAppMenu();
    }

    @Override
    protected void onDestroy() {
        loadingHandler.removeCallbacks(loadingTimeoutRunnable);
        dismissUpdateDialogs();
        if (updateManager != null) {
            updateManager.shutdown();
            updateManager = null;
        }
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        closePopup();
        WebView current = webView;
        webView = null;
        if (current != null) {
            if (root != null) {
                root.removeView(current);
            }
            current.stopLoading();
            current.destroy();
        }
        super.onDestroy();
    }
}
