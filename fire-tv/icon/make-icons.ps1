# Renders icon/logo.html into the Fire TV app's launcher images (Windows):
#   app/src/main/res/drawable-*/banner.png     the wide 16:9 tile
#   app/src/main/res/mipmap-*/ic_launcher.png  the square icon (Fire TV's home row shows this one)
#
#   powershell -ExecutionPolicy Bypass -File fire-tv\icon\make-icons.ps1
#
# Uses Microsoft Edge (or Chrome) in headless mode to draw the page, and Windows' System.Drawing to
# scale it. The images it makes are committed, so run this only after changing logo.html.
# install.ps1 runs it for you with -Icons.

$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Drawing

$res = (Resolve-Path (Join-Path $PSScriptRoot '..\app\src\main\res')).Path
$page = 'file:///' + ((Join-Path $PSScriptRoot 'logo.html') -replace '\\', '/')

$browser = @(
    "${env:ProgramFiles(x86)}\Microsoft\Edge\Application\msedge.exe",
    "$env:ProgramFiles\Microsoft\Edge\Application\msedge.exe",
    "$env:ProgramFiles\Google\Chrome\Application\chrome.exe",
    "$env:LOCALAPPDATA\Google\Chrome\Application\chrome.exe"
) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $browser) { throw 'Microsoft Edge or Google Chrome is needed to draw the icons.' }

$work = Join-Path $env:TEMP 'fresh4k-icons'
New-Item -ItemType Directory -Force $work | Out-Null

# Headless browsers have a minimum window width, so draw big and scale down.
function Render-Page([int]$w, [int]$h, [string]$out) {
    if (Test-Path $out) { Remove-Item $out }
    $argList = @('--headless', '--disable-gpu', '--hide-scrollbars', '--force-device-scale-factor=1',
              "--user-data-dir=$work\profile", "--window-size=$w,$h", "--screenshot=$out", $page)
    Start-Process -FilePath $browser -ArgumentList $argList -Wait -WindowStyle Hidden
    if (-not (Test-Path $out)) { throw "The browser did not save $out" }
}

function Save-Scaled([string]$src, [string]$dst, [int]$w, [int]$h) {
    $img = [System.Drawing.Image]::FromFile($src)
    $bmp = New-Object System.Drawing.Bitmap $w, $h, ([System.Drawing.Imaging.PixelFormat]::Format24bppRgb)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.InterpolationMode = [System.Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
    $g.PixelOffsetMode = [System.Drawing.Drawing2D.PixelOffsetMode]::HighQuality
    $g.SmoothingMode = [System.Drawing.Drawing2D.SmoothingMode]::HighQuality
    $g.DrawImage($img, 0, 0, $w, $h)
    $g.Dispose(); $img.Dispose()
    New-Item -ItemType Directory -Force (Split-Path $dst) | Out-Null
    $bmp.Save($dst, [System.Drawing.Imaging.ImageFormat]::Png)
    $bmp.Dispose()
    Write-Host "  $($dst.Substring($res.Length + 1))  ${w}x$h"
}

$wide = Join-Path $work 'banner.png'
$square = Join-Path $work 'square.png'
Render-Page 1280 720 $wide
Render-Page 768 768 $square

Write-Host "Icons written to $res"
Save-Scaled $wide "$res\drawable-xhdpi\banner.png" 320 180
Save-Scaled $wide "$res\drawable-xxhdpi\banner.png" 480 270
Save-Scaled $wide "$res\drawable-xxxhdpi\banner.png" 640 360
foreach ($d in @(@('mdpi', 48), @('hdpi', 72), @('xhdpi', 96), @('xxhdpi', 144), @('xxxhdpi', 192))) {
    Save-Scaled $square "$res\mipmap-$($d[0])\ic_launcher.png" $d[1] $d[1]
}
