param(
    [Parameter(Mandatory = $true)][string]$Launcher,
    [Parameter(Mandatory = $true)][string]$ClassPath
)

$ErrorActionPreference = 'Stop'
$logs = $env:CAT_DISK_CI_OUTPUT

Add-Type @'
using System;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Text;

public static class SmokeWindow {
    [StructLayout(LayoutKind.Sequential)]
    public struct Rect { public int Left, Top, Right, Bottom; }
    [StructLayout(LayoutKind.Sequential)]
    public struct Point { public int X, Y; }

    public sealed class Window {
        public IntPtr Handle;
        public uint OwnerId;
        public string Title;
        public bool Visible;
        public Rect Client;
    }

    private delegate bool EnumWindowsProc(IntPtr window, IntPtr parameter);

    [DllImport("user32.dll")]
    private static extern bool EnumWindows(EnumWindowsProc callback, IntPtr parameter);
    [DllImport("user32.dll")]
    private static extern uint GetWindowThreadProcessId(IntPtr window, out uint ownerId);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern int GetWindowText(IntPtr window, StringBuilder title, int maxLength);
    [DllImport("user32.dll")]
    private static extern bool IsWindowVisible(IntPtr window);
    [DllImport("user32.dll")]
    public static extern bool PostMessage(IntPtr window, uint message, IntPtr wparam, IntPtr lparam);

    public static Window[] Find(uint[] ownerIds) {
        var ids = new HashSet<uint>(ownerIds);
        var windows = new List<Window>();
        EnumWindows((handle, _) => {
            GetWindowThreadProcessId(handle, out uint ownerId);
            if (!ids.Contains(ownerId)) return true;
            var title = new StringBuilder(256);
            GetWindowText(handle, title, title.Capacity);
            GetClientRect(handle, out Rect client);
            windows.Add(new Window {
                Handle = handle, OwnerId = ownerId, Title = title.ToString(),
                Visible = IsWindowVisible(handle), Client = client
            });
            return true;
        }, IntPtr.Zero);
        return windows.ToArray();
    }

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

function Find-SmokeWindow([System.Diagnostics.Process]$App, [string]$Log) {
    $runner = Get-Process -Id $PID
    $desktop = "$([SmokeWindow]::GetSystemMetrics(0)) x $([SmokeWindow]::GetSystemMetrics(1))"
    "Runner session=$($runner.SessionId) interactive=$([Environment]::UserInteractive) desktop=$desktop" |
        Set-Content -LiteralPath $Log
    $deadline = (Get-Date).AddSeconds(60)
    $previous = ''
    do {
        $App.Refresh()
        if ($App.HasExited) { throw "Cat Disk exited before opening a window with code $($App.ExitCode)" }
        $children = @(Get-CimInstance -ClassName Win32_Process -Property ProcessId,SessionId,Name `
            -Filter "ParentProcessId = $($App.Id) AND Name = 'Cat Disk.exe'")
        $ids = @($App.Id) + @($children | ForEach-Object ProcessId)
        $windows = [SmokeWindow]::Find([uint[]]$ids)
        $state = @("Launcher pid=$($App.Id) session=$($App.SessionId) title='$($App.MainWindowTitle)'")
        $state += $children | ForEach-Object { "Child pid=$($_.ProcessId) session=$($_.SessionId) name=$($_.Name)" }
        $state += $windows | ForEach-Object {
            "Window pid=$($_.OwnerId) handle=$($_.Handle) visible=$($_.Visible) " +
                "client=$($_.Client.Right)x$($_.Client.Bottom) title='$($_.Title)'"
        }
        $summary = $state -join [Environment]::NewLine
        if ($summary -ne $previous) {
            Add-Content -LiteralPath $Log -Value $summary
            $previous = $summary
        }
        $window = $windows | Where-Object { $_.Visible -and $_.Title -eq 'Cat Disk' } |
            Sort-Object { [long]$_.Client.Right * $_.Client.Bottom } -Descending | Select-Object -First 1
        if ($null -ne $window) { return $window }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    throw 'The launcher and its child did not expose a visible Cat Disk window. See the window diagnostics.'
}

function Get-SmokeGeometry([IntPtr]$Window, [string]$Log) {
    $previousDpi = [SmokeWindow]::SetThreadDpiAwarenessContext([IntPtr](-4))
    try {
        $width = [Math]::Min(1140, [SmokeWindow]::GetSystemMetrics(0) - 40)
        $height = [Math]::Min(850, [SmokeWindow]::GetSystemMetrics(1) - 60)
        if ($width -lt 900 -or $height -lt 650) { throw "The smoke desktop is too small: $width x $height" }
        if (![SmokeWindow]::SetWindowPos($Window, [IntPtr]::Zero, 20, 20, $width, $height, 0x40)) {
            throw 'Could not position the Cat Disk window'
        }
        $foreground = [SmokeWindow]::SetForegroundWindow($Window)
        Add-Content -LiteralPath $Log -Value "SetForegroundWindow returned $foreground"
        $rect = [SmokeWindow+Rect]::new()
        $point = [SmokeWindow+Point]::new()
        if (![SmokeWindow]::GetClientRect($Window, [ref]$rect) -or
            ![SmokeWindow]::ClientToScreen($Window, [ref]$point)) {
            throw 'Could not read the Cat Disk client area'
        }
        $geometry = $point.X, $point.Y, $rect.Right, $rect.Bottom
        Add-Content -LiteralPath $Log -Value "Client area: $($geometry -join ', ')"
        return $geometry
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
    $window = $null
    $windowLog = Join-Path $logs "$Action-windows.log"
    try {
        $window = Find-SmokeWindow $app $windowLog
        $owner = Get-Process -Id $window.OwnerId
        $runtime = (Join-Path (Split-Path -Parent $Launcher) 'runtime') + '\'
        $jvm = $owner.Modules | Where-Object { $_.ModuleName -eq 'jvm.dll' } | Select-Object -First 1
        if ($null -eq $jvm -or !$jvm.FileName.StartsWith($runtime, [StringComparison]::OrdinalIgnoreCase)) {
            throw 'The installed Cat Disk process did not load its bundled JVM'
        }
        Write-Output "Installed launcher window PID $($owner.Id) loaded bundled JVM $($jvm.FileVersionInfo.ProductVersion)"
        $geometry = Get-SmokeGeometry $window.Handle $windowLog
        Write-Output "Client area: $($geometry -join ', ')"
        Invoke-Smoke $Action $geometry
    } catch {
        if (Test-Path -LiteralPath $windowLog) { Get-Content -LiteralPath $windowLog | Write-Host }
        throw
    } finally {
        $app.Refresh()
        if (!$app.HasExited) {
            if ($null -ne $window) {
                [void][SmokeWindow]::PostMessage($window.Handle, 0x10, [IntPtr]::Zero, [IntPtr]::Zero)
            }
            if ($null -eq $window -or !$app.WaitForExit(15000)) {
                Stop-Process -Id $app.Id -ErrorAction SilentlyContinue
                $app.WaitForExit()
            }
        }
    }
}

Invoke-Smoke 'seed' @()
Test-InstalledApp 'exercise'
Test-InstalledApp 'verify-restart'
