# 洛克王国云玩（飞牛 NAS / Docker 一键部署）

游戏跑在 NAS 容器的原版 Flash Player 里，手机 APP 只显示画面和回传触摸。
**无需创建 `.env`、无需填写令牌、无需配置登录信息**——手机连接时会自动把本地已保存的 QQ 登录令牌发给容器。

## 飞牛 NAS 部署（3 步）

1. 打开飞牛 **Docker → 项目 → 新建项目**，上传本目录（`cloud/`）全部文件。
2. 点「构建 / 启动」（等价于 `docker compose up -d --build`），无需任何环境变量。
3. 手机 APP → 返回菜单 → **连接云玩服务器** → 只填一行地址：

- 局域网：`ws://飞牛NAS的IP:8765`
- 公网（配好反代 HTTPS 后）：`wss://你的域名`

点「保存并连接」即可，登录信息自动同步，无需再登录 QQ。

## 公网 HTTPS（可选）

如果从外网连接，建议在飞牛「反向代理」里把域名指向本机 8765 并开启 WebSocket 支持：

```nginx
location / {
    proxy_pass http://127.0.0.1:8765;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_read_timeout 3600s;
}
```

然后手机填 `wss://你的域名`。

## 管理命令

```bash
docker compose up -d --build   # 构建/更新
docker compose logs -f         # 看日志
docker compose restart         # 重启
docker compose down            # 停止
```

## 可调参数（默认值已够用，不必改）

| 环境变量 | 默认 | 说明 |
|---|---|---|
| `ROCO_FPS` | 20 | 帧率，CPU 紧张可降到 15 |
| `ROCO_QUALITY` | 5 | MJPEG 质量（1 最好，10 最省带宽） |
| `ROCO_TOKEN` | roco | 内置访问令牌，手机端自动匹配 |

## 说明

- 容器内运行 Pale Moon + 去时间炸弹的 Flash Player 32 NPAPI，与电脑版原版 Flash 同引擎。
- 首次连接时手机把已保存的令牌发到容器，容器据此加载官方 `main.swf`；令牌只存在你自己的 NAS 内存中，不落盘。
- 当前传输画面与鼠标操作，不含音频；如需音频后续可加 WebRTC 音轨。
- Flash 32 为已停止支持的软件，仅建议在个人私有环境使用。
