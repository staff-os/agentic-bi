<#
.SYNOPSIS
  One-click local launcher for agentic-bi (backend + frontend, dev demo mode).

.DESCRIPTION
  Checks JDK 21+ and Node 24+, builds the backend JAR and installs frontend
  dependencies on first run, starts Spring Boot (dev profile with built-in H2
  demo warehouse) and Vite dev server, and stops both cleanly on Ctrl+C.

.EXAMPLE
  .\scripts\start.ps1
  .\scripts\start.ps1 -Rebuild
  .\scripts\start.ps1 -NoBrowser
#>
[CmdletBinding()]
param(
    [switch]$Rebuild,
    [switch]$NoBrowser,
    [switch]$BackendOnly,
    [int]$BackendPort = 8080,
    [int]$FrontendPort = 5173
)

$ErrorActionPreference = 'Stop'
$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$BackendDir = Join-Path $RepoRoot 'backend'
$JarPath = Join-Path $BackendDir 'bi-app\target\bi-app.jar'
$WebDir = Join-Path $RepoRoot 'frontend'
$BackendLog = Join-Path $RepoRoot '.server.log'
$BackendErrLog = Join-Path $RepoRoot '.server-err.log'

function Write-Step([string]$Message) {
    Write-Host "==> $Message" -ForegroundColor Cyan
}

function Assert-Command([string]$Name, [string]$Hint) {
    if (-not (Get-Command $Name -ErrorAction SilentlyContinue)) {
        throw "Missing required tool '$Name'. $Hint"
    }
}

function Get-JavaMajorVersion {
    $verOut = & java -version 2>&1 | Select-Object -First 1
    if ($verOut -match '"(\d+)') {
        return [int]$Matches[1]
    }
    return 0
}

function Get-NodeMajorVersion {
    $verOut = (& node -v 2>&1).Trim()
    if ($verOut -match '^v(\d+)') {
        return [int]$Matches[1]
    }
    return 0
}

Write-Step 'Checking toolchain (JDK 21+, Node 24+)'
Assert-Command 'java' 'Please install JDK 21 or newer (https://adoptium.net/).'
$javaMajor = Get-JavaMajorVersion
if ($javaMajor -lt 21) {
    throw "JDK 21+ is required (detected Java $javaMajor)."
}

if (-not $BackendOnly) {
    Assert-Command 'node' 'Please install Node.js 24+ (https://nodejs.org/).'
    Assert-Command 'npm' 'Please install Node.js 24+ (includes npm).'
    $nodeMajor = Get-NodeMajorVersion
    if ($nodeMajor -lt 24) {
        Write-Warning "Node.js 24+ is recommended (detected v$nodeMajor). Continuing anyway..."
    }
}

if ($Rebuild -or -not (Test-Path $JarPath)) {
    Write-Step 'Building backend JAR (first run or -Rebuild)'
    Push-Location $BackendDir
    try {
        & (Join-Path $BackendDir 'mvnw.cmd') -q install -DskipTests '-Dquality.skip=true'
        if ($LASTEXITCODE -ne 0) {
            throw "Maven build failed with exit code $LASTEXITCODE."
        }
    } finally {
        Pop-Location
    }
}

if (-not $BackendOnly -and -not (Test-Path (Join-Path $WebDir 'node_modules'))) {
    Write-Step 'Installing frontend dependencies (frontend)'
    Push-Location $WebDir
    try {
        & npm install
        if ($LASTEXITCODE -ne 0) {
            throw "npm install failed with exit code $LASTEXITCODE."
        }
    } finally {
        Pop-Location
    }
}

$backendProc = $null
$frontendProc = $null

try {
    Write-Step "Starting backend on http://localhost:$BackendPort (profile: dev)"
    $javaArgs = @(
        '-jar', $JarPath,
        '--spring.profiles.active=dev',
        "--server.port=$BackendPort"
    )
    $backendProc = Start-Process -FilePath 'java' `
        -ArgumentList $javaArgs `
        -WorkingDirectory $RepoRoot `
        -RedirectStandardOutput $BackendLog `
        -RedirectStandardError $BackendErrLog `
        -NoNewWindow `
        -PassThru

    $healthUrl = "http://127.0.0.1:$BackendPort/actuator/health"
    $ready = $false
    for ($i = 0; $i -lt 90; $i++) {
        if ($backendProc.HasExited) {
            Write-Host (Get-Content $BackendLog -Tail 40 -ErrorAction SilentlyContinue) -ForegroundColor Red
            Write-Host (Get-Content $BackendErrLog -Tail 40 -ErrorAction SilentlyContinue) -ForegroundColor Red
            throw "Backend exited prematurely with code $($backendProc.ExitCode)."
        }
        try {
            $resp = Invoke-WebRequest -Uri $healthUrl -UseBasicParsing -TimeoutSec 2
            if ($resp.StatusCode -eq 200) {
                $ready = $true
                break
            }
        } catch {
            Start-Sleep -Seconds 1
        }
    }

    if (-not $ready) {
        throw "Backend did not become healthy within 90s. Check $BackendLog."
    }

    $appUrl = if ($BackendOnly) { "http://localhost:$BackendPort" } else { "http://localhost:$FrontendPort" }

    if (-not $BackendOnly) {
        Write-Step "Starting frontend on http://localhost:$FrontendPort"
        $npmInfo = Get-Command npm.cmd -ErrorAction SilentlyContinue
        $npmCmd = if ($npmInfo) { $npmInfo.Source } else { 'npm' }
        $frontendProc = Start-Process -FilePath $npmCmd `
            -ArgumentList @('run', 'dev', '--', '--port', "$FrontendPort", '--strictPort') `
            -WorkingDirectory $WebDir `
            -NoNewWindow `
            -PassThru
        Start-Sleep -Seconds 2
    }

    Write-Host ''
    Write-Host '============================================================' -ForegroundColor Green
    Write-Host "  agentic-bi is running!" -ForegroundColor Green
    Write-Host "  Web UI : $appUrl" -ForegroundColor White
    Write-Host "  API    : http://localhost:$BackendPort" -ForegroundColor White
    Write-Host "  Logs   : $BackendLog" -ForegroundColor DarkGray
    Write-Host ''
    Write-Host '  Demo accounts (one-click sign-in):' -ForegroundColor Yellow
    Write-Host '    alice  - East China Analyst (row scope: area=华东)'
    Write-Host '    bob    - South China Analyst (row scope: area=华南)'
    Write-Host '    sam    - Data Steward (all regions, modeling, SQL, governance)'
    Write-Host '    ada    - Platform Admin (data permissions & full access)'
    Write-Host '    guest  - Viewer (read-only, clearance 0)'
    Write-Host ''
    Write-Host '  Try asking:' -ForegroundColor Yellow
    Write-Host '    - 上周各大区GMV'
    Write-Host '    - 为什么上周华东GMV下滑了'
    Write-Host '    - 华东一区就是华东'
    Write-Host ''
    Write-Host '  Press Ctrl+C to stop both services.' -ForegroundColor DarkGray
    Write-Host '============================================================' -ForegroundColor Green
    Write-Host ''

    if (-not $NoBrowser -and -not $BackendOnly) {
        Start-Process $appUrl
    }

    if ($BackendOnly) {
        Wait-Process -Id $backendProc.Id
    } else {
        while (-not $backendProc.HasExited -and -not $frontendProc.HasExited) {
            Start-Sleep -Milliseconds 500
        }
    }
} finally {
    Write-Host ''
    Write-Step 'Stopping agentic-bi services...'
    if ($frontendProc -and -not $frontendProc.HasExited) {
        try { taskkill /PID $frontendProc.Id /T /F 2>$null | Out-Null } catch {}
    }
    if ($backendProc -and -not $backendProc.HasExited) {
        try { Stop-Process -Id $backendProc.Id -Force -ErrorAction SilentlyContinue } catch {}
    }
}
