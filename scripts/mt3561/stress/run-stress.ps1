# Windows JVM-only replay. No Android runtime, network or inputs from the device.
[CmdletBinding()]
param(
    [ValidatePattern('^[A-Za-z0-9][A-Za-z0-9_-]{0,48}$')]
    [string]$Name = ("run-" + (Get-Date -Format 'yyyyMMdd-HHmmss')),
    [ValidateRange(0,1440)][int]$DurationMinutes = 0,
    [ValidateRange(0,5000)][int]$BatchPauseMs = 0,
    [ValidateRange(1,100000)][int]$Batches = 100,
    [long]$Seed = 35610335,
    [string]$Java = "$env:ProgramFiles/Android/Android Studio/jbr/bin/java.exe",
    [string]$Toolchain,
    [string]$KotlinCache = "$HOME/.gradle/caches/modules-2/files-2.1",
    [string]$AndroidJar = "$HOME/AppData/Local/Android/Sdk/platforms/android-37.0/android.jar"
)
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path "$PSScriptRoot/../../..").Path
$src = $root
$shared = "$src/shared/src/main/java/com/shilapi/xcertplay"
$common = "$src/common/src/main/java/com/shilapi/xcertplay"
$jar = "$src/shared/build/intermediates/runtime_library_classes_jar/debug/bundleLibRuntimeToJarDebug/classes.jar"
if (!$Toolchain) { $Toolchain = $env:DIPLAY_RUST_TOOLCHAIN }
if (!$Toolchain) { throw 'Specify -Toolchain with the Windows GNU Rust toolchain folder' }
foreach ($required in $Java, $AndroidJar, $jar, "$Toolchain/bin/cargo.exe", "$Toolchain/bin/rustc.exe") {
    if (!(Test-Path -LiteralPath $required -PathType Leaf)) { throw "Missing build dependency $required" }
}
$output = New-Item -ItemType Directory -Force -Path "$root/build/mt3561-stress"
$dir = (New-Item -ItemType Directory -Path "$output/$Name").FullName
$report = "$dir/result.txt"
$manifest = "$dir/sources.sha256"
$inputs = @(
    "$shared/orchestration/SessionShadow.kt"
    "$shared/orchestration/RecoveryShadow.kt"
    "$shared/orchestration/FirstTcpWatchdog.kt"
    "$shared/network/WirelessStartupPolicy.kt"
    "$shared/airplay/AirPlayTcpAccepted.kt"
    "$shared/media/MediaShadow.kt"
    "$shared/media/NavigationPrompt.kt"
    "$shared/media/VideoDecodeQueue.kt"
    "$shared/media/TouchMoveCoalescer.kt"
    "$shared/media/WirelessVideoBurst.kt"
    "$common/ReconnectPolicy.kt"
    "$common/WirelessStartupRetryBudget.kt"
    "$PSScriptRoot/Stress.kt"
)
$rustSources = Get-ChildItem "$src/rust/diplay-core/src","$src/rust/diplay-jni/src" -File -Recurse -Filter '*.rs' | ForEach-Object FullName
# Freeze Kotlin sources and the supporting class path. Parallel Gradle variants may replace both.
Copy-Item -LiteralPath $jar -Destination "$dir/shared.jar"
$kt = foreach ($file in $inputs) {
    $target = Join-Path $dir (Split-Path $file -Leaf)
    Copy-Item -LiteralPath $file -Destination $target
    $target
}
'package com.shilapi.xcertplay.shared
object BuildConfig { const val RUST_SHADOW = true }' | Set-Content -Encoding ascii "$dir/HostBuildConfig.kt"
$kt += "$dir/HostBuildConfig.kt"
$tracked = @($kt) + "$dir/shared.jar" + @($rustSources) + "$src/rust/Cargo.lock" + "$src/rust/Cargo.toml"
function Get-InputDigests {
    foreach ($file in $tracked) {
        $hash = Get-FileHash -Algorithm SHA256 -LiteralPath $file
        "$($hash.Hash)  $($hash.Path.Substring($root.Length + 1).Replace('\','/'))"
    }
}
Get-InputDigests | Set-Content -Encoding ascii $manifest
$compiler = @(
    'org.jetbrains.kotlin/kotlin-compiler-embeddable/2.2.10/*/*.jar'
    'org.jetbrains.kotlin/kotlin-stdlib/2.2.10/*/kotlin-stdlib-2.2.10.jar'
    'org.jetbrains.kotlin/kotlin-reflect/2.2.10/*/*.jar'
    'org.jetbrains.kotlin/kotlin-script-runtime/2.2.10/*/*.jar'
    'org.jetbrains.kotlinx/kotlinx-coroutines-core-jvm/1.9.0/*/*.jar'
    'org.jetbrains/annotations/23.0.0/*/*.jar'
) | ForEach-Object {
    $file = Get-ChildItem "$KotlinCache/$_" | Select-Object -First 1 -ExpandProperty FullName
    if (!$file) { throw "Missing cached compiler dependency $_" }
    $file
}
Copy-Item -LiteralPath $compiler[1] -Destination "$dir/stdlib.jar"
$cp = "$dir/shared.jar;$dir/stdlib.jar;$AndroidJar"
$oldPath = $env:PATH
$oldCargo = $env:CARGO_HOME
$oldRustc = $env:RUSTC
$oldLinker = $env:CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER
try {
    $env:PATH = "$Toolchain/bin;$Toolchain/lib/rustlib/x86_64-pc-windows-gnu/bin/self-contained;$oldPath"
    if (!$env:CARGO_HOME) { $env:CARGO_HOME = "$root/build/mt3561-stress/cargo-home" }
    $env:RUSTC = "$Toolchain/bin/rustc.exe"
    $env:CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER = 'x86_64-w64-mingw32-gcc.exe'
    & "$Toolchain/bin/cargo.exe" build --manifest-path "$src/rust/Cargo.toml" -p diplay-jni --release --locked --offline --target-dir "$dir/native"
    if ($LASTEXITCODE) { throw "Native build failed" }
} finally {
    $env:PATH = $oldPath
    $env:CARGO_HOME = $oldCargo
    $env:RUSTC = $oldRustc
    $env:CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER = $oldLinker
}
$dll = "$dir/native/release/diplay_core.dll"
if (Compare-Object (Get-Content -LiteralPath $manifest) (Get-InputDigests)) { throw 'Source changed during compilation' }
& $Java '-Xmx640m' '-XX:ActiveProcessorCount=2' -cp ($compiler -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 11 -module-name shared "-Xfriend-paths=$dir/shared.jar" -cp $cp -d "$dir/test.jar" @kt
if ($LASTEXITCODE) { throw "Kotlin compilation failed" }
"jniSha256=$((Get-FileHash -LiteralPath $dll).Hash) kotlinSha256=$((Get-FileHash -LiteralPath "$dir/test.jar").Hash)" | Tee-Object -FilePath $report
& $Java '--enable-native-access=ALL-UNNAMED' '-Xms48m' '-Xmx192m' '-XX:ActiveProcessorCount=2' "-Djava.library.path=$dir/native/release" -cp "$dir/test.jar;$dir/shared.jar;$dir/stdlib.jar" com.shilapi.xcertplay.StressKt $Batches $DurationMinutes $BatchPauseMs $Seed 2>&1 | Tee-Object -FilePath $report -Append
if ($LASTEXITCODE -or !((Get-Content -LiteralPath $report -Tail 1) -match '^PASS ')) { throw "JVM replay failed. See $report" }
