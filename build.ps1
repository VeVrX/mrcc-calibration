$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
Set-Location $Root

$JbrHome = "C:\Program Files\Android\Android Studio\jbr"
$JbrBin  = Join-Path $JbrHome "bin"
$SdkRoot = "$env:LOCALAPPDATA\Android\Sdk"
$BuildTools = Join-Path $SdkRoot "build-tools\36.0.0"

# Prefer android-35 if available, otherwise fall back to android-37.0
$AndroidJar = $null
$Candidates = @(
    (Join-Path $SdkRoot "platforms\android-35\android.jar"),
    (Join-Path $SdkRoot "platforms\android-36\android.jar"),
    (Join-Path $SdkRoot "platforms\android-37.0\android.jar")
)
foreach ($c in $Candidates) {
    if (Test-Path $c) {
        $AndroidJar = $c
        break
    }
}
if (-not $AndroidJar) {
    throw "Could not locate android.jar under $SdkRoot\platforms"
}

$env:JAVA_HOME = $JbrHome
$env:PATH = "$JbrBin;$env:PATH"

Write-Host "Using JAVA_HOME  : $JbrHome"
Write-Host "Using BuildTools : $BuildTools"
Write-Host "Using AndroidJar : $AndroidJar"

$BuildDir   = Join-Path $Root "build"
$ClassesDir = Join-Path $BuildDir "classes"
$DexDir     = Join-Path $BuildDir "dex"
$Keystore   = Join-Path $BuildDir "debug.keystore"
$Unsigned   = Join-Path $BuildDir "unsigned.apk"
$Aligned    = Join-Path $BuildDir "aligned.apk"
$FinalApk   = Join-Path $Root "MazdaMrccDiag.apk"

if (Test-Path $ClassesDir) { Remove-Item -Recurse -Force $ClassesDir }
if (Test-Path $DexDir)     { Remove-Item -Recurse -Force $DexDir }
New-Item -ItemType Directory -Force -Path $ClassesDir | Out-Null
New-Item -ItemType Directory -Force -Path $DexDir | Out-Null

# 1. Compile Java sources
Write-Host "`n[1/6] Compiling Java sources..."
$JavaFiles = Get-ChildItem -Path (Join-Path $Root "src") -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
& (Join-Path $JbrBin "javac.exe") -source 11 -target 11 -encoding UTF-8 -classpath $AndroidJar -d $ClassesDir $JavaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed with exit code $LASTEXITCODE" }

# 2. Dex classes with d8
Write-Host "`n[2/6] Converting bytecode to classes.dex with d8..."
$ClassFiles = Get-ChildItem -Path $ClassesDir -Recurse -Filter "*.class" | ForEach-Object { $_.FullName }
& (Join-Path $BuildTools "d8.bat") --min-api 26 --lib $AndroidJar --output $DexDir $ClassFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed with exit code $LASTEXITCODE" }

# 3. Package AndroidManifest with aapt2 link
Write-Host "`n[3/6] Linking manifest into unsigned APK with aapt2..."
& (Join-Path $BuildTools "aapt2.exe") link `
    -o $Unsigned `
    -I $AndroidJar `
    --manifest (Join-Path $Root "AndroidManifest.xml") `
    --min-sdk-version 26 `
    --target-sdk-version 35 `
    --version-code 3 `
    --version-name "1.2"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed with exit code $LASTEXITCODE" }

# 4. Add classes.dex to APK (using jar uf so it sits cleanly at archive root)
Write-Host "`n[4/6] Adding classes.dex to unsigned APK..."
& (Join-Path $JbrBin "jar.exe") uf $Unsigned -C $DexDir "classes.dex"
if ($LASTEXITCODE -ne 0) { throw "jar uf failed with exit code $LASTEXITCODE" }

# 5. Zipalign
Write-Host "`n[5/6] Aligning APK with zipalign..."
& (Join-Path $BuildTools "zipalign.exe") -f -p 4 $Unsigned $Aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign failed with exit code $LASTEXITCODE" }

# 6. Create debug keystore if missing & sign with apksigner
if (-not (Test-Path $Keystore)) {
    Write-Host "`nGenerating debug keystore..."
    & (Join-Path $JbrBin "keytool.exe") -genkeypair -v `
        -keystore $Keystore `
        -storepass android `
        -alias androiddebugkey `
        -keypass android `
        -keyalg RSA `
        -keysize 2048 `
        -validity 10000 `
        -dname "CN=Android Debug,O=Android,C=US"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed with exit code $LASTEXITCODE" }
}

Write-Host "`n[6/6] Signing APK with apksigner..."
& (Join-Path $BuildTools "apksigner.bat") sign `
    --ks $Keystore `
    --ks-pass pass:android `
    --key-pass pass:android `
    --out $FinalApk `
    $Aligned
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed with exit code $LASTEXITCODE" }

Write-Host "`nSUCCESS! Built signed APK: $FinalApk"
Get-Item $FinalApk | Select-Object Name, Length, LastWriteTime
