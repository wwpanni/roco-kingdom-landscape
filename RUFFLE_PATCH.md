# Ruffle 长时间运行内存修复

当前 APK 内置的 Ruffle 使用上游 [PR #23071](https://github.com/ruffle-rs/ruffle/pull/23071)
（`Xeleron/ruffle` 分支 `aqw-gc`，提交 `8cf1c55fe`）编译而来，对应 Ruffle 源码版本
`0.9.0-nightly.2026.12.26` 同期，解决长时间游玩后越来越卡、卡死的问题。

## 原因

原版 Ruffle 的 `Library` 会为每个加载过的 SWF/图片保留一个 `MovieLibrary`，直到播放器销毁；
`Loader.unload()` 只移除显示内容，不会释放该库，`Avm2ClassRegistry` 也继续持有符号与类。
游戏会反复加载、卸载宠物预览、图标、场景和活动 SWF，导致内存/显存持续增长。

相关上游讨论：

- https://github.com/ruffle-rs/ruffle/issues/24864
- https://github.com/ruffle-rs/ruffle/pull/23071
- https://github.com/ruffle-rs/ruffle/pull/24918

## 上游 PR #23071 的修复方式

- `MovieLibrary` 改为 GC 托管对象（`Gc<RefLock<MovieLibrary>>`），全局注册表只保留弱引用。
- 每个 `DisplayObject` 持有其来源库的强引用；卸载显示树后，库及 SWF 数据、字符、GPU 句柄
  会随 GC 自动回收。
- `Avm2ClassRegistry` 移除，符号类链接改存在 `ClassDefinition` 上，去掉全局循环引用。
- `BitmapCharacter` / `Font` 的 GPU 句柄改为可释放，卸载时主动释放显存。
- 事件监听改为弱引用，避免监听器无意间保活显示对象。

这一方案不需要猜测“内容是否还在被引用”，因此不会像“立即释放符号库”那样导致
`text.rs:176` TextField 找不到字体的 panic，也不会出现按钮文字消失的问题。

## 本项目的适配

- `ruffle.html` 同时兼容新版 `player.ruffle().load()` 与 PR 分支的旧版 `player.load()`。
- `ruffle.html` 规范化 `navigator.language`（部分 Android WebView 返回 `zh_CN` 下划线写法，
  会导致该分支 `new Intl.Locale()` 抛 `RangeError`）。
- 本地 `<script src="/ruffle/ruffle.js">` 沿用现有 `StaticAssetServer`，同目录下的
  `core.ruffle.*.js` 与两个 `.wasm` 由 webpack 按相对路径自动加载。

## 验证

1. 加载/卸载循环（读取 WASM `memory.buffer.byteLength`）：
   - 60 次大 SWF（约 1.1MB / 0.9MB）：原版峰值约 **603MB** → PR GC 版约 **122MB** 后稳定。
   - 120 次小 SWF/图片（约 97KB / 175KB / 31KB）：原版峰值约 **100MB** → PR GC 版约 **62MB** 后稳定。
2. 真实游戏登录页（完整 `ruffle.html` + 官方 `main.swf`）：
   - 推荐服务器列表、倒计时、按钮和中文文字全部正常显示，无 `non-registered character` 报错，
     无 panic；与未打补丁的原版画面一致。
   - `Missing WebSocket proxy for host ...` 日志格式与原生层 `MISSING_PROXY_PATTERN` 兼容。

## 重新构建

PR 分支使用 webpack + wasm-bindgen 0.2.108：

```bash
git clone https://github.com/Xeleron/ruffle.git /tmp/ruffle-gc
cd /tmp/ruffle-gc
git checkout 8cf1c55fe72f93d2f93d5831b9b16defa62070cf
cd web
npm ci
BUILD_WASM_MVP=true npm run build   # 需要 wasm-bindgen 0.2.108、wasm-opt、Rust nightly、JDK
```

将 `web/packages/selfhosted/dist/` 下的 `ruffle.js`、两个 `.wasm` 和两个
`core.ruffle.*.js` 复制到 `app/src/main/assets/ruffle/`。
注意：该分支 `jpegxr` 特性需要 wasm32 Clang 交叉编译，本次未启用。
