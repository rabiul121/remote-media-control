$ErrorActionPreference = 'Stop'
try {
    $script:trayMutex = [System.Threading.Mutex]::new($false, 'Local\RemoteDeckTray')
    if (-not $script:trayMutex.WaitOne(0)) { exit }
} catch [System.Threading.AbandonedMutexException] { }
Add-Type -AssemblyName System.Windows.Forms
Add-Type -AssemblyName System.Drawing

$root = Split-Path -Parent $MyInvocation.MyCommand.Path
$node = (Get-Command node.exe -ErrorAction Stop).Source
# Keep the tray's loopback URLs aligned with the listener configuration.
$script:port = if ($env:PORT -match '^\d{1,5}$' -and [int]$env:PORT -ge 1 -and [int]$env:PORT -le 65535) { [int]$env:PORT } else { 8765 }
$script:setupPort = if ($env:SETUP_PORT -match '^\d{1,5}$' -and [int]$env:SETUP_PORT -ge 1 -and [int]$env:SETUP_PORT -le 65535) { [int]$env:SETUP_PORT } else { $script:port + 1 }
$script:failures = 0
$script:retryAt = $null
$script:exitHandled = $false
$script:startedAt = Get-Date
$logDir = Join-Path $env:LOCALAPPDATA 'RemoteMediaControl'
$log = Join-Path $logDir 'listener.log'
$pidFile = Join-Path $logDir 'listener.pid'
New-Item -ItemType Directory -Force -Path $logDir | Out-Null

function Start-Listener {
    if ($script:listener -and -not $script:listener.HasExited) { return }
    $script:exitHandled = $false
    $script:retryAt = $null
    $script:startedAt = Get-Date
    $script:listener = Start-Process -FilePath $node -ArgumentList @('server.js') -WorkingDirectory $root -WindowStyle Hidden -PassThru -RedirectStandardOutput $log -RedirectStandardError (Join-Path $logDir 'listener-error.log')
    Set-Content -LiteralPath $pidFile -Value $script:listener.Id -NoNewline
    $script:icon.Text = 'RemoteDeck: starting'
}
$script:icon = New-Object System.Windows.Forms.NotifyIcon
$logoPath = Join-Path $root 'assets\remote-media.ico'
if (Test-Path -LiteralPath $logoPath) { $script:icon.Icon = New-Object System.Drawing.Icon($logoPath) } else { $script:icon.Icon = [System.Drawing.SystemIcons]::Application }
$script:icon.Text = 'RemoteDeck'
$script:icon.Visible = $true
$menu = New-Object System.Windows.Forms.ContextMenuStrip
$setup = $menu.Items.Add('Set / change phone passcode')
$setup.Add_Click({ Start-Process "http://127.0.0.1:$($script:setupPort)/passcode" })
$open = $menu.Items.Add('Open remote on this PC')
$open.Add_Click({ Start-Process "http://127.0.0.1:$($script:setupPort)/" })
$restart = $menu.Items.Add('Restart listener')
$restart.Add_Click({ if($script:listener -and -not $script:listener.HasExited){Stop-Process -Id $script:listener.Id -Force}; Start-Sleep -Milliseconds 300; $script:failures = 0; Start-Listener })
$menu.Items.Add('-') | Out-Null
$exit = $menu.Items.Add('Exit')
$exit.Add_Click({ $script:timer.Stop();if($script:listener -and -not $script:listener.HasExited){Stop-Process -Id $script:listener.Id -Force};Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue;$script:icon.Visible=$false;$script:icon.Dispose();[System.Windows.Forms.Application]::Exit() })
$script:icon.ContextMenuStrip = $menu
$script:icon.Add_DoubleClick({ Start-Process "http://127.0.0.1:$($script:setupPort)/" })
$script:timer = New-Object System.Windows.Forms.Timer
$script:timer.Interval = 2500
$script:timer.Add_Tick({
    if ($script:listener -and -not $script:listener.HasExited) { return }
    if ($script:listener -and -not $script:exitHandled) {
        # First time we notice this exit: a run shorter than 10 s counts as a failure and delays the next try (2, 4, 8 ... 60 s).
        $script:exitHandled = $true
        if (((Get-Date) - $script:startedAt).TotalSeconds -lt 10) { $script:failures++ } else { $script:failures = 0 }
        $script:retryAt = (Get-Date).AddSeconds([math]::Min(60, [math]::Pow(2, $script:failures)))
        if ($script:failures -ge 2) { $script:icon.Text = 'RemoteDeck: listener keeps stopping' }
    }
    if ($script:retryAt -and (Get-Date) -lt $script:retryAt) { return }
    Start-Listener
})
Start-Listener
$script:timer.Start()
[System.Windows.Forms.Application]::Run()
