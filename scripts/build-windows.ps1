$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)

Write-Host "==> 1/3 Building suqi8/coui wasmJs frontend..."
Push-Location (Join-Path $Root "ui-coui")
.\gradlew.bat wasmJsBrowserDistribution --no-daemon
$DistDir = Join-Path $Root "ui-coui\dist"
if (Test-Path $DistDir) { Remove-Item -Recurse -Force $DistDir }
Copy-Item -Recurse -Force "build\dist\wasmJs\productionExecutable" $DistDir
Pop-Location

Write-Host "==> 2/3 Running pure Rust pixcake-core tests..."
Push-Location $Root
cargo test -p pixcake-core

Write-Host "==> 3/3 Building Tauri v2 Windows NSIS installer & portable bundle..."
Push-Location (Join-Path $Root "src-tauri")
cargo tauri build --bundles nsis
Pop-Location

$PortableDir = Join-Path $Root "dist-windows-portable"
New-Item -ItemType Directory -Force -Path (Join-Path $PortableDir "portable") | Out-Null
$Exe = Join-Path $Root "target\release\pixcake-sync-app.exe"
if (Test-Path $Exe) {
    Copy-Item -Force $Exe (Join-Path $PortableDir "PixCakeSync.exe")
    Write-Host "Portable Windows build ready at: $PortableDir"
}
$NsisDir = Join-Path $Root "target\release\bundle\nsis"
if (Test-Path $NsisDir) {
    Write-Host "NSIS installer ready under: $NsisDir"
}
Pop-Location
