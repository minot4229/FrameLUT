param([string]$ToolHome = (Join-Path $PSScriptRoot '..\.android-tools'))
$ErrorActionPreference='Stop'
$bin=Join-Path $ToolHome 'jdk\bin'
$out=Join-Path $PSScriptRoot 'build\tests'
$src=Join-Path $PSScriptRoot 'app\src\main\java\studio\framelut'
New-Item -ItemType Directory -Path $out -Force | Out-Null
& "$bin\javac.exe" -encoding UTF-8 -d $out "$src\Look.java" "$src\PhotoFtp.java" "$src\PtpWire.java" "$src\SonyPhotos.java" "$PSScriptRoot\tests\CoreTest.java" "$PSScriptRoot\tests\PtpWireTest.java" "$PSScriptRoot\tests\SonyPhotosTest.java"
if ($LASTEXITCODE -ne 0) {throw 'Test compilation failed'}
foreach ($test in 'CoreTest','PtpWireTest','SonyPhotosTest') {
    & "$bin\java.exe" -cp $out "studio.framelut.$test"
    if ($LASTEXITCODE -ne 0) {throw "$test failed"}
}
