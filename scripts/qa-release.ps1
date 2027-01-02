param(
    [int]$BuildNumber = 0,
    [string]$Notes = "",
    [string]$NotesFile = "",
    [switch]$SkipBuild,
    [switch]$NoOpen,
    [switch]$SkipGitHub,
    [switch]$SkipGitee,
    [switch]$PruneOnly,
    [string]$Repo = "scrapyluo/MoRead",
    [string]$GiteeRepo = "ggonak/moread-qa",
    [string]$GiteeBranch = "master"
)

# Builds the side-by-side QA debug APK (com.mozhi.reader.qa) and publishes it so the in-app
# "App update" card can download and install it on the phone:
#   - GitHub release on $Repo (kept as the public mirror / fallback feed)
#   - Gitee release + releases.json feed on $GiteeRepo (fast download in mainland China);
#     when Gitee is enabled the QA build checks that feed via -PmoreadUpdateFeed.
# Tokens: GITHUB_TOKEN (or GH_TOKEN) for GitHub; GITEE_TOKEN (or GITEE_ACCESS_TOKEN, or
# .isolated-build/gitee-token) for Gitee. Without the GitHub token the script opens the
# prefilled "new release" page and prints the APK path.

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

function Resolve-GiteeToken {
    $value = $env:GITEE_TOKEN
    if (-not $value) { $value = $env:GITEE_ACCESS_TOKEN }
    if (-not $value) {
        $file = Join-Path $root ".isolated-build\gitee-token"
        if (Test-Path $file) { $value = (Get-Content $file -Raw).Trim() }
    }
    return $value
}

# QA releases kept per platform: the current version plus the previous two.
$QaKeepReleases = 3

function Get-QaBuildNumber([string]$Tag) {
    if ($Tag -match '-qa\.(\d+)$') { return [int]$Matches[1] }
    return -1
}

# Returns the newest $QaKeepReleases QA entries, always including $CurrentTag.
function Select-KeptQaReleases {
    param([array]$Releases, [string]$CurrentTag)
    $qa = @($Releases | Where-Object { $_ -and $_.tag_name -match '-qa\.\d+$' })
    $sorted = @($qa | Sort-Object @{ Expression = { Get-QaBuildNumber $_.tag_name } } -Descending)
    $kept = @($sorted | Select-Object -First $QaKeepReleases)
    $current = $sorted | Where-Object { $_.tag_name -eq $CurrentTag } | Select-Object -First 1
    if ($current -and -not ($kept | Where-Object { $_.tag_name -eq $CurrentTag })) {
        $kept = @($current) + @($kept | Select-Object -First ($QaKeepReleases - 1))
    }
    return @($kept | Where-Object { $_ })
}

# Removes APK assets from GitHub QA releases beyond the newest $QaKeepReleases.
# Release bodies are kept so the GitHub feed (used as fallback) still has full update history.
function Remove-OldGithubAssets {
    param([string]$Curl, [string]$Token, [string]$Api, [string]$CurrentTag = "")
    $listed = & $Curl -sS --max-time 30 `
        -H "Authorization: Bearer $Token" `
        -H "Accept: application/vnd.github+json" `
        -H "X-GitHub-Api-Version: 2022-11-28" `
        "$Api/releases?per_page=100"
    if ($LASTEXITCODE -ne 0 -or -not $listed) { return }
    try {
        $allReleases = @((($listed -join "`n") | ConvertFrom-Json))
        $keepTags = @(Select-KeptQaReleases -Releases $allReleases -CurrentTag $CurrentTag | ForEach-Object { $_.tag_name })
        foreach ($old in $allReleases) {
            if ($old.tag_name -notmatch '-qa\.\d+$') { continue }
            if ($keepTags -contains $old.tag_name) { continue }
            foreach ($asset in @($old.assets)) {
                if (-not $asset -or -not $asset.id) { continue }
                & $Curl -sS --max-time 30 -X DELETE `
                    -H "Authorization: Bearer $Token" `
                    -H "Accept: application/vnd.github+json" `
                    -H "X-GitHub-Api-Version: 2022-11-28" `
                    "$Api/releases/assets/$($asset.id)" | Out-Null
                if ($LASTEXITCODE -eq 0) {
                    Write-Host "GitHub: removed old APK asset $($old.tag_name)/$($asset.name)"
                } else {
                    Write-Host "GitHub: failed to remove asset $($old.tag_name)/$($asset.name)"
                }
            }
        }
    } catch {
        Write-Host "GitHub: skipping old asset cleanup: $_"
    }
}

# Deletes Gitee QA releases beyond the newest $QaKeepReleases (never touches non-QA releases).
function Remove-OldGiteeReleases {
    param([string]$Curl, [string]$Token, [string]$Repo, [string]$CurrentTag = "")
    $api = "https://gitee.com/api/v5/repos/$Repo"
    $listed = & $Curl -sS --max-time 30 "$api/releases?access_token=$Token&per_page=100"
    if ($LASTEXITCODE -ne 0 -or -not $listed) { return }
    try {
        $allReleases = @((($listed -join "`n") | ConvertFrom-Json))
        $keepTags = @(Select-KeptQaReleases -Releases $allReleases -CurrentTag $CurrentTag | ForEach-Object { $_.tag_name })
        foreach ($old in $allReleases) {
            if ($old.tag_name -notmatch '-qa\.\d+$') { continue }
            if ($keepTags -contains $old.tag_name) { continue }
            $deleted = & $Curl -sS --max-time 30 -X DELETE -d "access_token=$Token" "$api/releases/$($old.id)"
            if ($LASTEXITCODE -eq 0) {
                Write-Host "Gitee: pruned old release $($old.tag_name)"
            } else {
                Write-Host "Gitee: failed to prune $($old.tag_name): $(($deleted -join ' '))"
            }
        }
    } catch {
        Write-Host "Gitee: skipping old release cleanup: $_"
    }
}

# Publishes the APK to a Gitee release and maintains releases.json (GitHub-releases-shaped feed
# consumed by the app). Returns the public download URL of the uploaded APK.
function Publish-GiteeRelease {
    param(
        [string]$Curl,
        [string]$Token,
        [string]$Repo,
        [string]$Branch,
        [string]$ApkPath,
        [string]$VersionName,
        [string]$Tag,
        [string]$Title,
        [string]$Body,
        [string]$AssetName
    )
    $api = "https://gitee.com/api/v5/repos/$Repo"
    $releaseId = $null
    $existing = & $Curl -sS --max-time 30 "$api/releases/tags/$Tag"
    if ($LASTEXITCODE -eq 0 -and $existing) {
        try {
            $parsed = ($existing -join "`n") | ConvertFrom-Json
            if ($parsed.id) { $releaseId = $parsed.id }
        } catch { }
    }
    if (-not $releaseId) {
        $created = & $Curl -sS --fail-with-body -X POST `
            -d "access_token=$Token" `
            --data-urlencode "tag_name=$Tag" `
            --data-urlencode "name=$Title" `
            --data-urlencode "body=$Body" `
            -d "prerelease=true" `
            --data-urlencode "target_commitish=$Branch" `
            "$api/releases"
        if ($LASTEXITCODE -ne 0) { throw "Creating the Gitee release failed: $(($created -join "`n"))" }
        $releaseId = (($created -join "`n") | ConvertFrom-Json).id
        if (-not $releaseId) { throw "Creating the Gitee release returned no id." }
    }

    # Upload the APK; on a retry reuse an attachment with the same name when it already exists.
    $downloadUrl = $null
    $attachments = & $Curl -sS --max-time 30 "$api/releases/$releaseId/attach_files"
    if ($LASTEXITCODE -eq 0 -and $attachments) {
        try {
            $list = @((($attachments -join "`n") | ConvertFrom-Json))
            $found = $list | Where-Object { $_.name -eq $AssetName } | Select-Object -First 1
            if ($found) { $downloadUrl = $found.browser_download_url }
        } catch { }
    }
    if (-not $downloadUrl) {
        # Gitee names the attachment after the uploaded file, so upload a copy named $AssetName.
        $uploadDir = Join-Path ([System.IO.Path]::GetTempPath()) ("moread-gitee-" + [guid]::NewGuid().ToString("N"))
        New-Item -ItemType Directory -Path $uploadDir | Out-Null
        $uploadFile = Join-Path $uploadDir $AssetName
        try {
            Copy-Item -Path $ApkPath -Destination $uploadFile -Force
            $uploadForward = $uploadFile.Replace("\", "/")
            $uploaded = & $Curl -sS --fail-with-body -X POST `
                -F "access_token=$Token" `
                -F "file=@$uploadForward" `
                "$api/releases/$releaseId/attach_files"
            if ($LASTEXITCODE -ne 0) { throw "Uploading the APK to Gitee failed: $(($uploaded -join "`n"))" }
        } finally {
            Remove-Item -Path $uploadDir -Recurse -Force -ErrorAction SilentlyContinue
        }
        $downloadUrl = (($uploaded -join "`n") | ConvertFrom-Json).browser_download_url
        if (-not $downloadUrl) { throw "Gitee attachment upload returned no download URL." }
    }

    # Maintain releases.json: newest entry first, replace an entry with the same tag on retry.
    $entry = [ordered]@{
        tag_name = $Tag
        name = $Title
        body = $Body
        draft = $false
        prerelease = $true
        published_at = [DateTime]::UtcNow.ToString("yyyy-MM-ddTHH:mm:ssZ")
        assets = @([ordered]@{
            name = $AssetName
            browser_download_url = $downloadUrl
            size = (Get-Item $ApkPath).Length
        })
    }
    $entries = @()
    $sha = $null
    $contents = & $Curl -sS --max-time 30 "$api/contents/releases.json?ref=$Branch"
    if ($LASTEXITCODE -eq 0 -and $contents) {
        try {
            $info = ($contents -join "`n") | ConvertFrom-Json
            if ($info.content -and $info.sha) {
                $sha = $info.sha
                $text = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String(($info.content -replace '\s', '')))
                # Windows PowerShell 5.1 wraps a piped JSON array in an extra array (@($text | ConvertFrom-Json)).
                # Parse with -InputObject and flatten one level so an already nested feed is repaired too.
                # Keep this file ASCII-only: Windows PowerShell 5.1 reads BOM-less UTF-8 as ANSI and can eat line breaks.
                $parsed = ConvertFrom-Json -InputObject $text
                foreach ($item in @($parsed)) {
                    if ($null -eq $item) { continue }
                    if ($item -is [System.Array]) { $entries += @($item) } else { $entries += $item }
                }
            }
        } catch { }
    }
    $all = @($entry) + @($entries | Where-Object { $_.tag_name -ne $Tag })
    # Keep every feed entry for the full update history; only the newest releases keep APK assets.
    $keptTags = @($Tag)
    $listedReleases = & $Curl -sS --max-time 30 "$api/releases?access_token=$Token&per_page=100"
    if ($LASTEXITCODE -eq 0 -and $listedReleases) {
        try {
            $currentReleases = @((($listedReleases -join "`n") | ConvertFrom-Json))
            $keptTags = @(Select-KeptQaReleases -Releases $currentReleases -CurrentTag $Tag | ForEach-Object { $_.tag_name })
        } catch { }
    }
    foreach ($item in $all) {
        if ($keptTags -contains $item.tag_name) { continue }
        if ($item -is [System.Collections.IDictionary]) {
            $item['assets'] = @()
        } else {
            $item.assets = @()
        }
    }
    $items = @($all | ForEach-Object { ($_ | ConvertTo-Json -Depth 8 -Compress) })
    $json = "[" + ($items -join ",") + "]"
    $base64 = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($json))
    $method = if ($sha) { "PUT" } else { "POST" }
    $formArgs = @(
        "-sS", "--fail-with-body", "-X", $method,
        "-d", "access_token=$Token",
        "--data-urlencode", "content=$base64",
        "--data-urlencode", "message=release: $Tag",
        "--data-urlencode", "branch=$Branch"
    )
    if ($sha) { $formArgs += @("-d", "sha=$sha") }
    $formArgs += "$api/contents/releases.json"
    $saved = & $Curl @formArgs
    if ($LASTEXITCODE -ne 0) { throw "Updating Gitee releases.json failed: $(($saved -join "`n"))" }

    # Delete older Gitee QA releases so the repository attachment quota stays small.
    Remove-OldGiteeReleases -Curl $Curl -Token $Token -Repo $Repo -CurrentTag $Tag
    return $downloadUrl
}

$counterFile = Join-Path $root ".isolated-build\qa-build-number"
$apk = Join-Path $root ".isolated-build\app\outputs\apk\debug\app-debug.apk"
$giteeToken = Resolve-GiteeToken
if ($SkipGitee) { $giteeToken = $null }
if (-not $SkipGitee -and -not $giteeToken) {
    throw "GITEE_TOKEN is not set and .isolated-build/gitee-token is missing; pass -SkipGitee to publish to GitHub only."
}
$useGitee = [bool]$giteeToken
$giteeFeedUrl = "https://gitee.com/$GiteeRepo/raw/$GiteeBranch/releases.json"

if ($PruneOnly) {
    $pruneCurl = Join-Path $env:SystemRoot "System32\curl.exe"
    if (-not $SkipGitHub) {
        $ghToken = $env:GITHUB_TOKEN
        if (-not $ghToken) { $ghToken = $env:GH_TOKEN }
        if ($ghToken) {
            Remove-OldGithubAssets -Curl $pruneCurl -Token $ghToken -Api "https://api.github.com/repos/$Repo"
        } else {
            Write-Host "GitHub: GITHUB_TOKEN is not set; skipping cleanup."
        }
    }
    if ($useGitee) {
        Remove-OldGiteeReleases -Curl $pruneCurl -Token $giteeToken -Repo $GiteeRepo
    }
    return
}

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
    $gradleArgs = @(":app:assembleDebug", "-PmoreadQaDebug=true", "-PmoreadQaBuild=$BuildNumber", "--console=plain")
    if ($useGitee) { $gradleArgs += "-PmoreadUpdateFeed=$giteeFeedUrl" }
    & (Join-Path $root "gradlew.bat") @gradleArgs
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
$commit = (& git rev-parse --short HEAD)
$subject = (& git log -1 --pretty=%s)
# Release notes: -Notes wins over -NotesFile (UTF-8, multi-line Markdown); fall back to the commit line.
if (-not $Notes -and $NotesFile) {
    $notesPath = $NotesFile
    if (-not [System.IO.Path]::IsPathRooted($notesPath)) { $notesPath = Join-Path $root $notesPath }
    if (-not (Test-Path $notesPath)) { throw "Notes file not found: $notesPath" }
    $Notes = ([System.IO.File]::ReadAllText($notesPath, [System.Text.Encoding]::UTF8)).Trim()
}
if (-not $Notes) {
    $Notes = "QA debug build for device testing (package com.mozhi.reader.qa).`n`nCommit: $commit $subject"
} elseif ($Notes -notmatch '(?m)^Commit: ') {
    $Notes = $Notes.TrimEnd() + "`n`nCommit: $commit $subject"
}
$assetName = "MoRead-QA-$versionName.apk"
$curl = Join-Path $env:SystemRoot "System32\curl.exe"

if (-not $SkipGitHub) {
    $token = $env:GITHUB_TOKEN
    if (-not $token) { $token = $env:GH_TOKEN }

    if ($token) {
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
        $existingAsset = @($release.assets) | Where-Object { $_.name -eq $assetName } | Select-Object -First 1
        if ($existingAsset) {
            Write-Host "GitHub: $($release.html_url) (APK already uploaded)"
        } else {
            $uploadUrl = ($release.upload_url -replace '\{.*\}$', '')
            $uploaded = & $curl -sS --fail-with-body -X POST `
                -H "Authorization: Bearer $token" `
                -H "Accept: application/vnd.github+json" `
                -H "Content-Type: application/octet-stream" `
                --data-binary "@$apk" `
                ($uploadUrl + "?name=" + $assetName)
            if ($LASTEXITCODE -ne 0) { throw "Uploading the APK failed: $(($uploaded -join "`n"))" }
            Write-Host "GitHub: $($release.html_url)"
        }
        # Keep old release bodies for history; remove their APK assets (current + previous two keep assets).
        Remove-OldGithubAssets -Curl $curl -Token $token -Api $api -CurrentTag $tag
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
}

if ($useGitee) {
    $giteeApkUrl = Publish-GiteeRelease -Curl $curl -Token $giteeToken -Repo $GiteeRepo -Branch $GiteeBranch `
        -ApkPath $apk -VersionName $versionName -Tag $tag -Title $title -Body $Notes -AssetName $assetName
    Write-Host "Gitee: https://gitee.com/$GiteeRepo/releases/tag/$tag"
    Write-Host "Gitee feed: $giteeFeedUrl"
    Write-Host "Gitee APK: $giteeApkUrl"
}

Write-Host "On the phone: Settings -> App update -> Check (or wait for the startup check)."
