#requires -Version 5.1
# 使用隔离的临时目录，不读写项目的正式清单或 APK。
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$utf8 = [Text.UTF8Encoding]::new($false, $true)
$generator = Join-Path $PSScriptRoot 'generate-update-manifest.ps1'
$dir = Join-Path ([IO.Path]::GetTempPath()) ('energy-ledger-' + [guid]::NewGuid().ToString('N'))
$null = [IO.Directory]::CreateDirectory($dir)
$metadata = Join-Path $dir 'output-metadata.json'
$apk = Join-Path $dir 'app-release.apk'
$file = Join-Path $dir 'update-manifest.json'

function New-TestManifest {
    & $generator -MetadataPath $metadata -OutputPath $file | Out-Null
    $bytes = [IO.File]::ReadAllBytes($file)
    if ($bytes[0] -ne 123) { throw '应以 { 开头，不能包含 UTF-8 BOM。' }
    return ConvertFrom-Json -InputObject $utf8.GetString($bytes)
}

try {
    $sample = '{"applicationId":"com.energy.ledger","variantName":"release","elements":[{"versionCode":10,"versionName":"2.8","outputFile":"app-release.apk"}]}'
    [IO.File]::WriteAllText($metadata, $sample, $utf8)
    [IO.File]::WriteAllText($apk, 'abc', $utf8)
    $first = New-TestManifest
    $origin = 'https://github.com/Acysim/Energy-Ledger/releases/download/v2.8/EnergyLedger-v2.8-release.apk'
    if ($first.apkUrls.Count -ne 2 -or $first.apkUrls[0] -ne "https://gh-proxy.com/$origin" -or
        $first.apkUrls[1] -ne $origin -or $first.apkSizeBytes -ne 3 -or
        $first.sha256 -ne 'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad' -or
        $first.panDownload.label -cne '网盘下载' -or $first.panDownload.url -ne '' -or
        $first.panDownload.code -ne '' -or $first.forceUpdate -or $first.changelog.Count -ne 0) {
        throw '初始清单错误。'
    }
    $custom = '{"forceUpdate":true,"changelog":["一条更新"],"panDownload":{"label":"自选网盘","url":"https://example.org/s/abc#share","code":"0012"}}'
    [IO.File]::WriteAllText($file, $custom, $utf8)
    [IO.File]::WriteAllText($metadata, $sample.Replace('10','11').Replace('2.8','2.9'), $utf8)
    [IO.File]::WriteAllText($apk, 'abcd', $utf8)
    $second = New-TestManifest
    if ($second.versionCode -ne 11 -or $second.versionName -ne '2.9' -or $second.apkSizeBytes -ne 4 -or
        $second.sha256 -ne (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash -or
        $second.apkUrls[1] -ne $origin.Replace('2.8','2.9') -or -not $second.forceUpdate -or
        $second.changelog -isnot [array] -or $second.changelog[0] -cne '一条更新' -or
        $second.panDownload.label -cne '自选网盘' -or $second.panDownload.code -cne '0012' -or
        $second.panDownload.url -cne 'https://example.org/s/abc#share') {
        throw '刷新清单未保留用户设置，或未更新包元数据。'
    }
    [IO.File]::WriteAllText($file, '{}', $utf8)
    if ((New-TestManifest).panDownload.url -ne '') { throw '未为旧清单填入网盘占位。' }
    [IO.File]::WriteAllText($file, '{"panDownload":null}', $utf8)
    if ($null -ne (New-TestManifest).panDownload) { throw '未保留 null 网盘配置。' }
    foreach ($broken in '{"panDownload":', '{"changelog":"bad"}', '{"panDownload":123}', '[]') {
        [IO.File]::WriteAllText($file, $broken, $utf8)
        $rejected = $false
        try { $null = New-TestManifest } catch { $rejected = $true }
        if (-not $rejected -or [IO.File]::ReadAllText($file, $utf8) -cne $broken) {
            throw '清单错误时应中止并保留原文件。'
        }
    }
    Write-Output "PowerShell $($PSVersionTable.PSVersion) 清单生成测试通过。"
} finally {
    foreach ($path in $metadata, $apk, $file) {
        if ([IO.File]::Exists($path)) { Remove-Item -LiteralPath $path }
    }
    Remove-Item -LiteralPath $dir
}
