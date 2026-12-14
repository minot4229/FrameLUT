param([string]$ToolHome = (Join-Path $PSScriptRoot '..\.android-tools'))
$ErrorActionPreference='Stop'
$bin=Join-Path $ToolHome 'jdk\bin'
$out=Join-Path $PSScriptRoot 'build\tests'
$src=Join-Path $PSScriptRoot 'app\src\main\java\studio\framelut'
New-Item -ItemType Directory -Path $out -Force | Out-Null
& "$bin\javac.exe" -encoding UTF-8 -d $out "$src\Look.java" "$src\PhotoFtp.java" "$PSScriptRoot\tests\CoreTest.java"
if ($LASTEXITCODE -ne 0) {throw 'Test compilation failed'}
& "$bin\java.exe" -cp $out studio.framelut.CoreTest
if ($LASTEXITCODE -ne 0) {throw 'Tests failed'}
