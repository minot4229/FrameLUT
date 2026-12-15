param([string]$ToolHome=(Join-Path $PSScriptRoot '..\..\..\.android-tools'),[switch]$Snapshots,[switch]$Temporary)
$ErrorActionPreference='Stop'
$project=(Resolve-Path (Join-Path $PSScriptRoot '..\..')).Path
$tools=(Resolve-Path -LiteralPath $ToolHome).Path
$java=Join-Path $tools 'jdk\bin'
$android=Join-Path $tools 'platform-35\android.jar'
$bt=Join-Path $tools 'build-35'
$adb=Join-Path $tools 'platform-tools\adb.exe'
$build=Join-Path $project 'build'
$package='studio.framelut.sharetest'
function Invoke-ShareStep([string]$Program,[string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) {throw "$Program exited $LASTEXITCODE"}
}
# Reuse the compiled app and resources under an isolated UID, with no launcher or USB handlers.
$jar=Get-ChildItem -Path "$build\*\classes.jar" | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (!$jar -or (Get-FileHash -LiteralPath "$($jar.DirectoryName)\signed.apk").Hash -ne (Get-FileHash -LiteralPath "$build\FrameLUT-debug.apk").Hash) {
    throw 'Run build.ps1 first'
}
$stage=$jar.DirectoryName
$work=Join-Path $build ('share-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path "$work\classes","$work\dex" | Out-Null
Invoke-ShareStep "$bt\aapt2.exe" @('link','-I',$android,'--manifest',"$PSScriptRoot\AndroidManifest.xml",'-A',"$project\app\src\main\assets",'-A',"$project\luts",'-o',"$work\base.apk","$stage\resources.zip")
Invoke-ShareStep "$java\javac.exe" @('--release','8','-encoding','UTF-8','-classpath',"$android;$($jar.FullName)",'-d',"$work\classes","$PSScriptRoot\ShareTest.java")
Invoke-ShareStep "$java\jar.exe" @('cf',"$work\test.jar",'-C',"$work\classes",'studio')
Invoke-ShareStep "$java\java.exe" @('-cp',"$bt\lib\d8.jar",'com.android.tools.r8.D8','--lib',$android,'--classpath',$jar.FullName,'--min-api','29','--output',"$work\dex","$work\test.jar")
Copy-Item -LiteralPath "$work\dex\classes.dex" -Destination "$work\classes2.dex"
Invoke-ShareStep "$java\jar.exe" @('u0f',"$work\base.apk",'-C',"$stage\dex",'classes.dex','-C',$work,'classes2.dex','-C',$stage,'lib')
Invoke-ShareStep "$bt\zipalign.exe" @('-P','16','4',"$work\base.apk","$work\aligned.apk")
Invoke-ShareStep "$java\java.exe" @('-jar',"$bt\lib\apksigner.jar",'sign','--ks',"$project\.private\local-debug.jks",'--ks-pass','pass:android','--out',"$work\signed.apk","$work\aligned.apk")
$device=(& $adb -d get-serialno)
if ($LASTEXITCODE -ne 0 -or !$device) {throw 'Connect one Android phone over USB'}
$installed=@(& $adb -s $device shell pm list packages --user 0 $package)
if ($LASTEXITCODE -ne 0) {throw 'Unable to check test package'}
$existing=$installed -contains "package:$package"
# Reuse the signed, test-only package. Android checks its signing key on replacement.
Invoke-ShareStep $adb @('-s',$device,'install','--no-incremental','--user','0','-r','-t',"$work\signed.apk")
try {
    $capture=if($Snapshots){'yes'}else{'no'}
    $result=(& $adb -s $device shell am instrument --user 0 -w -e snapshots $capture "$package/studio.framelut.ShareTest") -join [Environment]::NewLine
    foreach($match in [regex]::Matches($result,'frame-(wide|tall)=([A-Za-z0-9+/=]+)')){
        [IO.File]::WriteAllBytes("$build\bubbles-$($match.Groups[1].Value).jpg",[Convert]::FromBase64String($match.Groups[2].Value))
    }
    Write-Output ($result -replace 'frame-(wide|tall)=[A-Za-z0-9+/=]+','')
    if ($LASTEXITCODE -ne 0 -or $result -notmatch 'PASS: photo grades') {throw 'Photo share test failed'}
} finally {
    if ($Temporary -and !$existing) {
        Invoke-ShareStep $adb @('-s',$device,'uninstall','--user','0',$package)
    }
}
