<div align="center">

<img src="docs/images/logo.png" width="112" alt="红果轻享版 logo">

# 红果轻享版

**红果短剧安卓 / TV 端绿色纯净客户端 — 基于原开源仓库优化完善。**

基于 Kotlin、Jetpack Compose 与 Media3 原生构建，支持红果账号登录、播放历史、收藏、多档倍速、长按加速与下滑锁速、自动连播、弹幕与离线批量缓存。<br>请求、媒体处理、缓存与播放均在本机完成，去除无用模块，无需部署后端服务器或配置 API key。

[![Release](https://img.shields.io/github/v/release/cdz-hy/hongguo-android?label=Release&color=F15A2B)](https://github.com/cdz-hy/hongguo-android/releases/latest) [![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)](#下载与安装) [![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4)](#功能一览) [![License](https://img.shields.io/badge/License-GPL--3.0--only-blue)](LICENSE)

[**下载 APK**](https://github.com/cdz-hy/hongguo-android/releases/latest) · [功能一览](#功能一览) · [界面预览](#界面预览) · [使用说明](#快速上手) · [源码构建](#源码构建) · [反馈问题](https://github.com/cdz-hy/hongguo-android/issues) · [开源声明与致谢](#来源开源协议与使用声明)

</div>

> [!IMPORTANT]
> 本项目（[cdz-hy/hongguo-android](https://github.com/cdz-hy/hongguo-android)）是基于原开源仓库 [OOIUa/hongguo-android](https://github.com/OOIUa/hongguo-android) 优化与扩展的**衍生版本（红果轻享版）**，严格遵循原仓库的 **GPL-3.0-only** 开源协议并保留全部原作者版权与第三方声明。本项目仅供个人学习、技术交流与研究使用，请遵守相关法律法规与互联网道德，支持正版内容。

## 下载与安装

当前版本为 **v0.10.0**（versionCode 58），支持 Android **8.0 / API 26** 及以上（手机、平板与 Android TV / 电视盒子通用单包）。

| 资源 | 链接 |
| --- | --- |
| 安装包（GitHub Releases） | [下载 v0.10.0 APK](https://github.com/cdz-hy/hongguo-android/releases/download/v0.10.0/hongguo-lite-v0.10.0.apk) |
| 全部版本与发布说明 | [GitHub Releases](https://github.com/cdz-hy/hongguo-android/releases) |
| 对应源码与校验 | [v0.10.0 完整源码](https://github.com/cdz-hy/hongguo-android/releases/download/v0.10.0/hongguo-lite-v0.10.0-source.zip) · [SHA-256 校验文件](https://github.com/cdz-hy/hongguo-android/releases/download/v0.10.0/SHA256SUMS-v0.10.0.txt) |

下载后打开 APK，按 Android 系统提示完成安装。

> **覆盖升级说明**：相同签名密钥打包的版本可直接覆盖安装并保留收藏、观看历史、续播位置与软件设置；若与原有安装包的签名不同（例如从原仓库版本首次切换至本分支发布包），请先备份或确认后卸载旧包再安装。

## 界面预览

<table>
  <tr>
    <th align="center">暖白精修 · 首页</th>
    <th align="center">沉浸暗场 · 首页刷剧</th>
    <th align="center">内容卡片 · 首页</th>
  </tr>
  <tr>
    <td><img src="docs/images/home.png" width="240" alt="暖白精修主题首页：今日推荐、继续观看与双列海报"></td>
    <td><img src="docs/images/home-immersive.png" width="240" alt="沉浸暗场主题首页：全屏上下滑动试看，右侧追剧、选集与详情"></td>
    <td><img src="docs/images/home-cards.png" width="240" alt="内容卡片主题首页：继续看、为你推荐榜单与猜你想看瀑布流"></td>
  </tr>
  <tr>
    <th align="center">发现与筛选</th>
    <th align="center">主题样式</th>
    <th align="center">我的</th>
  </tr>
  <tr>
    <td><img src="docs/images/categories.png" width="240" alt="发现页面：短剧、漫剧、AI 剧、筛选条件与双列海报"></td>
    <td><img src="docs/images/themes.png" width="240" alt="主题样式页面：三套主题与跟随系统、浅色、深色外观模式"></td>
    <td><img src="docs/images/my.png" width="240" alt="我的页面：账号登录、本机收藏与看过、设置和检查更新"></td>
  </tr>
</table>

截图来自 Android 端实拍，内容列表随上游更新。

## 功能一览

| 功能 | 说明 |
| --- | --- |
| 首页与续看 | 本机最新观看记录一键续播；推荐（猜你喜欢，登录后按本人账号推荐）、热度、最新短剧与漫剧榜单；沉浸暗场上下滑动自动试看第 1 集 |
| 发现与搜索 | 浏览短剧、漫剧、AI 剧与分类筛选；支持搜索建议词联想与搜索历史，优化联想词展示时不跳动列表 |
| 上新日历与演员榜 | 查看真人短剧、漫剧和 AI 剧近 14 天上新及即将上线预约；支持剧星榜与星光榜，点击演员直达作品搜索 |
| 竖屏与横屏播放 | 竖屏上下滑切集；横屏全屏支持顶部信息、右侧半屏选集、亮度与音量手势条、自定义手势与小窗画中画 |
| 倍速与长按锁速 | 支持 `0.5×–3×` 八档倍速记忆；播放中长按画面临时 2×/高倍加速，**长按期间下滑即可锁定当前倍速，再次长按下滑解除**，同步更新底部倍速展示 |
| 清屏与后台播放 | 双指外拉进入清屏播放；支持开启后台音频续播与通知栏/锁屏媒体控制，支持定时关闭 |
| 弹幕与本集评论 | 支持官方弹幕与表情混排（开关、占比、字号、透明度、速度可调）及只读/登录发表剧评与分集评论 |
| 个人红果账号 | 支持官网网页登录、扫码与手机验证码登录；支持读取云端收藏、历史与预约，以及可选的观看进度上报 |
| 离线批量缓存 | 支持详情页与播放器选集抽屉单集、区间及滑动多选缓存，支持清晰度选择与按实测片源估算体积；默认按剧名分文件夹保存至 `Download/hongguo/`，支持 `.nomedia` 隐藏相册开关、并发控制、保留空间保护与优先本地秒播 |
| 精简应用内更新 | 直连本仓库 GitHub Releases 检查正式版与可选 Beta 版更新，下载后校验大小、SHA-256、包名、版本与签名再交由系统安装 |
| 界面主题与 TV 端 | 暖白精修、沉浸暗场、内容卡片三套主题（支持深色跟随系统与经典/液态玻璃底栏），内置 Android TV 遥控器交互界面 |

本机收藏和观看历史各最多保存 **200 部**，两份列表独立管理；推荐在本机按匿名与不同账号分别保留最近 **540 部**已推荐作品用于去重。

## 快速上手

底部导航为「首页 / 发现 / 片单 / 我的」，点击首页或发现顶部搜索栏进入搜索页。

1. 在「首页」或「发现」挑选短剧，进入详情页或直接点播，首页「继续观看」可延续上次集数与进度。
2. 播放中轻点显示/隐藏控件，双击暂停或继续；长按画面临时加速，**保持长按同时下滑即可锁定该倍速**（暂停与切集保持有效，再次长按下滑或手动切换倍速即可取消）。
3. 在详情页「缓存」或播放器「更多设置 → 缓存剧集」打开选集抽屉，支持拖拽滑动连选与端点区间多选，后台前台服务会自动排队下载并支持断点续传。
4. 在「片单 → 缓存」或「我的 → 离线缓存 / 下载管理」查看已缓存剧集与进度，也可在「下载设置」中调整保存目录、并发数（1–3 集）、仅 Wi-Fi 下载与 `.nomedia` 相册隐藏开关。
5. 到「我的 → 账号与隐私」登录个人红果账号（网页登录、扫码或验证码）；到「我的 → 关于软件」查看项目源码链接、开源协议与检查应用更新。

## 在线更新

打开「**我的 → 关于软件 → 检查更新**」可手动检查更新；开启「启动时检查更新」后，冷启动会在后台静默检查一次，仅在存在兼容新版时提示。

- 更新清单与 APK 均直接从本仓库 [cdz-hy/hongguo-android Releases](https://github.com/cdz-hy/hongguo-android/releases) 通过匿名 HTTPS 获取，已精简移除第三方镜像/加速通道配置。
- 安装前客户端会严格校验文件大小、SHA-256、`applicationId`、`versionCode`、`minSdk` 与安装签名证书，校验通过后交由 Android 系统确认安装。
- 如需体验测试构建，可在「我的 → 关于软件」中开启「参与 Beta 版本更新」。[正式版更新清单](https://github.com/cdz-hy/hongguo-android/releases/latest/download/update.json)

## 播放、离线缓存与本机数据

- **渐进播放与完整回退**：支持的 MP4 片源通过 HTTP Range 按需取块并在本机完成处理；不兼容片源自动回退为整集缓存后播放。
- **离线缓存目录**：用户主动发起的剧集缓存默认保存在 `内部存储 / Download / hongguo/<剧名>/第N集.mp4`（也可选择应用私有目录或自定义 SAF 目录），`仅保留至少设定空间` 以上时才会继续写入。
- **隐私与相册隐藏**：在「下载设置」中开启「隐藏出相册 (`.nomedia`)」会在缓存根目录及各剧集目录写入 `.nomedia` 并触发媒体库刷新，关闭则会清理对应 `.nomedia` 并恢复扫描。
- **本机与账号隔离**：个人会话和账号片单加密保存在应用私有存储，退出或切换账号自动隔离，不会擅自上传本机游客记录。

## 源码构建

### 环境准备

- JDK **17 或 21**。
- Android SDK **Platform 36**（通过 `ANDROID_HOME` 或 `local.properties` 的 `sdk.dir` 指定）。
- 项目内置 Gradle Wrapper，支持 Windows / Linux / macOS 构建。

```bash
git clone https://github.com/cdz-hy/hongguo-android.git
cd hongguo-android
```

Windows / PowerShell 构建调试包、单元测试与 Lint 检查：

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

构建 Release 安装包：

```powershell
.\gradlew.bat :app:assembleRelease
```

规范化输出文件名（含版本与构建类型）：

- Debug APK：`app/build/outputs/apk/debug/hongguo-lite-v0.10.0-debug.apk`
- Release APK：`app/build/outputs/apk/release/hongguo-lite-v0.10.0-release.apk`（未签名配置时为 `hongguo-lite-v0.10.0-release-unsigned.apk`）
- 发布资产打包脚本：执行 `pwsh -File scripts/prepare-release.ps1` 将生成 `hongguo-lite-v0.10.0.apk`、`hongguo-lite-v0.10.0-source.zip`、`update.json` 与 `SHA256SUMS-v0.10.0.txt`，详见 [发布指南](RELEASING.md)。

### 项目结构

```text
app/src/
├── main/
│   ├── java/com/hongguo/android/   # Compose 界面、播放器、搜索、主题与在线更新
│   ├── java/com/hongguo/account/   # 个人红果账号会话、云端片单与评论
│   ├── java/com/hongguo/download/  # 离线缓存队列、通知服务、SAF/公开目录与存储管理
│   ├── java/com/hongguo/tv/        # Android TV 遥控器适配界面
│   ├── java/com/hongguo/api/       # Java 请求、签名、媒体解密与渐进流核心
│   └── assets/                     # 上游参数与开源许可证文本
├── test/                           # JVM 单元测试
└── androidTest/                    # Android 设备/Compose 测试
scripts/prepare-release.ps1         # 规范化发布产物与清单生成脚本
```

## 来源、开源协议与使用声明

1. **原仓库致谢与派生说明**：本仓库 [cdz-hy/hongguo-android](https://github.com/cdz-hy/hongguo-android) 基于原开源项目 [OOIUa/hongguo-android](https://github.com/OOIUa/hongguo-android) 优化完善，保留并延续其代码架构与安全边界，同时感谢上游协议与生态贡献项目（包括但不限于 `sunnysky123/hongguo-web`、`jackotom/hongguo-drama`、`tsukiyo-zero/hongguoTV`、`LiuWQ0809/hongguo-android`、`Amor5207/lvguo-core`、`jycao2/hongguoTV`、`N3urda/hongguoTV` 等）。
2. **开源许可证**：本项目继续严格遵守原仓库的 **GPL-3.0-only** 开源协议分发。完整协议条款与第三方版权/源码改动说明请见 [LICENSE](LICENSE) 与 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。任何二次分发或发布二进制 APK 时，必须同步开放该版本对应的完整源码与构建配置。
3. **互联网道德与合规须知**：
   - 本软件为免费、开源的纯净客户端，不包含广告、追踪模块或商业收费功能，也不提供任何服务端资源存储。
   - 所有网络请求、媒体解析与本地缓存均在用户个人设备上完成，**仅供个人技术学习、研究与自用**，严禁用于任何商业盈利、恶意爬取或违法违规用途。
   - 请遵守所在地区法律法规及内容平台服务协议，尊重原作者、开源贡献者与影视版权方权益，支持正版内容。若权益方认为项目内容不妥，请随时联系处理。

## Star History

<a href="https://www.star-history.com/#cdz-hy/hongguo-android&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=cdz-hy/hongguo-android&type=Date&theme=dark" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=cdz-hy/hongguo-android&type=Date" />
    <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=cdz-hy/hongguo-android&type=Date" />
  </picture>
</a>
