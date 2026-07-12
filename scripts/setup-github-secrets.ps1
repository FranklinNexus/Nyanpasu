# 一次性配置 GitHub Actions 签名 Secrets（需先 gh auth login）
param(
    [string]$Repo = "FranklinNexus/Nyanpasu"
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

$gh = if (Get-Command gh -ErrorAction SilentlyContinue) {
    "gh"
} elseif (Test-Path "${env:ProgramFiles}\GitHub CLI\gh.exe") {
    "${env:ProgramFiles}\GitHub CLI\gh.exe"
} else {
    Write-Error "请先安装 GitHub CLI: winget install GitHub.cli"
}

& $gh auth status 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) {
    Write-Host "请先登录: gh auth login" -ForegroundColor Yellow
    exit 1
}

$propsFile = Join-Path $Root "keystore.properties"
if (-not (Test-Path $propsFile)) {
    Write-Error "找不到 $propsFile（请从 keystore.properties.example 复制并填写）"
}

$props = @{}
Get-Content $propsFile | ForEach-Object {
    if ($_ -match '^([^=]+)=(.*)$') { $props[$Matches[1].Trim()] = $Matches[2].Trim() }
}

foreach ($name in @("storeFile", "storePassword", "keyAlias", "keyPassword")) {
    if ([string]::IsNullOrWhiteSpace($props[$name]) -or $props[$name] -like "your_*") {
        Write-Error "keystore.properties 中的 $name 尚未配置"
    }
}

$storeFile = $props["storeFile"]
if ([string]::IsNullOrWhiteSpace($storeFile)) {
    Write-Error "keystore.properties 缺少 storeFile"
}

$jks = if ([System.IO.Path]::IsPathRooted($storeFile)) {
    $storeFile
} else {
    Join-Path $Root $storeFile
}

if (-not (Test-Path $jks)) {
    Write-Error "找不到签名文件: $jks"
}

Write-Host ">> 使用 keystore: $jks" -ForegroundColor Cyan

$keytool = Get-Command keytool -ErrorAction SilentlyContinue
if (-not $keytool) {
    Write-Error "找不到 keytool，请先安装或启用 JDK 17"
}
& $keytool.Source -list -keystore $jks -storepass $props["storePassword"] -alias $props["keyAlias"] | Out-Null
if ($LASTEXITCODE -ne 0) {
    Write-Error "keystore 密码或 alias 校验失败"
}

if ($Repo -eq "FranklinNexus/Nyanpasu") {
    $expectedCertSha256 = "A470AE44AA9ECCE62B533C38C0CD3D372190610C9F30C2288A6F8293A843C262"
    $certFile = Join-Path ([IO.Path]::GetTempPath()) ("nyanpasu-cert-" + [guid]::NewGuid().ToString("N") + ".der")
    try {
        & $keytool.Source -exportcert -keystore $jks -storepass $props["storePassword"] -alias $props["keyAlias"] -file $certFile | Out-Null
        if ($LASTEXITCODE -ne 0) { Write-Error "无法导出签名证书" }
        $actualCertSha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $certFile).Hash
        if ($actualCertSha256 -ne $expectedCertSha256) {
            Write-Error "签名证书与现有发布包不一致，拒绝覆盖 GitHub Secrets。actual=$actualCertSha256"
        }
    } finally {
        Remove-Item -LiteralPath $certFile -Force -ErrorAction SilentlyContinue
    }
}

$b64 = [Convert]::ToBase64String([IO.File]::ReadAllBytes($jks))
& $gh secret set KEYSTORE_BASE64 --repo $Repo -b $b64
if ($LASTEXITCODE -ne 0) { Write-Error "上传 KEYSTORE_BASE64 失败" }

& $gh secret set KEYSTORE_PASSWORD --repo $Repo --body $props["storePassword"]
if ($LASTEXITCODE -ne 0) { Write-Error "上传 KEYSTORE_PASSWORD 失败" }
& $gh secret set KEY_ALIAS --repo $Repo --body $props["keyAlias"]
if ($LASTEXITCODE -ne 0) { Write-Error "上传 KEY_ALIAS 失败" }
& $gh secret set KEY_PASSWORD --repo $Repo --body $props["keyPassword"]
if ($LASTEXITCODE -ne 0) { Write-Error "上传 KEY_PASSWORD 失败" }

Write-Host "OK: GitHub Secrets 已配置。" -ForegroundColor Green
Write-Host "失败的既有工作流请用: gh run rerun <run-id> --failed"
Write-Host "新版本请先更新 versionName/versionCode 与 CHANGELOG，再创建新的 annotated tag。"
Write-Host "不要移动或 force-push 已公开的版本标签。" -ForegroundColor Yellow
