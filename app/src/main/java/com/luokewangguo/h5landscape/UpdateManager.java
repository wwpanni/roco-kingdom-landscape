package com.luokewangguo.h5landscape;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

/**
 * 应用内更新：读取 latest Release 中的 update.json，下载 APK 并做大小 + SHA-256 校验。
 *
 * <p>更新源有两个：GitHub 直连，或把同一个 GitHub 资源地址交给国内 gh-proxy 加速。
 * 自动模式按 “GitHub → 国内加速” 顺序尝试，清单和 APK 下载都支持回退。</p>
 *
 * <p>所有 callback 都在主线程触发。更换仓库、镜像或 Release 标签时修改下面三个常量。</p>
 */
public final class UpdateManager {

    private static final String TAG = "RocoUpdate";
    private static final String PREFS_NAME = "update_prefs";
    private static final String PREF_SOURCE = "update_source";

    /** GitHub 仓库地址。 */
    public static final String GITHUB_REPO_URL =
            "https://github.com/wwpanni/roco-kingdom-landscape";
    /** 国内加速前缀（gh-proxy）。 */
    public static final String MIRROR_PREFIX = "https://git.6666519.xyz/";
    /** Actions 每次更新滚动 Release 时使用的固定标签。 */
    public static final String RELEASE_TAG = "latest";

    private static final String MANIFEST_ASSET = "update.json";
    private static final String USER_AGENT = "RocoLandscapeUpdater/1.1";
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;
    private static final int MAX_APK_BYTES = 200 * 1024 * 1024;
    private static final int MANIFEST_CONNECT_TIMEOUT_MS = 6000;
    private static final int MANIFEST_READ_TIMEOUT_MS = 8000;
    private static final int DOWNLOAD_CONNECT_TIMEOUT_MS = 10000;
    private static final int DOWNLOAD_READ_TIMEOUT_MS = 20000;
    private static final int BUFFER_SIZE = 16 * 1024;
    private static final int MAX_NOTES_LENGTH = 1500;

    public interface CheckCallback {
        void onResult(CheckResult result);
    }

    public interface DownloadCallback {
        /**
         * @param percent 0-100；total 未知时为 -1
         */
        void onProgress(int percent, long downloaded, long total);

        void onSuccess(File apkFile);

        void onError(String message, boolean cancelled);
    }

    public static final class CheckResult {
        public final boolean upToDate;
        public final UpdateInfo update;
        public final UpdateSource source;
        public final String errorMessage;

        private CheckResult(boolean upToDate, UpdateInfo update, UpdateSource source,
                            String errorMessage) {
            this.upToDate = upToDate;
            this.update = update;
            this.source = source;
            this.errorMessage = errorMessage;
        }

        private static CheckResult update(UpdateInfo info) {
            return new CheckResult(false, info, info.source, null);
        }

        private static CheckResult upToDate(UpdateSource source) {
            return new CheckResult(true, null, source, null);
        }

        private static CheckResult error(String message) {
            return new CheckResult(false, null, null, message);
        }
    }

    private static final class DownloadOutcome {
        final boolean success;
        final boolean cancelled;
        final File file;
        final String message;

        private DownloadOutcome(boolean success, boolean cancelled, File file, String message) {
            this.success = success;
            this.cancelled = cancelled;
            this.file = file;
            this.message = message;
        }

        static DownloadOutcome success(File file) {
            return new DownloadOutcome(true, false, file, null);
        }

        static DownloadOutcome cancelled() {
            return new DownloadOutcome(false, true, null, null);
        }

        static DownloadOutcome error(String message) {
            return new DownloadOutcome(false, false, null, message);
        }
    }

    private static final class DownloadCancelledException extends IOException {
        DownloadCancelledException() {
            super("Download cancelled");
        }
    }

    private final Context appContext;
    private final SharedPreferences preferences;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final int currentVersionCode;

    private volatile boolean released;
    private volatile boolean checking;
    private volatile boolean downloading;
    private volatile boolean downloadCancelled;
    private volatile HttpURLConnection activeDownloadConnection;

    public UpdateManager(Context context) {
        appContext = context.getApplicationContext();
        preferences = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        currentVersionCode = readCurrentVersionCode();
    }

    public UpdateSource getPreferredSource() {
        return UpdateSource.fromPreference(
                preferences.getString(PREF_SOURCE, UpdateSource.MIRROR.preferenceValue));
    }

    public void setPreferredSource(UpdateSource source) {
        UpdateSource resolved = source == null ? UpdateSource.MIRROR : source;
        preferences.edit().putString(PREF_SOURCE, resolved.preferenceValue).apply();
    }

    public boolean isChecking() {
        return checking;
    }

    public boolean isDownloading() {
        return downloading;
    }

    public int getCurrentVersionCode() {
        return currentVersionCode;
    }

    /**
     * 检查更新。返回 false 表示当前已有检查/下载在进行，或管理器已关闭。
     */
    public boolean checkForUpdates(CheckCallback callback) {
        if (released || callback == null || checking || downloading) {
            return false;
        }
        checking = true;
        CheckCallback target = callback;
        try {
            executor.execute(() -> {
                CheckResult result;
                try {
                    result = checkInternal();
                } catch (Exception exception) {
                    Log.w(TAG, "Unexpected update check error", exception);
                    result = CheckResult.error(appContext.getString(R.string.update_check_failed));
                }
                checking = false;
                if (released) {
                    return;
                }
                CheckResult finalResult = result;
                mainHandler.post(() -> {
                    if (!released) {
                        target.onResult(finalResult);
                    }
                });
            });
        } catch (RejectedExecutionException exception) {
            checking = false;
            return false;
        }
        return true;
    }

    /**
     * 开始下载更新；下载成功后会校验大小和 SHA-256。
     */
    public boolean downloadUpdate(UpdateInfo info, DownloadCallback callback) {
        if (released || info == null || callback == null || checking || downloading) {
            return false;
        }
        downloading = true;
        downloadCancelled = false;

        List<UpdateSource> sources = new ArrayList<>();
        UpdateSource preferred = getPreferredSource();
        if (preferred == UpdateSource.AUTO) {
            UpdateSource first = info.source == UpdateSource.MIRROR
                    ? UpdateSource.MIRROR : UpdateSource.GITHUB;
            sources.add(first);
            sources.add(first == UpdateSource.MIRROR
                    ? UpdateSource.GITHUB : UpdateSource.MIRROR);
        } else {
            sources.add(preferred);
        }

        try {
            executor.execute(() -> runDownload(info, sources, callback));
        } catch (RejectedExecutionException exception) {
            downloading = false;
            return false;
        }
        return true;
    }

    public void cancelDownload() {
        if (!downloading) {
            return;
        }
        downloadCancelled = true;
        HttpURLConnection connection = activeDownloadConnection;
        if (connection != null) {
            try {
                connection.disconnect();
            } catch (Exception ignored) {
                // 断开连接只是加速取消；下载线程会检查 downloadCancelled。
            }
        }
    }

    public void shutdown() {
        if (released) {
            return;
        }
        released = true;
        downloadCancelled = true;
        HttpURLConnection connection = activeDownloadConnection;
        if (connection != null) {
            try {
                connection.disconnect();
            } catch (Exception ignored) {
                // 进程/Activity 正在销毁，忽略清理异常。
            }
        }
        executor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
    }

    @SuppressWarnings("deprecation")
    private int readCurrentVersionCode() {
        try {
            PackageInfo info = appContext.getPackageManager()
                    .getPackageInfo(appContext.getPackageName(), 0);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                return (int) info.getLongVersionCode();
            }
            return info.versionCode;
        } catch (PackageManager.NameNotFoundException exception) {
            Log.w(TAG, "Unable to read current version code", exception);
            return 0;
        }
    }

    private CheckResult checkInternal() {
        List<UpdateSource> sources = new ArrayList<>();
        UpdateSource preferred = getPreferredSource();
        if (preferred == UpdateSource.AUTO) {
            sources.add(UpdateSource.GITHUB);
            sources.add(UpdateSource.MIRROR);
        } else {
            sources.add(preferred);
        }

        for (UpdateSource source : sources) {
            if (released) {
                break;
            }
            try {
                UpdateInfo info = fetchManifest(source);
                if (info.versionCode > currentVersionCode) {
                    Log.i(TAG, "Update available from " + source + ": "
                            + info.versionName + " (" + info.versionCode + ")");
                    return CheckResult.update(info);
                }
                Log.i(TAG, "Already up to date via " + source + ": " + info.versionName);
                return CheckResult.upToDate(source);
            } catch (Exception exception) {
                Log.w(TAG, "Manifest fetch failed from " + source + ": " + exception);
            }
        }
        return CheckResult.error(appContext.getString(R.string.update_check_failed));
    }

    private UpdateInfo fetchManifest(UpdateSource source) throws Exception {
        HttpURLConnection connection = null;
        try {
            URL url = new URL(assetBaseUrl(source) + MANIFEST_ASSET
                    + "?t=" + System.currentTimeMillis());
            connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(MANIFEST_CONNECT_TIMEOUT_MS);
            connection.setReadTimeout(MANIFEST_READ_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Cache-Control", "no-cache");
            connection.setRequestProperty("User-Agent", USER_AGENT);

            int responseCode = connection.getResponseCode();
            if (responseCode != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + responseCode);
            }
            String body = readLimited(connection.getInputStream(), MAX_MANIFEST_BYTES);
            JSONObject json = new JSONObject(body);

            int versionCode = json.getInt("versionCode");
            if (versionCode <= 0) {
                throw new IOException("Invalid versionCode");
            }
            String versionName = json.optString("versionName", "").trim();
            if (versionName.isEmpty() || versionName.length() > 40) {
                throw new IOException("Invalid versionName");
            }
            String apkName = json.optString("apk", "").trim();
            if (!apkName.matches("[A-Za-z0-9._-]+\\.apk")) {
                throw new IOException("Invalid apk name");
            }
            String sha256 = json.optString("sha256", "").trim().toLowerCase(Locale.US);
            if (!sha256.matches("[0-9a-f]{64}")) {
                throw new IOException("Invalid sha256");
            }
            long size = json.optLong("size", -1L);
            if (size <= 0 || size > MAX_APK_BYTES) {
                throw new IOException("Invalid size: " + size);
            }
            String notes = json.optString("notes", "").trim();
            if (notes.length() > MAX_NOTES_LENGTH) {
                notes = notes.substring(0, MAX_NOTES_LENGTH) + "…";
            }
            if (notes.isEmpty()) {
                notes = appContext.getString(R.string.update_default_notes);
            }
            return new UpdateInfo(versionCode, versionName, apkName, sha256, size, notes, source);
        } finally {
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private String assetBaseUrl(UpdateSource source) {
        String githubUrl = GITHUB_REPO_URL + "/releases/download/" + RELEASE_TAG + "/";
        if (source == UpdateSource.MIRROR) {
            return MIRROR_PREFIX + githubUrl;
        }
        return githubUrl;
    }

    private void runDownload(UpdateInfo info, List<UpdateSource> sources,
                             DownloadCallback callback) {
        DownloadOutcome outcome;
        try {
            outcome = downloadInternal(info, sources, callback);
        } catch (Exception exception) {
            Log.w(TAG, "Unexpected download error", exception);
            outcome = DownloadOutcome.error(
                    appContext.getString(R.string.update_failed_message));
        }
        boolean wasCancelled = downloadCancelled;
        downloading = false;
        downloadCancelled = false;
        if (wasCancelled) {
            outcome = DownloadOutcome.cancelled();
        }
        if (released) {
            return;
        }
        DownloadOutcome finalOutcome = outcome;
        mainHandler.post(() -> {
            if (released) {
                return;
            }
            if (finalOutcome.success) {
                callback.onSuccess(finalOutcome.file);
            } else {
                callback.onError(finalOutcome.message, finalOutcome.cancelled);
            }
        });
    }

    private DownloadOutcome downloadInternal(UpdateInfo info, List<UpdateSource> sources,
                                             DownloadCallback callback) {
        File target = UpdateFileProvider.getApkFile(appContext);
        File parent = target.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            return DownloadOutcome.error(appContext.getString(R.string.update_failed_message));
        }
        File part = new File(parent, target.getName() + ".part");

        for (UpdateSource source : sources) {
            if (downloadCancelled || released || Thread.currentThread().isInterrupted()) {
                deleteQuietly(part);
                return DownloadOutcome.cancelled();
            }
            HttpURLConnection connection = null;
            try {
                deleteQuietly(part);
                URL url = new URL(assetBaseUrl(source) + info.apkName
                        + "?v=" + info.versionCode);
                connection = (HttpURLConnection) url.openConnection();
                activeDownloadConnection = connection;
                connection.setConnectTimeout(DOWNLOAD_CONNECT_TIMEOUT_MS);
                connection.setReadTimeout(DOWNLOAD_READ_TIMEOUT_MS);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("Accept", "application/octet-stream, */*");
                connection.setRequestProperty("Cache-Control", "no-cache");
                connection.setRequestProperty("User-Agent", USER_AGENT);

                int responseCode = connection.getResponseCode();
                if (responseCode != HttpURLConnection.HTTP_OK) {
                    throw new IOException("HTTP " + responseCode);
                }

                long downloaded = 0L;
                int lastPercent = -1;
                postProgress(callback, 0, 0L, info.size);
                try (InputStream input = connection.getInputStream();
                     FileOutputStream output = new FileOutputStream(part)) {
                    byte[] buffer = new byte[BUFFER_SIZE];
                    int read;
                    while ((read = input.read(buffer)) != -1) {
                        if (downloadCancelled || released
                                || Thread.currentThread().isInterrupted()) {
                            throw new DownloadCancelledException();
                        }
                        output.write(buffer, 0, read);
                        downloaded += read;
                        if (downloaded > info.size) {
                            throw new IOException("Downloaded more bytes than expected");
                        }
                        int percent = (int) Math.min(100L, downloaded * 100L / info.size);
                        if (percent != lastPercent) {
                            lastPercent = percent;
                            postProgress(callback, percent, downloaded, info.size);
                        }
                    }
                    output.flush();
                }

                if (downloadCancelled || released) {
                    throw new DownloadCancelledException();
                }
                long actualSize = part.length();
                if (actualSize != info.size) {
                    throw new IOException("Size mismatch: " + actualSize + " != " + info.size);
                }
                postProgress(callback, 100, actualSize, info.size);
                String actualSha256 = sha256(part);
                if (!actualSha256.equalsIgnoreCase(info.sha256)) {
                    throw new IOException("SHA-256 mismatch");
                }
                deleteQuietly(target);
                if (!part.renameTo(target)) {
                    throw new IOException("Unable to move downloaded APK");
                }
                return DownloadOutcome.success(target);
            } catch (DownloadCancelledException exception) {
                deleteQuietly(part);
                return DownloadOutcome.cancelled();
            } catch (Exception exception) {
                Log.w(TAG, "Download from " + source + " failed: " + exception);
                deleteQuietly(part);
                if (downloadCancelled || released
                        || Thread.currentThread().isInterrupted()) {
                    return DownloadOutcome.cancelled();
                }
            } finally {
                activeDownloadConnection = null;
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        return DownloadOutcome.error(appContext.getString(R.string.update_failed_message));
    }

    private void postProgress(DownloadCallback callback, int percent, long downloaded,
                              long total) {
        if (released) {
            return;
        }
        mainHandler.post(() -> {
            if (!released) {
                callback.onProgress(percent, downloaded, total);
            }
        });
    }

    private static String readLimited(InputStream inputStream, int maxBytes) throws IOException {
        try (InputStream input = inputStream;
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxBytes) {
                    throw new IOException("Response too large");
                }
                output.write(buffer, 0, read);
            }
            return new String(output.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = new FileInputStream(file)) {
            byte[] buffer = new byte[BUFFER_SIZE];
            int read;
            while ((read = input.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        byte[] bytes = digest.digest();
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            builder.append(String.format(Locale.US, "%02x", value & 0xff));
        }
        return builder.toString();
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists() && !file.delete()) {
            Log.w(TAG, "Unable to delete " + file.getName());
        }
    }
}
