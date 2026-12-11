param(
    [ValidatePattern('^\d+\.\d+\.\d+$')]
    [string]$Version
)

$ErrorActionPreference = "Stop"

Set-Location $PSScriptRoot
$gradleBuild = Get-Content -LiteralPath (Join-Path $PSScriptRoot 'build.gradle.kts') -Raw
if ($gradleBuild -notmatch '(?m)^version = "(\d+\.\d+\.\d+)"\r?$') { throw 'Cannot read the SyncDows version' }
$projectVersion = $Matches[1]
if (-not $Version) { $Version = $projectVersion }
if ($Version -ne $projectVersion -or $gradleBuild -notmatch ('packageVersion = "' + [regex]::Escape($Version) + '"')) {
    throw 'The bundle, project, and MSI package versions must match'
}
& .\gradlew.bat --no-daemon test
if ($LASTEXITCODE -ne 0) {
    throw "Gradle tests failed with exit code $LASTEXITCODE"
}

$bundleBuildDirectory = Join-Path $PSScriptRoot "build\installer"
New-Item -ItemType Directory -Force -Path $bundleBuildDirectory | Out-Null
$iconFile = Join-Path $PSScriptRoot "src\main\resources\icons\syncdows.ico"
$csharpCompiler = Join-Path $env:WINDIR "Microsoft.NET\Framework64\v4.0.30319\csc.exe"
if (-not (Test-Path -LiteralPath $csharpCompiler)) {
    throw "The Windows .NET Framework C# compiler was not found at $csharpCompiler"
}

& (Join-Path $PSScriptRoot "installer\tests\Test-UpdateInstaller.ps1") -Compiler $csharpCompiler
& (Join-Path $PSScriptRoot "installer\tests\Test-UninstallScript.ps1")

$uninstallerSource = Join-Path $PSScriptRoot "installer\UninstallSyncDows.cs"
$uninstaller = Join-Path $bundleBuildDirectory "Uninstall SyncDows.exe"
& $csharpCompiler /nologo /target:winexe /optimize+ /reference:System.Windows.Forms.dll `
    "/win32icon:$iconFile" "/out:$uninstaller" $uninstallerSource
if ($LASTEXITCODE -ne 0) {
    throw "Uninstaller compilation failed with exit code $LASTEXITCODE"
}

$migrationHelper = Join-Path $bundleBuildDirectory "SyncDowsInstallPreflight.exe"
$migrationSource = Join-Path $PSScriptRoot "installer\PreserveUserData.cs"
& $csharpCompiler /nologo /target:winexe /optimize+ /reference:System.Windows.Forms.dll `
    /reference:System.Drawing.dll /reference:System.Management.dll `
    "/win32icon:$iconFile" "/out:$migrationHelper" $migrationSource
if ($LASTEXITCODE -ne 0) {
    throw "Install preflight helper compilation failed with exit code $LASTEXITCODE"
}
& (Join-Path $PSScriptRoot "installer\tests\Test-PreflightClosesApp.ps1") -Compiler $csharpCompiler -Preflight $migrationHelper

$migrationTestRoot = Join-Path $bundleBuildDirectory ("migration test ' " + [Guid]::NewGuid().ToString("N"))
$migrationTestSource = Join-Path $migrationTestRoot "source"
$migrationTestDestination = Join-Path $migrationTestRoot "destination"
$migrationTestInstall = Join-Path $migrationTestRoot "install"
New-Item -ItemType Directory -Force -Path $migrationTestSource | Out-Null
[System.IO.File]::WriteAllBytes((Join-Path $migrationTestSource "syncdows.db"), [byte[]](1, 2, 3, 4))
[System.IO.File]::WriteAllBytes((Join-Path $migrationTestSource "identity.p12"), [byte[]](5, 6, 7))
$migrationTest = Start-Process -FilePath $migrationHelper -ArgumentList @(
    "--source", ('"{0}"' -f $migrationTestSource),
    "--destination", ('"{0}"' -f $migrationTestDestination),
    "--install-path", ('"{0}"' -f $migrationTestInstall),
    "--log", ('"{0}"' -f (Join-Path $migrationTestRoot 'migration.log')),
    "--skip-process-wait",
    "--quiet"
) -Wait -PassThru
if ($migrationTest.ExitCode -ne 0 -or
    -not (Test-Path -LiteralPath (Join-Path $migrationTestDestination "syncdows.db")) -or
    -not (Test-Path -LiteralPath (Join-Path $migrationTestDestination "identity.p12"))) {
    throw "Install preflight migration smoke test failed"
}
$overlapTest = Start-Process -FilePath $migrationHelper -ArgumentList @(
    "--source", ('"{0}"' -f $migrationTestSource),
    "--destination", ('"{0}"' -f $migrationTestDestination),
    "--install-path", ('"{0}"' -f $migrationTestDestination),
    "--log", ('"{0}"' -f (Join-Path $migrationTestRoot 'overlap.log')),
    "--skip-process-wait",
    "--quiet"
) -Wait -PassThru
if ($overlapTest.ExitCode -eq 0) {
    throw "Install preflight accepted a path that overlaps persistent data"
}
if ((Get-Content -LiteralPath (Join-Path $migrationTestRoot 'overlap.log') -Raw) -notmatch 'overlaps') {
    throw 'Install preflight did not log the rejected data-folder overlap'
}

& .\gradlew.bat --no-daemon --rerun-tasks createDistributable packageMsi
if ($LASTEXITCODE -ne 0) {
    throw "Gradle MSI packaging failed with exit code $LASTEXITCODE"
}

$internalMsi = (Get-Item -LiteralPath "build\compose\binaries\main\msi\SyncDows-$Version.msi").FullName
$wixDirectory = Join-Path $PSScriptRoot "build\wix311"
$candle = Join-Path $wixDirectory "candle.exe"
$light = Join-Path $wixDirectory "light.exe"
$balExtension = Join-Path $wixDirectory "WixBalExtension.dll"
if (-not (Test-Path -LiteralPath $candle) -or -not (Test-Path -LiteralPath $light) -or -not (Test-Path -LiteralPath $balExtension)) {
    throw "The WiX toolset downloaded by the Compose packaging task was not found in $wixDirectory"
}

$releaseDirectory = Join-Path $PSScriptRoot "build\release"
New-Item -ItemType Directory -Force -Path $releaseDirectory | Out-Null
$releaseExe = Join-Path $releaseDirectory "SyncDows-$Version-Windows-x64.exe"
$uninstallScript = Join-Path $PSScriptRoot 'installer\Uninstall-SyncDows.ps1'
Copy-Item -LiteralPath $uninstallScript -Destination $releaseDirectory -Force
Get-ChildItem -LiteralPath $releaseDirectory -File -Filter "SyncDows-*-Windows-x64.exe" |
    Where-Object FullName -ne $releaseExe |
    Remove-Item -Force
$bundleSource = Join-Path $PSScriptRoot "installer\SyncDowsBundle.wxs"
$themeFile = Join-Path $PSScriptRoot "installer\theme\SyncDowsTheme.xml"
$localizationFile = Join-Path $PSScriptRoot "installer\theme\SyncDowsTheme.wxl"
$logoFile = Join-Path $PSScriptRoot "installer\theme\logo.png"
# Keep the setup artwork identical to the application/tray source.
Add-Type -AssemblyName System.Drawing
$logoSource = [System.Drawing.Image]::FromFile((Join-Path $PSScriptRoot "..\..\design\icon\syncdows-icon-source.png"))
$logoBitmap = New-Object System.Drawing.Bitmap 68, 68
$logoGraphics = [System.Drawing.Graphics]::FromImage($logoBitmap)
try {
    $logoGraphics.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $logoGraphics.DrawImage($logoSource, 0, 0, 68, 68)
    $logoBitmap.Save($logoFile, [System.Drawing.Imaging.ImageFormat]::Png)
} finally {
    $logoGraphics.Dispose()
    $logoBitmap.Dispose()
    $logoSource.Dispose()
}
$uninstallerPackageSource = Join-Path $PSScriptRoot "installer\SyncDowsUninstaller.wxs"
$uninstallerPackageObject = Join-Path $bundleBuildDirectory "SyncDowsUninstaller.wixobj"
$uninstallerPackage = Join-Path $bundleBuildDirectory "SyncDowsUninstaller.msi"
$bundleObject = Join-Path $bundleBuildDirectory "SyncDowsBundle.wixobj"

& $candle -nologo -arch x64 `
    "-dPackageVersion=$Version" `
    "-dUninstallerPath=$uninstaller" `
    "-dUninstallScriptPath=$uninstallScript" `
    -out $uninstallerPackageObject $uninstallerPackageSource
if ($LASTEXITCODE -ne 0) {
    throw "Uninstaller package compilation failed with exit code $LASTEXITCODE"
}
& $light -nologo -spdb -out $uninstallerPackage $uninstallerPackageObject
if ($LASTEXITCODE -ne 0) {
    throw "Uninstaller package linking failed with exit code $LASTEXITCODE"
}

& $candle -nologo -ext $balExtension -arch x64 `
    "-dMsiPath=$internalMsi" `
    "-dBundleVersion=$Version.0" `
    "-dThemePath=$themeFile" `
    "-dLocalizationPath=$localizationFile" `
    "-dLogoPath=$logoFile" `
    "-dIconPath=$iconFile" `
    "-dMigrationHelperPath=$migrationHelper" `
    "-dUninstallerMsiPath=$uninstallerPackage" `
    -out $bundleObject $bundleSource
if ($LASTEXITCODE -ne 0) {
    throw "WiX bootstrapper compilation failed with exit code $LASTEXITCODE"
}

& $light -nologo -spdb -ext $balExtension -out $releaseExe $bundleObject
if ($LASTEXITCODE -ne 0) {
    throw "WiX bootstrapper linking failed with exit code $LASTEXITCODE"
}

Write-Host "SyncDows installer is ready in $releaseDirectory"
