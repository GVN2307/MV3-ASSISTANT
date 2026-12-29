$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
$bt = "$sdk\build-tools\35.0.0"
$platformJar = "$sdk\platforms\android-33\android.jar"

$build = "$root\build"
if (Test-Path $build) { Remove-Item $build -Recurse -Force }
New-Item -ItemType Directory -Force -Path "$build\res", "$build\gen", "$build\classes", "$build\dex" | Out-Null

# 1. Compile resources with aapt2
& "$bt\aapt2.exe" compile --dir "$root\res" -o "$build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

# 2. Link resources + manifest -> base APK + R.java
& "$bt\aapt2.exe" link -o "$build\unsigned.apk" -I $platformJar --manifest "$root\AndroidManifest.xml" --java "$build\gen" -R "$build\res.zip" --auto-add-overlay
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

# 3. Compile Java sources
$javaFiles = @(Get-ChildItem "$root\src" -Filter "*.java" -Recurse | Select-Object -ExpandProperty FullName) + @(Get-ChildItem "$build\gen" -Filter "*.java" -Recurse | Select-Object -ExpandProperty FullName)
javac --release 8 -encoding UTF-8 -cp $platformJar -d "$build\classes" $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

# 4. Dex classes
$classFiles = Get-ChildItem "$build\classes" -Filter "*.class" -Recurse | Select-Object -ExpandProperty FullName
java -cp "$bt\lib\d8.jar" com.android.tools.r8.D8 --min-api 27 --lib $platformJar --output "$build\dex" $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

# 5. Add classes.dex + native x86 & armeabi-v7a libs into APK, zipalign, and sign
$ndk = "$env:LOCALAPPDATA\Android\Sdk\ndk\27.1.12297006\toolchains\llvm\prebuilt\windows-x86_64"
$repoRoot = Split-Path -Parent $root
$rustX86 = "$repoRoot\rust-llm\target\i686-linux-android\release\callingagent-llm"
$rustX86_64 = "$repoRoot\rust-llm\target\x86_64-linux-android\release\callingagent-llm"
$rustArm = "$repoRoot\rust-llm\target\armv7-linux-androideabi\release\callingagent-llm"
$rustArm64 = "$repoRoot\rust-llm\target\aarch64-linux-android\release\callingagent-llm"
$libcppX86 = "$ndk\sysroot\usr\lib\i686-linux-android\libc++_shared.so"
$libcppX86_64 = "$ndk\sysroot\usr\lib\x86_64-linux-android\libc++_shared.so"
$libcppArm = "$ndk\sysroot\usr\lib\arm-linux-androideabi\libc++_shared.so"
$libcppArm64 = "$ndk\sysroot\usr\lib\aarch64-linux-android\libc++_shared.so"
$libompX86 = "$ndk\lib\clang\18\lib\linux\i386\libomp.so"
$libompX86_64 = "$ndk\lib\clang\18\lib\linux\x86_64\libomp.so"
$libompArm = "$ndk\lib\clang\18\lib\linux\arm\libomp.so"
$libompArm64 = "$ndk\lib\clang\18\lib\linux\aarch64\libomp.so"

Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [System.IO.Compression.ZipFile]::Open("$build\unsigned.apk", [System.IO.Compression.ZipArchiveMode]::Update)
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$build\dex\classes.dex", "classes.dex") | Out-Null
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $rustX86, "lib/x86/libcallingagent_llm.so") | Out-Null
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $libcppX86, "lib/x86/libc++_shared.so") | Out-Null
[System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $libompX86, "lib/x86/libomp.so") | Out-Null
if (Test-Path $rustX86_64) {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $rustX86_64, "lib/x86_64/libcallingagent_llm.so") | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $libcppX86_64, "lib/x86_64/libc++_shared.so") | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $libompX86_64, "lib/x86_64/libomp.so") | Out-Null
}
if (Test-Path $rustArm) {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $rustArm, "lib/armeabi-v7a/libcallingagent_llm.so") | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $libcppArm, "lib/armeabi-v7a/libc++_shared.so") | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $libompArm, "lib/armeabi-v7a/libomp.so") | Out-Null
}
if (Test-Path $rustArm64) {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $rustArm64, "lib/arm64-v8a/libcallingagent_llm.so") | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $libcppArm64, "lib/arm64-v8a/libc++_shared.so") | Out-Null
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, $libompArm64, "lib/arm64-v8a/libomp.so") | Out-Null
}
$zip.Dispose()

& "$bt\zipalign.exe" -f 4 "$build\unsigned.apk" "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

$keystore = "$env:USERPROFILE\.android\debug.keystore"
if (-not (Test-Path $keystore)) {
    keytool -genkey -v -keystore $keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"
}

java -jar "$bt\lib\apksigner.jar" sign --ks $keystore --ks-pass pass:android --key-pass pass:android --out "$build\mv3-debug.apk" "$build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

Write-Output "Built APK: $build\mv3-debug.apk"
