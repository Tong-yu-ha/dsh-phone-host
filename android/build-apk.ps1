# Build DSH-Phone APK without Gradle.
# Requires: JDK 17 (JAVA_HOME) and Android SDK (ANDROID_HOME or ANDROID_SDK_ROOT,
# build-tools 34.0.0 + platform android-34).
# NOTE: aapt2/zipalign are native tools and choke on non-ASCII paths, so all work
# happens in an ASCII staging dir and the final APK is copied back.
$ErrorActionPreference = 'Stop'

$root    = Split-Path -Parent $MyInvocation.MyCommand.Path
$jdk     = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { 'C:\Program Files\Java\jdk-17' }
$sdk     = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
$bt      = Join-Path $sdk 'build-tools\34.0.0'
$android = Join-Path $sdk 'platforms\android-34\android.jar'
$stage   = Join-Path $env:SystemDrive 'dsh-phone-build'
$build   = Join-Path $stage 'build'
$dist    = Join-Path (Split-Path -Parent $root) 'dist'
$ksDir   = Join-Path $env:USERPROFILE '.dsh-phone-keys'
$ks      = Join-Path $ksDir 'debug.keystore'

$env:JAVA_HOME = $jdk
$env:PATH = (Join-Path $jdk 'bin') + ';' + $env:PATH

foreach ($p in @($jdk, $sdk, $bt, $android)) { if (-not (Test-Path $p)) { throw "missing: $p" } }
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Force -Path $build, $dist, $ksDir | Out-Null

Write-Host '[0/8] stage sources'
Copy-Item (Join-Path $root 'AndroidManifest.xml') $stage
Copy-Item (Join-Path $root 'res') $stage -Recurse
Copy-Item (Join-Path $root 'src') $stage -Recurse
if (Test-Path (Join-Path $root 'assets')) { Copy-Item (Join-Path $root 'assets') $stage -Recurse }

Write-Host '[1/8] aapt2 compile'
$resOut = Join-Path $build 'res'
New-Item -ItemType Directory -Force -Path $resOut | Out-Null
& (Join-Path $bt 'aapt2.exe') compile --dir (Join-Path $stage 'res') -o $resOut
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Write-Host '[2/8] aapt2 link'
$base = Join-Path $build 'base.apk'
$gen  = Join-Path $build 'gen'
$flat = (Get-ChildItem $resOut -Recurse -Filter *.flat | ForEach-Object { $_.FullName })
$assetsArg = @()
if (Test-Path (Join-Path $stage 'assets')) { $assetsArg = @('-A', (Join-Path $stage 'assets')) }
& (Join-Path $bt 'aapt2.exe') link -o $base -I $android --manifest (Join-Path $stage 'AndroidManifest.xml') --java $gen --min-sdk-version 24 --target-sdk-version 34 --version-code 20 --version-name 2.10 @assetsArg $flat
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '[3/8] javac'
$classes = Join-Path $build 'classes'
New-Item -ItemType Directory -Force -Path $classes | Out-Null
$srcs = @(Get-ChildItem (Join-Path $stage 'src') -Recurse -Filter *.java | ForEach-Object { $_.FullName })
$srcs += @(Get-ChildItem $gen -Recurse -Filter *.java | ForEach-Object { $_.FullName })
& (Join-Path $jdk 'bin\javac.exe') -encoding UTF-8 -source 8 -target 8 -nowarn -classpath $android -d $classes $srcs
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

Write-Host '[4/8] d8'
$jar = Join-Path $build 'classes.jar'
& (Join-Path $jdk 'bin\jar.exe') cf $jar -C $classes .
$dexDir = Join-Path $build 'dex'
New-Item -ItemType Directory -Force -Path $dexDir | Out-Null
& (Join-Path $bt 'd8.bat') --release --lib $android --min-api 24 --output $dexDir $jar
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Write-Host '[5/8] pack apk'
$unsigned = Join-Path $build 'unsigned.apk'
$py = (Get-Command python -ErrorAction SilentlyContinue).Source
if (-not $py) { throw 'python not found in PATH' }
& $py (Join-Path $root 'pack_apk.py') $base (Join-Path $dexDir 'classes.dex') $unsigned
if ($LASTEXITCODE -ne 0) { throw 'pack failed' }

Write-Host '[6/8] zipalign'
$aligned = Join-Path $build 'aligned.apk'
& (Join-Path $bt 'zipalign.exe') -f -p 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

Write-Host '[7/8] sign'
if (-not (Test-Path $ks)) {
    & (Join-Path $jdk 'bin\keytool.exe') -genkeypair -keystore $ks -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=Android Debug,O=Android,C=US'
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}
$signed = Join-Path $build 'DSH-Phone.apk'
& (Join-Path $bt 'apksigner.bat') sign --ks $ks --ks-pass pass:android --key-pass pass:android --out $signed $aligned
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

Write-Host '[8/8] copy + verify'
$out = Join-Path $dist 'DSH-Phone.apk'
Copy-Item $signed $out -Force
Write-Host ''
Write-Host "OK -> $out"
& (Join-Path $bt 'apksigner.bat') verify --print-certs $out | Select-Object -First 4
& (Join-Path $bt 'aapt2.exe') dump badging $out | Select-Object -First 4
