param(
    [string]$Apk = '',
    [string]$OutputDirectory = 'dist',
    [string]$Repository = 'cdz-hy/hongguo-android',
    [switch]$SkipSigningPin,
    [switch]$AllowDirty,
    [switch]$LegacyManifest,
    [string]$Notes = '',
    [string]$NotesFile = ''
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
    if ($version -cnotmatch '^\d+\.\d+\.\d+(\.\d+)?(-(alpha|beta|rc)\.[1-9][0-9]*)?$') {
        throw 'Use a semantic release version such as 0.10.1 or 0.10.1-beta.1.'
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
    if (-not $AllowDirty) {
        & git diff --exit-code HEAD --quiet
        if ($LASTEXITCODE -ne 0) { throw 'Commit source changes before preparing a release APK (or pass -AllowDirty for local verification).' }
        $untracked = & git ls-files --others --exclude-standard
        if ($untracked) { throw 'Untracked source files must be reviewed and committed first.' }
    }
    $null = New-Item -ItemType Directory -Force -Path $OutputDirectory
    $output = (Resolve-Path -LiteralPath $OutputDirectory).Path
    $apkName = "hongguo-lite-v$version.apk"
    $destApk = Join-Path $output $apkName
    Copy-Item -LiteralPath $apkPath -Destination $destApk -Force
    $sha256 = (Get-FileHash -LiteralPath $destApk -Algorithm SHA256).Hash.ToLowerInvariant()
    $sizeBytes = (Get-Item -LiteralPath $destApk).Length
    if ($LegacyManifest) {
        $noteText = $Notes
        if ($NotesFile) {
            $resolvedNotes = (Resolve-Path -LiteralPath $NotesFile).Path
            $noteText = (Get-Content -LiteralPath $resolvedNotes -Raw -Encoding UTF8).Trim()
        }
        if ([string]::IsNullOrWhiteSpace($noteText)) {
            throw 'Pass -Notes or -NotesFile when using -LegacyManifest.'
        }
        $manifest = [ordered]@{
            schemaVersion = 1
            applicationId = 'com.hongguo.android'
            versionCode   = $code
            versionName   = $version
            apkUrl        = "https://github.com/$Repository/releases/download/v$version/$apkName"
            sha256        = $sha256
            sizeBytes     = $sizeBytes
            minSdk        = $minimum
            notes         = $noteText
            publishedAt   = [DateTime]::UtcNow.ToString('yyyy-MM-ddTHH:mm:ssZ')
        }
        $utf8 = New-Object System.Text.UTF8Encoding($false)
        $manifestPath = Join-Path $output 'update.json'
        [IO.File]::WriteAllText($manifestPath, ($manifest | ConvertTo-Json -Depth 4) + "`n", $utf8)
        Write-Output "Legacy update manifest ready: $manifestPath"
    }
    [pscustomobject]@{
        tag         = "v$version"
        apk         = $destApk
        versionCode = $code
        versionName = $version
        minSdk      = $minimum
        sizeBytes   = $sizeBytes
        sha256      = $sha256
    }
    Write-Output "Release APK ready: $destApk"
    if ($LegacyManifest) {
        Write-Output "Upload '$apkName' and 'update.json' (for 0.10.0 legacy clients) to GitHub Release tag 'v$version' on https://github.com/$Repository/releases"
    } else {
        Write-Output "Upload ONLY '$apkName' to GitHub Release tag 'v$version' on https://github.com/$Repository/releases"
    }
} finally { Pop-Location }
