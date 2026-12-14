param([switch]$Burst)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing
$outDir=Join-Path $PSScriptRoot '..\build\cards'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$count=if($Burst){30}else{3}
for($index=1;$index -le $count;$index++) {
    $large=($Burst -and $index -eq $count)
    if($large){$bmp=New-Object System.Drawing.Bitmap 7008,4672}
    else{$bmp=New-Object System.Drawing.Bitmap 1600,1200}
    $g=[Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode=[Drawing.Drawing2D.SmoothingMode]::AntiAlias
    $g.Clear([Drawing.ColorTranslator]::FromHtml('#141619'))
    if($large){$g.TranslateTransform(389,0);$g.ScaleTransform(3.8933,3.8933)}
    $headline=New-Object Drawing.Font 'Segoe UI',45,([Drawing.FontStyle]::Bold)
    $small=New-Object Drawing.Font 'Consolas',25
    $g.DrawString("FrameLUT",$headline,[Drawing.Brushes]::White,78,52)
    $tag='{0:D2}' -f $index
    $total='{0:D2}' -f $count
    $g.DrawString("COLOR TEST      $tag / $total",$small,[Drawing.Brushes]::LightGray,1060,83)
    $palette=@('775442','c3957d','637a95','576f44','8680ae','64b5ac','e5832f','56589e','c55361','5f3c6c','9bbc43','e1a42f','3d4c93','4e963f','b6373d','ebca21','bb5696','2086a4','fafafa','d2d2d2','a5a5a5','797979','565656','303030')
    for($i=0;$i -lt $palette.Length;$i++){
        $brush=New-Object Drawing.SolidBrush ([Drawing.ColorTranslator]::FromHtml('#'+$palette[$i]))
        $g.FillRectangle($brush,90+($i%6)*238,189+[Math]::Floor($i/6)*207,226,195)
        $brush.Dispose()
    }
    $r=New-Object Drawing.Rectangle 90,1045,1416,70
    $ramp=New-Object Drawing.Drawing2D.LinearGradientBrush $r,([Drawing.Color]::Black),([Drawing.Color]::White),([single]0)
    $g.FillRectangle($ramp,$r)
    $base=if($Burst){'BURST'}else{'TEST'}
    $bmp.Save((Join-Path $outDir "$base-$tag.JPG"),[Drawing.Imaging.ImageFormat]::Jpeg)
    $ramp.Dispose();$headline.Dispose();$small.Dispose();$g.Dispose();$bmp.Dispose()
}
Get-ChildItem -LiteralPath $outDir -Filter '*.JPG' | Select-Object Name,Length
