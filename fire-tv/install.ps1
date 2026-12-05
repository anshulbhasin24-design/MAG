# Installs IP TV on an Amazon Fire TV, sets up its launcher icon and puts it next to Netflix.
#
#   powershell -ExecutionPolicy Bypass -File fire-tv\install.ps1 -Ip 192.168.1.40
#
# Steps: connect over Wi-Fi (or USB), build the app, install it, put its tile right after
# Netflix in Your Apps & Games (and so on the home row), and open it.
#
# Options:
#   -Ip ADDRESS   The Fire TV's IP address (Settings > My Fire TV > About > Network). Leave it
#                 out if the Fire TV is the only device adb sees, or the only one on the network.
#   -Update       Update in place: faster, keeps the tile where it is, but Fire TV keeps showing
#                 the old icon. Without it the app is reinstalled from scratch (its data, such as
#                 My List and resume points, is backed up and put back), which refreshes the icon.
#   -Icons        Redraw the icons from icon/logo.html first (icon/make-icons.ps1).
#   -NoBuild      Install the APK that is already built.
#   -NoPin        Don't move the tile next to Netflix.
#
# Needs: Android Studio's SDK (for adb), Python 3 and config.json, as for any build (README.md),
# and ADB debugging turned on on the Fire TV.

param(
    [string]$Ip,
    [switch]$Update,
    [switch]$Icons,
    [switch]$NoBuild,
    [switch]$NoPin
)

# 'Continue': Windows PowerShell treats adb's messages on stderr as errors; exit codes are checked instead.
$ErrorActionPreference = 'Continue'
$Package = 'com.fresh4k.firetv'
$Activity = "$Package/.FireMainActivity"
$Apk = Join-Path $PSScriptRoot 'app\build\outputs\apk\debug\app-debug.apk'
$Grid = 'com.amazon.venezia/.grid.AppsGridLauncherActivity'     # Your Apps & Games

function Step([string]$text) { Write-Host "`n== $text" -ForegroundColor Cyan }
function Fail([string]$text) { Write-Host $text -ForegroundColor Red; exit 1 }

# ------------------------------------------------------------------ adb
$adb = @(
    $(if ($env:ANDROID_HOME) { Join-Path $env:ANDROID_HOME 'platform-tools\adb.exe' }),
    $(if ($env:ANDROID_SDK_ROOT) { Join-Path $env:ANDROID_SDK_ROOT 'platform-tools\adb.exe' }),
    (Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe')
) | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $adb) {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { $adb = $cmd.Source } else { Fail 'adb not found: install Android Studio and its SDK first.' }
}

$script:Dev = $null
function Adb { & $adb -s $script:Dev @args }
function Shell([string]$command) { (& $adb -s $script:Dev shell $command) -join "`n" }
function Key([string[]]$keys) { foreach ($k in $keys) { & $adb -s $script:Dev shell input keyevent "KEYCODE_$k"; Start-Sleep -Milliseconds 700 } }

# ------------------------------------------------------------------ connect
Step 'Connecting to the Fire TV'
& $adb start-server | Out-Null
if ($Ip) {
    $script:Dev = if ($Ip -match ':') { $Ip } else { "${Ip}:5555" }
    & $adb connect $script:Dev | Write-Host
} else {
    $attached = @(& $adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\S+\s+(device|unauthorized)$' } |
        ForEach-Object { ($_ -split '\s+')[0] })
    if ($attached.Count -eq 1) {
        $script:Dev = $attached[0]
    } else {
        $found = @(& $adb mdns services | Where-Object { $_ -match '_adb\._tcp' } |
            ForEach-Object { [regex]::Match($_, '\d+\.\d+\.\d+\.\d+:\d+').Value } | Where-Object { $_ } | Select-Object -Unique)
        if ($found.Count -ne 1) {
            Fail ("Found $($found.Count) devices; run again with -Ip FIRE_TV_IP " +
                  "(Fire TV: Settings > My Fire TV > About > Network).")
        }
        $script:Dev = $found[0]
        & $adb connect $script:Dev | Write-Host
    }
}

$state = ''
for ($i = 0; $i -lt 90; $i++) {
    $state = (& $adb -s $script:Dev get-state 2>$null) -join ''
    if ($state -eq 'device') { break }
    if ($i -eq 0) { Write-Host 'On the TV, allow USB debugging: tick "Always allow from this computer" and choose OK.' -ForegroundColor Yellow }
    Start-Sleep -Seconds 2
    if ($Ip -and $i % 5 -eq 4) { & $adb connect $script:Dev | Out-Null }
}
if ($state -ne 'device') { Fail "The Fire TV ($script:Dev) did not allow the connection. Check ADB debugging is on and try again." }
$model = Shell 'getprop ro.product.model'
$maker = Shell 'getprop ro.product.manufacturer'
Write-Host "Connected: $maker $model ($script:Dev)"
if ($maker -notmatch 'Amazon') { Write-Host 'This is not an Amazon device: the icon and tile steps may not work.' -ForegroundColor Yellow }

# ------------------------------------------------------------------ build
if ($Icons) {
    Step 'Drawing the icons'
    & (Join-Path $PSScriptRoot 'icon\make-icons.ps1')
}
if (-not $NoBuild) {
    Step 'Building the app'
    & (Join-Path $PSScriptRoot 'gradlew.bat') -p $PSScriptRoot assembleDebug --console=plain -q
    if ($LASTEXITCODE -ne 0) { Fail 'The build failed (see above).' }
}
if (-not (Test-Path $Apk)) { Fail "No APK at ${Apk}: build it first." }

# ------------------------------------------------------------------ install
$installed = (Shell "pm list packages $Package") -match "package:$Package\b"
if ($installed -and $Update) {
    Step 'Updating the app in place'
    Adb install -r $Apk
    if ($LASTEXITCODE -ne 0) { Fail 'Install failed.' }
} else {
    if ($installed) {
        # Fire TV caches an app's icon until the app is installed afresh, so reinstall it,
        # keeping its data: My List, resume points, settings (the debug build allows run-as).
        Step 'Backing up the app''s data'
        Shell "am force-stop $Package" | Out-Null
        $remote = '/data/local/tmp/fresh4k-backup.tar'
        Shell "run-as $Package tar -cf - --exclude=cache --exclude=code_cache . > $remote" | Out-Null
        $size = [int64]((Shell "stat -c %s $remote") -replace '\D', '')
        if ($size -lt 1024) { Fail 'Could not back up the app''s data, so it was left as it is. Use -Update to update in place.' }
        $local = Join-Path $env:TEMP 'fresh4k-firetv-backup.tar'
        Adb pull $remote $local | Out-Null
        Write-Host "Backed up $([math]::Round($size / 1KB)) KB (a copy is in $local)"

        Step 'Reinstalling the app'
        Adb uninstall $Package | Out-Null
    } else {
        Step 'Installing the app'
    }
    Adb install $Apk
    if ($LASTEXITCODE -ne 0) { Fail 'Install failed.' }
    if ($installed) {
        Shell "am force-stop $Package" | Out-Null
        Shell "chmod 644 $remote; run-as $Package tar -xf $remote 2>/dev/null; rm $remote" | Out-Null
        Write-Host 'Data restored.'
    }
}

# ------------------------------------------------------------------ tile next to Netflix
# Your Apps & Games describes each tile as "NAME\n\n row R column C". The first row there is the
# home screen's apps row. Move IP TV to the place right after Netflix with the remote's keys.
function Get-Tiles {
    Shell 'uiautomator dump /sdcard/fresh4k-ui.xml' | Out-Null
    $xml = Shell 'cat /sdcard/fresh4k-ui.xml'
    $tiles = foreach ($m in [regex]::Matches($xml, '<node [^>]*?text="([^"]*?)&#10;&#10; row (\d+) column (\d+)"[^>]*?focused="(true|false)"')) {
        [pscustomobject]@{ Name = [System.Net.WebUtility]::HtmlDecode($m.Groups[1].Value)
                           Row = [int]$m.Groups[2].Value; Col = [int]$m.Groups[3].Value
                           Focused = $m.Groups[4].Value -eq 'true' }
    }
    @($tiles)
}

function Set-TilePlace {
    Shell "am start -n $Grid" | Out-Null
    $tiles = @()
    for ($i = 0; $i -lt 15 -and -not ($tiles | Where-Object Name -eq 'IP TV'); $i++) {
        Start-Sleep -Seconds 2
        $tiles = Get-Tiles
    }
    $me = $tiles | Where-Object Name -eq 'IP TV' | Select-Object -First 1
    $netflix = $tiles | Where-Object Name -eq 'Netflix' | Select-Object -First 1
    if (-not $me) { Write-Host 'IP TV is not in Your Apps & Games yet: move it by hand (see README.md).' -ForegroundColor Yellow; return }
    $cols = ($tiles | Measure-Object Col -Maximum).Maximum
    $index = { param($t) ($t.Row - 1) * $cols + ($t.Col - 1) }
    $mine = & $index $me
    $target = 0
    if ($netflix) {
        $theirs = & $index $netflix
        $target = if ($mine -lt $theirs) { $theirs } else { $theirs + 1 }
    }
    if ($mine -eq $target) { Write-Host 'IP TV is already in place.'; Key @('HOME'); return }

    # Put the focus on IP TV, then: Menu > Move, slide it to the target, OK.
    $at = $tiles | Where-Object Focused | Select-Object -First 1
    $r = if ($at) { $at.Row } else { 1 }; $c = if ($at) { $at.Col } else { 1 }
    $keys = @()
    $keys += @(if ($me.Row -gt $r) { ,'DPAD_DOWN' * ($me.Row - $r) } elseif ($me.Row -lt $r) { ,'DPAD_UP' * ($r - $me.Row) })
    $keys += @(if ($me.Col -gt $c) { ,'DPAD_RIGHT' * ($me.Col - $c) } elseif ($me.Col -lt $c) { ,'DPAD_LEFT' * ($c - $me.Col) })
    Key $keys
    Key @('MENU', 'DPAD_CENTER')                                  # Move is the first option
    $tr = [math]::Floor($target / $cols) + 1; $tc = $target % $cols + 1
    $keys = @()
    $keys += @(if ($me.Row -gt $tr) { ,'DPAD_UP' * ($me.Row - $tr) } elseif ($me.Row -lt $tr) { ,'DPAD_DOWN' * ($tr - $me.Row) })
    $keys += @(if ($me.Col -gt $tc) { ,'DPAD_LEFT' * ($me.Col - $tc) } elseif ($me.Col -lt $tc) { ,'DPAD_RIGHT' * ($tc - $me.Col) })
    Key $keys
    Key @('DPAD_CENTER')
    Start-Sleep -Seconds 2

    $now = Get-Tiles | Where-Object Name -eq 'IP TV' | Select-Object -First 1
    if ($now -and (& $index $now) -eq $target) {
        Write-Host $(if ($netflix) { 'IP TV is next to Netflix.' } else { 'IP TV is first in the apps row (no Netflix found).' })
    } else {
        Write-Host 'Could not confirm the tile''s place: check Your Apps & Games (see README.md).' -ForegroundColor Yellow
    }
    Key @('HOME')
}

if (-not $NoPin -and $maker -match 'Amazon') {
    Step 'Placing IP TV next to Netflix'
    Set-TilePlace
}

# ------------------------------------------------------------------ open
Step 'Opening IP TV'
Shell "am start -n $Activity" | Out-Null
Write-Host 'Done.' -ForegroundColor Green
