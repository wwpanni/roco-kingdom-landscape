package com.luokewangguo.h5landscape;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * QQ H5 一键登录（wtloginmqq://）URL 桥接。
 *
 * <p>腾讯手机登录页在手机上只提供“一键登录”：页面跳转到
 * {@code wtloginmqq://ptlogin/qlogin?p=<编码后的 jump URL>&schemacallback=googlechrome://}，
 * 由手机 QQ 完成授权后再通过 schemacallback 跳回浏览器。直接把它交给系统，可能被
 * 浏览器接管；即使成功拉起 QQ，登录完成后也常常跳到外部浏览器。</p>
 *
 * <p>这里做两件事：</p>
 * <ul>
 *     <li>把 schemacallback 改成 App 自己的 {@code rocoqq://}，并保存解码后的 jump URL；</li>
 *     <li>QQ 回调 {@code rocoqq://(null)<suffix>} 时，把 suffix 拼回 jump URL，
 *     交还 WebView 加载以在 App 内完成登录。</li>
 * </ul>
 *
 * <p>本类不依赖 Android API，方便本地单元验证。</p>
 */
public final class QqLoginUrl {

    public static final String CALLBACK_SCHEME = "rocoqq";
    private static final String CALLBACK_PREFIX = CALLBACK_SCHEME + "://";
    private static final String ENCODED_CALLBACK = "rocoqq%3A%2F%2F";

    public static final class Request {
        public final String qqLaunchUrl;
        public final String innerLoginUrl;

        Request(String qqLaunchUrl, String innerLoginUrl) {
            this.qqLaunchUrl = qqLaunchUrl;
            this.innerLoginUrl = innerLoginUrl;
        }
    }

    private QqLoginUrl() {
    }

    public static boolean isQqLoginUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.US);
        if (!lower.startsWith("wtloginmqq://") && !lower.startsWith("wtloginmqq3://")) {
            return false;
        }
        int queryIndex = url.indexOf('?');
        if (queryIndex < 0) {
            return false;
        }
        for (String part : url.substring(queryIndex + 1).split("&")) {
            if (part.startsWith("p=") && part.length() > 2) {
                return true;
            }
        }
        return false;
    }

    /**
     * 把页面生成的 wtloginmqq URL 改写成回跳到本 App 的版本，同时取出解码后的 jump URL。
     * 无法解析时返回 null。
     */
    public static Request parse(String url) {
        if (!isQqLoginUrl(url)) {
            return null;
        }
        int queryIndex = url.indexOf('?');
        String base = url.substring(0, queryIndex);
        String[] parts = url.substring(queryIndex + 1).split("&");
        String rawP = null;
        StringBuilder params = new StringBuilder();
        for (String part : parts) {
            if (part.isEmpty()) {
                continue;
            }
            String lower = part.toLowerCase(Locale.US);
            if (lower.startsWith("schemacallback=")) {
                // 丢弃页面原本给外部浏览器的回调，避免 QQ 登录后打开 Chrome 等浏览器。
                continue;
            }
            if (lower.startsWith("p=") && rawP == null) {
                rawP = part.substring(2);
            }
            if (params.length() > 0) {
                params.append('&');
            }
            params.append(part);
        }
        if (rawP == null || rawP.isEmpty()) {
            return null;
        }
        if (params.length() > 0) {
            params.append('&');
        }
        params.append("schemacallback=").append(ENCODED_CALLBACK);
        return new Request(base + "?" + params, percentDecode(rawP));
    }

    /**
     * @param innerLoginUrl      {@link #parse(String)} 得到的解码后 jump URL
     * @param callbackIntentUrl  手机 QQ 返回的 {@code rocoqq://...} 完整 URL
     * @return 应交给 WebView 完成的 HTTP(S) URL；无法构造时返回 null
     */
    public static String buildCompletionUrl(String innerLoginUrl, String callbackIntentUrl) {
        if (innerLoginUrl == null || callbackIntentUrl == null) {
            return null;
        }
        if (!isWebUrl(innerLoginUrl)) {
            return null;
        }
        String lowerCallback = callbackIntentUrl.toLowerCase(Locale.US);
        if (!lowerCallback.startsWith(CALLBACK_PREFIX)) {
            return null;
        }
        String suffix = percentDecode(callbackIntentUrl.substring(CALLBACK_PREFIX.length()));
        if (suffix.startsWith("(null)")) {
            suffix = suffix.substring("(null)".length());
        }
        String completion = innerLoginUrl + suffix;
        return isWebUrl(completion) ? completion : null;
    }

    public static boolean isWebUrl(String url) {
        if (url == null) {
            return false;
        }
        String lower = url.toLowerCase(Locale.US);
        return lower.startsWith("https://") || lower.startsWith("http://");
    }

    /**
     * 只解码 %XX，不把 '+' 当作空格；QQ 的 p 参数是 encodeURIComponent 结果，
     * 用 URLDecoder 会错误处理 token 中的 '+'。
     */
    private static String percentDecode(String value) {
        ByteArrayOutputStream output = new ByteArrayOutputStream(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%' && i + 2 < value.length()) {
                int high = Character.digit(value.charAt(i + 1), 16);
                int low = Character.digit(value.charAt(i + 2), 16);
                if (high >= 0 && low >= 0) {
                    output.write((high << 4) | low);
                    i += 2;
                    continue;
                }
            }
            byte[] bytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            output.write(bytes, 0, bytes.length);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }
}
