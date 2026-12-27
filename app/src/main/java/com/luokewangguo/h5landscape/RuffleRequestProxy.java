package com.luokewangguo.h5landscape;

import android.net.Uri;
import android.util.LruCache;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 在 WebView 网络层拦截 Ruffle 对 17roco 域名的 HTTP 请求，原生转发并补上 CORS 头。
 *
 * <p>关键点：SWF 的 URL 仍然是官方地址（如 https://res.17roco.qq.com/main.swf），
 * 这样游戏里的域名校验（checkDomain）和相对路径解析才会正常。浏览器同源策略由
 * shouldInterceptRequest 返回的 CORS 响应头解决。</p>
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
    private static final int ASSET_ATTEMPTS = 3;
    private static final long ASSET_RETRY_DELAY_MS = 200L;
    private static final String STORAGE_APP_ASSET = "roco/SpiritStorageApp.swf";
    private static volatile byte[] patchedStorageApp;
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
        if (!isGameHost(host.toLowerCase(Locale.US))) {
            return null;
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
            try {
                cached = fetchAsset(state, uri, requestHeaders);
                if (shouldCache(cached)) {
                    ASSET_CACHE.put(cacheKey, cached);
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
        if (!"GET".equals(method) || !"res.17roco.qq.com".equalsIgnoreCase(uri.getHost())) {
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
        return lower.endsWith(".swf") || lower.endsWith(".png")
                || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".gif") || lower.endsWith(".webp")
                || lower.endsWith(".bmp") || lower.endsWith(".mp3")
                || lower.endsWith(".ogg") || lower.endsWith(".wav")
                || lower.endsWith(".xml") || lower.endsWith(".json")
                || lower.endsWith(".txt") || lower.endsWith(".css")
                || lower.endsWith(".js") || lower.endsWith(".ttf")
                || lower.endsWith(".otf") || lower.endsWith(".fnt")
                || lower.endsWith(".atf");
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
        return !lower.contains("no-store") && !lower.contains("private");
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

    private static String safeHostPath(Uri uri) {
        String path = uri.getPath();
        return uri.getHost() + (path == null || path.isEmpty() ? "/" : path);
    }
}
