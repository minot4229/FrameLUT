param(
    [string]$ToolHome = (Join-Path $PSScriptRoot '..\.android-tools'),
    [switch]$Install
)
$ErrorActionPreference = 'Stop'
$tools = (Resolve-Path -LiteralPath $ToolHome).Path
$javaBin = Join-Path $tools 'jdk\bin'
$env:JAVA_HOME = Join-Path $tools 'jdk'
$bt = Join-Path $tools 'build-35'
$jar = Join-Path $tools 'platform-35\android.jar'
$src = Join-Path $PSScriptRoot 'app\src\main'
$out = Join-Path $PSScriptRoot 'build'
$stage = Join-Path $out ([guid]::NewGuid().ToString('N'))
$keys = Join-Path $PSScriptRoot '.private'
foreach($d in @($out,$stage,"$stage\classes","$stage\dex","$stage\gen",$keys)) {
    New-Item -ItemType Directory -Force -Path $d | Out-Null
}
function Invoke-BuildStep([string]$Program,[string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) {throw "$Program exited $LASTEXITCODE"}
}
$deps = Join-Path $tools 'ptp-docs'
New-Item -ItemType Directory -Force -Path $deps | Out-Null
$ssh = Join-Path $deps 'jsch.jar'
if (-not (Test-Path -LiteralPath $ssh)) {
    Invoke-BuildStep 'curl.exe' @('-fsSL','--max-time','90','-o',$ssh,'https://repo.maven.apache.org/maven2/com/github/mwiede/jsch/2.28.9/jsch-2.28.9.jar')
}
if ((Get-FileHash -Algorithm SHA256 -LiteralPath $ssh).Hash -ne 'C474D2EAEBC8B7D9FF019D9BEC37EDE5D8D9A102CEAE5FCEC39B79CEE0402C98') {
    throw 'JSch 2.28.9 verification failed'
}
# Only package the Java 8 base classes from this multi-release JAR.
Push-Location -LiteralPath $stage
try {
    Invoke-BuildStep "$javaBin\jar.exe" @('xf',$ssh,'com/')
    Invoke-BuildStep "$javaBin\jar.exe" @('cf','ssh-android.jar','com/')
} finally { Pop-Location }
$uvcCache = Join-Path $tools 'uvc'
New-Item -ItemType Directory -Force -Path $uvcCache | Out-Null
$cachedUvc = Join-Path $uvcCache 'UVCAndroid-1.0.13.aar'
$uvc = $cachedUvc
if (-not (Test-Path -LiteralPath $uvc)) {
    $uvc = Join-Path $stage 'UVCAndroid-1.0.13.aar'
    Invoke-BuildStep 'curl.exe' @('-fsSL','--max-time','90','-o',$uvc,'https://repo.maven.apache.org/maven2/com/herohan/UVCAndroid/1.0.13/UVCAndroid-1.0.13.aar')
}
if ((Get-FileHash -Algorithm SHA256 -LiteralPath $uvc).Hash -ne '4F1295A6C6B5E8590FB7DDE3C60F30A94166DB45C2D07EFA63C85D5DA8BFFF17') {
    throw 'UVCAndroid 1.0.13 verification failed'
}
if ($uvc -ne $cachedUvc) { Copy-Item -LiteralPath $uvc -Destination $cachedUvc }
# The manual build only needs the low-level UVC API. Exclude CameraDialog
# and the AndroidX UI, encoder and rendering layers from the dex inputs.
$uvcStage = Join-Path $stage 'uvc'
New-Item -ItemType Directory -Path $uvcStage | Out-Null
Push-Location -LiteralPath $uvcStage
try {
    Invoke-BuildStep "$javaBin\jar.exe" @('xf',$uvc,'classes.jar','jni/')
    $uvcClasses = @(& "$javaBin\jar.exe" tf 'classes.jar' | Where-Object {
        $_ -cmatch '^com/serenegiant/(usb/(?!CameraDialog)[^/]+|utils/HandlerThreadHandler|uvccamera/BuildConfig)\.class$'
    })
    if ($LASTEXITCODE -ne 0 -or $uvcClasses.Count -eq 0) { throw 'Cannot list UVCAndroid classes' }
    Invoke-BuildStep "$javaBin\jar.exe" (@('xf','classes.jar') + $uvcClasses)
    Invoke-BuildStep "$javaBin\jar.exe" @('cf',"$stage\uvc-android.jar",'com/')
    Copy-Item -LiteralPath "$uvcStage\jni" -Destination "$stage\lib" -Recurse
} finally { Pop-Location }
$manifest = (Get-Content -LiteralPath "$src\AndroidManifest.xml" -Raw -Encoding UTF8).Replace('<manifest xmlns:', '<manifest package="studio.framelut" xmlns:')
[IO.File]::WriteAllText("$stage\AndroidManifest.xml", $manifest, (New-Object Text.UTF8Encoding($false)))
Invoke-BuildStep "$bt\aapt2.exe" @('compile','--dir',"$src\res",'-o',"$stage\resources.zip")
Invoke-BuildStep "$bt\aapt2.exe" @('link','-I',$jar,'--manifest',"$stage\AndroidManifest.xml",'--java',"$stage\gen",'-A',"$src\assets",'-A',"$PSScriptRoot\luts",'-o',"$stage\base.apk","$stage\resources.zip")
$files = @(Get-ChildItem -Recurse -File -LiteralPath "$src\java","$stage\gen" -Filter '*.java' | ForEach-Object {$_.FullName})
Invoke-BuildStep "$javaBin\javac.exe" (@('-encoding','UTF-8','--release','8','-classpath',"$jar;$stage\ssh-android.jar;$stage\uvc-android.jar",'-d',"$stage\classes") + $files)
Invoke-BuildStep "$javaBin\jar.exe" @('cf',"$stage\classes.jar",'-C',"$stage\classes",'.')
Invoke-BuildStep "$javaBin\java.exe" @('-cp',"$bt\lib\d8.jar",'com.android.tools.r8.D8','--lib',$jar,'--min-api','29','--output',"$stage\dex","$stage\classes.jar","$stage\ssh-android.jar","$stage\uvc-android.jar")
# Store the shared objects uncompressed so zipalign can page-align them.
Invoke-BuildStep "$javaBin\jar.exe" @('u0f',"$stage\base.apk",'-C',"$stage\dex",'classes.dex','-C',$stage,'lib')
Invoke-BuildStep "$bt\zipalign.exe" @('-P','16','4',"$stage\base.apk","$stage\aligned.apk")
$key = Join-Path $keys 'local-debug.jks'
if (-not (Test-Path -LiteralPath $key)) {
    Invoke-BuildStep "$javaBin\keytool.exe" @('-genkeypair','-keystore',$key,'-alias','androiddebugkey','-storepass','android','-keypass','android','-keyalg','RSA','-keysize','2048','-validity','10000','-dname','CN=FrameLUT Local Debug')
}
$apk = Join-Path $out 'FrameLUT-debug.apk'
Invoke-BuildStep "$javaBin\java.exe" @('-jar',"$bt\lib\apksigner.jar",'sign','--ks',$key,'--ks-pass','pass:android','--out',"$stage\signed.apk","$stage\aligned.apk")
Invoke-BuildStep "$javaBin\java.exe" @('-jar',"$bt\lib\apksigner.jar",'verify',"$stage\signed.apk")
Invoke-BuildStep "$bt\zipalign.exe" @('-c','-P','16','4',"$stage\signed.apk")
Copy-Item -LiteralPath "$stage\signed.apk" -Destination $apk -Force
Write-Output "Verified $apk"
if ($Install) {
    $adb=Join-Path $tools 'platform-tools\adb.exe'
    Invoke-BuildStep $adb @('-d','install','-r',$apk)
    Invoke-BuildStep $adb @('-d','shell','am','start','-n','studio.framelut/.MainActivity')
}
