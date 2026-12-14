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
$manifest = (Get-Content -LiteralPath "$src\AndroidManifest.xml" -Raw -Encoding UTF8).Replace('<manifest xmlns:', '<manifest package="studio.framelut" xmlns:')
[IO.File]::WriteAllText("$stage\AndroidManifest.xml", $manifest, (New-Object Text.UTF8Encoding($false)))
Invoke-BuildStep "$bt\aapt2.exe" @('compile','--dir',"$src\res",'-o',"$stage\resources.zip")
Invoke-BuildStep "$bt\aapt2.exe" @('link','-I',$jar,'--manifest',"$stage\AndroidManifest.xml",'--java',"$stage\gen",'-o',"$stage\base.apk","$stage\resources.zip")
$files = @(Get-ChildItem -Recurse -File -LiteralPath "$src\java","$stage\gen" -Filter '*.java' | ForEach-Object {$_.FullName})
Invoke-BuildStep "$javaBin\javac.exe" (@('-encoding','UTF-8','--release','8','-classpath',$jar,'-d',"$stage\classes") + $files)
Invoke-BuildStep "$javaBin\jar.exe" @('cf',"$stage\classes.jar",'-C',"$stage\classes",'.')
Invoke-BuildStep "$javaBin\java.exe" @('-cp',"$bt\lib\d8.jar",'com.android.tools.r8.D8','--lib',$jar,'--min-api','29','--output',"$stage\dex","$stage\classes.jar")
Invoke-BuildStep "$javaBin\jar.exe" @('uf',"$stage\base.apk",'-C',"$stage\dex",'classes.dex')
Invoke-BuildStep "$bt\zipalign.exe" @('-p','4',"$stage\base.apk","$stage\aligned.apk")
$key = Join-Path $keys 'local-debug.jks'
if (-not (Test-Path -LiteralPath $key)) {
    Invoke-BuildStep "$javaBin\keytool.exe" @('-genkeypair','-keystore',$key,'-alias','androiddebugkey','-storepass','android','-keypass','android','-keyalg','RSA','-keysize','2048','-validity','10000','-dname','CN=FrameLUT Local Debug')
}
$apk = Join-Path $out 'FrameLUT-debug.apk'
Invoke-BuildStep "$javaBin\java.exe" @('-jar',"$bt\lib\apksigner.jar",'sign','--ks',$key,'--ks-pass','pass:android','--out',"$stage\signed.apk","$stage\aligned.apk")
Invoke-BuildStep "$javaBin\java.exe" @('-jar',"$bt\lib\apksigner.jar",'verify',"$stage\signed.apk")
Copy-Item -LiteralPath "$stage\signed.apk" -Destination $apk -Force
Write-Output "Verified $apk"
if ($Install) {
    $adb=Join-Path $tools 'platform-tools\adb.exe'
    Invoke-BuildStep $adb @('-d','install','-r',$apk)
    Invoke-BuildStep $adb @('-d','shell','am','start','-n','studio.framelut/.MainActivity')
}
