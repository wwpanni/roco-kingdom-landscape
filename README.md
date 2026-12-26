# 洛克王国横屏版（非官方 Android 套壳）

一个极简的原生 Android WebView 套壳：启动后强制横屏、全屏沉浸，直接打开腾讯官方的 **洛克王国 H5 Lite** 页面。项目可以直接上传到 GitHub，由 GitHub Actions 自动打包 APK 并发布到 Releases；App 内置应用内更新，既支持 **GitHub 直连**，也支持通过公开的国内加速源 `https://git.6666519.xyz/` 下载新版本。

> **非官方项目**：本项目与腾讯无关，不提供游戏服务端，也不修改游戏内容。游戏页面、账号、素材和商标均归腾讯及相关权利人所有。
>
> **重要说明**：官网首页 `https://17roco.qq.com/` 的经典版依赖 Flash，手机 WebView 无法运行。本项目打开的是官方 H5 Lite 入口 `https://17roco.qq.com/h5/`。Lite 版是腾讯官方提供的手机可玩版本，数据与电脑端互通，但功能范围以官方为准，不等同于完整经典版。

## 功能特点

- **强制横屏**：`sensorLandscape`，横屏正反方向都可用，旋转手机不会重载页面
- **全屏沉浸**：隐藏状态栏和导航栏，保持屏幕常亮，适配刘海/挖孔屏
- **官方入口**：固定加载 `https://17roco.qq.com/h5/`，不在本地保存账号密码
- **完整 WebView 能力**：JavaScript、DOM Storage、Cookie、第三方登录 Cookie、内嵌 iframe 和 WebSocket
- **QQ 一键登录桥接**：显式拉起手机 QQ，并用 App 自己的 `rocoqq://` 回调把授权结果带回 App 内完成登录，不会把登录交给外部浏览器
- **网页账号 / 扫码登录兜底**：无法拉起手机 QQ 时，可在原生提示或返回菜单里切换为应用内网页登录；该模式显示二维码，并可点页面里的“密码登录”输入 QQ 号/邮箱/手机号和密码，全程不离开 App
- **其他外部应用**：微信等外部 App 只按包名显式拉起；网页链接始终留在 WebView 内；无法拉起 QQ 时显示原生提示
- **弹窗链接**：`window.open` / `target="_blank"` 会在应用内的全屏弹层打开，右上角可关闭
- **文件选择与下载**：支持网页 `<input type="file">` 以及常规 HTTP(S) 文件下载
- **加载与容错**：原生启动加载页、断网/加载失败重试、WebView 渲染进程崩溃后一键重载
- **返回键菜单**：先关闭弹窗，再回退网页历史；在游戏首页按返回键打开原生菜单（检查更新、切换更新源、网页账号/扫码登录、手机 QQ 一键登录、刷新页面、退出应用）
- **应用内更新**：启动时自动检查更新；支持 GitHub 直连、国内加速或自动回退；下载后校验大小和 SHA-256，再调起系统安装程序
- **自动构建发布**：GitHub Actions 自动递增版本号，生成 APK、`update.json` 和校验文件，并更新固定的 `latest` Release

## 直接下载 APK

Actions 至少成功运行一次后，可在这里下载最新 APK：

```text
https://github.com/wwpanni/roco-kingdom-landscape/releases/latest/download/RocoKingdom-Landscape.apk
```

也可以打开仓库的 **Releases** 页面，下载最新的 `RocoKingdom-Landscape.apk`。

手机要求：**Android 7.0（API 24）及以上**。首次安装需要允许浏览器/文件管理器“安装未知来源应用”，并按系统提示完成安装。

## 应用内更新（GitHub 直连 / 国内加速）

### 怎么触发

- **自动检查**：每次打开 App 都会在后台读取 `update.json`。有新版本时弹出原生更新框；没有更新或网络失败时不打扰。
- **手动检查**：在游戏首页按一次返回键，打开原生菜单，选择 **检查更新**。
- **切换更新源**：同一菜单选择 **更新源：…**，可在下面三种模式间切换并保存。

### 三种更新源模式

| 模式 | 行为 |
| --- | --- |
| **自动选择（默认）** | 先尝试 GitHub 直连；连接失败、404 或下载校验失败时，自动切换到国内加速源重试 |
| **GitHub 直连** | 只访问 `https://github.com/wwpanni/roco-kingdom-landscape/releases/download/latest/…` |
| **国内加速** | 只访问 `https://git.6666519.xyz/https://github.com/wwpanni/roco-kingdom-landscape/releases/download/latest/…` |

国内加速源 `https://git.6666519.xyz/` 是一个公开的 gh-proxy GitHub 文件加速代理：它只是代理**同一个** GitHub Release 资源地址，不是另一个仓库。自动模式会先读更新清单，再下载 APK；如果清单读取成功但 APK 下载失败（例如 GitHub 资源域名被拦截），也会自动回退到另一个源。

### `update.json` 放在哪里

工作流每次构建都会生成 `update.json`，并把它和 APK 一起上传到固定标签 `latest` 的 Release。App 不依赖 GitHub API，也不读取仓库源码，只读取下面这两个文件：

```text
releases/download/latest/update.json
releases/download/latest/RocoKingdom-Landscape.apk
```

GitHub 直连与国内加速的区别只是：后者在完整 GitHub 链接前加上 `https://git.6666519.xyz/`。App 还会给清单加 `?t=时间戳`、给 APK 加 `?v=versionCode` 查询参数，避免 CDN 返回旧文件。

`update.json` 字段：

| 字段 | 说明 |
| --- | --- |
| `versionCode` | 整数，必须大于当前 App 的 versionCode 才会提示更新 |
| `versionName` | 展示给用户的版本名，例如 `1.1.5` |
| `apk` | Release 中的 APK 文件名，默认 `RocoKingdom-Landscape.apk` |
| `size` | APK 字节数 |
| `sha256` | APK 的 SHA-256（64 位小写十六进制） |
| `publishedAt` | 清单生成时间（UTC） |
| `notes` | 更新说明，展示在更新对话框中 |

> 不要删除 `latest` 这个 Release 或标签，否则应用内更新会找不到清单。版本标签（例如 `v1.1.0`）发布的是额外的带版本号 Release，不影响 App 固定读取 `latest`。

### 校验与安装

1. 下载到应用私有目录（`files/updates/`），先写临时文件 `.part`。
2. 下载完成后校验文件大小和 SHA-256；任意一项不匹配都不会安装，自动模式下会切换另一个源重试。
3. 通过只读、未导出的 `UpdateFileProvider` 把 APK 临时授权给系统安装程序。
4. 如果系统尚未允许本应用“安装未知应用”，会跳到对应设置页；授权后返回会自动继续调起安装。
5. 最终由 Android 系统安装界面确认安装；系统还会再次校验 APK 签名。只要新旧 APK 使用同一签名（本仓库自动构建默认如此），就可以直接覆盖升级并保留应用数据。

### 发布一个新版本

1. 修改代码并推送到默认分支（通常是 `main`）。
2. Actions 自动构建，并自动生成：
   - `versionName`：`1.1.<GitHub 运行编号>`；
   - `versionCode`：`100000 + GitHub 运行编号`（单调递增，供 App 判断新旧）；
   - 新的 APK、`update.json` 和 `.sha256`，并覆盖更新到 `latest` Release。
3. 已安装的 App 下次启动时自动发现新版本，也可以按返回键手动检查更新。

发布带版本号的 Release（仍然是同一个构建，额外打一个标签）：

```bash
git tag v1.1.0
git push origin v1.1.0
```

> 手动本地构建默认是 `versionCode 2`、`versionName 1.1.0`；Actions 第一次构建的 `versionCode` 从 `100001` 起，因此本地安装的包也能收到第一次云端构建的更新。如果你用本地构建发布了更大的 `versionCode`，请确保之后的云端构建 `versionCode` 更大，否则 App 不会提示降级。

### 更换仓库或加速源

编辑 `app/src/main/java/com/luokewangguo/h5landscape/UpdateManager.java` 顶部的三个常量：

```java
public static final String GITHUB_REPO_URL =
        "https://github.com/wwpanni/roco-kingdom-landscape";
public static final String MIRROR_PREFIX = "https://git.6666519.xyz/";
public static final String RELEASE_TAG = "latest";
```

如果你 fork 后改了 GitHub 用户名或仓库名，请同步修改 `GITHUB_REPO_URL`，否则 App 会继续检查原仓库的 `latest` Release。若不再使用国内代理，把 App 的更新源切换为 **GitHub 直连** 即可。

## 上传到 GitHub 并自动生成 APK

1. 在 GitHub 上新建一个空仓库（不要勾选 README、`.gitignore` 或 License）。
2. 进入本项目目录。本目录已经初始化好 Git、配置了 `origin` 并提交过；如果远程地址不是你的目标仓库，先改远程再推送：

   ```bash
   git remote set-url origin https://github.com/<你的用户名>/<仓库名>.git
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

   如果使用 SSH 或 Deploy Key，把远程地址换成 `git@github.com:<你的用户名>/<仓库名>.git` 即可。

3. 推送后打开仓库的 **Actions** 页面，等待 `Build Android APK` 工作流完成（通常 2～5 分钟）。
4. 构建成功后：
   - 打开 **Releases**，下载 `RocoKingdom-Landscape.apk`；
   - 或使用上面的固定直链；
   - 或在本次 Actions 运行页面底部下载 `RocoKingdom-Landscape-APK` 构建产物（zip，内含 APK、`update.json`、`.sha256`）。

### 自动构建触发规则

| 操作 | 结果 |
| --- | --- |
| 推送到任意分支、提交 Pull Request | 构建 Release APK、`update.json`，上传到 Actions Artifacts |
| 推送到默认分支（通常是 `main`），或在默认分支手动运行工作流 | 额外更新固定标签 `latest` 的 Release，App 内更新从这个 Release 读取新版本 |
| 推送 `v` 开头的标签，例如 `v1.1.0` | 额外发布带版本号的 Release（同样带 APK、`update.json`、`.sha256`） |
| 在 Actions 页面点击 **Run workflow** | 手动触发一次构建；在默认分支运行时会更新 `latest` Release |

> 如果发布步骤提示 `403` 或 `Resource not accessible by integration`，请到仓库 **Settings → Actions → General → Workflow permissions**，选择 **Read and write permissions** 并保存，然后重新运行工作流。工作流文件里已经声明了 `contents: write` 权限。

## 手机上怎么用

1. 安装并打开“洛克王国横屏版”，应用会自动进入横屏全屏加载页；如果 `latest` Release 里有更新的版本，会自动弹出更新提示。
2. 页面加载完成后会显示官方 H5 Lite 登录界面，点击 **QQ登录**，按腾讯登录页提示完成登录。
3. 点击登录页的 **一键登录** 后，App 会直接拉起手机 QQ（只按 QQ/TIM 包名唤起，不会被浏览器接管）。在 QQ 里确认授权后会自动回到本应用并继续完成登录。
4. 如果手机无法拉起 QQ（例如没装 QQ、QQ 被分身/隐私空间隔离、或系统拦截），App 会弹出“无法拉起手机 QQ”的原生提示；点 **网页账号/扫码登录** 即可在 App 内登录：页面默认显示二维码，也可以点页面里的 **密码登录**，输入 QQ 号/邮箱/手机号和密码，并按页面提示确认授权。整个登录过程不依赖手机 QQ，也不会跳到外部浏览器。进入网页登录时原生加载页最多停留约 5 秒，之后即使腾讯页面还有资源没加载完，也会自动露出二维码/密码登录页。
5. 返回键行为：有弹窗时先关闭弹窗；网页有历史时先后退；在游戏首页按返回键会打开原生菜单：
   - **检查更新**：手动检查并下载新版本；
   - **更新源：…**：切换自动 / GitHub 直连 / 国内加速；
   - **网页账号/扫码登录**：切换到不依赖手机 QQ 的网页登录；
   - **手机 QQ 一键登录**：切回手机版 H5 游戏登录页；
   - **刷新页面**：重新加载当前游戏页面（对局中慎用）；
   - **退出应用**：退出 App。
6. 首次应用内安装更新时，Android 8.0+ 会要求允许本应用“安装未知应用”；按提示打开开关，返回后会自动继续调起系统安装界面。
7. 如需退出登录或清理缓存：系统 **设置 → 应用 → 洛克王国横屏版 → 存储 → 清除数据**，或直接卸载应用。

## 权限与隐私

- `android.permission.INTERNET`：加载游戏页面、检查更新、下载更新 APK。
- `android.permission.REQUEST_INSTALL_PACKAGES`：**仅**用于应用内更新时调起系统安装界面。App 不会静默安装，任何安装都必须经过 Android 系统安装界面的确认；Android 8.0+ 首次使用时还需要你手动允许“安装未知应用”。
- 没有广告 SDK、统计 SDK、推送 SDK 或第三方运行库；没有读取通讯录、短信、位置、相册、摄像头等权限。
- 登录、实名、防沉迷、支付等流程都在腾讯官方页面中完成。本应用不注入脚本、不收集、不上传账号密码。
- 应用内更新只会访问 GitHub 或你选择的国内加速源，请求的是 `update.json` 和 APK，不携带账号信息。
- 为保持登录状态，WebView 会在应用私有目录保存腾讯页面的 Cookie 和 localStorage；更新 APK 也只保存在应用私有目录。这些数据不会参与系统云备份或设备迁移，卸载应用即清除。

## 项目结构

```text
.
├── .github/workflows/android.yml   # 自动构建 APK、生成 update.json、发布 Release
├── app/
│   ├── build.gradle                # 应用配置、版本注入与签名配置
│   ├── roco-dev.keystore           # 公开的社区构建签名密钥
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── java/com/luokewangguo/h5landscape/
│       │   ├── MainActivity.java           # WebView 外壳、返回菜单、更新对话框
│       │   ├── UpdateManager.java          # 双源检查、下载、回退、SHA-256 校验
│       │   ├── UpdateSource.java           # 自动 / GitHub / 国内加速
│       │   ├── UpdateInfo.java             # update.json 数据模型
│       │   └── UpdateFileProvider.java     # 把更新 APK 授权给系统安装程序
│       └── res/                    # 布局、图标、颜色、主题、字符串
├── scripts/update_manifest.py      # 生成 update.json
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
- Android SDK Build-Tools 35.0.0（AGP 的 Release Lint 检查还需要 Build-Tools 34.0.0）
- 设置环境变量 `ANDROID_HOME`，或在项目根目录创建 `local.properties`：

  ```properties
  sdk.dir=/path/to/Android/Sdk
  ```

然后执行：

```bash
chmod +x ./gradlew
./gradlew assembleRelease
```

Windows 使用 `gradlew.bat assembleRelease`。本地默认构建 `versionName 1.1.0`、`versionCode 2`，生成的 APK 位于：

```text
app/build/outputs/apk/release/app-release.apk
```

可选检查：

```bash
./gradlew lintRelease
```

模拟 Actions 的版本注入和 `update.json` 生成：

```bash
./gradlew assembleRelease -PversionCodeOverride=100099 -PversionNameOverride=1.1.99
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk dist/RocoKingdom-Landscape.apk
python3 scripts/update_manifest.py \
  --apk dist/RocoKingdom-Landscape.apk \
  --version-code 100099 \
  --version-name 1.1.99 \
  --output dist/update.json \
  --notes "本地测试更新"
```

## 自定义

- **修改游戏入口**：编辑 `app/src/main/java/com/luokewangguo/h5landscape/MainActivity.java` 中的 `START_URL`。请保持为官方 HTTPS 地址；经典 Flash 版无法在 WebView 中运行。
- **修改应用名称**：编辑 `app/src/main/res/values/strings.xml` 中的 `app_name`（加载页、菜单、更新对话框的文案也在这个文件里）。
- **修改更新仓库 / 加速源**：编辑 `UpdateManager.java` 顶部的 `GITHUB_REPO_URL`、`MIRROR_PREFIX`、`RELEASE_TAG`，详见上面“更换仓库或加速源”。
- **修改版本号**：Actions 会自动注入递增版本，一般不需要手改；本地构建可在 `app/build.gradle` 修改 `resolvedVersionCode` / `resolvedVersionName` 的默认值，或用 `-PversionCodeOverride=… -PversionNameOverride=…` 覆盖。**versionCode 必须严格递增**，否则 App 不会提示更新。
- **修改包名**：编辑 `app/build.gradle` 里的 `namespace` 与 `applicationId`。改成新包名会被系统视为另一个应用；`UpdateFileProvider` 的 authority 会自动跟随 `applicationId`。
- **更换图标**：替换 `app/src/main/res/mipmap-*` 下的 PNG、`drawable/ic_launcher_foreground.xml` 和 `drawable/ic_launcher_background.xml`。
- **修改更新说明**：编辑 `.github/workflows/android.yml` 中传给 `scripts/update_manifest.py --notes` 的文本；或发布前手动编辑 `update.json`（需要同时更新大小和 SHA-256）。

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
- 应用内更新依赖新旧 APK 签名一致；如果你换用自己的私钥签名，已经安装旧版本的用户需要先卸载旧应用（会清除应用内登录状态）才能安装新版本；
- 只要一直使用同一个仓库自动构建，所有 APK 签名一致，应用内更新可以直接覆盖升级。

## 常见问题

**检查更新失败 / 一直提示“当前已是最新版本”但 Releases 里有新包？**

1. 应用内更新读取的是固定标签 `latest` 的 Release。确认默认分支的 Actions 至少成功运行过一次，并且 Releases 里存在标签为 `latest` 的 Release，含 `update.json` 和 `RocoKingdom-Landscape.apk`；
2. 在返回菜单里切换更新源后再试：国内网络可优先选“国内加速”，海外或代理环境选“GitHub 直连”；
3. 更新清单里的 `versionCode` 必须大于当前安装包的 `versionCode`；版本标签 Release 的 `versionCode` 也是构建时注入的，并不一定比之后默认分支的构建更新；
4. 国内加速源是第三方公开代理，偶尔会不可用或缓存更新不及时；App 已加缓存破坏参数，但仍失败时请换源或稍后再试。

**更新提示“更新失败”？**

自动模式下 App 会尝试 GitHub 和国内加速两个源；都失败时请检查网络，或在“更新源”里手动选择另一个源后重试。`update.json` 的大小或 SHA-256 与下载文件不一致时，App 会拒绝安装并换源。

**点击“立即更新”后跳到了系统设置？**

Android 8.0+ 首次应用内安装需要你允许本应用“安装未知应用”。打开开关后返回 App 会自动继续；如果没有自动继续，再点一次“检查更新 → 立即更新”。之后不会再要求。

**更新会清除游戏进度或登录状态吗？**

通过系统安装界面覆盖升级不会清除应用数据；WebView 登录态和游戏服务器上的进度都会保留。**不要**先卸载旧版再装新版，卸载会清除登录状态。

**为什么更新安装时提示“应用未安装”或签名冲突？**

新旧 APK 的签名不一致（例如自行更换了密钥，或安装了别人改包的 APK）。卸载旧版本后再安装新版本即可，注意卸载会清除应用内的登录状态。

**为什么不是完整的洛克王国？**

经典网页版依赖 Flash，而 Android WebView 及现代手机浏览器都不再支持 Flash。官方为手机提供的就是 H5 Lite 版，本项目只能打开这个官方页面。需要完整经典版请使用电脑浏览器或 QQ 游戏大厅。

**为什么启动后是白屏或提示加载失败？**

1. 检查网络，切换 Wi-Fi / 移动数据后点击“重新加载”；
2. 在应用商店更新 **Android System WebView**（或系统 WebView）；
3. 首次加载游戏资源较多，请多等几秒，并保持应用在前台；
4. 如果网络拦截了腾讯相关域名，换一个网络环境再试。

**点击 QQ 登录没有反应或拉起 QQ 失败？**

1. 确认手机已安装并登录最新版手机 QQ（或 TIM）；确认 QQ 没有被“应用分身/隐私空间/双开”隔离，也不是被系统冻结。无法拉起时 App 会显示“无法拉起手机 QQ”的原生提示，而不会跳到浏览器。
2. 游戏内登录页只提供“一键登录”：App 会拦截 `wtloginmqq://`，把浏览器回调改成 App 自己的 `rocoqq://`，只显式拉起手机 QQ；授权完成后 QQ 会通过 `rocoqq://` 回调本应用，App 再把登录完成 URL 载入 WebView 完成登录。
3. **最省事的兜底**：在“无法拉起手机 QQ”弹窗里点 **网页账号/扫码登录**；或者按返回键打开菜单，选择 **网页账号/扫码登录**。该模式会让 QQ 登录页以电脑版形式显示：可以用另一台设备上的 QQ 扫码，或点 **密码登录** 输入 QQ 号/邮箱/手机号和密码。登录成功后会自动回到游戏，全程留在 App 内。
4. 如果页面只显示“使用一键登录，请安装最新版本的QQ手机版”，说明腾讯页面没有检测到 QQ 被拉起；请直接使用第 3 条的网页账号/扫码登录。
5. 如果仍然失败，请把手机型号、系统版本、QQ 版本、App 版本和失败时看到的提示发给开发者排查。

**为什么切到别的应用再回来，游戏要重新连接？**

H5 游戏在手机内存紧张或切到后台时可能被系统暂停/回收，这是官方页面和 Android 系统的行为。尽量在网络稳定、内存充足的情况下游戏，对局中不要频繁切换应用。

**为什么进游戏时系统导航条偶尔会闪出来？**

这是 Android 全面屏手势的“临时呼出”机制，从屏幕边缘滑动时系统会短暂显示导航条，随后自动隐藏。应用本身已经强制横屏并请求沉浸式全屏。

**H5 Lite 以后换域名或登录方式怎么办？**

修改 `START_URL` 并重新推送即可触发构建。如果腾讯修改了登录协议或页面依赖新的浏览器能力，可能还需要相应调整 WebView 配置。

## 免责声明

本项目仅是一个加载官方公开网页的浏览器套壳，不提供、不托管、不分发任何游戏客户端文件或游戏服务端内容，也不代表腾讯官方。请通过腾讯官方渠道登录并遵守其用户协议；使用第三方非官方客户端可能带来的账号风险由使用者自行承担。国内加速源 `https://git.6666519.xyz/` 是第三方公开 GitHub 文件代理，可用性和缓存行为以其服务为准。
