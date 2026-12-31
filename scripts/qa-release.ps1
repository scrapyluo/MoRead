param(
    [int]$BuildNumber = 0,
    [string]$Notes = "",
    [switch]$SkipBuild,
    [switch]$NoOpen,
    [string]$Repo = "scrapyluo/MoRead"
)

# Builds the side-by-side QA debug APK (com.mozhi.reader.qa) and publishes it as a GitHub
# release so the in-app "App update" card can download and install it on the phone.
# Set GITHUB_TOKEN (or GH_TOKEN) to create the release and upload the APK automatically;
# without a token the script opens the prefilled "new release" page and prints the APK path.

$ErrorActionPreference = "Stop"
# Decode native command output (git commit subjects) and our own stdout as UTF-8 on Windows PowerShell 5.1.
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8
$OutputEncoding = [System.Text.Encoding]::UTF8
$root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
Set-Location $root

function Find-Jdk {
    $candidates = @()
    if ($env:JAVA_HOME) { $candidates += $env:JAVA_HOME }
    foreach ($base in @((Join-Path $HOME ".moread-jdk"), "C:\Program Files\Java", "C:\Program Files\Eclipse Adoptium", "C:\Program Files\Microsoft")) {
        if (Test-Path $base) {
            $candidates += Get-ChildItem -Path $base -Directory -ErrorAction SilentlyContinue |
                Sort-Object Name -Descending | ForEach-Object { $_.FullName }
        }
    }
    foreach ($candidate in $candidates) {
        $jlink = Join-Path $candidate "bin\jlink.exe"
        $java = Join-Path $candidate "bin\java.exe"
        if (-not ((Test-Path $jlink) -and (Test-Path $java))) { continue }
        $previous = $ErrorActionPreference
        $ErrorActionPreference = "Continue"
        $line = (& $java -version 2>&1 | Select-Object -First 1) -join " "
        $ErrorActionPreference = $previous
        if ($line -match '"(\d+)' -and [int]$Matches[1] -ge 17) { return $candidate }
    }
    return $null
}

function Find-Aapt2 {
    $sdks = @()
    if ($env:ANDROID_HOME) { $sdks += $env:ANDROID_HOME }
    if ($env:ANDROID_SDK_ROOT) { $sdks += $env:ANDROID_SDK_ROOT }
    $sdks += (Join-Path $HOME ".moread-android-sdk")
    $localProps = Join-Path $root "local.properties"
    if (Test-Path $localProps) {
        $line = Select-String -Path $localProps -Pattern '^sdk\.dir=(.+)$' | Select-Object -First 1
        if ($line) { $sdks += $line.Matches[0].Groups[1].Value.Trim().Replace("\\", "\") }
    }
    foreach ($sdk in $sdks) {
        if (-not $sdk) { continue }
        $tools = Join-Path $sdk "build-tools"
        if (-not (Test-Path $tools)) { continue }
        $aapt = Get-ChildItem -Path $tools -Directory | Sort-Object Name -Descending | ForEach-Object {
            $exe = Join-Path $_.FullName "aapt2.exe"
            if (Test-Path $exe) { $exe }
        } | Select-Object -First 1
        if ($aapt) { return $aapt }
    }
    return $null
}

$counterFile = Join-Path $root ".isolated-build\qa-build-number"
$apk = Join-Path $root ".isolated-build\app\outputs\apk\debug\app-debug.apk"

if (-not $SkipBuild) {
    $lastNumber = 0
    if (Test-Path $counterFile) {
        $raw = (Get-Content $counterFile -Raw).Trim()
        if ($raw -match '^\d+$') { $lastNumber = [int]$raw }
    }
    if ($BuildNumber -le 0) { $BuildNumber = $lastNumber + 1 }
    if ($BuildNumber -le $lastNumber) {
        throw "BuildNumber $BuildNumber must be greater than the last used $lastNumber."
    }

    $jdk = Find-Jdk
    if (-not $jdk) {
        throw "No JDK 17+ with jlink found. Set JAVA_HOME to a full JDK (the project recommends JDK 21)."
    }
    if (-not $env:ANDROID_HOME -and -not $env:ANDROID_SDK_ROOT) {
        $defaultSdk = Join-Path $HOME ".moread-android-sdk"
        if (Test-Path $defaultSdk) { $env:ANDROID_HOME = $defaultSdk }
    }
    Write-Host "JDK: $jdk"
    $env:JAVA_HOME = $jdk
    $env:ORG_GRADLE_PROJECT_moreadBuildDir = "../.isolated-build/app"
    & (Join-Path $root "gradlew.bat") :app:assembleDebug "-PmoreadQaDebug=true" "-PmoreadQaBuild=$BuildNumber" "--console=plain"
    if ($LASTEXITCODE -ne 0) { throw "Gradle build failed (exit $LASTEXITCODE)." }

    $counterDir = Split-Path $counterFile -Parent
    if (-not (Test-Path $counterDir)) { New-Item -ItemType Directory -Path $counterDir | Out-Null }
    Set-Content -Path $counterFile -Value $BuildNumber -Encoding ASCII
}

if (-not (Test-Path $apk)) { throw "APK not found: $apk" }

# Read the authoritative version from the built APK.
$aapt = Find-Aapt2
if (-not $aapt) { throw "aapt2 not found; set ANDROID_HOME to your Android SDK." }
$badging = (& $aapt dump badging $apk) -join "`n"
$packageName = [regex]::Match($badging, "package: name='([^']+)'").Groups[1].Value
$versionName = [regex]::Match($badging, "versionName='([^']+)'").Groups[1].Value
$versionCode = [regex]::Match($badging, "versionCode='([^']+)'").Groups[1].Value
if ($packageName -ne "com.mozhi.reader.qa") {
    throw "Unexpected package '$packageName' in $apk; build with -PmoreadQaDebug=true."
}
Write-Host "APK: $apk"
Write-Host "Package: $packageName  Version: $versionName ($versionCode)"

$tag = "v$versionName"
$title = "QA $versionName"
if (-not $Notes) {
    $commit = (& git rev-parse --short HEAD)
    $subject = (& git log -1 --pretty=%s)
    $Notes = "QA debug build for device testing (package com.mozhi.reader.qa).`n`nCommit: $commit $subject"
}
$assetName = "MoRead-QA-$versionName.apk"

$token = $env:GITHUB_TOKEN
if (-not $token) { $token = $env:GH_TOKEN }

if ($token) {
    $curl = Join-Path $env:SystemRoot "System32\curl.exe"
    $api = "https://api.github.com/repos/$Repo"
    $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ("moread-qa-release-" + [guid]::NewGuid().ToString("N") + ".json")
    $payload = @{
        tag_name = $tag
        name = $title
        body = $Notes
        draft = $false
        prerelease = $true
    } | ConvertTo-Json -Compress
    [System.IO.File]::WriteAllText($tmp, $payload, (New-Object System.Text.UTF8Encoding($false)))
    try {
        $created = & $curl -sS --fail-with-body -X POST `
            -H "Authorization: Bearer $token" `
            -H "Accept: application/vnd.github+json" `
            -H "X-GitHub-Api-Version: 2022-11-28" `
            -H "Content-Type: application/json" `
            --data-binary "@$tmp" `
            "$api/releases"
        $createExit = $LASTEXITCODE
    } finally {
        Remove-Item $tmp -ErrorAction SilentlyContinue
    }
    $releaseText = ($created -join "`n")
    if ($createExit -ne 0) {
        # A previous run may have created the release but failed before uploading the APK.
        $existing = & $curl -sS --fail-with-body `
            -H "Authorization: Bearer $token" `
            -H "Accept: application/vnd.github+json" `
            -H "X-GitHub-Api-Version: 2022-11-28" `
            "$api/releases/tags/$tag"
        if ($LASTEXITCODE -ne 0) { throw "Creating the GitHub release failed: $releaseText" }
        $releaseText = ($existing -join "`n")
    }
    $release = $releaseText | ConvertFrom-Json
    $uploadUrl = ($release.upload_url -replace '\{.*\}$', '')
    $uploaded = & $curl -sS --fail-with-body -X POST `
        -H "Authorization: Bearer $token" `
        -H "Accept: application/vnd.github+json" `
        -H "Content-Type: application/octet-stream" `
        --data-binary "@$apk" `
        ($uploadUrl + "?name=" + $assetName)
    if ($LASTEXITCODE -ne 0) { throw "Uploading the APK failed: $(($uploaded -join "`n"))" }
    Write-Host "Published: $($release.html_url)"
    Write-Host "On the phone: Settings -> App update -> Check (or wait for the startup check)."
} else {
    $encodedTitle = [uri]::EscapeDataString($title)
    $encodedBody = [uri]::EscapeDataString($Notes)
    $url = "https://github.com/$Repo/releases/new?tag=$tag&title=$encodedTitle&prerelease=true&body=$encodedBody"
    Write-Host "GITHUB_TOKEN is not set. Publish the release manually:"
    Write-Host "  1. Open: $url"
    Write-Host "  2. Attach this APK: $apk"
    Write-Host "  3. Publish the release (prerelease is fine)."
    if (-not $NoOpen) { Start-Process $url }
}
