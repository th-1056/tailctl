param(
    [string]$SdkRoot = "",
    [string]$JavaHome = "",
    [switch]$Install,
    [string]$DeviceSerial = ""
)

$ErrorActionPreference = "Stop"
$ProjectRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $ProjectRoot

# Load optional untracked local overrides (build.local.ps1)
$LocalCfg = Join-Path $ProjectRoot "build.local.ps1"
if (Test-Path $LocalCfg) {
    . $LocalCfg
    if (-not $SdkRoot -and $LocalSdkRoot) { $SdkRoot = $LocalSdkRoot }
    if (-not $JavaHome -and $LocalJavaHome) { $JavaHome = $LocalJavaHome }
    if (-not $DeviceSerial -and $LocalDeviceSerial) { $DeviceSerial = $LocalDeviceSerial }
}

# 1. Resolve JDK / Java runtime
if (-not $JavaHome) { $JavaHome = $env:JAVA_HOME }
if ($JavaHome -and (Test-Path (Join-Path $JavaHome "bin\java.exe"))) {
    $JavaExe = Join-Path $JavaHome "bin\java.exe"
    $KeytoolExe = Join-Path $JavaHome "bin\keytool.exe"
    $JavacExe = Join-Path $JavaHome "bin\javac.exe"
} else {
    $JavaExe = (Get-Command java -ErrorAction Stop).Source
    $KeytoolExe = (Get-Command keytool -ErrorAction Stop).Source
    $JavacCmd = Get-Command javac -ErrorAction SilentlyContinue
    $JavacExe = if ($JavacCmd) { $JavacCmd.Source } else { "" }
}

# 2. Resolve Android SDK root
if (-not $SdkRoot) {
    foreach ($cand in @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT, "$env:LOCALAPPDATA\Android\Sdk")) {
        if ($cand -and (Test-Path $cand)) { $SdkRoot = $cand; break }
    }
}
if (-not $SdkRoot -or -not (Test-Path $SdkRoot)) {
    throw "Android SDK not found. Set ANDROID_HOME or pass -SdkRoot <path>."
}

$Aapt2 = (Get-ChildItem "$SdkRoot\build-tools" -Recurse -Filter "aapt2.exe" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1).FullName
$ZipAlign = (Get-ChildItem "$SdkRoot\build-tools" -Recurse -Filter "zipalign.exe" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1).FullName
$D8Jar = (Get-ChildItem "$SdkRoot\build-tools" -Recurse -Filter "d8.jar" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1).FullName
$ApkSignerJar = (Get-ChildItem "$SdkRoot\build-tools" -Recurse -Filter "apksigner.jar" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1).FullName
$AndroidJar = (Get-ChildItem $SdkRoot -Recurse -Filter "android.jar" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1).FullName
$EcjJar = Join-Path $SdkRoot "ecj.jar"

foreach ($tool in @($Aapt2, $ZipAlign, $D8Jar, $ApkSignerJar, $AndroidJar)) {
    if (-not $tool -or -not (Test-Path $tool)) {
        throw "Missing Android SDK build component under $SdkRoot"
    }
}

# 3. Clean build dir
$BuildDir = Join-Path $ProjectRoot "build\apk"
$DistDir = Join-Path $ProjectRoot "dist"
if (Test-Path $BuildDir) { Remove-Item $BuildDir -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$BuildDir\gen", "$BuildDir\classes", "$BuildDir\dex", $DistDir | Out-Null

Write-Host "[1/6] aapt2 compile resources..."
& $Aapt2 compile --dir "app\src\main\res" -o "$BuildDir\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "[2/6] aapt2 link resources & generate R.java..."
& $Aapt2 link `
    -I $AndroidJar `
    --manifest "app\src\main\AndroidManifest.xml" `
    --java "$BuildDir\gen" `
    --min-sdk-version 26 `
    --target-sdk-version 34 `
    -o "$BuildDir\unsigned.apk" `
    "$BuildDir\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[3/6] Compile Java sources..."
$JavaSources = @()
$JavaSources += (Get-ChildItem "app\src\main\java" -Recurse -Filter "*.java").FullName
$JavaSources += (Get-ChildItem "$BuildDir\gen" -Recurse -Filter "*.java").FullName

if ($JavacExe -and (Test-Path $JavacExe)) {
    & $JavacExe --release 8 -encoding UTF-8 -classpath $AndroidJar -d "$BuildDir\classes" $JavaSources
} elseif (Test-Path $EcjJar) {
    & $JavaExe -jar $EcjJar -8 -proc:none -encoding UTF-8 -bootclasspath $AndroidJar -d "$BuildDir\classes" $JavaSources
} else {
    throw "Neither javac nor ecj.jar was found."
}
if ($LASTEXITCODE -ne 0) { throw "Java compile failed" }

Write-Host "[4/6] D8 convert bytecode to DEX..."
$ClassFiles = (Get-ChildItem "$BuildDir\classes" -Recurse -Filter "*.class").FullName
& $JavaExe -cp $D8Jar com.android.tools.r8.D8 `
    --lib $AndroidJar `
    --min-api 26 `
    --release `
    --output "$BuildDir\dex" `
    $ClassFiles
if ($LASTEXITCODE -ne 0) { throw "D8 failed" }

Write-Host "[5/6] Pack classes.dex & zipalign..."
python -c "
import zipfile
with zipfile.ZipFile(r'$BuildDir\unsigned.apk', 'a', compression=zipfile.ZIP_DEFLATED) as z:
    z.write(r'$BuildDir\dex\classes.dex', 'classes.dex')
"
& $ZipAlign -f -p 4 "$BuildDir\unsigned.apk" "$BuildDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "[6/6] Sign APK (V1/V2/V3)..."
$Keystore = Join-Path $DistDir "signing.keystore"
if (-not (Test-Path $Keystore)) {
    & $KeytoolExe -genkeypair `
        -v `
        -keystore $Keystore `
        -alias tailctl `
        -keyalg RSA `
        -keysize 2048 `
        -validity 10000 `
        -storepass android `
        -keypass android `
        -dname "CN=TailCtl, OU=OpenSource, O=TailCtl, L=Unknown, ST=Unknown, C=US" 2>$null
}

$OutApk = Join-Path $DistDir "TailCtl.apk"
& $JavaExe -jar $ApkSignerJar sign `
    --ks $Keystore `
    --ks-key-alias tailctl `
    --ks-pass pass:android `
    --key-pass pass:android `
    --out $OutApk `
    "$BuildDir\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

$ApkInfo = Get-Item $OutApk
Write-Host "Build succeeded: $($ApkInfo.FullName) ($([math]::Round($ApkInfo.Length / 1024, 1)) KB)"

if ($Install) {
    $adbArgs = @()
    if ($DeviceSerial) { $adbArgs += @("-s", $DeviceSerial) }
    $adbArgs += @("install", "-r", $OutApk)
    Write-Host "Installing APK via adb..."
    & adb @adbArgs
    if ($LASTEXITCODE -ne 0) { throw "adb install failed" }
    Write-Host "Installed successfully!"
}
