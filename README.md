# 洛克王国经典 Flash 版 · Android（Ruffle）

本仓库现在提供的是**洛克王国经典 Flash 版**的 Android 应用，通过 Ruffle 运行官网经典版
（`https://17roco.qq.com/main.swf` 及官方资源），不再是 H5 Lite 套壳。

应用沿用原 H5 版的包名 `com.luokewangguo.h5landscape` 与签名密钥，因此旧版用户可以通过
应用内更新直接升级，也可以直接覆盖安装。

## 功能

- PC 版 QQ 登录页（二维码/密码），登录成功后自动进入经典版。
- 登录令牌使用 Android Keystore AES-GCM 加密保存在本机，重启无需再次登录；
  返回菜单“重新登录”可清除。
- 画面默认全屏拉伸铺满（覆盖经典版 `Stage.align="TL"`），可在返回菜单切换
  “等比例居中”；画面比例和清晰度切换都会立即生效，不会重新载入游戏或重新登录。
- 内置目录/日志/区服 Socket 映射，自动学习缺少的服务器地址；清晰度可选
  “流畅（1.0x）/ 清晰（1.5x）/ 高清（2.0x）”，默认清晰。
- 应用内更新：检查 `latest` Release 的 `update.json`，下载并校验大小和 SHA-256 后
  调起系统安装；更新源支持“自动（GitHub → 国内加速）/ GitHub 直连 / 国内加速”。
  打开 App 会自动检查，也可按返回菜单 →“检查更新”。

## 已知问题

- **NPC/人物对话弹窗的关闭按钮可能无效**：点击人物后会停在对话界面，角色被锁住
  无法移动；当前按返回键 →“重新加载游戏”可以恢复。根因仍在排查中。
- HTTP 代理只处理 GET/HEAD/OPTIONS，POST 请求体会被直接放行，少数接口可能失败。
- 一键手机 QQ 登录暂未实现，只支持 PC 版 QQ 扫码/密码登录。
- 经典版语音、支付、外部跳转、部分特效仍需验证；WebView 性能取决于设备。
- 支持 Android 8.0（API 26）及以上，建议使用较新的 Android System WebView。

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
