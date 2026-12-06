# Build DSH-Phone APK without Gradle.
# Requires: D:\DSH\jdk17 (JDK 17), D:\DSH\android-sdk (build-tools 34.0.0 + platform android-34)
# NOTE: aapt2/zipalign are native tools and choke on non-ASCII paths, so all work
# happens in an ASCII staging dir and the final APK is copied back.
#
# Connection defaults are NOT stored in git. Put them in local.properties at the
# repo root (gitignored):
#   DSH_DEFAULT_HOST=my-bridge-host
#   DSH_DEFAULT_IP=100.64.0.1
#   DSH_DEFAULT_LAN=192.168.1.2
# Without that file, or with -Public, the build uses neutral example values and
# the app asks for the bridge address on first launch.
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File android\build-apk.ps1
#   powershell -ExecutionPolicy Bypass -File android\build-apk.ps1 -Public

param([switch]$Public)

$ErrorActionPreference = 'Stop'

$root    = Split-Path -Parent $MyInvocation.MyCommand.Path
$jdk     = 'D:\DSH\jdk17'
$sdk     = 'D:\DSH\android-sdk'
$bt      = Join-Path $sdk 'build-tools\34.0.0'
$android = Join-Path $sdk 'platforms\android-34\android.jar'
$stage   = 'D:\DSH\tmp\dsh-phone-build'
$build   = Join-Path $stage 'build'
$dist    = Join-Path (Split-Path -Parent $root) 'dist'
$ksDir   = 'D:\DSH\dsh-phone-keys'
$ks      = Join-Path $ksDir 'debug.keystore'
$versionCode = 36
$versionName = '3.1.2'

$env:JAVA_HOME = $jdk
$env:PATH = (Join-Path $jdk 'bin') + ';' + $env:PATH

foreach ($p in @($jdk, $sdk, $bt, $android)) { if (-not (Test-Path $p)) { throw "missing: $p" } }
if (Test-Path $stage) { Remove-Item $stage -Recurse -Force }
New-Item -ItemType Directory -Force -Path $build, $dist, $ksDir | Out-Null

Write-Host '[0/8] stage sources'
Copy-Item (Join-Path $root 'AndroidManifest.xml') $stage
Copy-Item (Join-Path $root 'res') $stage -Recurse
Copy-Item (Join-Path $root 'src') $stage -Recurse

# Inject connection defaults into the staged MainActivity only. The repository
# keeps @DSH_DEFAULT_*@ placeholders so no private addresses are committed.
$defaults = [ordered]@{
  DSH_DEFAULT_HOST = 'dsh-phone.local'
  DSH_DEFAULT_IP   = '100.64.0.1'
  DSH_DEFAULT_LAN  = '192.168.1.2'
}
$localProps = Join-Path (Split-Path -Parent $root) 'local.properties'
if ($Public) {
  Write-Host '    build profile: public (neutral defaults)'
} elseif (Test-Path $localProps) {
  Write-Host '    build profile: local (local.properties injected)'
  Get-Content $localProps | ForEach-Object {
    if ($_ -match '^\s*([A-Z0-9_]+)\s*=\s*(.*?)\s*$') { $defaults[$matches[1]] = $matches[2] }
  }
} else {
  Write-Host '    build profile: no local.properties (neutral defaults)'
}
$stagedMain = Join-Path $stage 'src\com\littledsh\phone\MainActivity.java'
$text = [System.IO.File]::ReadAllText($stagedMain)
foreach ($k in @($defaults.Keys)) { $text = $text.Replace("@$k@", $defaults[$k]) }
if ($text -match '@DSH_DEFAULT_[A-Z]+@') { throw 'unreplaced @DSH_DEFAULT_*@ placeholder' }
[System.IO.File]::WriteAllText($stagedMain, $text, (New-Object System.Text.UTF8Encoding($false)))

Write-Host '[1/8] aapt2 compile'
$resOut = Join-Path $build 'res'
New-Item -ItemType Directory -Force -Path $resOut | Out-Null
& (Join-Path $bt 'aapt2.exe') compile --dir (Join-Path $stage 'res') -o $resOut
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }

Write-Host '[2/8] aapt2 link'
$base = Join-Path $build 'base.apk'
$gen  = Join-Path $build 'gen'
$flat = (Get-ChildItem $resOut -Recurse -Filter *.flat | ForEach-Object { $_.FullName })
& (Join-Path $bt 'aapt2.exe') link -o $base -I $android --manifest (Join-Path $stage 'AndroidManifest.xml') --java $gen --min-sdk-version 24 --target-sdk-version 34 --version-code $versionCode --version-name $versionName $flat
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
$py = @(
  (Join-Path $env:USERPROFILE '.dsh\dsh-runtimes\dsh-primary-runtime\dependencies\python\python.exe'),
  (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python312\python.exe'),
  (Join-Path $env:LOCALAPPDATA 'Programs\Python\Python311\python.exe')
) | Where-Object { Test-Path $_ } | Select-Object -First 1
if (-not $py) {
  $cmd = Get-Command python -ErrorAction SilentlyContinue
  if ($cmd) { $py = $cmd.Source }
}
if (-not $py) { throw 'python.exe not found (needed by pack_apk.py)' }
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
$outName = 'DSH-Phone.apk'
if ($Public) { $outName = 'DSH-Phone-public.apk' }
$out = Join-Path $dist $outName
Copy-Item $signed $out -Force
Write-Host ''
Write-Host "OK -> $out"
& (Join-Path $bt 'apksigner.bat') verify --print-certs $out | Select-Object -First 4
& (Join-Path $bt 'aapt2.exe') dump badging $out | Select-Object -First 4