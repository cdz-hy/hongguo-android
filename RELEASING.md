# 发布与在线更新

## 当前发布约定

- GitHub 仓库：[cdz-hy/hongguo-android](https://github.com/cdz-hy/hongguo-android)（基于原项目 [OOIUa/hongguo-android](https://github.com/OOIUa/hongguo-android) 优化派生）。
- 当前源码版本为 `0.10.0`，`versionCode=58`，应用显示名称为「红果轻享版」。
- 应用 ID：`com.hongguo.android`；当前最低系统为 API 26（Android 8.0+）。
- Gradle 构建会按版本输出规范文件名：`hongguo-lite-v<版本>-debug.apk`、`hongguo-lite-v<版本>-release.apk`（未配置签名时带 `-unsigned` 后缀）。
- 在线更新直接访问本仓库 GitHub Releases，不再使用第三方代理或加速通道：
  - 正式版清单：`https://github.com/cdz-hy/hongguo-android/releases/latest/download/update.json`
  - 预发行清单：用户在「我的 → 关于软件」开启「参与 Beta 版本更新」后，额外读取 `https://api.github.com/repos/cdz-hy/hongguo-android/releases?per_page=10` 中最新的附带 `update.json` 预发行版本，并选取 `versionCode` 更高的兼容版本。
- 自动检查开关开启时，冷启动后在后台检查一次，仅在发现兼容新版时提示；「我的 → 关于软件」提供手动检查入口，下载与系统安装均由用户确认触发。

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

- Debug：`app/build/outputs/apk/debug/hongguo-lite-v0.10.0-debug.apk`
- Release：`app/build/outputs/apk/release/hongguo-lite-v0.10.0-release.apk`（若未签名则为 `-release-unsigned.apk`）

## 生成 update.json 与规范发布产物

清单 `schemaVersion` 固定为 `1`：

| 字段 | 要求 |
| --- | --- |
| `schemaVersion` | 整数 `1` |
| `applicationId` | `com.hongguo.android` |
| `versionCode` | 正整数，且高于客户端已安装版本才会提示更新 |
| `versionName` | 与最终 APK 完全一致 |
| `apkUrl` | 本仓库 `releases/download/<tag>/<APK文件名>` 下的 HTTPS 地址，不带 query、fragment 或用户信息 |
| `sha256` | 最终 APK 文件的 64 位小写十六进制 SHA-256 |
| `sizeBytes` | 最终 APK 的真实字节数，最大 150 MiB |
| `minSdk` | 与 APK 的最低 Android API 一致（当前为 26） |
| `notes` | 本版更新说明 |
| `publishedAt` | UTC ISO 8601 发布时间 |

先提交全部源码和文档并确保 Git 工作区干净，再从仓库根目录执行：

```powershell
pwsh -File scripts/prepare-release.ps1 -Apk app/build/outputs/apk/release/hongguo-lite-v0.10.0-release.apk
```

（省略 `-Apk` 时，脚本会依次自动查找已构建的签名 Release APK、`app/release/*.apk` 或 Debug APK。）

脚本会把以下规范化产物输出到项目上级的 `../dist/`：

- `hongguo-lite-v<版本>.apk`：最终发布的安装包。
- `hongguo-lite-v<版本>-source.zip`：由当前 Git `HEAD` 生成的对应完整源码包（遵循 GPL-3.0-only）。
- `update.json`：自动提取版本、体积、SHA-256 与 GitHub Releases 下载地址的更新清单。
- `SHA256SUMS-v<版本>.txt`：安装包、源码压缩包与清单的 SHA-256 校验汇总。

## 上传到 GitHub Releases

1. 确认代码已提交并打上 `v<版本>` 标签（如 `v0.10.0`），保障与对应版本源码一致（GPL-3.0-only 要求）。
2. 在 GitHub Releases 创建对应 tag 的 Release，上传 `hongguo-lite-v<版本>.apk`、`hongguo-lite-v<版本>-source.zip`、`update.json` 与 `SHA256SUMS-v<版本>.txt`。
3. 正式版发布为 Latest；测试版勾选 **Set as a pre-release** 并同样附上 `update.json` 与 APK。
4. 安装校验：客户端仅允许 `https://github.com/.../releases/...` 与 GitHub 官方签名资源主机（`release-assets.githubusercontent.com`、`objects.githubusercontent.com`），确保更新来源单一透明。
