# 洛克王国经典 Flash 版 · Android（Ruffle）

本仓库现在提供的是**洛克王国经典 Flash 版**的 Android 应用，通过 Ruffle 运行官网经典版
（`https://17roco.qq.com/main.swf` 及官方资源），不再是 H5 Lite 套壳。

应用沿用原 H5 版的包名 `com.luokewangguo.h5landscape` 与签名密钥，因此旧版用户可以通过
应用内更新直接升级，也可以直接覆盖安装。

## 功能

- PC 版 QQ 登录页（二维码/密码），登录成功后自动进入经典版。
- 登录令牌使用 Android Keystore AES-GCM 加密保存在本机，重启无需再次登录；
  返回菜单“重新登录”可清除。
- 画面默认“等比例居中”（保留 960×560 比例），可在返回菜单切换“全屏拉伸”；
  画面比例和清晰度切换都会立即生效，不会重新载入游戏或重新登录。
- 内置目录/日志/区服 Socket 映射，自动学习缺少的服务器地址；清晰度可选
  “流畅（1.0x）/ 清晰（1.5x）/ 高清（2.0x）”，默认清晰。
- 外部资源代理：官方 `Global.xml` 的 `AVATAR_ROOT` 使用腾讯云头像图床
  （如 `roco-xxxx.sh.gfp.tencent-cloud.com`），该 CDN 不带 CORS 头。应用会代理
  游戏页面的外部 GET/HEAD/OPTIONS 请求并补齐 CORS，同时缓存头像资源，修复
  Ruffle 下好友/宠物头像空白的问题。
- 自动画质保护：连续异常退出、WebGL 上下文丢失、WebView 渲染进程退出或显存过高
  时，自动降低渲染分辨率，必要时把渲染方式从 `wgpu-webgl` 降到 `webgl` 再到
  `canvas`；连续两次正常启动后自动回升一档画质。可在返回菜单 →“自动画质保护”
  关闭（关闭后不再自动降低画质，并立即恢复当前分辨率）。
- 显存看护：每隔一段时间读取图形内存占用，超过软阈值就降低分辨率，超过硬阈值就
  自动重载页面释放纹理；自动恢复有次数上限，避免死循环。
- 游戏内“性能与诊断”：返回菜单 →“性能与诊断”，可查看实时帧率、画布分辨率、
  渲染倍率、文字缓存命中率、实际渲染后端、显存占用等，支持复制信息和恢复自动画质。
- 后台运行默认“保持连接（继续运行，实验功能）”，可在返回菜单切换“省电（暂停）”；
  切换后重新加载游戏生效。
- 应用内更新：检查 `latest` Release 的 `update.json`，下载并校验大小和 SHA-256 后
  调起系统安装；更新源默认“国内加速”，也支持“自动（GitHub → 国内加速）/ GitHub 直连”。
  打开 App 会自动检查，也可按返回菜单 →“检查更新”。

## 已知问题

- **NPC/人物对话弹窗的关闭按钮可能无效**：点击人物后会停在对话界面，角色被锁住
  无法移动；当前按返回键 →“重新加载游戏”可以恢复。根因仍在排查中。
- HTTP 代理只处理 GET/HEAD/OPTIONS，POST 请求体会被直接放行，少数接口可能失败。
- 一键手机 QQ 登录暂未实现，只支持 PC 版 QQ 扫码/密码登录。
- 经典版语音、支付、外部跳转、部分特效仍需验证；WebView 性能取决于设备
  （见下方“性能优化与排查”）。
- 支持 Android 8.0（API 26）及以上，建议使用较新的 Android System WebView。

## 性能优化与排查

经典版由 Ruffle（WASM）在 Android System WebView 中运行，性能主要取决于设备
单核性能与 WebView 版本。当前版本针对卡顿做了以下处理：

- **24fps 帧调度**：按 `main.swf` 的真实 24fps 节流 `requestAnimationFrame`，
  并截断后台/卡顿恢复时的超长时间戳，避免一次补跑多帧（补帧风暴）。
- **中文文本测量缓存**：Canvas 设备字体渲染器会对每个相邻字符对做 3 次
  `measureText`，短串结果做记忆化后，仓库/聊天/战斗等文字密集界面的卡顿明显减少。
- **渲染像素预算**：清晰度档位（1.0x / 1.5x / 2.0x）作为上限，另加约 120 万像素的
  画布总预算，平板、折叠屏和分屏不会因为画布过大拖垮 GPU。
- **显式渲染参数**：`frameRate: 24`、`wmode: opaque`、`preferredRenderer: wgpu-webgl`。
- **资源缓存与流式下发**：本地 `ruffle.js` / wasm 由 WebView 缓存（带哈希的 wasm
  长期缓存），静态资源直接流式输出，减少重新加载游戏时的等待和 Java 堆内存拷贝。
- **前后台暂停/恢复**：`onPause` 暂停 Ruffle、`onResume` 恢复，避免后台耗电，
  也避免恢复时一次性追帧。
- **异常恢复与自适应**：连续闪退/渲染进程退出会自动降档并带次数上限地重载；
  WebGL 上下文丢失会切到兼容渲染方式；系统内存紧张时清理缓存。

排查卡顿：连接 `adb` 后执行

```bash
adb logcat -s RocoClassic | grep ROCO_PERF
```

可看到渲染后端（如 `Used renderer: wgpu-webgl`）、画布尺寸、影片帧率、每秒实际
tick 数、单帧耗时和文本缓存命中率。如果 `Used renderer` 回落到 `canvas`，
说明 WebGL 不可用或设备 WebView 版本过旧，建议先更新 Android System WebView。

## 发布与测试流程

- 推送到普通分支（包括 `main`）：只构建并上传 Actions Artifact，**不会**改动线上
  `latest` Release，方便先测试。
- 只有推送 `v*` 标签（例如 `v1.1.5`）才会：
  - 构建 release APK；
  - 更新固定的 `latest` Release（供应用内更新使用）；
  - 创建带版本号的 Release（例如 `v1.1.5`）。
- 后续发版流程：本地/测试 Artifact 验证通过 → 用户确认 → 推送版本标签。
- 每次发版前先更新根目录 `RELEASE_NOTES.md`；工作流会把它写入 `update.json` 的
  `notes` 和 GitHub Release 说明，App 的“发现新版本”弹窗中会显示为
  “更新说明 / 更新日志”。

## 构建

```bash
./gradlew :app:assembleRelease
```

GitHub Actions 自动注入版本：

```bash
./gradlew :app:assembleRelease \
  -PversionCodeOverride=100005 \
  -PversionNameOverride=1.1.5
```

## 目录

- `app/src/main/java/com/luokewangguo/h5landscape/`
  - `MainActivity.java`：登录/游戏 WebView、返回菜单、画面与清晰度设置、应用内更新 UI。
  - `BridgeState.java` / `TokenVault.java`：服务器映射与加密会话存储。
  - `StaticAssetServer.java` / `SocketBridgeServer.java` / `RuffleRequestProxy.java`：
    本地 Ruffle 页面服务、WebSocket→TCP Socket 桥接、游戏 HTTP 代理与 CORS。
  - `UpdateManager.java` / `UpdateInfo.java` / `UpdateSource.java` / `UpdateFileProvider.java`：
    应用内更新（沿用原 H5 版实现）。
- `app/src/main/assets/`
  - `ruffle.html`、`login_token_watcher.js`、`ruffle/`（Ruffle Web 运行资源）。
- `.github/workflows/android.yml`：构建、Artifact 和标签发版。
- `scripts/update_manifest.py`：生成 `update.json`。

## 说明

- 这是非官方 Android 兼容运行方案，与腾讯官方无关。
- 应用内更新地址固定为 `https://github.com/wwpanni/roco-kingdom-landscape/releases/download/latest/`，
  国内加速使用 `https://git.6666519.xyz/`。
