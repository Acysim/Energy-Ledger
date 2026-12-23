#requires -Version 5.1
<#
.SYNOPSIS
生成精力账本更新清单。先构建 Release，再运行本脚本。
.DESCRIPTION
脚本只生成本地清单，保留 changelog、panDownload 和 forceUpdate。
发布时请另行创建 v{versionName} 对应的 GitHub Release，
上传 EnergyLedger-v{versionName}-release.apk，再提交清单。
#>
[CmdletBinding()]
param(
    [string] $MetadataPath = (Join-Path $PSScriptRoot '../app/build/outputs/apk/release/output-metadata.json'),
    [string] $OutputPath = (Join-Path $PSScriptRoot '../docs/update-manifest.json')
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$utf8 = [Text.UTF8Encoding]::new($false, $true)

function Read-UpdateJsonObject([string] $Path) {
    $text = [IO.File]::ReadAllText($Path, $utf8)
    if (-not $text.TrimStart().StartsWith('{')) { throw "需要 JSON 对象，请检查 $Path" }
    $json = ConvertFrom-Json -InputObject $text
    if ($json -isnot [PSCustomObject]) { throw "无法读取 JSON 对象，请检查 $Path" }
    return $json
}

$metadataFile = Get-Item -LiteralPath $MetadataPath
$metadata = Read-UpdateJsonObject $metadataFile.FullName
if ($metadata.applicationId -ne 'com.energy.ledger' -or $metadata.variantName -ne 'release' -or
    $metadata.elements.Count -ne 1) {
    throw '需要精力账本的单个 Release APK。请先执行 ./gradlew assembleRelease。'
}
$release = $metadata.elements[0]
$version = [string] $release.versionName
if ($version -notmatch '^[0-9A-Za-z][0-9A-Za-z._-]{0,63}$' -or [int] $release.versionCode -lt 1 -or
    $release.outputFile -notmatch '^[0-9A-Za-z._-]+\.apk$') {
    throw 'Release 版本或 APK 文件名无效。'
}
$apk = Get-Item -LiteralPath (Join-Path $metadataFile.DirectoryName $release.outputFile)
if ($apk.Length -le 0) { throw 'Release APK 不能为空。' }
$digest = (Get-FileHash -LiteralPath $apk.FullName -Algorithm SHA256).Hash.ToLowerInvariant()
$origin = "https://github.com/Acysim/Energy-Ledger/releases/download/v$version/EnergyLedger-v$version-release.apk"

$target = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputPath)
$log = @()
$pan = [ordered]@{ label = '网盘下载'; url = ''; code = '' }
$force = $false
if ([IO.File]::Exists($target)) {
    $previous = Read-UpdateJsonObject $target
    if ($previous.PSObject.Properties['changelog']) {
        if ($previous.changelog -isnot [array]) { throw 'changelog 应为字符串数组。' }
        foreach ($line in $previous.changelog) {
            if ($line -isnot [string]) { throw 'changelog 每一项都应为字符串。' }
        }
        $log = $previous.changelog
    }
    if ($previous.PSObject.Properties['panDownload']) {
        $pan = $previous.panDownload
        if ($null -ne $pan) {
            if ($pan -isnot [PSCustomObject]) { throw 'panDownload 应为对象或 null。' }
            foreach ($field in 'label', 'url', 'code') {
                if ($pan.PSObject.Properties[$field] -and $pan.$field -isnot [string]) {
                    throw "panDownload.$field 应为字符串。"
                }
            }
        }
    }
    if ($previous.PSObject.Properties['forceUpdate']) {
        if ($previous.forceUpdate -isnot [bool]) { throw 'forceUpdate 应为布尔值。' }
        $force = $previous.forceUpdate
    }
}

$manifest = [ordered]@{
    versionCode = [int] $release.versionCode
    versionName = $version
    publishedAt = (Get-Date).ToString('yyyy-MM-dd', [Globalization.CultureInfo]::InvariantCulture)
    apkSizeBytes = $apk.Length
    sha256 = $digest
    apkUrls = @("https://gh-proxy.com/$origin", $origin)
    forceUpdate = $force
    changelog = $log
    panDownload = $pan
}
$json = ConvertTo-Json -InputObject $manifest -Depth 16
# 同目录原子替换。读取、校验或写入失败时保留原清单。
$directory = [IO.Path]::GetDirectoryName($target)
$null = [IO.Directory]::CreateDirectory($directory)
$temp = Join-Path $directory ([IO.Path]::GetRandomFileName())
try {
    [IO.File]::WriteAllText($temp, $json + [Environment]::NewLine, $utf8)
    if ([IO.File]::Exists($target)) {
        [IO.File]::Replace($temp, $target, [Management.Automation.Language.NullString]::Value)
    } else {
        [IO.File]::Move($temp, $target)
    }
} finally {
    if ([IO.File]::Exists($temp)) { Remove-Item -LiteralPath $temp }
}
Write-Output "已生成 $target"
Write-Output "v$version ($($release.versionCode)) · $($apk.Length) bytes · SHA-256 $digest"
