# 洛克王国横屏版（非官方 Android 套壳）

一个极简的原生 Android WebView 套壳：启动后强制横屏、全屏沉浸，直接打开腾讯官方的 **洛克王国 H5 Lite** 页面。项目可以直接上传到 GitHub，由 GitHub Actions 自动打包 APK，并发布到 Releases 供手机直接下载安装。

> **非官方项目**：本项目与腾讯无关，不提供游戏服务端，也不修改游戏内容。游戏页面、账号、素材和商标均归腾讯及相关权利人所有。
>
> **重要说明**：官网首页 `https://17roco.qq.com/` 的经典版依赖 Flash，手机 WebView 无法运行。本项目打开的是官方 H5 Lite 入口 `https://17roco.qq.com/h5/`。Lite 版是腾讯官方提供的手机可玩版本，数据与电脑端互通，但功能范围以官方为准，不等同于完整经典版。

## 功能特点

- **强制横屏**：`sensorLandscape`，横屏正反方向都可用，旋转手机不会重载页面
- **全屏沉浸**：隐藏状态栏和导航栏，保持屏幕常亮，适配刘海/挖孔屏
- **官方入口**：固定加载 `https://17roco.qq.com/h5/`，不在本地保存账号密码
- **完整 WebView 能力**：JavaScript、DOM Storage、Cookie、第三方登录 Cookie、内嵌 iframe 和 WebSocket
- **登录与外部应用**：支持拉起手机 QQ、微信等外部 App，并处理 `intent://` 回退链接
- **弹窗链接**：`window.open` / `target="_blank"` 会在应用内的全屏弹层打开，右上角可关闭
- **文件选择与下载**：支持网页 `<input type="file">` 以及常规 HTTP(S) 文件下载
- **加载与容错**：原生启动加载页、断网/加载失败重试、WebView 渲染进程崩溃后一键重载
- **省心返回键**：先关弹窗，再回退网页历史，最后“再按一次退出”
- **自动构建发布**：GitHub Actions 自动打包可直接安装的 Release APK，并更新固定下载直链

## 直接下载 APK

把项目推到 GitHub 后，Actions 会自动构建。发布完成后可在这里下载：

```text
https://github.com/<你的用户名>/<仓库名>/releases/latest/download/RocoKingdom-Landscape.apk
```

也可以打开仓库的 **Releases** 页面，下载最新的 `RocoKingdom-Landscape.apk`。

手机要求：**Android 7.0（API 24）及以上**。首次安装需要允许浏览器/文件管理器“安装未知来源应用”，并按系统提示完成安装。

## 上传到 GitHub 并自动生成 APK

1. 在 GitHub 上新建一个空仓库（不要勾选 README、`.gitignore` 或 License）。
2. 进入本项目目录。本目录已经初始化好 Git 并提交过一次，只需要绑定远程仓库并推送：

   ```bash
   git remote add origin https://github.com/<你的用户名>/<仓库名>.git
   git push -u origin main
   ```

   如果目录里的 `.git` 丢失了，先执行：

   ```bash
   git init -b main
   git add .
   git commit -m "Initial commit"
   git branch -M main
   git remote add origin https://github.com/<你的用户名>/<仓库名>.git
   git push -u origin main
   ```

3. 推送后打开仓库的 **Actions** 页面，等待 `Build Android APK` 工作流完成（通常 2～5 分钟）。
4. 构建成功后：
   - 打开 **Releases**，下载 `RocoKingdom-Landscape.apk`；
   - 或者使用上面的固定直链；
   - 或者在本次 Actions 运行页面底部下载 `RocoKingdom-Landscape-APK` 构建产物（zip）。

### 自动构建触发规则

| 操作 | 结果 |
| --- | --- |
| 推送到任意分支、提交 Pull Request | 构建 Release APK，上传到 Actions Artifacts |
| 推送到默认分支（通常是 `main`），或在默认分支手动运行工作流 | 额外更新名为 `latest` 的 Release，Releases 页面始终有最新 APK，固定直链保持可用 |
| 推送 `v` 开头的标签，例如 `v1.0.0` | 额外发布带版本号的 Release |
| 在 Actions 页面点击 **Run workflow** | 手动触发一次构建；在默认分支运行时会更新 `latest` Release |

发布一个版本标签：

```bash
git tag v1.0.0
git push origin v1.0.0
```

> 如果发布步骤提示 `403` 或 `Resource not accessible by integration`，请到仓库 **Settings → Actions → General → Workflow permissions**，选择 **Read and write permissions** 并保存，然后重新运行工作流。工作流文件里已经声明了 `contents: write` 权限。

## 手机上怎么用

1. 安装并打开“洛克王国横屏版”，应用会自动进入横屏全屏加载页。
2. 页面加载完成后会显示官方 H5 Lite 登录界面，点击 **QQ登录**，按腾讯登录页提示完成登录。
3. 如果登录页唤起手机 QQ，授权完成后切回本应用即可；如果手机上没有 QQ，请按登录页提供的其他方式登录，或安装最新版 QQ 后重试。
4. 返回键行为：有弹窗时先关闭弹窗；网页有历史时先后退；在游戏首页再按一次返回键退出应用。
5. 如需退出登录或清理缓存：系统 **设置 → 应用 → 洛克王国横屏版 → 存储 → 清除数据**，或直接卸载应用。

## 权限与隐私

- 仅申请 `android.permission.INTERNET`（网络访问）权限。
- 没有广告 SDK、统计 SDK、推送 SDK 或第三方依赖；没有读取通讯录、短信、位置、相册、摄像头等权限。
- 登录、实名、防沉迷、支付等流程都在腾讯官方页面中完成。本应用不注入脚本、不收集、不上传账号密码。
- 为保持登录状态，WebView 会在应用私有目录保存腾讯页面的 Cookie 和 localStorage；这些数据不会参与系统云备份或设备迁移，卸载应用即清除。

## 项目结构

```text
.
├── .github/workflows/android.yml   # 自动构建 APK 并发布 Release
├── app/
│   ├── build.gradle                # 应用配置与签名配置
│   ├── roco-dev.keystore           # 公开的社区构建签名密钥
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/.../MainActivity.java
│       └── res/                    # 布局、图标、颜色、主题、字符串
├── build.gradle
├── settings.gradle
├── gradle.properties
├── gradlew / gradlew.bat
├── gradle/wrapper/
├── LICENSE
└── README.md
```

## 本地构建

需要：

- JDK 17
- Android SDK Platform 35
- Android SDK Build-Tools 35.0.0（完整运行 Release Lint 还需要 Build-Tools 34.0.0）
- 设置环境变量 `ANDROID_HOME`，或在项目根目录创建 `local.properties`：

  ```properties
  sdk.dir=/path/to/Android/Sdk
  ```

然后执行：

```bash
chmod +x ./gradlew
./gradlew assembleRelease
```

Windows 使用 `gradlew.bat assembleRelease`。生成的 APK 位于：

```text
app/build/outputs/apk/release/app-release.apk
```

可选检查：

```bash
./gradlew lintRelease
```

## 自定义

- **修改入口地址**：编辑 `app/src/main/java/com/luokewangguo/h5landscape/MainActivity.java` 中的 `START_URL`。请保持为官方 HTTPS 地址；经典 Flash 版无法在 WebView 中运行。
- **修改应用名称**：编辑 `app/src/main/res/values/strings.xml` 中的 `app_name`（加载页文案、弹窗“关闭”等也在这个文件里）。
- **升级版本号**：编辑 `app/build.gradle` 里的 `versionCode`（每次加 1）和 `versionName`（例如 `1.0.1`）。工作流的 Release 说明会自动读取 `versionName`。
- **修改包名**：编辑 `app/build.gradle` 里的 `namespace` 与 `applicationId`。改成新包名会被系统视为另一个应用。
- **更换图标**：替换 `app/src/main/res/mipmap-*` 下的 PNG、`drawable/ic_launcher_foreground.xml` 和 `drawable/ic_launcher_background.xml`。

## 签名说明

为了方便“下载即可安装、后续新构建可以直接覆盖安装”，仓库内置了一个**公开的社区签名密钥**：

```text
文件：app/roco-dev.keystore
别名：roco
密码：roco-landscape
```

密码也写在 `app/build.gradle` 中。它不是机密，任何人都可以用它签名，因此：

- 它只适合个人侧载、群内分享和自动构建演示；
- **不要**用这个密钥发布到 Google Play 或其他正式应用商店；
- 如果你换用自己的私钥签名，已经安装旧版本的用户需要先卸载旧应用（会清除应用内登录状态）才能安装新版本；
- 只要一直使用同一个仓库自动构建，所有 APK 签名一致，可以直接覆盖升级。

## 常见问题

**为什么不是完整的洛克王国？**

经典网页版依赖 Flash，而 Android WebView 及现代手机浏览器都不再支持 Flash。官方为手机提供的就是 H5 Lite 版，本项目只能打开这个官方页面。需要完整经典版请使用电脑浏览器或 QQ 游戏大厅。

**为什么启动后是白屏或提示加载失败？**

1. 检查网络，切换 Wi-Fi / 移动数据后点击“重新加载”；
2. 在应用商店更新 **Android System WebView**（或系统 WebView）；
3. 首次加载游戏资源较多，请多等几秒，并保持应用在前台；
4. 如果网络拦截了腾讯相关域名，换一个网络环境再试。

**点击 QQ 登录没有反应或拉起 QQ 失败？**

请确认手机已安装并登录最新版手机 QQ；也可以稍后重试，或按腾讯登录页上的其他提示操作。登录流程由腾讯官方页面控制，本应用只负责用标准 WebView 加载它并转发外部 App 跳转。

**更新时提示“应用未安装”或签名冲突？**

通常是新旧 APK 使用了不同签名（例如你自己重新生成了密钥，或安装了别人修改过的包）。卸载旧版本后再安装新版本即可，注意卸载会清除应用内的登录状态。

**为什么切到别的应用再回来，游戏要重新连接？**

H5 游戏在手机内存紧张或切到后台时可能被系统暂停/回收，这是官方页面和 Android 系统的行为。尽量在网络稳定、内存充足的情况下游戏，对局中不要频繁切换应用。

**为什么进游戏时系统导航条偶尔会闪出来？**

这是 Android 全面屏手势的“临时呼出”机制，从屏幕边缘滑动时系统会短暂显示导航条，随后自动隐藏。应用本身已经强制横屏并请求沉浸式全屏。

**H5 Lite 以后换域名或登录方式怎么办？**

修改 `START_URL` 并重新推送即可触发构建。如果腾讯修改了登录协议或页面依赖新的浏览器能力，可能还需要相应调整 WebView 配置。

## 免责声明

本项目仅是一个加载官方公开网页的浏览器套壳，不提供、不托管、不分发任何游戏客户端文件或游戏服务端内容，也不代表腾讯官方。请通过腾讯官方渠道登录并遵守其用户协议；使用第三方非官方客户端可能带来的账号风险由使用者自行承担。
