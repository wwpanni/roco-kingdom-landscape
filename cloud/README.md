# 洛克王国云玩（Docker 部署）

在 Linux / 飞牛 NAS 上用 Docker 运行原版 Adobe Flash Player，手机 APP 只负责显示画面和回传触摸。
游戏逻辑与内存全部在服务器上，不再受手机端 Ruffle 性能和内存泄漏限制。

## 组成

- `Dockerfile`：Ubuntu 22.04 + Xvfb + Pale Moon（支持 NPAPI）+ 去时间炸弹的 Flash Player 32 NPAPI + ffmpeg + xdotool + Python WebSocket 服务
- `entrypoint.sh`：生成页面、启动虚拟显示器和浏览器
- `server.py`：WebSocket 画面流（MJPEG 帧）+ 触摸回传（xdotool）
- `web/roco.html`：内嵌官方 `main.swf` 与补齐的 ExternalInterface 函数
- `docker-compose.yml`：单容器部署

## 飞牛 NAS 部署步骤

1. 在飞牛上打开 **Docker → 项目 / Compose**，新建项目，上传本目录（`cloud/`）全部文件。
2. 在项目目录创建 `.env` 文件：

```env
ROCO_PORT=8765
ROCO_TOKEN=换成你自己的随机令牌
ROCO_FPS=20
ROCO_QUALITY=5
ROCO_TOKENS={"angel_uin":"你的QQ号","angel_key":"...","skey":"...","pskey":"..."}
```

> 令牌获取：手机 APP 登录一次后，`ROCO_TOKENS` 可在容器内通过游戏重新登录获取；
> 也可以留空 `{}`，然后在容器的 Pale Moon 里访问 `https://17roco.qq.com/login.html` 登录一次，
> 把得到的 cookie 填入 `.env` 后重启容器。

3. 构建并启动：

```bash
docker compose up -d --build
docker compose logs -f
```

看到 `Roco Cloud listening on 0.0.0.0:8765` 即为启动成功。

4. 手机 APP：返回菜单 → **连接云玩服务器** → 填写：

- 局域网：`ws://飞牛NAS的IP:8765`
- 公网（建议配反代 + HTTPS）：`wss://你的域名`
- 访问令牌：与 `.env` 中 `ROCO_TOKEN` 一致

## 公网安全建议

不要直接把 8765 裸奔到公网。建议在飞牛的反向代理（Nginx / Caddy）里配置 WebSocket 转发 + HTTPS：

```nginx
location / {
    proxy_pass http://127.0.0.1:8765;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_read_timeout 3600s;
}
```

这样手机用 `wss://你的域名`，流量加密且带 `ROCO_TOKEN` 鉴权。

## 参数调整

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `ROCO_FPS` | 20 | 画面帧率，服务器 CPU 紧张可降到 15 |
| `ROCO_QUALITY` | 5 | MJPEG 质量（1 最好，10 最省带宽），网络差可调到 8~10 |
| `ROCO_WIDTH` / `ROCO_HEIGHT` | 960 / 560 | 虚拟显示器分辨率 |
| `ROCO_TOKEN` | roco | 手机连接时必须一致的访问令牌 |

## 常用管理命令

```bash
docker compose up -d --build   # 构建/更新
docker compose restart         # 重启
docker compose logs -f         # 看日志
docker compose down            # 停止
```

## 已知限制

- 首次运行需向容器提供有效的 QQ 登录令牌（`angel_uin` / `angel_key`）；令牌只保存在你自己的 NAS 上。
- 音频当前不随画面流传输（仅画面与鼠标操作）；如需要音频可后续加 WebRTC 音轨。
- 原版 Flash 32 NPAPI 为已停止支持的软件，仅建议在私有网络/个人环境使用。
