param(
    [string]$Apk = '',
    [string]$OutputDirectory = '../dist',
    [string]$Repository = 'cdz-hy/hongguo-android',
    [switch]$SkipSigningPin
)
$ErrorActionPreference = 'Stop'
$project = Split-Path $PSScriptRoot -Parent
Push-Location $project
try {
    if (-not $Apk) {
        $candidates = @(
            Get-ChildItem -Path 'app/build/outputs/apk/release' -Filter '*-release.apk' -ErrorAction SilentlyContinue |
                Where-Object { $_.Name -notlike '*-unsigned.apk' } | Sort-Object LastWriteTime -Descending
            Get-ChildItem -Path 'app/release' -Filter '*.apk' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending
            Get-ChildItem -Path 'app/build/outputs/apk/debug' -Filter '*.apk' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending
        )
        $resolved = $candidates | Select-Object -First 1
        if (-not $resolved) {
            throw 'No built APK found. Build release/debug APK first or pass -Apk <path>.'
        }
        $apkPath = $resolved.FullName
    } else {
        $apkPath = (Resolve-Path -LiteralPath $Apk).Path
    }
    $sdk = $env:ANDROID_HOME
    if (-not $sdk) { throw 'Set ANDROID_HOME to the Android SDK directory.' }
    $buildToolsRoot = Join-Path $sdk 'build-tools'
    $buildTools = Join-Path $buildToolsRoot '36.0.0'
    if (-not (Test-Path -LiteralPath $buildTools)) {
        $latestTools = Get-ChildItem -LiteralPath $buildToolsRoot -Directory -ErrorAction SilentlyContinue |
            Sort-Object Name -Descending | Select-Object -First 1
        if (-not $latestTools) { throw 'Cannot find Android SDK build-tools under ANDROID_HOME.' }
        $buildTools = $latestTools.FullName
    }
    # Build Tools ship aapt.exe / apksigner.bat on Windows and aapt / apksigner on macOS and Linux.
    $onWindows = $PSVersionTable.PSEdition -eq 'Desktop' -or $IsWindows
    $aapt = Join-Path $buildTools ($(if ($onWindows) { 'aapt.exe' } else { 'aapt' }))
    $apksigner = Join-Path $buildTools ($(if ($onWindows) { 'apksigner.bat' } else { 'apksigner' }))
    $badging = (& $aapt dump badging $apkPath) -join "`n"
    if ($LASTEXITCODE -ne 0) { throw 'Cannot inspect APK.' }
    if ($badging -notmatch "package: name='com.hongguo.android' versionCode='(\d+)' versionName='([^']+)'") {
        throw 'Unexpected application ID or APK metadata.'
    }
    $code = [long]$Matches[1]
    $version = $Matches[2]
    if ($version -cnotmatch '^\d+\.\d+\.\d+(\.\d+)?(-beta\.[1-9][0-9]*)?$') {
        throw 'Use a numeric release version or add a suffix such as -beta.1.'
    }
    if ($badging -notmatch "sdkVersion:'(\d+)'") { throw 'Missing minSdk.' }
    $minimum = [int]$Matches[1]
    $signature = (& $apksigner verify --print-certs $apkPath) -join "`n"
    if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed.' }
    if (-not $SkipSigningPin -and (Test-Path -LiteralPath 'release-signing.sha256')) {
        $expected = (Get-Content 'release-signing.sha256' -Raw).Trim().ToLowerInvariant()
        if ($expected -and ($signature -notmatch 'Signer #1 certificate SHA-256 digest: ([0-9a-fA-F]{64})' -or $Matches[1].ToLowerInvariant() -ne $expected)) {
            throw 'Signing certificate differs from release-signing.sha256. Update release-signing.sha256 or pass -SkipSigningPin.'
        }
    }
    & git diff --exit-code HEAD --quiet
    if ($LASTEXITCODE -ne 0) { throw 'Commit source changes before preparing the matching source archive.' }
    $untracked = & git ls-files --others --exclude-standard
    if ($untracked) { throw 'Untracked source files must be reviewed and committed first.' }
    $null = New-Item -ItemType Directory -Force -Path $OutputDirectory
    $output = (Resolve-Path -LiteralPath $OutputDirectory).Path
    $apkName = "hongguo-lite-v$version.apk"
    $sourceName = "hongguo-lite-v$version-source.zip"
    $sumsName = "SHA256SUMS-v$version.txt"
    Copy-Item -LiteralPath $apkPath -Destination (Join-Path $output $apkName)
    & git archive --format=zip "--prefix=hongguo-lite-v$version/" "--output=$(Join-Path $output $sourceName)" HEAD
    if ($LASTEXITCODE -ne 0) { throw 'Source archive failed.' }
    $manifest = [ordered]@{
        schemaVersion = 1
        applicationId = 'com.hongguo.android'
        versionCode = $code
        versionName = $version
        apkUrl = "https://github.com/$Repository/releases/download/v$version/$apkName"
        sha256 = (Get-FileHash -LiteralPath (Join-Path $output $apkName) -Algorithm SHA256).Hash.ToLowerInvariant()
        sizeBytes = (Get-Item -LiteralPath (Join-Path $output $apkName)).Length
        minSdk = $minimum
        notes = "### 新增`n- 新增短剧离线批量缓存、多选区间选集与离线管理（默认保存至 Download/hongguo）。`n- 播放器长按加速支持下滑锁定与再次下滑解除倍速。`n`n### 优化`n- 优化应用品牌为「红果轻享版」，规范安装包与发布产物命名。`n- 精简应用内检查更新流程，直连 cdz-hy/hongguo-android GitHub Releases。`n`n### 修复`n- 修复搜索联想词出现时列表内容下移跳转的问题。"
        publishedAt = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
    }
    $utf8 = New-Object System.Text.UTF8Encoding($false)
    [IO.File]::WriteAllText((Join-Path $output 'update.json'), ($manifest | ConvertTo-Json -Depth 4) + "`n", $utf8)
    $sums = foreach ($name in @($apkName, $sourceName, 'update.json')) {
        $hash = (Get-FileHash -LiteralPath (Join-Path $output $name) -Algorithm SHA256).Hash.ToLowerInvariant()
        "$hash  $name"
    }
    [IO.File]::WriteAllText((Join-Path $output $sumsName), ($sums -join "`n") + "`n", $utf8)
    [pscustomobject]$manifest | Select-Object versionCode, versionName, sizeBytes, sha256
    Write-Output "Release assets prepared in $output ($apkName)"
} finally { Pop-Location }
