# 发布与在线更新

## 当前发布约定

- GitHub 仓库：[cdz-hy/hongguo-android](https://github.com/cdz-hy/hongguo-android)（基于原项目 [OOIUa/hongguo-android](https://github.com/OOIUa/hongguo-android) 优化派生）。
- 当前源码版本为 `0.10.1`，`versionCode=59`，应用显示名称为「红果轻享版」。
- 应用 ID：`com.hongguo.android`；当前最低系统为 API 26（Android 8.0+）。
- Gradle 构建会按版本输出规范文件名：`hongguo-lite-v<版本>-debug.apk`、`hongguo-lite-v<版本>-release.apk`（未配置签名时带 `-unsigned` 后缀）。
- **单文件极简在线更新机制（v0.10.1+）**：
  - 客户端通过单次匿名 HTTPS 请求直接读取 `https://api.github.com/repos/cdz-hy/hongguo-android/releases?per_page=10`；若 API 触发匿名限额或网络异常，会自动降级到 `https://github.com/cdz-hy/hongguo-android/releases.atom` 与 `releases/expanded_assets/{tag}` 网页端点。**无需上传 `update.json`、源码压缩包或 `SHA256SUMS.txt`**（GitHub 会自动附带对应 Tag 源码归档）。
  - 客户端自动解析 GitHub Release 的 `tag_name`（语义化版本，且必须与 APK 的 `versionName` 一致）、正文 `body`（更新弹窗说明）、APK 资产大小 `size` 与 GitHub 原生生成的不可变 `digest`（`sha256:...`），同时覆盖正式版与可选 Beta 通道（开启「参与 Beta 版本更新」时自动纳入 `prerelease` 或带 `-beta.N`/`-rc.N` 的版本）。
  - 请求携带 `If-None-Match`（ETag），未发布新版本时服务端返回 `304 Not Modified`（不消耗 GitHub 匿名 API 限额）；自动冷启动检查默认带有 **6 小时节流冷却**，手动点击「检查更新」则随时即时检查。
- **兼容 0.10.0 旧版更新机制（过渡用）**：
  - `v0.10.0` 稳定版固定读取 `https://github.com/cdz-hy/hongguo-android/releases/latest/download/update.json`，Beta 通道则查找 `prerelease` 中带 `update.json` 的最新 Release。
  - 若希望仍在用 `0.10.0` 的设备也能检查到新版本：将该 Release 设为 **Latest**（不要勾选 pre-release，也不要保存为草稿），并在 `v0.10.1` Release 中额外上传 `update.json`（使用脚本的 `-LegacyManifest` 选项自动生成，字段与 APK 的 `versionCode`、`sha256`、`sizeBytes` 精确匹配）。`0.10.0` 升级到 `0.10.1` 后即切换为新机制，后续版本不再需要 `update.json`；若仍要长期兼容停留在 `0.10.0` 的用户，则每次正式 Latest 发布都需附带该文件，若兼容旧版 Beta 通道，旧版 prerelease 也需附带。

## 签名与覆盖安装

- 若需让用户覆盖升级，后续发布必须继续使用同一个发布签名证书。
- `release-signing.sha256` 保存的是**签名证书的公开 SHA-256 指纹**（并非密钥本身）。首次切换到新发布签名时，应将本地发布签名证书的 SHA-256 指纹写入 `release-signing.sha256`（勿提交 `.keystore`、`.jks`、密码或 `local.properties`）。
- 若未更新 `release-signing.sha256` 且仅用于本地验证打包，可在运行 `prepare-release.ps1` 时显式传入 `-SkipSigningPin`。

## 构建与验证

构建调试与单元测试校验：

```powershell
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

构建正式包（或使用 `-PappVersionCode=... -PappVersionName=...` 覆写版本）：

```powershell
.\gradlew.bat :app:assembleRelease
```

APK 输出位置：

- Debug：`app/build/outputs/apk/debug/hongguo-lite-v0.10.1-debug.apk`
- Release：`app/build/outputs/apk/release/hongguo-lite-v0.10.1-release.apk`（若未签名则为 `-release-unsigned.apk`）

## 校验并输出规范发布 APK

先提交全部源码和文档并确保 Git 工作区干净，再从仓库根目录执行：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/prepare-release.ps1 -Apk app/build/outputs/apk/release/hongguo-lite-v0.10.1-release.apk
```

如需同时生成兼容 `0.10.0` 旧版的更新清单，可追加 `-LegacyManifest` 并传入发布说明：

```powershell
powershell -ExecutionPolicy Bypass -File scripts/prepare-release.ps1 -Apk app/build/outputs/apk/release/hongguo-lite-v0.10.1-release.apk -LegacyManifest -NotesFile dist/release-notes-v0.10.1.md
```

（省略 `-Apk` 时，脚本会依次自动查找已构建的签名 Release APK、`app/release/*.apk` 或 Debug APK。）

脚本会自动完成以下校验，默认仅向 `dist/` 输出 **1 个文件** `hongguo-lite-v<版本>.apk`；使用 `-LegacyManifest` 时会额外输出兼容旧版的 `update.json`：

- 校验 `applicationId`（`com.hongguo.android`）、语义化 `versionName`、`versionCode` 与 `minSdk`。
- 使用 `apksigner` 验证 APK 签名并与 `release-signing.sha256` 比对证书指纹，防止误发错签包导致无法覆盖安装。
- 校验 Git 工作区干净，确保发布包与对应 Tag 源码完全一致（遵循 GPL-3.0-only）。

## 上传到 GitHub Releases

1. 确认代码已提交并推送对应 `v<版本>` 标签（如 `v0.10.1` 或 `v0.10.2-beta.1`），GitHub 会自动为该 Tag 附带完整源码归档。
2. 在 GitHub Releases 创建对应 Tag 的 Release，在正文中填写本次更新说明（应用内更新弹窗会直接解析显示），**`v0.10.1` 及以后版本仅需上传 `dist/hongguo-lite-v<版本>.apk` 这 1 个文件**；若要兼容 `0.10.0` 旧版，再额外上传脚本生成的 `dist/update.json`。
   - 正式版发布为 Latest；测试版勾选 **Set as a pre-release**（版本号以 `-beta.N` / `-rc.N` 结尾）。
   - GitHub 会自动为上传的 APK 计算并展示不可变 `SHA-256` 摘要，客户端下载后会自动校验精确文件大小、ZIP 文件头、`SHA-256`、包名、`versionCode` 防降级、`versionName`、`minSdk` 与安装签名证书，校验通过后才交由 Android 系统确认安装。
