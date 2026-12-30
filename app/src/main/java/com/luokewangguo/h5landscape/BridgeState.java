package com.luokewangguo.h5landscape;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 运行期状态：登录令牌与已学习的 Socket 映射。
 * 登录令牌通过 Android Keystore 加密保存在应用私有存储，不打印明文。
 */
final class BridgeState {
    private static final String TAG = "RocoClassic";
    private static final String PREFS = "roco_classic_bridge";
    private static final String KEY_MAPPINGS = "learned_socket_mappings";
    private static final String KEY_TOKENS = "session_tokens_v1";
    private static final String[] TOKEN_KEYS = {"angel_uin", "angel_key", "skey", "pskey"};
    private static final String KEY_DISPLAY_MODE = "display_mode";
    private static final String KEY_RENDER_MODE = "render_mode";
    private static final String DISPLAY_STRETCH = "stretch";
    private static final String DISPLAY_FIT = "fit";
    private static final String RENDER_BALANCED = "balanced";
    private static final String RENDER_PERFORMANCE = "performance";
    private static final String RENDER_HIGH = "high";
    private static final String KEY_PIXEL_LEVEL = "stability_pixel_level_v1";
    private static final String KEY_RENDERER_TIER = "stability_renderer_tier_v1";
    private static final String KEY_GOOD_RUNS = "stability_good_runs_v1";
    private static final String KEY_RUN_ACTIVE = "stability_run_active_v1";
    private static final String KEY_LAST_EXIT_TS = "stability_last_exit_ts_v1";
    private static final String KEY_CRASH_STREAK = "stability_crash_streak_v1";
    private static final String KEY_BACKGROUND_MODE = "background_mode";
    private static final String KEY_AUTO_QUALITY = "auto_quality_protection";
    private static final String BACKGROUND_PAUSE = "pause";
    private static final String BACKGROUND_KEEP = "keep";
    // 0=最高画质（121 万像素），5=最低保护档（21 万像素）。
    private static final int[] PIXEL_BUDGETS =
            {1210000, 900000, 660000, 460000, 320000, 210000};
    private static final String[] RENDERER_NAMES = {"wgpu-webgl", "webgl", "canvas"};
    private static final int PRESEED_ZONE_COUNT = 200;
    private static final int PRESEED_ZONE_PORT = 443;
    private static final Pattern ZONE_HOST_PATTERN =
            Pattern.compile("^zone(\\d+)\\.17roco\\.qq\\.com$");
    private final Context appContext;
    private final SharedPreferences preferences;
    private final Object lock = new Object();
    // key = host:port
    private final LinkedHashMap<String, Integer> mappings = new LinkedHashMap<>();
    private JSONObject tokens = new JSONObject();
    private int wsPort;
    private int rendererEventCount;
    private String lastUsedRenderer = "";

    BridgeState(Context context) {
        appContext = context.getApplicationContext();
        preferences = appContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        loadMappingsLocked();
        // 经典版固定使用的服务器：目录、日志，以及常见区服 zone1~zone200:443。
        // 其余非常见 host:port 在运行中自动学习，并按区服端口批量展开。
        addMappingLocked("dir.17roco.qq.com", 443);
        addMappingLocked("stat.17roco.qq.com", 443);
        for (int zone = 1; zone <= PRESEED_ZONE_COUNT; zone++) {
            addMappingLocked(zoneHost(zone), PRESEED_ZONE_PORT);
        }
        loadSavedTokensLocked();
    }

    private static String zoneHost(int zone) {
        return "zone" + zone + ".17roco.qq.com";
    }

    void setWsPort(int port) {
        synchronized (lock) {
            wsPort = port;
        }
    }

    void setTokens(JSONObject value) {
        synchronized (lock) {
            tokens = value == null ? new JSONObject() : value;
            saveTokensLocked();
        }
    }

    void clearTokens() {
        synchronized (lock) {
            tokens = new JSONObject();
            preferences.edit().remove(KEY_TOKENS).commit();
        }
    }

    private void saveTokensLocked() {
        if (!hasTokensLocked()) {
            preferences.edit().remove(KEY_TOKENS).commit();
            return;
        }
        String encrypted = TokenVault.encrypt(tokens.toString());
        if (encrypted == null) {
            Log.w(TAG, "Token storage unavailable; session will not persist");
            return;
        }
        preferences.edit().putString(KEY_TOKENS, encrypted).commit();
    }

    private void loadSavedTokensLocked() {
        String stored = preferences.getString(KEY_TOKENS, null);
        if (stored == null || stored.isEmpty()) {
            return;
        }
        String json = TokenVault.decrypt(stored);
        if (json != null) {
            try {
                JSONObject saved = new JSONObject(json);
                JSONObject restored = new JSONObject();
                for (String key : TOKEN_KEYS) {
                    String value = saved.optString(key, "");
                    if (!value.isEmpty()) {
                        restored.put(key, value);
                    }
                }
                if (!restored.optString("angel_uin", "").isEmpty()
                        && !restored.optString("angel_key", "").isEmpty()) {
                    tokens = restored;
                    return;
                }
            } catch (JSONException exception) {
                Log.w(TAG, "Unable to parse saved session tokens", exception);
            }
        }
        // 密钥失效或内容损坏：删除旧会话，要求重新登录。
        preferences.edit().remove(KEY_TOKENS).commit();
        tokens = new JSONObject();
    }

    boolean hasTokens() {
        synchronized (lock) {
            return hasTokensLocked();
        }
    }

    private boolean hasTokensLocked() {
        return !tokens.optString("angel_uin", "").isEmpty()
                && !tokens.optString("angel_key", "").isEmpty();
    }

    /**
     * 学习一个新的 host:port 映射；返回 true 表示确实新增了映射。
     */
    boolean addMapping(String host, int port) {
        String normalized = normalizeHost(host);
        if (normalized == null || port < 1 || port > 65535) {
            return false;
        }
        synchronized (lock) {
            boolean changed = addMappingLocked(normalized, port);
            // 一旦知道某个区服端口（如 zone8:443），把其他区服同端口也全部补上，
            // 避免下次重载又因为另一个 zoneN 缺少映射而再次重载。
            Matcher matcher = ZONE_HOST_PATTERN.matcher(normalized);
            if (matcher.matches()) {
                int zoneId;
                try {
                    zoneId = Integer.parseInt(matcher.group(1));
                } catch (NumberFormatException exception) {
                    zoneId = 0;
                }
                int maxZone = Math.max(PRESEED_ZONE_COUNT, zoneId);
                for (int zone = 1; zone <= maxZone; zone++) {
                    if (addMappingLocked(zoneHost(zone), port)) {
                        changed = true;
                    }
                }
            }
            if (changed) {
                saveMappingsLocked();
            }
            return changed;
        }
    }

    private boolean addMappingLocked(String host, int port) {
        String key = host + ":" + port;
        if (mappings.containsKey(key)) {
            return false;
        }
        mappings.put(key, port);
        return true;
    }

    private static String normalizeHost(String host) {
        if (host == null) {
            return null;
        }
        String normalized = host.trim().toLowerCase(Locale.US);
        if (!normalized.equals("17roco.qq.com") && !normalized.endsWith(".17roco.qq.com")) {
            return null;
        }
        return normalized;
    }

    private void loadMappingsLocked() {
        String raw = preferences.getString(KEY_MAPPINGS, "[]");
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String host = normalizeHost(item.optString("host", ""));
                int port = item.optInt("port", -1);
                if (host != null && port > 0 && port <= 65535) {
                    addMappingLocked(host, port);
                }
            }
        } catch (JSONException exception) {
            Log.w(TAG, "Unable to parse saved socket mappings", exception);
        }
    }

    private void saveMappingsLocked() {
        JSONArray array = new JSONArray();
        for (Map.Entry<String, Integer> entry : mappings.entrySet()) {
            String key = entry.getKey();
            if (isPreseedMappingKey(key)) {
                continue;
            }
            int separator = key.lastIndexOf(':');
            if (separator <= 0) {
                continue;
            }
            try {
                JSONObject item = new JSONObject();
                item.put("host", key.substring(0, separator));
                item.put("port", entry.getValue());
                array.put(item);
            } catch (JSONException ignored) {
                // host/port 都是简单值，不会失败。
            }
        }
        preferences.edit().putString(KEY_MAPPINGS, array.toString()).commit();
    }

    private static boolean isPreseedMappingKey(String key) {
        if ("dir.17roco.qq.com:443".equals(key) || "stat.17roco.qq.com:443".equals(key)) {
            return true;
        }
        Matcher matcher = Pattern.compile("^zone(\\d+)\\.17roco\\.qq\\.com:443$").matcher(key);
        if (!matcher.matches()) {
            return false;
        }
        try {
            int zone = Integer.parseInt(matcher.group(1));
            return zone >= 1 && zone <= PRESEED_ZONE_COUNT;
        } catch (NumberFormatException exception) {
            return false;
        }
    }

    String getDisplayMode() {
        synchronized (lock) {
            return preferences.getString(KEY_DISPLAY_MODE, DISPLAY_FIT);
        }
    }

    boolean isFitDisplayMode() {
        return DISPLAY_FIT.equals(getDisplayMode());
    }

    void setFitDisplayMode(boolean fit) {
        synchronized (lock) {
            preferences.edit().putString(KEY_DISPLAY_MODE,
                    fit ? DISPLAY_FIT : DISPLAY_STRETCH).apply();
        }
    }

    /**
     * @return 0=流畅，1=清晰，2=高清
     */
    int getRenderLevel() {
        synchronized (lock) {
            String mode = preferences.getString(KEY_RENDER_MODE, RENDER_BALANCED);
            if (RENDER_PERFORMANCE.equals(mode)) {
                return 0;
            }
            if (RENDER_HIGH.equals(mode)) {
                return 2;
            }
            return 1;
        }
    }

    void setRenderLevel(int level) {
        synchronized (lock) {
            String mode;
            if (level <= 0) {
                mode = RENDER_PERFORMANCE;
            } else if (level >= 2) {
                mode = RENDER_HIGH;
            } else {
                mode = RENDER_BALANCED;
            }
            preferences.edit().putString(KEY_RENDER_MODE, mode).apply();
        }
    }

    float getDprCap() {
        int level = getRenderLevel();
        if (level == 0) {
            return 1.0f;
        }
        if (level == 2) {
            return 2.0f;
        }
        return 1.5f;
    }

    // ------------------------------------------------------------ 稳定性 / 自动画质

    int getPixelLevel() {
        synchronized (lock) {
            return pixelLevelLocked();
        }
    }

    int getPixelBudget() {
        synchronized (lock) {
            return PIXEL_BUDGETS[pixelLevelLocked()];
        }
    }

    int getRendererTier() {
        synchronized (lock) {
            return rendererTierLocked();
        }
    }

    String getRendererName() {
        synchronized (lock) {
            return RENDERER_NAMES[rendererTierLocked()];
        }
    }

    void setRendererTier(int tier) {
        synchronized (lock) {
            int clamped = Math.max(0, Math.min(RENDERER_NAMES.length - 1, tier));
            preferences.edit().putInt(KEY_RENDERER_TIER, clamped).commit();
        }
    }

    String getLastUsedRenderer() {
        synchronized (lock) {
            return lastUsedRenderer;
        }
    }

    void setLastUsedRenderer(String name) {
        synchronized (lock) {
            lastUsedRenderer = name == null ? "" : name;
        }
    }

    int getGoodRuns() {
        synchronized (lock) {
            return preferences.getInt(KEY_GOOD_RUNS, 0);
        }
    }

    boolean isBackgroundKeepAlive() {
        synchronized (lock) {
            return BACKGROUND_KEEP.equals(
                    preferences.getString(KEY_BACKGROUND_MODE, BACKGROUND_KEEP));
        }
    }

    boolean isAutoQualityEnabled() {
        synchronized (lock) {
            return preferences.getBoolean(KEY_AUTO_QUALITY, true);
        }
    }

    void setAutoQualityEnabled(boolean enabled) {
        synchronized (lock) {
            preferences.edit().putBoolean(KEY_AUTO_QUALITY, enabled).commit();
        }
    }

    void setBackgroundKeepAlive(boolean keep) {
        synchronized (lock) {
            preferences.edit().putString(KEY_BACKGROUND_MODE,
                    keep ? BACKGROUND_KEEP : BACKGROUND_PAUSE).commit();
        }
    }

    boolean isRunActive() {
        synchronized (lock) {
            return preferences.getBoolean(KEY_RUN_ACTIVE, false);
        }
    }

    void setRunActive(boolean active) {
        synchronized (lock) {
            preferences.edit().putBoolean(KEY_RUN_ACTIVE, active).commit();
        }
    }

    long getLastExitTimestamp() {
        synchronized (lock) {
            return preferences.getLong(KEY_LAST_EXIT_TS, 0L);
        }
    }

    void setLastExitTimestamp(long timestamp) {
        synchronized (lock) {
            preferences.edit().putLong(KEY_LAST_EXIT_TS, timestamp).commit();
        }
    }

    /** 一次正常启动（非崩溃）：连续两次正常启动后自动回升一档画质。 */
    void recordCleanRun() {
        synchronized (lock) {
            int goodRuns = preferences.getInt(KEY_GOOD_RUNS, 0) + 1;
            int level = pixelLevelLocked();
            SharedPreferences.Editor editor = preferences.edit();
            editor.putInt(KEY_CRASH_STREAK, 0);
            if (goodRuns >= 2 && level > 0) {
                level--;
                goodRuns = 0;
                editor.putInt(KEY_PIXEL_LEVEL, level);
            }
            editor.putInt(KEY_GOOD_RUNS, goodRuns);
            editor.commit();
        }
    }

    /** 一次崩溃：降低一档画质；连续两次崩溃再降一档渲染方式。 */
    void recordCrash() {
        synchronized (lock) {
            int level = pixelLevelLocked();
            int tier = rendererTierLocked();
            int crashStreak = preferences.getInt(KEY_CRASH_STREAK, 0) + 1;
            SharedPreferences.Editor editor = preferences.edit();
            if (level < PIXEL_BUDGETS.length - 1) {
                editor.putInt(KEY_PIXEL_LEVEL, level + 1);
            }
            editor.putInt(KEY_GOOD_RUNS, 0);
            if (crashStreak >= 2 && tier < RENDERER_NAMES.length - 1) {
                editor.putInt(KEY_RENDERER_TIER, tier + 1);
                crashStreak = 0;
            }
            editor.putInt(KEY_CRASH_STREAK, crashStreak);
            editor.commit();
        }
    }

    /** WebGL 上下文丢失且没有恢复：立刻降低画质并切换一档渲染方式。 */
    void recordContextLoss() {
        synchronized (lock) {
            int level = pixelLevelLocked();
            int tier = rendererTierLocked();
            SharedPreferences.Editor editor = preferences.edit();
            if (level < PIXEL_BUDGETS.length - 1) {
                editor.putInt(KEY_PIXEL_LEVEL, level + 1);
            }
            if (tier < RENDERER_NAMES.length - 1) {
                editor.putInt(KEY_RENDERER_TIER, tier + 1);
            }
            editor.putInt(KEY_GOOD_RUNS, 0);
            editor.putInt(KEY_CRASH_STREAK, 0);
            editor.commit();
        }
    }

    /** WebView 渲染进程退出：降一档画质，连续两次时再降渲染方式。 */
    void recordRendererProcessGone() {
        recordGpuEvent(true, true);
    }

    /** 显存偏高：只降画质，不切渲染方式。 */
    void recordGpuPressure() {
        synchronized (lock) {
            int level = pixelLevelLocked();
            SharedPreferences.Editor editor = preferences.edit();
            if (level < PIXEL_BUDGETS.length - 1) {
                editor.putInt(KEY_PIXEL_LEVEL, level + 1);
            }
            editor.putInt(KEY_GOOD_RUNS, 0);
            editor.commit();
        }
    }

    /** 显存过高需要重载：降画质，连续两次时再降渲染方式。 */
    void recordGpuCritical() {
        recordGpuEvent(true, true);
    }

    private void recordGpuEvent(boolean lowerQuality, boolean bumpEvent) {
        synchronized (lock) {
            int level = pixelLevelLocked();
            SharedPreferences.Editor editor = preferences.edit();
            if (lowerQuality && level < PIXEL_BUDGETS.length - 1) {
                editor.putInt(KEY_PIXEL_LEVEL, level + 1);
            }
            editor.putInt(KEY_GOOD_RUNS, 0);
            if (bumpEvent) {
                rendererEventCount++;
                if (rendererEventCount >= 2) {
                    rendererEventCount = 0;
                    int tier = rendererTierLocked();
                    if (tier < RENDERER_NAMES.length - 1) {
                        editor.putInt(KEY_RENDERER_TIER, tier + 1);
                    }
                }
            }
            editor.commit();
        }
    }

    /** 恢复默认自动画质：清空自动降档与渲染方式记录。 */
    void resetAutomaticQuality() {
        synchronized (lock) {
            rendererEventCount = 0;
            lastUsedRenderer = "";
            preferences.edit()
                    .putInt(KEY_PIXEL_LEVEL, 0)
                    .putInt(KEY_RENDERER_TIER, 0)
                    .putInt(KEY_GOOD_RUNS, 0)
                    .putInt(KEY_CRASH_STREAK, 0)
                    .commit();
        }
    }

    private int pixelLevelLocked() {
        return Math.max(0, Math.min(PIXEL_BUDGETS.length - 1,
                preferences.getInt(KEY_PIXEL_LEVEL, 0)));
    }

    private int rendererTierLocked() {
        return Math.max(0, Math.min(RENDERER_NAMES.length - 1,
                preferences.getInt(KEY_RENDERER_TIER, 0)));
    }

    /**
     * 给本地 ruffle.html 读取的运行配置，包含登录令牌和 socketProxy 列表。
     * 只通过 127.0.0.1 本地页面提供，不写入磁盘。
     */
    String buildRuntimeJson() {
        synchronized (lock) {
            JSONObject root = new JSONObject();
            try {
                root.put("wsPort", wsPort);
                root.put("tokens", tokens);
                root.put("displayMode", getDisplayMode());
                root.put("dprCap", getDprCap());
                root.put("pixelBudget", getPixelBudget());
                root.put("renderer", getRendererName());
                root.put("backgroundMode",
                        isBackgroundKeepAlive() ? BACKGROUND_KEEP : BACKGROUND_PAUSE);
                JSONArray proxies = new JSONArray();
                for (Map.Entry<String, Integer> entry : mappings.entrySet()) {
                    String key = entry.getKey();
                    int separator = key.lastIndexOf(':');
                    if (separator <= 0) {
                        continue;
                    }
                    String host = key.substring(0, separator);
                    int port = entry.getValue();
                    JSONObject item = new JSONObject();
                    item.put("host", host);
                    item.put("port", port);
                    item.put("proxyUrl", "ws://127.0.0.1:" + wsPort
                            + "/bridge?host=" + Uri.encode(host) + "&port=" + port);
                    proxies.put(item);
                }
                root.put("socketProxies", proxies);
            } catch (JSONException exception) {
                Log.w(TAG, "Unable to build runtime json", exception);
            }
            return root.toString();
        }
    }

    void log(String message) {
        if (message == null) {
            return;
        }
        Log.i(TAG, message.length() > 700 ? message.substring(0, 700) + "…" : message);
    }

    byte[] readAsset(String path) {
        try (InputStream input = appContext.getAssets().open(path)) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        } catch (IOException exception) {
            Log.w(TAG, "Unable to read bundled asset: " + path, exception);
            return null;
        }
    }

    File assetCacheDirectory() {
        return new File(appContext.getCacheDir(), "roco-assets");
    }
}
