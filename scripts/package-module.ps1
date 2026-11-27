param(
    [ValidateSet("arm64", "amd64")]
    [string]$Arch = "arm64",
    [string]$TailscaleVersion = "",
    [string]$BinaryDir = ""
)

$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)
Set-Location $ProjectRoot

$MagiskArch = if ($Arch -eq "amd64") { "x64" } else { "arm64" }
$StageDir = Join-Path $ProjectRoot "build\module-stage-$Arch"
$DistDir = Join-Path $ProjectRoot "dist"
if (Test-Path $StageDir) { Remove-Item $StageDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$StageDir\bin", $DistDir | Out-Null

# 1. Obtain official Linux tailscale & tailscaled static binaries
if ($BinaryDir -and (Test-Path (Join-Path $BinaryDir "tailscaled"))) {
    $SrcBinDir = $BinaryDir
    if (-not $TailscaleVersion) { $TailscaleVersion = "custom" }
} else {
    if (-not $TailscaleVersion) {
        Write-Host "[1/3] Querying latest stable Tailscale $Arch version..."
        $html = (Invoke-WebRequest -Uri "https://pkgs.tailscale.com/stable/" -UseBasicParsing).Content
        $m = [regex]::Match($html, "tailscale_([0-9.]+)_$Arch\.tgz")
        if (-not $m.Success) { throw "Failed to resolve latest tailscale $Arch tarball" }
        $TailscaleVersion = $m.Groups[1].Value
    }
    $tgz = "tailscale_${TailscaleVersion}_${Arch}.tgz"
    $dlDir = Join-Path $ProjectRoot "build\dl"
    New-Item -ItemType Directory -Force -Path $dlDir | Out-Null
    $tgzPath = Join-Path $dlDir $tgz
    if (-not (Test-Path $tgzPath)) {
        Write-Host "[1/3] Downloading https://pkgs.tailscale.com/stable/$tgz ..."
        Invoke-WebRequest -Uri "https://pkgs.tailscale.com/stable/$tgz" -OutFile $tgzPath -UseBasicParsing
    }
    tar -xzf $tgzPath -C $dlDir
    $SrcBinDir = Join-Path $dlDir "tailscale_${TailscaleVersion}_${Arch}"
}

Write-Host "[2/3] Assembling Magisk/KernelSU module ($Arch)..."
Copy-Item -Path "module\*" -Destination $StageDir -Recurse -Force
Copy-Item -Path (Join-Path $SrcBinDir "tailscaled") -Destination "$StageDir\bin\tailscaled" -Force
Copy-Item -Path (Join-Path $SrcBinDir "tailscale") -Destination "$StageDir\bin\tailscale" -Force
[System.IO.File]::WriteAllText((Join-Path $StageDir "arch.txt"), "$MagiskArch`n", [System.Text.UTF8Encoding]::new($false))

# Update module.prop version and ensure LF line endings for all shell scripts
$propPath = Join-Path $StageDir "module.prop"
$prop = (Get-Content -Raw $propPath) -replace 'version=.*', "version=v$TailscaleVersion"
[System.IO.File]::WriteAllText($propPath, ($prop -replace "`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))

Get-ChildItem $StageDir -Recurse -File | Where-Object {
    $_.Extension -in @('.sh', '.prop', '.txt') -or $_.Name -in @('update-binary', 'updater-script')
} | ForEach-Object {
    $txt = [System.IO.File]::ReadAllText($_.FullName)
    [System.IO.File]::WriteAllText($_.FullName, ($txt -replace "`r`n", "`n"), [System.Text.UTF8Encoding]::new($false))
}

$OutZip = Join-Path $DistDir "tailscale-daemon-v${TailscaleVersion}-${Arch}.zip"
if (Test-Path $OutZip) { Remove-Item $OutZip -Force }

Write-Host "[3/3] Creating flashable zip: $OutZip ..."
python -c "
import os, zipfile
stage = r'$StageDir'
out_zip = r'$OutZip'
with zipfile.ZipFile(out_zip, 'w', compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
    for root, dirs, files in os.walk(stage):
        for fn in sorted(files):
            full = os.path.join(root, fn)
            rel = os.path.relpath(full, stage).replace(os.sep, '/')
            zi = zipfile.ZipInfo(rel)
            zi.compress_type = zipfile.ZIP_DEFLATED
            if rel.startswith('bin/') or rel.endswith('.sh') or rel.endswith('update-binary'):
                zi.external_attr = 0o100755 << 16
            else:
                zi.external_attr = 0o100644 << 16
            with open(full, 'rb') as f:
                zf.writestr(zi, f.read())
"

$info = Get-Item $OutZip
Write-Host "Module built: $($info.FullName) ($([math]::Round($info.Length / 1MB, 2)) MB)"
