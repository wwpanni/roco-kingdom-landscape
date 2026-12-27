#!/usr/bin/env python3
"""Roco Cloud: WebSocket 画面流 + 触摸回传 -> xdotool。"""
import argparse
import asyncio
import subprocess
import websockets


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


async def frame_loop(websocket, ffmpeg_proc, fps):
    stream = ffmpeg_proc.stdout
    loop = asyncio.get_running_loop()
    last = 0.0
    while True:
        frame = await loop.run_in_executor(None, read_jpeg_frame, stream)
        if not frame:
            await asyncio.sleep(0.1)
            continue
        now = loop.time()
        interval = 1.0 / max(fps, 1)
        if now - last < interval:
            await asyncio.sleep(interval - (now - last))
        last = loop.time()
        await websocket.send(frame)


async def handler(websocket, token, ffmpeg_proc, fps, width, height):
    try:
        auth = await asyncio.wait_for(websocket.recv(), timeout=10)
    except Exception:
        return
    if auth != f"AUTH {token}":
        if auth.startswith("AUTH "):
            await websocket.send("BAD_TOKEN")
            await websocket.close()
            return

    await websocket.send(f"READY {width} {height} {fps}")
    sender = asyncio.create_task(frame_loop(websocket, ffmpeg_proc, fps))
    try:
        async for message in websocket:
            if isinstance(message, str) and message.startswith("LOGIN "):
                # 手机把已保存的 QQ 令牌直接传过来，无需在 NAS 上手工配置
                tokens_json = message[6:]
                subprocess.Popen(["/opt/roco/start_browser.sh", tokens_json],
                                 stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                await websocket.send("LOGIN_OK")
            elif isinstance(message, str) and message.startswith("TOUCH "):
                parts = message.split()
                if len(parts) == 4:
                    action, x, y = parts[1], float(parts[2]), float(parts[3])
                    x = max(0, min(width - 1, int(x)))
                    y = max(0, min(height - 1, int(y)))
                    cmd = ["xdotool", "mousemove", str(x), str(y)]
                    if action == "down":
                        cmd += ["mousedown", "1"]
                    elif action == "up":
                        cmd += ["mouseup", "1"]
                    elif action != "move":
                        continue
                    subprocess.run(cmd, check=False)
    except websockets.ConnectionClosed:
        pass
    finally:
        sender.cancel()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--token", default="roco")
    parser.add_argument("--fps", type=int, default=20)
    parser.add_argument("--quality", type=int, default=5)
    parser.add_argument("--width", type=int, default=960)
    parser.add_argument("--height", type=int, default=560)
    parser.add_argument("--port", type=int, default=8765)
    args = parser.parse_args()

    ffmpeg_proc = subprocess.Popen(
        ["ffmpeg", "-hide_banner", "-loglevel", "error",
         "-f", "x11grab", "-framerate", str(args.fps),
         "-video_size", f"{args.width}x{args.height}", "-i", ":99",
         "-c:v", "mjpeg", "-q:v", str(args.quality), "-f", "image2pipe", "pipe:1"],
        stdout=subprocess.PIPE,
    )

    async def serve():
        async with websockets.serve(
            lambda ws: handler(ws, args.token, ffmpeg_proc, args.fps, args.width, args.height),
            "0.0.0.0", args.port, max_size=1 << 20,
            ping_interval=20, ping_timeout=20,
        ):
            print(f"Roco Cloud listening on 0.0.0.0:{args.port}", flush=True)
            await asyncio.Future()

    try:
        asyncio.run(serve())
    finally:
        ffmpeg_proc.terminate()


if __name__ == "__main__":
    main()
