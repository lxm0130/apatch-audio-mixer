param(
    [string]$JdkDir = $env:JAVA_HOME,
    [string]$SdkDir = "$env:LOCALAPPDATA\Android\Sdk",
    [string]$ApiLevel = "36",
    [string]$BuildTools = ""
)

$ErrorActionPreference = "Stop"
if (-not $JdkDir) { throw "Set JAVA_HOME or pass -JdkDir (JDK 21)." }
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$finalOut = Join-Path $root "build"
New-Item -ItemType Directory -Force -Path $finalOut | Out-Null

# Stage in ASCII temp dir because aapt2/d8 on Windows fail on non-ASCII paths.
$work = Join-Path $env:TEMP ("lsposed_mixer_" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $work | Out-Null
try {
New-Item -ItemType Directory -Force -Path "$work\src_root", "$work\gen", "$work\stub_classes", "$work\classes", "$work\dex" | Out-Null

Copy-Item -Recurse -Force "$root\res" "$work\src_root\res"
Copy-Item -Recurse -Force "$root\assets" "$work\src_root\assets"
Copy-Item -Recurse -Force "$root\stubs" "$work\src_root\stubs"
Copy-Item -Recurse -Force "$root\src" "$work\src_root\src"
Copy-Item -Force "$root\AndroidManifest.xml" "$work\src_root\AndroidManifest.xml"

$env:JAVA_HOME = $JdkDir
$javac = Join-Path $JdkDir "bin\javac.exe"
$jar = Join-Path $JdkDir "bin\jar.exe"
$keytool = Join-Path $JdkDir "bin\keytool.exe"

if (-not $BuildTools) {
    $btDir = Get-ChildItem (Join-Path $SdkDir "build-tools") -Directory | Sort-Object Name -Descending | Select-Object -First 1
    if (-not $btDir) { throw "No build-tools found under $SdkDir\build-tools" }
    $BuildTools = $btDir.Name
}
$bt = Join-Path $SdkDir "build-tools\$BuildTools"
$aapt2 = Join-Path $bt "aapt2.exe"
$d8 = Join-Path $bt "d8.bat"
$zipalign = Join-Path $bt "zipalign.exe"
$apksigner = Join-Path $bt "apksigner.bat"
$androidJar = Join-Path $SdkDir "platforms\android-$ApiLevel\android.jar"

if (-not (Test-Path $androidJar)) { throw "Missing $androidJar" }

Write-Host "[1/6] Compiling resources with aapt2..."
& $aapt2 compile --dir "$work\src_root\res" -o "$work\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

& $aapt2 link `
    -I $androidJar `
    --manifest "$work\src_root\AndroidManifest.xml" `
    -A "$work\src_root\assets" `
    --java "$work\gen" `
    -o "$work\unsigned.apk" `
    "$work\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "[2/6] Compiling Xposed compile-only stubs..."
$stubFiles = Get-ChildItem "$work\src_root\stubs" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
& $javac -source 11 -target 11 -encoding UTF-8 -cp $androidJar -d "$work\stub_classes" $stubFiles
if ($LASTEXITCODE -ne 0) { throw "stub javac failed" }
& $jar cf "$work\xposed-stubs.jar" -C "$work\stub_classes" .
if ($LASTEXITCODE -ne 0) { throw "stub jar failed" }

Write-Host "[3/6] Compiling module sources..."
$srcFiles = @()
$srcFiles += Get-ChildItem "$work\src_root\src" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
$srcFiles += Get-ChildItem "$work\gen" -Recurse -Filter "*.java" | ForEach-Object { $_.FullName }
& $javac -source 11 -target 11 -encoding UTF-8 -cp "$androidJar;$work\xposed-stubs.jar" -d "$work\classes" $srcFiles
if ($LASTEXITCODE -ne 0) { throw "src javac failed" }

Write-Host "[4/6] Dexing with d8..."
$classFiles = Get-ChildItem "$work\classes" -Recurse -Filter "*.class" | ForEach-Object { $_.FullName }
& $d8 --min-api 31 --lib $androidJar --classpath "$work\xposed-stubs.jar" --output "$work\dex" $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "[5/6] Packaging classes.dex into APK..."
Push-Location "$work\dex"
try {
    & $jar uf "$work\unsigned.apk" classes.dex
    if ($LASTEXITCODE -ne 0) { throw "jar uf failed" }
} finally {
    Pop-Location
}

Write-Host "[6/6] Aligning and signing APK..."
& $zipalign -f 4 "$work\unsigned.apk" "$work\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

$ks = Join-Path $root "debug.keystore"
$workKs = Join-Path $work "debug.keystore"
if (Test-Path $ks) {
    Copy-Item -Force $ks $workKs
} else {
    & $keytool -genkeypair -keystore $workKs -storepass android -alias debug -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Local,O=VolumeMixer,C=CN" | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
    Copy-Item -Force $workKs $ks
}

$workApk = Join-Path $work "volume-mixer-lsposed.apk"
& $apksigner sign --ks $workKs --ks-pass pass:android --key-pass pass:android --out $workApk "$work\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

$finalApk = Join-Path $finalOut "volume-mixer-lsposed.apk"
Copy-Item -Force $workApk $finalApk
Write-Host "DONE: $finalApk"
Get-Item $finalApk | Select-Object FullName, Length
} finally {
    Remove-Item -Recurse -Force -LiteralPath $work
}
