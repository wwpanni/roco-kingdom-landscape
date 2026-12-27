# Ruffle 长时间运行内存修复

当前 APK 内置的 Ruffle 基于上游 `0.9.0-nightly.2026.12.26`（tag `nightly-2026-12-26`），并加入了针对
`Loader.unload()` / `Loader.unloadAndStop()` 的资源释放修复。

## 原因

上游 Ruffle 的 `Library` 会为每个加载过的 SWF/图片保留一个 `MovieLibrary`，直到播放器销毁；
`Loader.unload()` 只移除显示内容，不会释放该库，`Avm2ClassRegistry` 也继续持有符号与类。
游戏会反复加载、卸载宠物预览、图标、场景和活动 SWF，导致内存/显存持续增长。

相关上游讨论：

- https://github.com/ruffle-rs/ruffle/issues/24864
- https://github.com/ruffle-rs/ruffle/pull/24918

## 修改内容

补丁文件：`patches/ruffle-2026.12.26-movie-library-release.patch`

在 Ruffle 源码上做了以下修改：

- `Library` 新增 `release_movie()`：移除对应 `MovieLibrary`，清理 `Avm2ClassRegistry`
  中该影片的符号类映射；累计释放的压缩字节数。
- `Avm2` 新增 `unregister_broadcast_listeners_of_movie()`，移除已卸载影片的广播事件监听。
- AVM2 `Loader.unload()` 和 `Loader.unloadAndStop()` 不再立即删除符号库，而是记录内容根节点的弱引用；
  等该内容真正不可达后，再在后续帧释放符号库，避免游戏把 `Loader.content` 保留下来继续显示时文字/动画失去字体或符号。
  同时给 TextField 字体查找、Graphic/MorphShape 渲染以及 MovieClip 帧脚本域查找加上缺失保护，避免极端情况下因库已被释放而 panic。
- 卸载较大的 SWF（压缩后 ≥ 256KB）或累计释放量达到 4MB 时，请求在下一帧执行完整 GC；
  避免小图片/宠物预览频繁卸载时每张图都触发一次 GC，同时防止资源无限累积。

本修复参考上游 PR #24918，并额外覆盖游戏实际大量使用的 `Loader.unload()`（上游 PR 只覆盖
`unloadAndStop()`）。完整的上游 PR #23071 采用 GC 托管 `MovieLibrary` 的方案，改动更大且至今
未合并，本仓库采用侵入更小的定向释放方案。

## 验证

本地用同一个加载/卸载循环测试（读取 WASM `memory.buffer.byteLength`）：

- 60 次加载/卸载大 SWF（HomePluginLib 约 1.1MB、SpiritBagPluginLib 约 0.9MB）：
  原版峰值 632,619,008 字节（约 603MB）→ 修补版稳定在 33,947,648 字节（约 32MB）。
- 120 次加载/卸载小 SWF/图片（约 97KB、175KB、31KB）：
  原版峰值 105,119,744 字节（约 100MB）→ 修补版稳定在 55,246,848 字节（约 52.7MB）。

另外测试了“卸载 Loader 后把 `loader.content` 保留并继续显示”的路径（模拟游戏
`LocalFileQueueLoader` 的用法），修补版会保留符号库直到该内容不可达，避免这一路径触发
TextField/Graphic 渲染 panic。

注意：此修复在确认卸载后的内容已不可达后会放弃该影片的符号库；已经在内存中的对象仍可使用，
但之后若仍尝试从同一个已卸载影片实例化新的符号，行为会与 Flash Player 略有不同。
本项目仓库/宠物等资源在卸载后不会继续实例化，按实际测试正常；如果后续适应新版本发现异常，
需重新评估释放时机。

## 重新构建

基础环境（本项目实际构建所用版本）：

- Rust nightly（构建时 `rustc 1.103.0-nightly 2026-12-25`，带 `wasm32-unknown-unknown` 与 `rust-src`）
- Node.js 24 + `npm ci`
- wasm-bindgen 0.2.127、wasm-opt（binaryen 134）
- JDK（构建 playerglobal），本机使用 JDK 17
- AVM 构建脚本需要 C 链接器；本次环境用 Zig 0.17.1 的 `cc` 作为链接器

```bash
cd <ruffle-checkout>
git checkout nightly-2026-12-26
git apply /path/to/patches/ruffle-2026.12.26-movie-library-release.patch
cd web
npm ci
CARGO_FEATURES=jpegxr BUILD_WASM_MVP=true npm run build
```

将 `web/packages/selfhosted/dist/` 下的 `ruffle.js` 和两个带 hash 的 `.wasm` 复制到
`app/src/main/assets/ruffle/`，并删除旧 hash 的 `.wasm`。
