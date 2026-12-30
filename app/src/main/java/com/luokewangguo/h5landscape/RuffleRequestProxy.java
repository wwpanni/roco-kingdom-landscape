package com.luokewangguo.h5landscape;

import android.net.Uri;
import android.util.LruCache;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 在 WebView 网络层拦截 Ruffle 的 HTTP 请求，原生转发并补上 CORS 头。
 *
 * <p>关键点：SWF 的 URL 仍然是官方地址（如 https://res.17roco.qq.com/main.swf），
 * 这样游戏里的域名校验（checkDomain）和相对路径解析才会正常。浏览器同源策略由
 * shouldInterceptRequest 返回的 CORS 响应头解决。</p>
 *
 * <p>除 17roco 外，官方还要从部分非 17roco 域名加载资源，最典型的是 Global.xml 里的
 * AVATAR_ROOT（好友/宠物头像图床，形如 https://roco-xxxx.sh.gfp.tencent-cloud.com/）。
 * 这些 CDN 不带 Access-Control-Allow-Origin，如果不代理，Ruffle 的 fetch 会被
 * WebView 的跨域策略拦截，表现就是头像一直空白/显示占位图。</p>
 *
 * <p>原型限制：目前只代理 GET / HEAD / OPTIONS；POST 带有请求体，WebView 的
 * shouldInterceptRequest 无法读取，暂时放行。</p>
 */
final class RuffleRequestProxy {
    private static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final int MAX_ASSET_CACHE_BYTES = 32 * 1024 * 1024;
    private static final int MAX_CACHEABLE_ASSET_BYTES = 8 * 1024 * 1024;
    private static final long ASSET_DISK_CACHE_BYTES = 128L * 1024 * 1024;
    private static final long ASSET_DISK_TARGET_BYTES = ASSET_DISK_CACHE_BYTES * 9L / 10L;
    private static final long DEFAULT_DISK_TTL_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final int DISK_CACHE_MAGIC = 0x524F434F;
    private static final int DISK_CACHE_VERSION = 1;
    private static final int ASSET_ATTEMPTS = 3;
    private static final long ASSET_RETRY_DELAY_MS = 200L;
    private static final String STORAGE_APP_ASSET = "roco/SpiritStorageApp.swf";
    private static volatile byte[] patchedStorageApp;
    private static final Set<String> LOGGED_EXTERNAL_HOSTS =
            Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>());
    private static final LruCache<String, CachedAsset> ASSET_CACHE =
            new LruCache<String, CachedAsset>(MAX_ASSET_CACHE_BYTES) {
                @Override
                protected int sizeOf(String key, CachedAsset value) {
                    return value.body.length;
                }
            };

    private RuffleRequestProxy() {
    }

    static WebResourceResponse intercept(BridgeState state, WebResourceRequest request) {
        Uri uri = request.getUrl();
        if (uri == null) {
            return null;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null
                || !("http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme))) {
            return null;
        }
        String lowerHost = host.toLowerCase(Locale.US);
        if ("127.0.0.1".equals(lowerHost) || "localhost".equals(lowerHost)) {
            return null;
        }
        if (!isGameHost(lowerHost) && LOGGED_EXTERNAL_HOSTS.add(lowerHost)) {
            state.log("Ruffle 代理外部资源主机: " + lowerHost);
        }

        Map<String, String> requestHeaders = request.getRequestHeaders();
        String origin = requestHeaders.get("Origin");
        if (origin == null || origin.isEmpty()) {
            origin = "*";
        }
        String method = request.getMethod() == null
                ? "GET" : request.getMethod().toUpperCase(Locale.US);
        if ("OPTIONS".equals(method)) {
            return preflight(requestHeaders, origin);
        }
        if (!"GET".equals(method) && !"HEAD".equals(method)) {
            state.log("HTTP " + method + " 未代理(WebView 不提供请求体): " + safeHostPath(uri));
            return null;
        }
        if ("GET".equals(method) && isStorageAppPath(uri)) {
            WebResourceResponse patched = patchedStorageAppResponse(state, origin);
            if (patched != null) {
                state.log("使用内置仓库兼容模块");
                return patched;
            }
        }
        if (isCacheableAsset(uri, method, requestHeaders)) {
            return interceptCachedAsset(state, uri, requestHeaders, origin);
        }

        HttpURLConnection connection = null;
        try {
            URL url = new URL(uri.toString());
            if ("http".equalsIgnoreCase(url.getProtocol())) {
                // 官方老资源偶有 http 链接；统一走 https，避免 HttpURLConnection 不跨协议跟随 302。
                url = new URL("https", url.getHost(), 443, url.getFile());
            }
            connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(true);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setRequestMethod(method);
            connection.setRequestProperty("User-Agent", DESKTOP_UA);
            connection.setRequestProperty("Accept", "*/*");
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Referer", "https://17roco.qq.com/");
            String accept = requestHeaders.get("Accept");
            if (accept != null && !accept.isEmpty()) {
                connection.setRequestProperty("Accept", accept);
            }
            String range = requestHeaders.get("Range");
            if (range != null && !range.isEmpty()) {
                connection.setRequestProperty("Range", range);
            }
            try {
                String cookies = CookieManager.getInstance().getCookie(uri.toString());
                if (cookies != null && !cookies.isEmpty()) {
                    connection.setRequestProperty("Cookie", cookies);
                }
            } catch (Exception exception) {
                state.log("读取 Cookie 失败: " + exception.getClass().getSimpleName());
            }

            int status = connection.getResponseCode();
            InputStream data = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
            if (data == null) {
                data = new ByteArrayInputStream(new byte[0]);
            }
            String mime = "application/octet-stream";
            String encoding = null;
            String contentType = connection.getContentType();
            if (contentType != null) {
                int semicolon = contentType.indexOf(';');
                String base = (semicolon >= 0 ? contentType.substring(0, semicolon) : contentType).trim();
                if (!base.isEmpty()) {
                    mime = base;
                }
                int charset = contentType.toLowerCase(Locale.US).indexOf("charset=");
                if (charset >= 0) {
                    encoding = contentType.substring(charset + "charset=".length()).trim();
                    int end = encoding.indexOf(';');
                    if (end >= 0) {
                        encoding = encoding.substring(0, end);
                    }
                    encoding = encoding.replace("\"", "").trim();
                    if (encoding.isEmpty()) {
                        encoding = null;
                    }
                }
            }

            String path = uri.getPath();
            boolean apiRequest = path != null
                    && (path.contains("cgi-bin") || path.contains("fcgi-bin"));
            if (status != HttpURLConnection.HTTP_OK && status != HttpURLConnection.HTTP_PARTIAL) {
                state.log("HTTP GET " + safeHostPath(uri) + " -> " + status);
            } else if (apiRequest) {
                state.log("HTTP " + method + " " + safeHostPath(uri) + " -> " + status);
            }
            Map<String, String> responseHeaders = corsHeaders(origin);
            String cacheControl = connection.getHeaderField("Cache-Control");
            responseHeaders.put("Cache-Control",
                    cacheControl == null ? "no-store" : cacheControl);
            String reason = connection.getResponseMessage();
            if (reason == null) {
                reason = status == HttpURLConnection.HTTP_OK ? "OK" : "";
            }
            return new WebResourceResponse(mime, encoding, status, reason, responseHeaders, data);
        } catch (Exception exception) {
            state.log("HTTP 代理失败 " + safeHostPath(uri) + " ("
                    + exception.getClass().getSimpleName() + ")");
            if (connection != null) {
                connection.disconnect();
            }
            return errorResponse(origin, "upstream fetch failed");
        }
    }

    private static WebResourceResponse interceptCachedAsset(BridgeState state, Uri uri,
            Map<String, String> requestHeaders, String origin) {
        String cacheKey = uri.toString();
        CachedAsset cached = ASSET_CACHE.get(cacheKey);
        if (cached == null) {
            cached = DiskAssetCache.get(state, cacheKey);
            if (cached != null) {
                ASSET_CACHE.put(cacheKey, cached);
            }
        }
        if (cached == null) {
            try {
                cached = fetchAsset(state, uri, requestHeaders);
                if (shouldCache(cached)) {
                    ASSET_CACHE.put(cacheKey, cached);
                    DiskAssetCache.put(state, cacheKey, cached);
                }
            } catch (Exception exception) {
                state.log("HTTP 代理失败 " + safeHostPath(uri) + " ("
                        + exception.getClass().getSimpleName() + ")");
                return errorResponse(origin, "upstream fetch failed");
            }
        }
        return cached.toResponse(origin);
    }

    private static WebResourceResponse patchedStorageAppResponse(BridgeState state, String origin) {
        byte[] data = patchedStorageApp;
        if (data == null) {
            data = state.readAsset(STORAGE_APP_ASSET);
            if (data != null) {
                patchedStorageApp = data;
            }
        }
        if (data == null) {
            return null;
        }
        Map<String, String> headers = corsHeaders(origin);
        headers.put("Cache-Control", "no-store");
        return new WebResourceResponse("application/x-shockwave-flash", null, 200, "OK",
                headers, new ByteArrayInputStream(data));
    }

    private static boolean isStorageAppPath(Uri uri) {
        String path = uri.getPath();
        if (path == null) {
            return false;
        }
        String lower = path.toLowerCase(Locale.US);
        int slash = lower.lastIndexOf('/');
        String name = slash >= 0 ? lower.substring(slash + 1) : lower;
        return name.equals("spiritstorageapp.swf")
                || name.matches("spiritstorageapp_\\d+\\.swf");
    }

    private static CachedAsset fetchAsset(BridgeState state, Uri uri,
            Map<String, String> requestHeaders) throws IOException {
        IOException lastError = null;
        for (int attempt = 1; attempt <= ASSET_ATTEMPTS; attempt++) {
            HttpURLConnection connection = null;
            try {
                connection = openAssetConnection(uri, requestHeaders);
                int status = connection.getResponseCode();
                if (isRetryableStatus(status) && attempt < ASSET_ATTEMPTS) {
                    state.log("HTTP 资源重试 " + safeHostPath(uri) + " -> " + status);
                    sleepBeforeRetry(attempt);
                    continue;
                }
                InputStream data = status >= 400
                        ? connection.getErrorStream() : connection.getInputStream();
                byte[] body = readAll(data);
                String mime = "application/octet-stream";
                String encoding = null;
                String contentType = connection.getContentType();
                if (contentType != null) {
                    int semicolon = contentType.indexOf(';');
                    String base = (semicolon >= 0
                            ? contentType.substring(0, semicolon) : contentType).trim();
                    if (!base.isEmpty()) {
                        mime = base;
                    }
                    int charset = contentType.toLowerCase(Locale.US).indexOf("charset=");
                    if (charset >= 0) {
                        encoding = contentType.substring(charset + "charset=".length()).trim();
                        int end = encoding.indexOf(';');
                        if (end >= 0) {
                            encoding = encoding.substring(0, end);
                        }
                        encoding = encoding.replace("\"", "").trim();
                        if (encoding.isEmpty()) {
                            encoding = null;
                        }
                    }
                }
                if (status != HttpURLConnection.HTTP_OK
                        && status != HttpURLConnection.HTTP_PARTIAL) {
                    state.log("HTTP GET " + safeHostPath(uri) + " -> " + status);
                }
                String reason = connection.getResponseMessage();
                if (reason == null) {
                    reason = status == HttpURLConnection.HTTP_OK ? "OK" : "";
                }
                return new CachedAsset(status, reason, mime, encoding,
                        connection.getHeaderField("Cache-Control"), body);
            } catch (IOException exception) {
                lastError = exception;
                if (attempt >= ASSET_ATTEMPTS) {
                    break;
                }
                state.log("HTTP 资源重试 " + safeHostPath(uri) + " ("
                        + exception.getClass().getSimpleName() + ")");
                sleepBeforeRetry(attempt);
            } finally {
                if (connection != null) {
                    connection.disconnect();
                }
            }
        }
        throw lastError == null ? new IOException("asset fetch failed") : lastError;
    }

    private static HttpURLConnection openAssetConnection(Uri uri,
            Map<String, String> requestHeaders) throws IOException {
        URL url = new URL(uri.toString());
        if ("http".equalsIgnoreCase(url.getProtocol())) {
            url = new URL("https", url.getHost(), 443, url.getFile());
        }
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setRequestMethod("GET");
        connection.setRequestProperty("User-Agent", DESKTOP_UA);
        connection.setRequestProperty("Accept", "*/*");
        connection.setRequestProperty("Accept-Encoding", "identity");
        connection.setRequestProperty("Referer", "https://17roco.qq.com/");
        String accept = requestHeaders.get("Accept");
        if (accept != null && !accept.isEmpty()) {
            connection.setRequestProperty("Accept", accept);
        }
        try {
            String cookies = CookieManager.getInstance().getCookie(uri.toString());
            if (cookies != null && !cookies.isEmpty()) {
                connection.setRequestProperty("Cookie", cookies);
            }
        } catch (Exception ignored) {
        }
        return connection;
    }

    private static boolean isCacheableAsset(Uri uri, String method,
            Map<String, String> requestHeaders) {
        if (!"GET".equals(method) || uri.getHost() == null) {
            return false;
        }
        String lowerHost = uri.getHost().toLowerCase(Locale.US);
        boolean resHost = "res.17roco.qq.com".equals(lowerHost);
        boolean avatarHost = isAvatarHost(lowerHost);
        if (!resHost && !avatarHost) {
            return false;
        }
        for (String key : requestHeaders.keySet()) {
            if ("range".equalsIgnoreCase(key)) {
                return false;
            }
        }
        String path = uri.getPath();
        if (path == null) {
            return false;
        }
        String lower = path.toLowerCase(Locale.US);
        if (lower.contains("/cgi-bin/") || lower.contains("/fcgi-bin/")) {
            return false;
        }
        if (avatarHost) {
            // 头像 URL 形如 /avatar/{key}?key=0&ver={ver}（没有扩展名）；
            // ver 会随换装变化，URL 本身就是版本号，可以安全缓存。
            return lower.startsWith("/avatar/") || "/download".equals(lower);
        }
        if (lower.endsWith("/main.swf")) {
            // Ruffle 每次都会给 main.swf 带时间戳，缓存它只会不断堆积无用副本。
            return false;
        }
        String fileVersion = uri.getQueryParameter("fileVersion");
        if (fileVersion != null && fileVersion.indexOf('.') >= 0) {
            // 类似 0.12345 的随机 fileVersion 用于强制刷新配置，不适合进入缓存。
            return false;
        }
        return lower.endsWith(".swf") || lower.endsWith(".png")
                || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".gif") || lower.endsWith(".webp")
                || lower.endsWith(".bmp") || lower.endsWith(".mp3")
                || lower.endsWith(".ogg") || lower.endsWith(".wav")
                || lower.endsWith(".xml") || lower.endsWith(".json")
                || lower.endsWith(".config")
                || lower.endsWith(".txt") || lower.endsWith(".css")
                || lower.endsWith(".js") || lower.endsWith(".ttf")
                || lower.endsWith(".otf") || lower.endsWith(".fnt")
                || lower.endsWith(".atf") || lower.endsWith(".fint");
    }

    private static boolean shouldCache(CachedAsset asset) {
        if (asset.status != HttpURLConnection.HTTP_OK
                || asset.body.length > MAX_CACHEABLE_ASSET_BYTES) {
            return false;
        }
        if (asset.cacheControl == null) {
            return true;
        }
        String lower = asset.cacheControl.toLowerCase(Locale.US);
        return !lower.contains("no-store") && !lower.contains("private")
                && !lower.contains("no-cache");
    }

    private static boolean isRetryableStatus(int status) {
        return status == 408 || status == 429 || (status >= 500 && status <= 599);
    }

    private static void sleepBeforeRetry(int attempt) {
        try {
            Thread.sleep(ASSET_RETRY_DELAY_MS * attempt);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static byte[] readAll(InputStream data) throws IOException {
        if (data == null) {
            return new byte[0];
        }
        try (InputStream input = data; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }

    private static long parseMaxAgeMillis(String cacheControl) {
        if (cacheControl == null) {
            return -1L;
        }
        String lower = cacheControl.toLowerCase(Locale.US);
        for (String token : lower.split(",")) {
            String part = token.trim();
            if (!part.startsWith("max-age=")) {
                continue;
            }
            String value = part.substring("max-age=".length()).replace("\"", "").trim();
            try {
                long seconds = Long.parseLong(value);
                if (seconds <= 0) {
                    return 0L;
                }
                return seconds > Long.MAX_VALUE / 1000L
                        ? Long.MAX_VALUE : seconds * 1000L;
            } catch (NumberFormatException exception) {
                return 0L;
            }
        }
        return -1L;
    }

    private static final class CachedAsset {
        final int status;
        final String reason;
        final String mime;
        final String encoding;
        final String cacheControl;
        final byte[] body;

        CachedAsset(int status, String reason, String mime, String encoding,
                String cacheControl, byte[] body) {
            this.status = status;
            this.reason = reason;
            this.mime = mime;
            this.encoding = encoding;
            this.cacheControl = cacheControl;
            this.body = body;
        }

        WebResourceResponse toResponse(String origin) {
            Map<String, String> headers = corsHeaders(origin);
            headers.put("Cache-Control",
                    cacheControl == null ? "no-store" : cacheControl);
            return new WebResourceResponse(mime, encoding, status, reason, headers,
                    new ByteArrayInputStream(body));
        }
    }

    private static final class DiskAssetCache {
        private static final Object LOCK = new Object();
        private static File directory;
        private static long totalBytes;
        private static boolean initialized;

        static CachedAsset get(BridgeState state, String cacheKey) {
            synchronized (LOCK) {
                if (!ensureInitialized(state)) {
                    return null;
                }
                File file = new File(directory, diskKey(cacheKey) + ".bin");
                if (!file.isFile()) {
                    return null;
                }
                Entry entry = readEntry(file);
                if (entry == null || isExpired(entry.asset.cacheControl, entry.fetchedAt)) {
                    deleteTracked(file);
                    return null;
                }
                long now = System.currentTimeMillis();
                if (now - file.lastModified() > 60000L) {
                    file.setLastModified(now);
                }
                return entry.asset;
            }
        }

        static void put(BridgeState state, String cacheKey, CachedAsset asset) {
            if (!shouldCache(asset) || parseMaxAgeMillis(asset.cacheControl) == 0L) {
                return;
            }
            synchronized (LOCK) {
                if (!ensureInitialized(state)) {
                    return;
                }
                String key = diskKey(cacheKey);
                File temp = new File(directory, key + ".tmp");
                try {
                    writeEntry(temp, asset);
                } catch (IOException exception) {
                    temp.delete();
                    return;
                }
                long entryBytes = temp.length();
                if (entryBytes > ASSET_DISK_CACHE_BYTES) {
                    temp.delete();
                    return;
                }
                File target = new File(directory, key + ".bin");
                long oldBytes = 0L;
                if (target.isFile()) {
                    oldBytes = target.length();
                    if (!target.delete()) {
                        temp.delete();
                        return;
                    }
                }
                if (!temp.renameTo(target)) {
                    temp.delete();
                    return;
                }
                totalBytes += entryBytes - oldBytes;
                trimLocked();
            }
        }

        private static boolean ensureInitialized(BridgeState state) {
            if (initialized) {
                return directory != null;
            }
            File dir = state.assetCacheDirectory();
            if (!dir.exists() && !dir.mkdirs()) {
                initialized = true;
                return false;
            }
            long total = 0L;
            File[] files = dir.listFiles();
            if (files != null) {
                for (File file : files) {
                    if (!file.isFile()) {
                        continue;
                    }
                    if (file.getName().endsWith(".tmp")) {
                        file.delete();
                    } else if (file.getName().endsWith(".bin")) {
                        total += file.length();
                    }
                }
            }
            directory = dir;
            totalBytes = total;
            initialized = true;
            trimLocked();
            return true;
        }

        private static void trimLocked() {
            if (directory == null || totalBytes <= ASSET_DISK_CACHE_BYTES) {
                return;
            }
            File[] files = directory.listFiles();
            if (files == null) {
                totalBytes = 0L;
                return;
            }
            Arrays.sort(files, (left, right) ->
                    Long.compare(left.lastModified(), right.lastModified()));
            for (File file : files) {
                if (totalBytes <= ASSET_DISK_TARGET_BYTES) {
                    break;
                }
                if (!file.isFile() || !file.getName().endsWith(".bin")) {
                    continue;
                }
                long length = file.length();
                if (file.delete()) {
                    totalBytes -= length;
                }
            }
            if (totalBytes < 0L) {
                totalBytes = 0L;
            }
        }

        private static void deleteTracked(File file) {
            if (file == null) {
                return;
            }
            long length = file.length();
            if (file.delete()) {
                totalBytes -= length;
            }
        }

        private static boolean isExpired(String cacheControl, long fetchedAt) {
            long maxAge = parseMaxAgeMillis(cacheControl);
            if (maxAge < 0L) {
                maxAge = DEFAULT_DISK_TTL_MS;
            }
            return maxAge <= 0L || System.currentTimeMillis() - fetchedAt > maxAge;
        }

        private static Entry readEntry(File file) {
            try (DataInputStream input = new DataInputStream(
                    new BufferedInputStream(new FileInputStream(file)))) {
                if (input.readInt() != DISK_CACHE_MAGIC
                        || input.readInt() != DISK_CACHE_VERSION) {
                    return null;
                }
                int status = input.readInt();
                if (status != HttpURLConnection.HTTP_OK) {
                    return null;
                }
                String reason = input.readUTF();
                String mime = input.readUTF();
                String encoding = input.readUTF();
                String cacheControl = input.readUTF();
                if (encoding.isEmpty()) {
                    encoding = null;
                }
                if (cacheControl.isEmpty()) {
                    cacheControl = null;
                }
                long fetchedAt = input.readLong();
                int length = input.readInt();
                if (length < 0 || length > MAX_CACHEABLE_ASSET_BYTES) {
                    return null;
                }
                byte[] body = new byte[length];
                input.readFully(body);
                CachedAsset asset = new CachedAsset(status, reason,
                        mime.isEmpty() ? "application/octet-stream" : mime,
                        encoding, cacheControl, body);
                if (!shouldCache(asset)) {
                    return null;
                }
                return new Entry(asset, fetchedAt);
            } catch (IOException exception) {
                return null;
            }
        }

        private static void writeEntry(File file, CachedAsset asset) throws IOException {
            try (DataOutputStream output = new DataOutputStream(
                    new BufferedOutputStream(new FileOutputStream(file)))) {
                output.writeInt(DISK_CACHE_MAGIC);
                output.writeInt(DISK_CACHE_VERSION);
                output.writeInt(asset.status);
                output.writeUTF(asset.reason == null ? "" : asset.reason);
                output.writeUTF(asset.mime == null ? "" : asset.mime);
                output.writeUTF(asset.encoding == null ? "" : asset.encoding);
                output.writeUTF(asset.cacheControl == null ? "" : asset.cacheControl);
                output.writeLong(System.currentTimeMillis());
                output.writeInt(asset.body.length);
                output.write(asset.body);
            }
        }

        private static String diskKey(String cacheKey) {
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] hash = digest.digest(cacheKey.getBytes(StandardCharsets.UTF_8));
                StringBuilder builder = new StringBuilder(hash.length * 2);
                for (byte value : hash) {
                    builder.append(Character.forDigit((value >> 4) & 0xF, 16));
                    builder.append(Character.forDigit(value & 0xF, 16));
                }
                return builder.toString();
            } catch (NoSuchAlgorithmException exception) {
                return Integer.toHexString(cacheKey.hashCode())
                        + "_" + Integer.toHexString(cacheKey.length());
            }
        }

        private static final class Entry {
            final CachedAsset asset;
            final long fetchedAt;

            Entry(CachedAsset asset, long fetchedAt) {
                this.asset = asset;
                this.fetchedAt = fetchedAt;
            }
        }
    }

    private static WebResourceResponse preflight(Map<String, String> requestHeaders, String origin) {
        Map<String, String> headers = corsHeaders(origin);
        headers.put("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
        String requestedHeaders = requestHeaders.get("Access-Control-Request-Headers");
        headers.put("Access-Control-Allow-Headers",
                requestedHeaders == null || requestedHeaders.isEmpty() ? "*" : requestedHeaders);
        headers.put("Access-Control-Max-Age", "600");
        return new WebResourceResponse("text/plain", null, 204, "No Content",
                headers, new ByteArrayInputStream(new byte[0]));
    }

    private static WebResourceResponse errorResponse(String origin, String message) {
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        return new WebResourceResponse("text/plain", "utf-8", 502, "Bad Gateway",
                corsHeaders(origin), new ByteArrayInputStream(bytes));
    }

    private static Map<String, String> corsHeaders(String origin) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Access-Control-Allow-Origin", origin);
        if (!"*".equals(origin)) {
            headers.put("Access-Control-Allow-Credentials", "true");
        }
        headers.put("Access-Control-Expose-Headers", "*");
        headers.put("Vary", "Origin");
        return headers;
    }

    static boolean isGameHost(String lowerHost) {
        return "17roco.qq.com".equals(lowerHost) || lowerHost.endsWith(".17roco.qq.com");
    }

    /** 系统内存紧张时释放内存缓存；磁盘缓存保留。 */
    static void trimMemoryCache() {
        ASSET_CACHE.evictAll();
    }

    /**
     * 官方头像图床。当前 Global.xml 里 AVATAR_ROOT 指向
     * roco-xxxxx.sh.gfp.tencent-cloud.com/avatar/{key}，旧地址是 roco.store.qq.com。
     */
    private static boolean isAvatarHost(String lowerHost) {
        return lowerHost.endsWith(".gfp.tencent-cloud.com")
                || "gfp.tencent-cloud.com".equals(lowerHost)
                || "roco.store.qq.com".equals(lowerHost);
    }

    private static String safeHostPath(Uri uri) {
        String path = uri.getPath();
        return uri.getHost() + (path == null || path.isEmpty() ? "/" : path);
    }
}
