#!/usr/bin/env python3
"""Roco Cloud: 纯标准库 WebSocket 画面流 + 触摸回传 -> xdotool。"""
import argparse
import base64
import hashlib
import os
import socket
import struct
import subprocess
import threading
import time

GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"


def read_jpeg_frame(stream):
    """从 MJPEG image2pipe 读取一帧 JPEG（SOI..EOI）。"""
    data = bytearray()
    while True:
        byte = stream.read(1)
        if not byte:
            return None
        data += byte
        if byte == b'\xff':
            while True:
                marker = stream.read(1)
                if not marker:
                    return None
                data += marker
                if marker != b'\xff':
                    break
            if marker == b'\xd8':
                break
    while True:
        b = stream.read(1)
        if not b:
            return None
        data += b
        if data[-2:] == b'\xff\xd9':
            return bytes(data)


def ws_send(conn, payload, opcode=2):
    """服务端发送帧：按 RFC 6455 服务端帧不掩码。"""
    header = bytearray([0x80 | opcode])
    n = len(payload)
    if n < 126:
        header.append(n)
    elif n < 65536:
        header.append(126)
        header += struct.pack("!H", n)
    else:
        header.append(127)
        header += struct.pack("!Q", n)
    conn.sendall(bytes(header) + payload)


def ws_recv(conn):
    def exact(n):
        buf = bytearray()
        while len(buf) < n:
            chunk = conn.recv(n - len(buf))
            if not chunk:
                return None
            buf += chunk
        return bytes(buf)

    head = exact(2)
    if not head:
        return None
    opcode = head[0] & 0x0F
    length = head[1] & 0x7F
    if length == 126:
        ext = exact(2)
        if not ext:
            return None
        length = struct.unpack("!H", ext)[0]
    elif length == 127:
        ext = exact(8)
        if not ext:
            return None
        length = struct.unpack("!Q", ext)[0]
    mask = exact(4) if (head[1] & 0x80) else None
    payload = exact(length)
    if payload is None:
        return None
    if mask:
        payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    return opcode, payload


def start_ffmpeg(fps, quality, width, height):
    return subprocess.Popen(
        ["ffmpeg", "-hide_banner", "-loglevel", "error",
         "-f", "x11grab", "-framerate", str(fps),
         "-video_size", f"{width}x{height}", "-i", ":99",
         "-c:v", "mjpeg", "-q:v", str(quality),
         "-f", "image2pipe", "pipe:1"],
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
    )


def handle_client(conn, token, fps, quality, width, height):
    ffmpeg_proc = None
    try:
        request = b""
        while b"\r\n\r\n" not in request:
            chunk = conn.recv(4096)
            if not chunk:
                return
            request += chunk
        key = ""
        for line in request.decode("utf-8", "ignore").split("\r\n"):
            if line.lower().startswith("sec-websocket-key:"):
                key = line.split(":", 1)[1].strip()
        accept = base64.b64encode(hashlib.sha1((key + GUID).encode()).digest()).decode()
        conn.sendall(
            ("HTTP/1.1 101 Switching Protocols\r\n"
             "Upgrade: websocket\r\nConnection: Upgrade\r\n"
             f"Sec-WebSocket-Accept: {accept}\r\n\r\n").encode()
        )

        first = ws_recv(conn)
        if not first:
            return
        opcode, data = first
        if opcode != 1 or data.decode("utf-8", "ignore") != f"AUTH {token}":
            ws_send(conn, b"BAD_TOKEN", 1)
            return
        send_lock = threading.Lock()
        ws_send(conn, f"READY {width} {height} {fps}".encode(), 1)

        # 每个连接独立抓屏，避免多个客户端同时读同一条 MJPEG 管道造成花屏。
        ffmpeg_proc = start_ffmpeg(fps, quality, width, height)
        stop = threading.Event()
        stream = ffmpeg_proc.stdout

        def frame_sender():
            last = 0.0
            while not stop.is_set():
                frame = read_jpeg_frame(stream)
                if not frame:
                    time.sleep(0.05)
                    continue
                now = time.monotonic()
                interval = 1.0 / max(fps, 1)
                if now - last < interval:
                    time.sleep(interval - (now - last))
                last = time.monotonic()
                try:
                    with send_lock:
                        ws_send(conn, frame, 2)
                except Exception:
                    stop.set()
                    break

        sender = threading.Thread(target=frame_sender, daemon=True)
        sender.start()

        while not stop.is_set():
            msg = ws_recv(conn)
            if msg is None:
                break
            opcode, data = msg
            if opcode == 8:
                break
            if opcode == 9:
                with send_lock:
                    ws_send(conn, data, 10)
                continue
            if opcode != 1:
                continue
            text = data.decode("utf-8", "ignore")
            if text.startswith("LOGIN "):
                subprocess.Popen(["/opt/roco/start_browser.sh", text[6:]],
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                with send_lock:
                    ws_send(conn, b"LOGIN_OK", 1)
            elif text.startswith("TOUCH "):
                parts = text.split()
                if len(parts) == 4:
                    action = parts[1]
                    x = max(0, min(width - 1, int(float(parts[2]))))
                    y = max(0, min(height - 1, int(float(parts[3]))))
                    cmd = ["xdotool", "mousemove", str(x), str(y)]
                    if action == "down":
                        cmd += ["mousedown", "1"]
                    elif action == "up":
                        cmd += ["mouseup", "1"]
                    elif action != "move":
                        continue
                    subprocess.run(cmd, check=False)
        stop.set()
    except Exception as exc:
        print("client error:", exc, flush=True)
    finally:
        try:
            conn.close()
        except Exception:
            pass
        if ffmpeg_proc is not None:
            ffmpeg_proc.terminate()
            try:
                ffmpeg_proc.wait(timeout=2)
            except Exception:
                ffmpeg_proc.kill()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--token", default="roco")
    parser.add_argument("--fps", type=int, default=20)
    parser.add_argument("--quality", type=int, default=5)
    parser.add_argument("--width", type=int, default=960)
    parser.add_argument("--height", type=int, default=560)
    parser.add_argument("--port", type=int, default=8765)
    args = parser.parse_args()

    server = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    server.bind(("0.0.0.0", args.port))
    server.listen(5)
    print(f"Roco Cloud listening on 0.0.0.0:{args.port}", flush=True)
    try:
        while True:
            conn, _ = server.accept()
            threading.Thread(
                target=handle_client,
                args=(conn, args.token, args.fps, args.quality, args.width, args.height),
                daemon=True,
            ).start()
    finally:
        server.close()


if __name__ == "__main__":
    main()
