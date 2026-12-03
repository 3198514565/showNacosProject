<#
.SYNOPSIS
  One-click start for local Redis and Nacos (standalone mode).
.DESCRIPTION
  - Nacos: resolves via -NacosHome param, env NACOS_HOME, then auto-discovery.
           Default discovery includes E:\develop\nacos\nacos and the
           showcase-tools cache. Runs bin\startup.cmd -m standalone
           (embedded derby, no MySQL required).
  - Redis: resolves via -RedisHome param, env REDIS_HOME, redis-server in PATH,
           then auto-discovery (E:\develop\redis\Redis-x64-5.0.14.1 etc.).
           If still missing, pass -InstallRedisIfMissing to download a portable
           Windows build (tporadowski) into the user cache and start it.
.PARAMETER NacosHome
  Nacos install dir (must contain bin\startup.cmd).
.PARAMETER RedisHome
  Redis dir (must contain redis-server.exe).
.PARAMETER InstallRedisIfMissing
  Auto-download and start portable Redis when none is found locally.
.PARAMETER RedisPort
  Redis port, default 6379.
.PARAMETER NacosPort
  Nacos port, default 8848.
.PARAMETER NoVerify
  Skip port reachability checks.
.EXAMPLE
  .\start-redis-nacos.ps1
  Starts whatever is found; missing Redis prints a hint.
.EXAMPLE
  .\start-redis-nacos.ps1 -InstallRedisIfMissing
  Starts Nacos; downloads and starts portable Redis if missing.
#>
[CmdletBinding()]
param(
    [string]$NacosHome,
    [string]$RedisHome,
    [switch]$InstallRedisIfMissing,
    [int]$RedisPort = 6379,
    [int]$NacosPort = 8848,
    [switch]$NoVerify
)

$ErrorActionPreference = 'Stop'

function Write-Step($msg)  { Write-Host ""; Write-Host "==> $msg" -ForegroundColor Cyan }
function Write-Ok($msg)    { Write-Host "[OK]   $msg" -ForegroundColor Green }
function Write-Warn($msg)  { Write-Host "[WARN] $msg" -ForegroundColor Yellow }
function Write-Err($msg)   { Write-Host "[ERR]  $msg" -ForegroundColor Red }

# Is a given port currently listening? Uses a real TCP handshake (most reliable).
function Test-PortListening([int]$port) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $iar = $client.BeginConnect('127.0.0.1', $port, $null, $null)
        $ok = $iar.AsyncWaitHandle.WaitOne(800, $false)
        if ($ok -and $client.Connected) { return $true }
    } catch {
        return $false
    } finally {
        $client.Close()
    }
    return $false
}

# Wait up to 90s for a port to start listening.
function Wait-Port([int]$port, [string]$name) {
    if ($NoVerify) { return $true }
    Write-Host "    Waiting for $name port $port ..." -NoNewline
    for ($i = 0; $i -lt 90; $i++) {
        if (Test-PortListening $port) { Write-Host " ready" -ForegroundColor Green; return $true }
        Start-Sleep -Seconds 1
        Write-Host "." -NoNewline
    }
    Write-Host " timeout" -ForegroundColor Red
    return $false
}

# Launch a process in the background (hidden window), logging stdout/stderr to files.
# Returns the process object. Non-blocking; works in both interactive and headless sessions.
function Start-Background([string]$exe, [string]$argList, [string]$workdir, [string]$logPrefix) {
    $out = "$logPrefix.out.log"
    $err = "$logPrefix.err.log"
    $params = @{
        FilePath               = $exe
        RedirectStandardOutput = $out
        RedirectStandardError  = $err
        PassThru               = $true
        WindowStyle            = 'Hidden'
    }
    if ($workdir -and (Test-Path $workdir)) { $params.WorkingDirectory = $workdir }
    if ($argList) { $params.ArgumentList = $argList }
    return Start-Process @params
}

# ============ 1. Start Nacos ============
Write-Step "Check / Start Nacos"

if (-not $NacosHome) { $NacosHome = $env:NACOS_HOME }
if (-not $NacosHome) {
    $candidates = @(
        'E:\develop\nacos\nacos',
        'E:\develop\nacos',
        (Join-Path $env:USERPROFILE '.cache\showcase-tools\nacos-dist\nacos'),
        'D:\Nacos', 'D:\nacos', 'C:\Nacos', 'C:\nacos'
    )
    foreach ($c in $candidates) {
        if ($c -and (Test-Path (Join-Path $c 'bin\startup.cmd'))) { $NacosHome = $c; break }
    }
}

if (Test-PortListening $NacosPort) {
    Write-Ok "Nacos already running (port $NacosPort listening), skipped"
} elseif ($NacosHome -and (Test-Path (Join-Path $NacosHome 'bin\startup.cmd'))) {
    Write-Host "    Nacos home: $NacosHome"
    $startup = Join-Path $NacosHome 'bin\startup.cmd'
    Start-Background -exe 'cmd.exe' -argList "/c `"$startup`" -m standalone" -workdir (Join-Path $NacosHome 'bin') -logPrefix (Join-Path $env:TEMP 'nacos-start') | Out-Null
    if (Wait-Port $NacosPort 'Nacos') {
        Write-Ok "Nacos started: http://127.0.0.1:$NacosPort/nacos"
    } else {
        Write-Warn "Nacos port not ready in 90s. Check log: $NacosHome\logs\nacos.log (port in use / JDK mismatch?)"
    }
} else {
    Write-Err "Nacos not found. Pass -NacosHome <dir> or set env NACOS_HOME."
    Write-Host "    Expected layout: <NacosHome>\bin\startup.cmd" -ForegroundColor DarkGray
}

# ============ 2. Start Redis ============
Write-Step "Check / Start Redis"

# 2.1 Resolve redis-server.exe
if (-not $RedisHome) { $RedisHome = $env:REDIS_HOME }
$redisExe = $null
if ($RedisHome -and (Test-Path (Join-Path $RedisHome 'redis-server.exe'))) {
    $redisExe = Join-Path $RedisHome 'redis-server.exe'
} else {
    $cmd = Get-Command redis-server -ErrorAction SilentlyContinue
    if ($cmd) { $redisExe = $cmd.Source }
}
if (-not $redisExe) {
    $candidates = @(
        'E:\develop\redis\Redis-x64-5.0.14.1',
        'E:\develop\redis',
        (Join-Path $env:USERPROFILE '.cache\showcase-tools\redis'),
        'C:\Redis', 'D:\Redis', 'C:\Program Files\Redis'
    )
    foreach ($c in $candidates) {
        $p = Join-Path $c 'redis-server.exe'
        if (Test-Path $p) { $redisExe = $p; break }
    }
}

# 2.2 Already listening -> skip
if (Test-PortListening $RedisPort) {
    Write-Ok "Redis already running (port $RedisPort listening), skipped"
}
# 2.3 Found exe -> start
elseif ($redisExe) {
    Write-Host "    redis-server: $redisExe"
    $redisDir = Split-Path $redisExe -Parent
    $conf = Join-Path $redisDir 'redis.windows.conf'
    $argList = if (Test-Path $conf) { $conf } else { '' }
    Start-Background -exe $redisExe -argList $argList -workdir $redisDir -logPrefix (Join-Path $redisDir 'redis-server') | Out-Null
    if (Wait-Port $RedisPort 'Redis') {
        Write-Ok "Redis started: 127.0.0.1:$RedisPort"
    } else {
        Write-Warn "Redis port not ready in 90s. Check log: $redisDir\redis-server.out.log"
    }
}
# 2.4 Not found, auto-install requested -> download portable build
elseif ($InstallRedisIfMissing) {
    Write-Host "    Redis not found, downloading portable build (tporadowski) ..." -ForegroundColor Yellow
    $cacheRoot = Join-Path $env:USERPROFILE '.cache\showcase-tools\redis'
    $zipPath   = Join-Path $env:TEMP 'Redis-x64-portable.zip'
    $url = 'https://github.com/tporadowski/redis/releases/download/v5.0.14.1/Redis-x64-5.0.14.1.zip'

    New-Item -ItemType Directory -Force -Path $cacheRoot | Out-Null
    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
        Invoke-WebRequest -Uri $url -OutFile $zipPath -UseBasicParsing -TimeoutSec 120
        Write-Ok "Downloaded, extracting to $cacheRoot"
        Expand-Archive -Path $zipPath -DestinationPath $cacheRoot -Force
        $redisExe = Join-Path $cacheRoot 'redis-server.exe'
        if (-not (Test-Path $redisExe)) { throw "redis-server.exe not found after extraction" }
        Start-Background -exe $redisExe -argList '' -workdir $cacheRoot -logPrefix (Join-Path $cacheRoot 'redis-server') | Out-Null
        if (Wait-Port $RedisPort 'Redis') {
            Write-Ok "Redis started: 127.0.0.1:$RedisPort"
        } else {
            Write-Warn "Redis port not ready in 90s. Check log: $cacheRoot\redis-server.out.log"
        }
    } catch {
        Write-Err "Redis auto-download failed: $($_.Exception.Message)"
        Write-Host "    Manual download: $url" -ForegroundColor DarkGray
        Write-Host "    Then run: .\start-redis-nacos.ps1 -RedisHome <extracted_dir>" -ForegroundColor DarkGray
    } finally {
        if (Test-Path $zipPath) { Remove-Item $zipPath -Force -ErrorAction SilentlyContinue }
    }
}
# 2.5 Not found, no install flag -> hint only
else {
    Write-Warn "Redis not found, skipped."
    Write-Host "    Redis is not installed. To enable it:" -ForegroundColor DarkGray
    Write-Host "      Option 1 (recommended, no install): .\start-redis-nacos.ps1 -InstallRedisIfMissing" -ForegroundColor DarkGray
    Write-Host "      Option 2: install Redis, then pass -RedisHome <dir> or set env REDIS_HOME" -ForegroundColor DarkGray
}

Write-Step "Done"
Write-Host "  Nacos console: http://127.0.0.1:$NacosPort/nacos  (default user/pass: nacos / nacos, if auth enabled)" -ForegroundColor White
