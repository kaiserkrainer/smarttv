# Builds "Smart Channel Player Setup.exe" into windows\dist: the computer player, packed into a Windows installer.
# Build the player first (it needs Java 17+ with jpackage, e.g. the one that comes with Android Studio):
#   gradle -p android :desktop:packageApp
# then run:
#   powershell -ExecutionPolicy Bypass -File windows\build-player.ps1 [-Package "<folder called Smart Channel Player>"]
param([string]$Package = "")
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$repo = Split-Path -Parent $here
if (-not $Package) { $Package = Join-Path $repo 'android\desktop\build\package\Smart Channel Player' }
if (-not (Test-Path (Join-Path $Package 'Smart Channel Player.exe'))) {
    throw "No player found at $Package. Build it first: gradle -p android :desktop:packageApp"
}
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path $csc)) { $csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework\v4.0.30319\csc.exe' }
$dist = Join-Path $here 'dist'
New-Item -ItemType Directory -Force -Path $dist | Out-Null

# the player folder, zipped, rides inside the installer
$zip = Join-Path ([System.IO.Path]::GetTempPath()) 'smart-channel-player.zip'
if (Test-Path $zip) { Remove-Item $zip }
Add-Type -AssemblyName System.IO.Compression.FileSystem
[System.IO.Compression.ZipFile]::CreateFromDirectory($Package, $zip, [System.IO.Compression.CompressionLevel]::Optimal, $false)

$ico = Join-Path $repo 'android\desktop\icons\smart-channel.ico'
$common = @('/nologo', '/target:winexe', '/optimize+', '/codepage:65001', '/define:PLAYER',
            '/r:System.dll', '/r:System.Core.dll', '/r:System.Drawing.dll', '/r:System.Windows.Forms.dll',
            '/r:System.IO.Compression.dll', '/r:System.IO.Compression.FileSystem.dll',
            "/win32icon:$ico", '/main:SmartChannel.SetupProgram')
$sources = @((Join-Path $here 'SmartChannel.cs'), (Join-Path $here 'Setup.cs'))

# 1. the uninstaller: the same program without the player inside (left in the player's folder)
$uninstall = Join-Path ([System.IO.Path]::GetTempPath()) 'smart-channel-player-uninstall.exe'
& $csc @common "/out:$uninstall" $sources
$failed = $LASTEXITCODE -ne 0

# 2. the installer, carrying the player and the uninstaller
$out = Join-Path $dist 'Smart Channel Player Setup.exe'
if (-not $failed) {
    & $csc @common "/resource:$zip,player.zip" "/resource:$uninstall,uninstall.exe" "/out:$out" $sources
    $failed = $LASTEXITCODE -ne 0
}
Remove-Item $zip, $uninstall -ErrorAction SilentlyContinue
if ($failed) { throw 'compile failed' }
Write-Host ("Built {0} ({1:N0} MB)" -f $out, ((Get-Item $out).Length / 1MB))
