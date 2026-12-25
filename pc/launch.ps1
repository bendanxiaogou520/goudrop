param([switch]$NoBrowser)

$ErrorActionPreference = 'SilentlyContinue'

$nodeCmd = Get-Command node -ErrorAction SilentlyContinue
$nodeExe = if ($nodeCmd) { $nodeCmd.Source } elseif (Test-Path 'C:\Program Files\nodejs\node.exe') { 'C:\Program Files\nodejs\node.exe' } else { 'node.exe' }
$serverJs = Join-Path $PSScriptRoot 'server.mjs'
$url = 'http://127.0.0.1:19876'

function Test-LocalPort {
    param([int]$Port = 19876)
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $task = $client.ConnectAsync('127.0.0.1', $Port)
        if ($task.Wait(300) -and $client.Connected) {
            return $true
        }
        return $false
    } catch {
        return $false
    } finally {
        try { $client.Close() } catch {}
    }
}

if (-not (Test-LocalPort -Port 19876)) {
    Start-Process -FilePath $nodeExe -ArgumentList "`"$serverJs`"" -WorkingDirectory $PSScriptRoot -WindowStyle Hidden
    for ($i = 0; $i -lt 30; $i++) {
        Start-Sleep -Milliseconds 200
        if (Test-LocalPort -Port 19876) { break }
    }
}

if (-not $NoBrowser) {
    Start-Process $url
}
