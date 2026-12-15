param([string]$ToolHome = (Join-Path $PSScriptRoot '..\.android-tools'), [switch]$AndroidMjpeg)
$ErrorActionPreference='Stop'
$bin=Join-Path $ToolHome 'jdk\bin'
$out=Join-Path $PSScriptRoot 'build\tests'
$src=Join-Path $PSScriptRoot 'app\src\main\java\studio\framelut'
New-Item -ItemType Directory -Path $out -Force | Out-Null
$classes = 'Look','LookStore','LookPack','PickStore','PhotoFtp','PtpTransport','PtpWire','UsbPtpPackets','SonyLive','SonyFocus','SonyInfo','SonyPhotos','SonyHost','CameraAccount','LibraryOrder','SceneGuide','BubbleLens','UsbDiscovery','UvcModes','SonyMjpeg','MjpegQueue' | ForEach-Object { "$src\$_.java" }
$tests = 'CoreTest','LookStoreTest','LookPackTest','PickStoreTest','PtpWireTest','SonyPhotosTest','CameraAccountTest','LibraryOrderTest','SceneGuideTest','BubbleLensTest','MonitorLutTest','UsbPtpTest','SonyLiveTest','UsbDiscoveryTest','UvcModesTest','SonyMjpegTest','MjpegQueueTest'
$sources = $tests | ForEach-Object { "$PSScriptRoot\tests\$_.java" }
& "$bin\javac.exe" -encoding UTF-8 -d $out @classes @sources
if ($LASTEXITCODE -ne 0) {throw 'Test compilation failed'}
foreach ($test in $tests) {
    & "$bin\java.exe" "-Dframelut.root=$PSScriptRoot" -cp $out "studio.framelut.$test"
    if ($LASTEXITCODE -ne 0) {throw "$test failed"}
}

if ($AndroidMjpeg) {
    # The Android tests stay outside the APK. Use one wired debug device.
    $adb=Join-Path $ToolHome 'platform-tools\adb.exe'
    $platform=Join-Path $ToolHome 'platform-35\android.jar'
    $bench=Join-Path $PSScriptRoot 'build\mjpeg-test'
    $classesDir=Join-Path $bench 'classes'
    New-Item -ItemType Directory -Path $classesDir -Force | Out-Null
    & "$bin\javac.exe" --release 8 -encoding UTF-8 -classpath $platform -d $classesDir `
        "$src\PhotoFtp.java" "$src\PhotoStore.java" "$PSScriptRoot\tests\PhotoExportTest.java" `
        "$src\MjpegQueue.java" "$src\MjpegPreview.java" "$src\SonyMjpeg.java" "$src\UvcModes.java" `
        "$src\MonitorView.java" "$src\Look.java" "$src\FocusLines.java" "$src\SonyFocus.java" "$PSScriptRoot\tests\RemoteGlTest.java" `
        "$PSScriptRoot\tests\MjpegBenchmark.java" "$PSScriptRoot\tests\MjpegPipelineTest.java"
    if ($LASTEXITCODE -ne 0) {throw 'Android test compilation failed'}
    & "$bin\jar.exe" cf "$bench\test.jar" -C $classesDir studio
    if ($LASTEXITCODE -ne 0) {throw 'Android test packaging failed'}
    & "$bin\java.exe" -cp "$ToolHome\build-35\lib\d8.jar" com.android.tools.r8.D8 `
        --lib $platform --min-api 29 --output "$bench\bench.jar" "$bench\test.jar"
    if ($LASTEXITCODE -ne 0) {throw 'Android test dexing failed'}
    $device=(& $adb -d get-serialno)
    if ($LASTEXITCODE -ne 0 -or !$device) {throw 'Connect one Android phone with USB debugging enabled'}
    $remote='/data/local/tmp/framelut-'+[Guid]::NewGuid().ToString('N')+'.jar'
    & $adb -s $device push "$bench\bench.jar" $remote
    if ($LASTEXITCODE -ne 0) {throw 'Test upload failed'}
    try {
        & $adb -s $device shell chmod 444 $remote
        if ($LASTEXITCODE -ne 0) {throw 'Could not mark the test jar read-only'}
        foreach ($test in 'PhotoExportTest','RemoteGlTest','MjpegBenchmark','MjpegPipelineTest') {
            & $adb -s $device shell "CLASSPATH=$remote timeout 60 app_process /system/bin studio.framelut.$test"
            if ($LASTEXITCODE -ne 0) {throw "$test failed"}
        }
    } finally {
        & $adb -s $device shell rm $remote
    }
}
