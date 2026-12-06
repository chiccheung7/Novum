param(
    [string]$FlutterRoot = 'D:/Novum-toolchain/flutter',
    [string]$JavaRoot = 'D:/Novum-toolchain/jdk-17.0.20.1+1',
    [string]$AndroidSdk = 'D:/Novum-sdk',
    [string]$PubCache = 'D:/Novum-toolchain/flutter-pub-cache',
    [string]$Python = 'python',
    [string]$MdkRuntimeWork = $env:NOVUM_MDK_RUNTIME_WORK,
    [switch]$IncludeEmulator,
    [switch]$SkipChecks
)
$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$module = Join-Path $repo 'mdk-flutter'
$flutter = Join-Path $FlutterRoot 'bin/flutter.bat'
$dart = Join-Path $FlutterRoot 'bin/dart.bat'
$expectedFlutter = 'ab2912035e160d9cad6306df307576da6128ebdb' # Official 3.50.0 tag.
$expectedMdk = '80079993f308bcd0afb5b34421e9f4034dcefb6d901d0f31e23b8508d694630f'
if (!(Test-Path -LiteralPath $flutter)) {
    throw 'Install official Flutter 3.50.0 in FlutterRoot first; see mdk-flutter/README.md.'
}
$actualFlutter = (& git -C $FlutterRoot rev-parse HEAD).Trim()
if ($actualFlutter -ne $expectedFlutter) { throw "Unreviewed Flutter revision: $actualFlutter" }
$env:JAVA_HOME = $JavaRoot
$env:ANDROID_HOME = $AndroidSdk
$env:PUB_CACHE = $PubCache
$env:PATH = "$FlutterRoot/bin;$JavaRoot/bin;$env:PATH"
$env:FVP_DEPS_URL = 'https://github.com/wang-bin/mdk-sdk/releases/download/v0.40.1'
$env:FVP_DEPS_SHA256 = $expectedMdk
Remove-Item Env:FVP_DEPS_LATEST -ErrorAction SilentlyContinue
$receiptDir = Join-Path $repo '.gradle/fvp-validation'
New-Item -ItemType Directory -Force -Path $receiptDir | Out-Null
if (!$MdkRuntimeWork) { $MdkRuntimeWork = Join-Path $receiptDir 'mdk-lgpl' }
$MdkRuntimeWork = [IO.Path]::GetFullPath($MdkRuntimeWork)
if (!(Test-Path -LiteralPath (Join-Path $MdkRuntimeWork 'runtime-verification.json'))) {
    throw 'Prepare the two ARM LGPL runtimes with tools/mdk-runtime/build.sh under MSYS2 first; see tools/mdk-runtime/README.md.'
}
$runtimeSource = Join-Path $MdkRuntimeWork 'Novum-MDK-FFmpeg-corresponding-source.zip'
& $Python (Join-Path $repo 'tools/mdk-runtime/verify.py') --work $MdkRuntimeWork --ndk (Join-Path $AndroidSdk 'ndk/28.2.13676358') --cache-valid
if ($LASTEXITCODE -ne 0) { throw 'MDK LGPL runtime build fingerprint changed; rebuild both ARM runtimes first' }
& $Python (Join-Path $repo 'tools/mdk-runtime/verify.py') --work $MdkRuntimeWork --ndk (Join-Path $AndroidSdk 'ndk/28.2.13676358') --source-bundle $runtimeSource
if ($LASTEXITCODE -ne 0) { throw 'MDK LGPL runtime input validation failed' }
Push-Location $module
try {
    & $flutter pub get --enforce-lockfile
    if ($LASTEXITCODE -ne 0) { throw 'Pinned Flutter pub resolution failed' }
    & $Python (Join-Path $repo 'tools/prepare-fvp-video-player.py') --pub-cache $PubCache
    if ($LASTEXITCODE -ne 0) { throw 'Flutter Android video plugin source preparation failed' }
    & $Python (Join-Path $repo 'tools/prepare-fvp-surface.py') --pub-cache $PubCache
    if ($LASTEXITCODE -ne 0) { throw 'FVP SurfaceView lifetime source preparation failed' }
    # The generated .android project is deliberately not tracked. Limit the
    # standalone module build; the Android host consumes its published AARs.
    $properties = Join-Path $module '.android/gradle.properties'
    $config = Get-Content -LiteralPath $properties -Raw
    $config = $config -replace '(?m)^org.gradle.jvmargs=.*$', 'org.gradle.jvmargs=-Xmx3G -XX:MaxMetaspaceSize=1G -Dfile.encoding=UTF-8'
    $config = $config -replace '(?m)^org.gradle.workers.max=.*\r?\n?', ''
    [IO.File]::WriteAllText($properties, $config + "`norg.gradle.workers.max=2`n")
    $gradleFile = Join-Path $module '.android/build.gradle'
    $gradleSource = Get-Content -LiteralPath $gradleFile -Raw
    if (!$gradleSource.Contains('// Novum fixed native toolchain')) {
        [IO.File]::AppendAllText($gradleFile, @'

// Novum fixed native toolchain
allprojects {
    plugins.withId('com.android.library') {
        android.ndkVersion = '28.2.13676358'
        android.externalNativeBuild.cmake.version = '3.22.1'
    }
}
'@)
    }
    $gradleSource = Get-Content -LiteralPath $gradleFile -Raw
    if (!$gradleSource.Contains('// Novum single ASS provider')) {
        [IO.File]::AppendAllText($gradleFile, @'

// Novum single ASS provider
allprojects {
    plugins.withId('com.android.library') {
        if (project.name == 'fvp') {
            android.packaging.jniLibs.excludes.add('**/libass.so')
        }
    }
}
'@)
    }
    $cached = Join-Path $receiptDir 'mdk-sdk-android.7z'
    if (Test-Path -LiteralPath $cached) {
        if ((Get-FileHash -LiteralPath $cached -Algorithm SHA256).Hash.ToLowerInvariant() -ne $expectedMdk) {
            throw 'Cached MDK archive does not match the fixed release digest'
        }
        $plugin = Join-Path $PubCache 'hosted/pub.dev/fvp-0.40.0/android'
        if (!(Test-Path -LiteralPath $plugin)) { throw 'Pinned FVP source is missing from PUB_CACHE' }
        Copy-Item -LiteralPath $cached -Destination (Join-Path $plugin 'mdk-sdk-android.7z') -Force
    }
    if (!$SkipChecks) {
        & $dart format --output=none --set-exit-if-changed lib test
        if ($LASTEXITCODE -ne 0) { throw 'Dart formatting check failed' }
        & $flutter analyze --no-pub
        if ($LASTEXITCODE -ne 0) { throw 'Flutter analysis failed' }
        & $flutter test --no-pub
        if ($LASTEXITCODE -ne 0) { throw 'Flutter bridge tests failed' }
    }
    $platforms = 'android-arm,android-arm64'
    if ($IncludeEmulator) { $platforms += ',android-x64' }
    & $flutter build aar --no-debug --no-profile "--target-platform=$platforms" --build-number=1.0
    if ($LASTEXITCODE -ne 0) { throw 'Flutter Release AAR build failed' }
    $output = Join-Path $module 'build/host/outputs/repo'
    & $Python (Join-Path $repo 'tools/mdk-runtime/package-fvp.py') --fvp-aar (Join-Path $output 'com/mediadevkit/fvp/fvp_release/1.0/fvp_release-1.0.aar') --runtime-work $MdkRuntimeWork
    if ($LASTEXITCODE -ne 0) { throw 'FVP LGPL runtime packaging failed' }
    $files = Get-ChildItem -LiteralPath $output -File -Recurse |
        Where-Object { $_.Extension -in '.aar', '.pom', '.module' } |
        ForEach-Object { @{ path = $_.FullName.Substring($module.Length + 1).Replace('\', '/'); bytes = $_.Length; sha256 = (Get-FileHash -LiteralPath $_.FullName -Algorithm SHA256).Hash.ToLowerInvariant() } }
    $inputs = @('pubspec.lock', 'lib/main.dart', 'lib/mdk_bridge.dart', 'test/mdk_bridge_test.dart', 'test/fvp_surface_retirement_test.dart') |
        ForEach-Object { @{ path = $_; sha256 = (Get-FileHash -LiteralPath (Join-Path $module $_) -Algorithm SHA256).Hash.ToLowerInvariant() } }
    $receipt = @{ flutterRevision = $actualFlutter; flutterVersion = '3.50.0'; fvpVersion = '0.40.0'; mdkVersion = '0.40.1'; mdkArchiveSha256 = $expectedMdk; mdkFfmpegSourceCommit = '464fc8c2ed53648b9ede81555921e3995d32bbe5'; mdkFfmpegSourceBundleSha256 = (Get-FileHash -LiteralPath $runtimeSource -Algorithm SHA256).Hash.ToLowerInvariant(); ndkVersion = '28.2.13676358'; cmakeVersion = '3.22.1'; media3Version = '1.11.1'; videoPlayerAndroidVersion = '2.13.0'; moduleCoordinate = 'com.novum.tv.novum_mdk_flutter:flutter_release:1.0'; targetPlatforms = $platforms; checked = !$SkipChecks; inputs = @($inputs); artifacts = @($files) }
    $receipt.fvpSurfacePatch = Get-Content -LiteralPath (Join-Path $receiptDir 'fvp-surface-source-patch.json') -Raw | ConvertFrom-Json
    $receipt | ConvertTo-Json -Depth 12 | Set-Content -LiteralPath (Join-Path $receiptDir 'module-build-receipt.json') -Encoding utf8
    Write-Output "Flutter module repository: $output"
} finally { Pop-Location }
