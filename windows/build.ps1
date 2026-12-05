# Builds "Smart Channel.exe" into windows\dist with the C# compiler that comes with Windows (.NET Framework 4.x).
# Nothing to download. Run:  powershell -ExecutionPolicy Bypass -File windows\build.ps1
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $MyInvocation.MyCommand.Path
$csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
if (-not (Test-Path $csc)) { $csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework\v4.0.30319\csc.exe' }
$src = Join-Path $here 'SmartChannel.cs'
$dist = Join-Path $here 'dist'
New-Item -ItemType Directory -Force -Path $dist | Out-Null
$common = @('/nologo', '/target:winexe', '/optimize+', '/codepage:65001',
            '/r:System.dll', '/r:System.Core.dll', '/r:System.Drawing.dll', '/r:System.Windows.Forms.dll')

# 1. build once without an icon, and let the app draw its icon (the same artwork as its splash screen)
$maker = Join-Path $dist 'make-icon.exe'
& $csc @common "/out:$maker" $src
if ($LASTEXITCODE -ne 0) { throw 'compile failed' }
$ico = Join-Path $dist 'icon.ico'
$png = Join-Path $dist 'favicon.png'
Start-Process -FilePath $maker -ArgumentList '--make-icon', "`"$ico`"", "`"$png`"" -Wait
Remove-Item $maker

# 2. the real build, with the icon
$exe = Join-Path $dist 'Smart Channel.exe'
& $csc @common "/win32icon:$ico" "/out:$exe" $src
if ($LASTEXITCODE -ne 0) { throw 'compile failed' }
Write-Host "Built $exe"

# 3. the installer, with the app packed inside it
$setup = Join-Path $dist 'Smart Channel Setup.exe'
& $csc @common "/win32icon:$ico" '/main:SmartChannel.SetupProgram' "/resource:$exe,SmartChannel.exe" "/out:$setup" $src (Join-Path $here 'Setup.cs')
if ($LASTEXITCODE -ne 0) { throw 'compile failed' }
Write-Host "Built $setup"
