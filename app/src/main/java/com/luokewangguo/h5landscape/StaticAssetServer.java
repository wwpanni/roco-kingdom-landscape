package com.luokewangguo.h5landscape;

import android.content.Context;
import android.content.res.AssetManager;
import android.util.Log;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import fi.iki.elonen.NanoHTTPD;

/**
 * 仅监听 127.0.0.1 的静态文件服务器：提供 Ruffle 页面、Ruffle 本体（js/wasm）和运行期 JSON。
 * 游戏资源请求不经过这里，而是由 WebViewClient.shouldInterceptRequest 加 CORS 后转发。
 */
final class StaticAssetServer extends NanoHTTPD {
    private static final String TAG = "RocoClassic";

    private final AssetManager assets;
    private final BridgeState state;

    StaticAssetServer(Context context, BridgeState state) {
        super("127.0.0.1", 0);
        this.assets = context.getApplicationContext().getAssets();
        this.state = state;
    }

    int getHttpPort() {
        return getListeningPort();
    }

    @Override
    public Response serve(IHTTPSession session) {
        String uri = session.getUri();
        if (uri == null || uri.isEmpty() || "/".equals(uri) || "/ruffle.html".equals(uri)) {
            return serveAsset("ruffle.html", "text/html; charset=utf-8");
        }
        if ("/runtime.json".equals(uri)) {
            byte[] bytes = state.buildRuntimeJson().getBytes(StandardCharsets.UTF_8);
            Response response = newFixedLengthResponse(Response.Status.OK,
                    "application/json; charset=utf-8", new ByteArrayInputStream(bytes), bytes.length);
            response.addHeader("Cache-Control", "no-store");
            return response;
        }
        if (uri.startsWith("/ruffle/")) {
            String name = uri.substring("/ruffle/".length());
            if (name.isEmpty() || name.contains("..") || name.indexOf('/') >= 0
                    || name.indexOf('\\') >= 0) {
                return notFound();
            }
            String mime = "application/octet-stream";
            if (name.endsWith(".js")) {
                mime = "application/javascript";
            } else if (name.endsWith(".wasm")) {
                mime = "application/wasm";
            } else if (name.endsWith(".html")) {
                mime = "text/html; charset=utf-8";
            }
            return serveAsset("ruffle/" + name, mime);
        }
        if ("/favicon.ico".equals(uri)) {
            return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "");
        }
        return notFound();
    }

    private Response serveAsset(String assetPath, String mime) {
        try (InputStream input = assets.open(assetPath)) {
            byte[] bytes = readAll(input);
            Response response = newFixedLengthResponse(Response.Status.OK, mime,
                    new ByteArrayInputStream(bytes), bytes.length);
            response.addHeader("Cache-Control", "no-store");
            return response;
        } catch (IOException exception) {
            Log.w(TAG, "Unable to serve asset " + assetPath, exception);
            return notFound();
        }
    }

    private Response notFound() {
        return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "not found");
    }

    private static byte[] readAll(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            output.write(buffer, 0, read);
        }
        return output.toByteArray();
    }
}
