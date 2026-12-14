param([string]$ToolHome = (Join-Path $PSScriptRoot '..\.android-tools'))
$ErrorActionPreference='Stop'
$bin=Join-Path $ToolHome 'jdk\bin'
$out=Join-Path $PSScriptRoot 'build\tests'
$src=Join-Path $PSScriptRoot 'app\src\main\java\studio\framelut'
New-Item -ItemType Directory -Path $out -Force | Out-Null
$classes = 'Look','PhotoFtp','PtpTransport','PtpWire','UsbPtpPackets','SonyLive','SonyPhotos','CameraAccount','LibraryOrder' | ForEach-Object { "$src\$_.java" }
$tests = 'CoreTest','PtpWireTest','SonyPhotosTest','CameraAccountTest','LibraryOrderTest','MonitorLutTest','UsbPtpTest','SonyLiveTest'
$sources = $tests | ForEach-Object { "$PSScriptRoot\tests\$_.java" }
& "$bin\javac.exe" -encoding UTF-8 -d $out @classes @sources
if ($LASTEXITCODE -ne 0) {throw 'Test compilation failed'}
foreach ($test in $tests) {
    & "$bin\java.exe" -cp $out "studio.framelut.$test"
    if ($LASTEXITCODE -ne 0) {throw "$test failed"}
}
