param([string]$ToolHome = (Join-Path $PSScriptRoot '..\..\..\.android-tools'))
$ErrorActionPreference='Stop'
$project=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$tools=(Resolve-Path -LiteralPath $ToolHome).Path
$java=Join-Path $tools 'jdk\bin'
$android=Join-Path $tools 'platform-35\android.jar'
$bt=Join-Path $tools 'build-35'
$adb=Join-Path $tools 'platform-tools\adb.exe'
$build=Join-Path $project 'build'
$target=Join-Path $build 'FrameLUT-debug.apk'
$package='studio.framelut.overlaytest'
function Invoke-OverlayStep([string]$Program,[string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) {throw "$Program exited $LASTEXITCODE"}
}
$stage=Get-ChildItem -Path "$build\*\classes.jar" | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (!$stage -or (Get-FileHash -LiteralPath "$($stage.DirectoryName)\signed.apk").Hash -ne (Get-FileHash -LiteralPath $target).Hash) {
    throw 'Build and install FrameLUT first using build.ps1 -Install'
}
$work=Join-Path $build ('overlay-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path "$work\classes","$work\dex" | Out-Null
Invoke-OverlayStep "$bt\aapt2.exe" @('link','-I',$android,'--manifest',"$PSScriptRoot\AndroidManifest.xml",'-o',"$work\base.apk")
Invoke-OverlayStep "$java\javac.exe" @('--release','8','-encoding','UTF-8','-classpath',"$android;$($stage.FullName)",'-d',"$work\classes","$PSScriptRoot\PreviewOverlayTest.java")
Invoke-OverlayStep "$java\jar.exe" @('cf',"$work\test.jar",'-C',"$work\classes",'studio')
Invoke-OverlayStep "$java\java.exe" @('-cp',"$bt\lib\d8.jar",'com.android.tools.r8.D8','--lib',$android,'--classpath',$stage.FullName,'--min-api','29','--output',"$work\dex","$work\test.jar")
Invoke-OverlayStep "$java\jar.exe" @('u0f',"$work\base.apk",'-C',"$work\dex",'classes.dex')
Invoke-OverlayStep "$bt\zipalign.exe" @('4',"$work\base.apk","$work\aligned.apk")
Invoke-OverlayStep "$java\java.exe" @('-jar',"$bt\lib\apksigner.jar",'sign','--ks',"$project\.private\local-debug.jks",'--ks-pass','pass:android','--out',"$work\signed.apk","$work\aligned.apk")
$device=(& $adb -d get-serialno)
if ($LASTEXITCODE -ne 0 -or !$device) {throw 'Connect one Android phone over USB'}
$existing=(& $adb -s $device shell pm list packages $package)
if ($LASTEXITCODE -ne 0 -or $existing) {throw 'Unable to confirm test package name is unused'}
Invoke-OverlayStep $adb @('-s',$device,'install','--no-incremental','-t',"$work\signed.apk")
try {
    $result=(& $adb -s $device shell am instrument -w "$package/studio.framelut.PreviewOverlayTest") -join [Environment]::NewLine
    Write-Output $result
    if ($LASTEXITCODE -ne 0 -or $result -notmatch 'PASS: landscape') {throw 'Preview overlay test failed'}
} finally {
    Invoke-OverlayStep $adb @('-s',$device,'uninstall',$package)
}
