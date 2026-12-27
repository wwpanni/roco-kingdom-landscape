package com.luokewangguo.h5landscape;

import android.net.Uri;
import android.util.Log;

import org.java_websocket.WebSocket;
import org.java_websocket.handshake.ClientHandshake;
import org.java_websocket.server.WebSocketServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 本地 WebSocket → TCP 中继，专门给 Ruffle Web 的 socketProxy 使用。
 *
 * <p>Ruffle 网页版不能直接创建 TCP 连接，只能通过 WebSocket 把 Socket 数据交给外部中继。
 * 这里只监听 127.0.0.1，并且只允许连接 *.17roco.qq.com，避免变成开放代理。</p>
 */
final class SocketBridgeServer extends WebSocketServer {
    private static final String TAG = "RocoClassic";

    interface ConnectionListener {
        void onTcpConnected(String host, int port);
    }

    private final BridgeState state;
    private final Map<WebSocket, Upstream> connections = new ConcurrentHashMap<>();
    private volatile ConnectionListener connectionListener;

    SocketBridgeServer(int port, BridgeState state) {
        super(new InetSocketAddress("127.0.0.1", port));
        this.state = state;
        setReuseAddr(true);
        setConnectionLostTimeout(0);
    }

    void setConnectionListener(ConnectionListener listener) {
        connectionListener = listener;
    }

    @Override
    public void onStart() {
        state.log("SocketBridge 已启动 127.0.0.1:" + getPort());
    }

    @Override
    public void onOpen(WebSocket webSocket, ClientHandshake handshake) {
        String resource = handshake == null ? "" : handshake.getResourceDescriptor();
        String host = null;
        int port = -1;
        try {
            Uri uri = Uri.parse(resource);
            host = uri.getQueryParameter("host");
            String portValue = uri.getQueryParameter("port");
            port = portValue == null ? -1 : Integer.parseInt(portValue);
        } catch (Exception exception) {
            state.log("SocketBridge 非法参数: " + resource);
            webSocket.close(1008, "bad target");
            return;
        }
        host = host == null ? "" : host.trim().toLowerCase(Locale.US);
        if (!isAllowedTarget(host) || port < 1 || port > 65535) {
            state.log("SocketBridge 拒绝目标: " + host + ":" + port);
            webSocket.close(1008, "target not allowed");
            return;
        }

        try {
            Upstream upstream = new Upstream(webSocket, host, port);
            connections.put(webSocket, upstream);
            state.log("SocketBridge TCP 已连接 " + host + ":" + port);
            upstream.startReader();
            ConnectionListener listener = connectionListener;
            if (listener != null) {
                listener.onTcpConnected(host, port);
            }
        } catch (IOException exception) {
            state.log("SocketBridge TCP 连接失败 " + host + ":" + port
                    + " (" + exception.getClass().getSimpleName() + ")");
            try {
                webSocket.close(1011, "tcp connect failed");
            } catch (Exception ignored) {
                // 连接可能已经关闭。
            }
        }
    }

    @Override
    public void onClose(WebSocket webSocket, int code, String reason, boolean remote) {
        cleanup(webSocket);
    }

    @Override
    public void onMessage(WebSocket webSocket, ByteBuffer message) {
        Upstream upstream = connections.get(webSocket);
        if (upstream != null) {
            upstream.writeToTcp(message);
        }
    }

    @Override
    public void onMessage(WebSocket webSocket, String message) {
        Upstream upstream = connections.get(webSocket);
        if (upstream != null) {
            upstream.writeToTcp(message.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Override
    public void onError(WebSocket webSocket, Exception exception) {
        if (webSocket != null) {
            cleanup(webSocket);
        }
        state.log("SocketBridge 错误: " + (exception == null ? "unknown"
                : exception.getClass().getSimpleName()));
        Log.w(TAG, "SocketBridge error", exception);
    }

    private void cleanup(WebSocket webSocket) {
        Upstream upstream = connections.remove(webSocket);
        if (upstream != null) {
            upstream.close();
        }
    }

    private static boolean isAllowedTarget(String host) {
        return "17roco.qq.com".equals(host) || host.endsWith(".17roco.qq.com");
    }

    private final class Upstream {
        private final WebSocket webSocket;
        private final Socket tcpSocket;
        private final InputStream tcpInput;
        private final OutputStream tcpOutput;
        private final String targetHost;
        private final int targetPort;
        private volatile boolean closed;

        Upstream(WebSocket webSocket, String host, int port) throws IOException {
            this.webSocket = webSocket;
            this.targetHost = host;
            this.targetPort = port;
            this.tcpSocket = new Socket();
            this.tcpSocket.connect(new InetSocketAddress(host, port), 12000);
            this.tcpSocket.setTcpNoDelay(true);
            this.tcpInput = tcpSocket.getInputStream();
            this.tcpOutput = tcpSocket.getOutputStream();
        }

        void startReader() {
            Thread reader = new Thread(() -> {
                byte[] buffer = new byte[16 * 1024];
                try {
                    int read;
                    while (!closed && (read = tcpInput.read(buffer)) != -1) {
                        if (read > 0) {
                            byte[] chunk = new byte[read];
                            System.arraycopy(buffer, 0, chunk, 0, read);
                            if (webSocket.isOpen()) {
                                webSocket.send(chunk);
                            } else {
                                break;
                            }
                        }
                    }
                } catch (IOException exception) {
                    if (!closed) {
                        state.log("SocketBridge 读取断开 " + targetHost + ":" + targetPort);
                    }
                } finally {
                    close();
                }
            }, "roco-tcp-reader");
            reader.setDaemon(true);
            reader.start();
        }

        void writeToTcp(ByteBuffer message) {
            if (message == null) {
                return;
            }
            byte[] bytes = new byte[message.remaining()];
            message.get(bytes);
            writeToTcp(bytes);
        }

        synchronized void writeToTcp(byte[] bytes) {
            if (closed) {
                return;
            }
            try {
                tcpOutput.write(bytes);
                tcpOutput.flush();
            } catch (IOException exception) {
                close();
            }
        }

        void close() {
            if (closed) {
                return;
            }
            closed = true;
            connections.remove(webSocket, this);
            try {
                tcpSocket.close();
            } catch (IOException ignored) {
                // 关闭失败无需处理。
            }
            try {
                if (webSocket.isOpen()) {
                    webSocket.close();
                }
            } catch (Exception ignored) {
                // 连接可能已经关闭。
            }
            state.log("SocketBridge 关闭 " + targetHost + ":" + targetPort);
        }
    }
}
