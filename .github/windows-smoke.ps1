param(
    [Parameter(Mandatory = $true)][string]$Launcher,
    [Parameter(Mandatory = $true)][string]$ClassPath
)

$ErrorActionPreference = 'Stop'
$logs = $env:CAT_DISK_CI_OUTPUT

Add-Type @'
using System;
using System.Runtime.InteropServices;

public static class SmokeWindow {
    [StructLayout(LayoutKind.Sequential)]
    public struct Rect { public int Left, Top, Right, Bottom; }
    [StructLayout(LayoutKind.Sequential)]
    public struct Point { public int X, Y; }

    [DllImport("user32.dll")]
    public static extern IntPtr SetThreadDpiAwarenessContext(IntPtr context);
    [DllImport("user32.dll")]
    public static extern int GetSystemMetrics(int index);
    [DllImport("user32.dll")]
    public static extern bool SetForegroundWindow(IntPtr window);
    [DllImport("user32.dll")]
    public static extern bool SetWindowPos(IntPtr window, IntPtr after, int x, int y, int width, int height, uint flags);
    [DllImport("user32.dll")]
    public static extern bool GetClientRect(IntPtr window, out Rect rect);
    [DllImport("user32.dll")]
    public static extern bool ClientToScreen(IntPtr window, ref Point point);
}
'@

function Invoke-Smoke([string]$Action, [int[]]$Geometry) {
    $javaArgs = @(
        '--enable-native-access=ALL-UNNAMED', '-Dsun.java2d.uiScale=1', '-cp', $ClassPath,
        'app.catdisk.NativePackageSmokeKt', $Action
    ) + $Geometry
    & java @javaArgs 2>&1 | Tee-Object (Join-Path $logs "$Action.log")
    if ($LASTEXITCODE -ne 0) { throw "Desktop smoke step $Action failed with exit code $LASTEXITCODE" }
}

function Get-SmokeGeometry([System.Diagnostics.Process]$App) {
    $deadline = (Get-Date).AddSeconds(60)
    $ready = $false
    $initialRect = [SmokeWindow+Rect]::new()
    do {
        $App.Refresh()
        if ($App.HasExited) { throw "Cat Disk exited before opening a window with code $($App.ExitCode)" }
        $window = $App.MainWindowHandle
        $ready = $window -ne [IntPtr]::Zero -and $App.MainWindowTitle -eq 'Cat Disk' -and
            [SmokeWindow]::GetClientRect($window, [ref]$initialRect) -and $initialRect.Right -ge 800
        if (!$ready) { Start-Sleep -Milliseconds 250 }
    } while (!$ready -and (Get-Date) -lt $deadline)
    if (!$ready) { throw 'Cat Disk window did not open' }

    $previousDpi = [SmokeWindow]::SetThreadDpiAwarenessContext([IntPtr](-4))
    try {
        $width = [Math]::Min(1140, [SmokeWindow]::GetSystemMetrics(0) - 40)
        $height = [Math]::Min(850, [SmokeWindow]::GetSystemMetrics(1) - 60)
        if ($width -lt 900 -or $height -lt 650) { throw "The smoke desktop is too small: $width x $height" }
        if (![SmokeWindow]::SetWindowPos($window, [IntPtr]::Zero, 20, 20, $width, $height, 0x44)) {
            throw 'Could not position the Cat Disk window'
        }
        [void][SmokeWindow]::SetForegroundWindow($window)
        $rect = [SmokeWindow+Rect]::new()
        $point = [SmokeWindow+Point]::new()
        if (![SmokeWindow]::GetClientRect($window, [ref]$rect) -or
            ![SmokeWindow]::ClientToScreen($window, [ref]$point)) {
            throw 'Could not read the Cat Disk client area'
        }
        return $point.X, $point.Y, $rect.Right, $rect.Bottom
    } finally {
        if ($previousDpi -ne [IntPtr]::Zero) {
            [void][SmokeWindow]::SetThreadDpiAwarenessContext($previousDpi)
        }
    }
}

function Test-InstalledApp([string]$Action) {
    $startup = @{
        FilePath = $Launcher
        PassThru = $true
        RedirectStandardOutput = (Join-Path $logs "$Action-app.stdout.log")
        RedirectStandardError = (Join-Path $logs "$Action-app.stderr.log")
    }
    $app = Start-Process @startup
    try {
        $geometry = Get-SmokeGeometry $app
        $runtime = (Join-Path (Split-Path -Parent $Launcher) 'runtime') + '\'
        $jvm = $app.Modules | Where-Object { $_.ModuleName -eq 'jvm.dll' } | Select-Object -First 1
        if ($null -eq $jvm -or !$jvm.FileName.StartsWith($runtime, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'The installed Cat Disk process did not load its bundled JVM'
        }
        Write-Output "Installed launcher loaded its bundled JVM version $($jvm.FileVersionInfo.ProductVersion)"
        Write-Output "Client area: $($geometry -join ', ')"
        Invoke-Smoke $Action $geometry
    } finally {
        $app.Refresh()
        if (!$app.HasExited -and (!$app.CloseMainWindow() -or !$app.WaitForExit(15000))) {
            Stop-Process -Id $app.Id -ErrorAction SilentlyContinue
            $app.WaitForExit()
        }
    }
}

Invoke-Smoke 'seed' @()
Test-InstalledApp 'exercise'
Test-InstalledApp 'verify-restart'
