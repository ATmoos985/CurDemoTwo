<#
.SYNOPSIS
    CurDemoTwo 跨设备求解器环境一键初始化与一致性校验脚本（Windows PowerShell）。
.DESCRIPTION
    幂等创建/校准项目根目录下的隔离虚拟环境 .venv-solver/，按 scripts/solver-python-requirements.txt
    精确锁定 numpy 与 scipy 版本，执行 HiGHS LP/MIP 实测冒烟，并打印完整跨机环境指纹报告。
.PARAMETER CheckOnly
    纯体检模式：不创建或修改 .venv-solver/，仅校验依赖版本、HiGHS 可用性并输出指纹报告。
.PARAMETER ForceRecreate
    强制删除并重建 .venv-solver/（与 -CheckOnly 互斥）。
.PARAMETER PythonPath
    可选：显式指定用于创建虚拟环境的宿主机 Python 可执行文件路径（要求 >= 3.11）。
.PARAMETER PipIndexUrl
    可选：自定义 PyPI 镜像地址（如 https://pypi.tuna.tsinghua.edu.cn/simple），默认遵循 PIP_INDEX_URL 或官方源。
#>
[CmdletBinding()]
param(
    [switch]$CheckOnly,
    [switch]$ForceRecreate,
    [string]$PythonPath = "",
    [string]$PipIndexUrl = ""
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

if ($CheckOnly -and $ForceRecreate) {
    Write-Error "参数冲突：-CheckOnly 与 -ForceRecreate 不能同时指定。"
    exit 2
}

$RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$VenvDir = Join-Path $RepoRoot '.venv-solver'
$VenvPython = Join-Path $VenvDir 'Scripts\python.exe'
$ReqFile = Join-Path $RepoRoot 'scripts\solver-python-requirements.txt'
$DataSolverDir = Join-Path $RepoRoot 'data\solver'

if (-not (Test-Path -LiteralPath $ReqFile)) {
    Write-Error "缺少依赖锁定清单：$ReqFile"
    exit 1
}

function Invoke-CommandCapture {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string[]]$Arguments = @()
    )
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = & $FilePath @Arguments 2>&1
        $code = $LASTEXITCODE
        $text = ($output | ForEach-Object { $_.ToString() }) -join "`n"
        return [PSCustomObject]@{
            ExitCode = if ($null -eq $code) { 0 } else { [int]$code }
            Output   = $text.Trim()
        }
    } catch {
        return [PSCustomObject]@{
            ExitCode = -1
            Output   = $_.Exception.Message
        }
    } finally {
        $ErrorActionPreference = $prevPref
    }
}

function Parse-LockedRequirements {
    param([string]$Path)
    $map = @{}
    foreach ($rawLine in Get-Content -LiteralPath $Path -Encoding UTF8) {
        $line = $rawLine.Trim()
        if ([string]::IsNullOrWhiteSpace($line) -or $line.StartsWith('#')) {
            continue
        }
        if ($line -match '^([A-Za-z0-9_.\-]+)\s*==\s*([^\s;#]+)') {
            $map[$Matches[1].ToLowerInvariant()] = $Matches[2]
        }
    }
    return $map
}

function Invoke-PythonStdinCapture {
    param(
        [Parameter(Mandatory = $true)][string]$PythonExe,
        [Parameter(Mandatory = $true)][string]$Code
    )
    $prevPref = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $output = $Code | & $PythonExe - 2>&1
        $codeExit = $LASTEXITCODE
        $text = ($output | ForEach-Object { $_.ToString() }) -join "`n"
        return [PSCustomObject]@{
            ExitCode = if ($null -eq $codeExit) { 0 } else { [int]$codeExit }
            Output   = $text.Trim()
        }
    } catch {
        return [PSCustomObject]@{
            ExitCode = -1
            Output   = $_.Exception.Message
        }
    } finally {
        $ErrorActionPreference = $prevPref
    }
}

function Test-PythonCandidate {
    param([string]$ExePath)
    if ([string]::IsNullOrWhiteSpace($ExePath)) {
        return $null
    }
    if (-not (Test-Path -LiteralPath $ExePath -PathType Leaf)) {
        return $null
    }
    $probe = Invoke-CommandCapture -FilePath $ExePath -Arguments @(
        '-c',
        'import sys; v=sys.version_info; print(str(v[0])+chr(46)+str(v[1])+chr(46)+str(v[2])+chr(124)+sys.executable)'
    )
    if ($probe.ExitCode -ne 0 -or [string]::IsNullOrWhiteSpace($probe.Output)) {
        return $null
    }
    $lastLine = ($probe.Output -split "`r?`n")[-1].Trim()
    if ($lastLine -match '^(\d+)\.(\d+)\.(\d+)\|(.+)$') {
        $major = [int]$Matches[1]
        $minor = [int]$Matches[2]
        $ver = "$($Matches[1]).$($Matches[2]).$($Matches[3])"
        $realExe = $Matches[4].Trim()
        if ($major -gt 3 -or ($major -eq 3 -and $minor -ge 11)) {
            return [PSCustomObject]@{
                Version    = $ver
                Executable = $realExe
            }
        }
    }
    return $null
}

function Find-BasePython {
    param([string]$ExplicitPath)
    $candidates = New-Object System.Collections.Generic.List[string]
    if (-not [string]::IsNullOrWhiteSpace($ExplicitPath)) {
        $candidates.Add($ExplicitPath.Trim())
    } else {
        if (-not [string]::IsNullOrWhiteSpace($env:HIGHS_PYTHON_PATH)) {
            $candidates.Add($env:HIGHS_PYTHON_PATH.Trim())
        }
        $pyLauncher = Get-Command py.exe -ErrorAction SilentlyContinue
        if ($null -ne $pyLauncher) {
            foreach ($tag in @('-3.14', '-3.13', '-3.12', '-3.11', '-3')) {
                $r = Invoke-CommandCapture -FilePath $pyLauncher.Source -Arguments @($tag, '-c', 'import sys; print(sys.executable)')
                if ($r.ExitCode -eq 0 -and -not [string]::IsNullOrWhiteSpace($r.Output)) {
                    $resolved = ($r.Output -split "`r?`n")[-1].Trim()
                    if (-not [string]::IsNullOrWhiteSpace($resolved)) {
                        $candidates.Add($resolved)
                    }
                }
            }
        }
        foreach ($cmdName in @('python', 'python3')) {
            $found = Get-Command $cmdName -All -ErrorAction SilentlyContinue
            foreach ($item in $found) {
                if ($item.Source -and ($item.Source -notlike '*\WindowsApps\*')) {
                    $candidates.Add($item.Source)
                }
            }
        }
    }

    $seen = New-Object 'System.Collections.Generic.HashSet[string]' ([System.StringComparer]::OrdinalIgnoreCase)
    foreach ($cand in $candidates) {
        if ($seen.Add($cand)) {
            $info = Test-PythonCandidate -ExePath $cand
            if ($null -ne $info) {
                return $info
            }
        }
    }
    return $null
}

function Get-VenvPackageVersions {
    param([string]$PythonExe)
    $code = @'
import json, sys
res = {'python': sys.version.split()[0], 'executable': sys.executable, 'numpy': None, 'scipy': None}
for mod in ('numpy', 'scipy'):
    try:
        m = __import__(mod)
        res[mod] = getattr(m, '__version__', None)
    except Exception:
        res[mod] = None
print(json.dumps(res))
'@
    $r = Invoke-PythonStdinCapture -PythonExe $PythonExe -Code $code
    if ($r.ExitCode -ne 0 -or [string]::IsNullOrWhiteSpace($r.Output)) {
        return $null
    }
    $lastLine = ($r.Output -split "`r?`n")[-1].Trim()
    try {
        return $lastLine | ConvertFrom-Json
    } catch {
        return $null
    }
}

function Invoke-HighsSmokeProbe {
    param([string]$PythonExe)
    $code = @'
import sys, numpy as np
from scipy.optimize import linprog, milp, LinearConstraint, Bounds
lp = linprog([1.0], A_ub=[[-1.0]], b_ub=[-1.0], method='highs', options={'disp': True})
if not lp.success or abs(float(lp.x[0]) - 1.0) > 1e-6:
    print('SMOKE_ERROR: LP_FAILED', file=sys.stderr)
    sys.exit(2)
mip = milp(c=np.array([1.0]), integrality=np.array([1]), bounds=Bounds(0.0, np.inf),
           constraints=LinearConstraint(np.array([[1.0]]), np.array([1.5]), np.array([np.inf])),
           options={'disp': False, 'mip_rel_gap': 0.0})
if not mip.success or abs(float(mip.x[0]) - 2.0) > 1e-6:
    print('SMOKE_ERROR: MIP_FAILED', file=sys.stderr)
    sys.exit(3)
print('HIGHS_SMOKE_OK')
'@
    $r = Invoke-PythonStdinCapture -PythonExe $PythonExe -Code $code
    $highsVersion = "unknown"
    if ($r.Output -match 'Running HiGHS\s+([0-9]+\.[0-9]+\.[0-9]+(?:\s*\(git hash:\s*[^)]+\))?)') {
        $highsVersion = $Matches[1].Trim()
    }
    $ok = ($r.ExitCode -eq 0) -and ($r.Output -match 'HIGHS_SMOKE_OK')
    return [PSCustomObject]@{
        Success      = $ok
        HighsVersion = $highsVersion
        RawOutput    = $r.Output
    }
}

$locked = Parse-LockedRequirements -Path $ReqFile
$expectedNumpy = $locked['numpy']
$expectedScipy = $locked['scipy']
if ([string]::IsNullOrWhiteSpace($expectedNumpy) -or [string]::IsNullOrWhiteSpace($expectedScipy)) {
    Write-Error "scripts/solver-python-requirements.txt 必须精确锁定 numpy==... 与 scipy==..."
    exit 1
}

$issues = New-Object System.Collections.Generic.List[string]
$warnings = New-Object System.Collections.Generic.List[string]
$actionTaken = if ($CheckOnly) { "check-only" } else { "up-to-date" }

Write-Host "=== CurDemoTwo 求解器环境初始化与校验 (Windows) ===" -ForegroundColor Cyan
Write-Host "仓库根目录 : $RepoRoot"
Write-Host "锁定清单   : numpy==$expectedNumpy, scipy==$expectedScipy"

if (-not $CheckOnly) {
    if ($ForceRecreate -and (Test-Path -LiteralPath $VenvDir)) {
        Write-Host "[1/3] 强制重建：移除旧 .venv-solver/ ..." -ForegroundColor Yellow
        Remove-Item -LiteralPath $VenvDir -Recurse -Force
        $actionTaken = "recreated"
    }

    if (-not (Test-Path -LiteralPath $VenvPython -PathType Leaf)) {
        $basePy = Find-BasePython -ExplicitPath $PythonPath
        if ($null -eq $basePy) {
            $issues.Add("未找到 Python >= 3.11，请安装 Python 3.11~3.14 或通过 -PythonPath 指定路径。")
        } else {
            Write-Host "[1/3] 使用 $($basePy.Executable) (Python $($basePy.Version)) 创建 .venv-solver/ ..." -ForegroundColor Cyan
            $mk = Invoke-CommandCapture -FilePath $basePy.Executable -Arguments @('-m', 'venv', $VenvDir)
            if ($mk.ExitCode -ne 0) {
                $issues.Add("创建 .venv-solver 失败：$($mk.Output)")
            } else {
                $actionTaken = if ($actionTaken -eq "recreated") { "recreated" } else { "created" }
            }
        }
    }

    if ($issues.Count -eq 0 -and (Test-Path -LiteralPath $VenvPython -PathType Leaf)) {
        $cur = Get-VenvPackageVersions -PythonExe $VenvPython
        $needsInstall = ($null -eq $cur) -or ($cur.numpy -ne $expectedNumpy) -or ($cur.scipy -ne $expectedScipy)
        if ($needsInstall) {
            Write-Host "[2/3] 校准 .venv-solver 依赖至 numpy==$expectedNumpy, scipy==$expectedScipy ..." -ForegroundColor Cyan
            $pipArgs = @('-m', 'pip', 'install', '--disable-pip-version-check', '--no-input')
            if (-not [string]::IsNullOrWhiteSpace($PipIndexUrl)) {
                $pipArgs += @('-i', $PipIndexUrl.Trim())
            }
            $pipArgs += @('-r', $ReqFile)
            $inst = Invoke-CommandCapture -FilePath $VenvPython -Arguments $pipArgs
            if ($inst.ExitCode -ne 0) {
                $issues.Add("pip 安装锁定依赖失败：`n$($inst.Output)")
            } elseif ($actionTaken -eq "up-to-date") {
                $actionTaken = "calibrated"
            }
        } else {
            Write-Host "[2/3] .venv-solver 依赖已精确匹配锁定版本，跳过安装。" -ForegroundColor Green
        }
    }
}

# === 采集并校验完整环境指纹 ===
$venvExists = Test-Path -LiteralPath $VenvPython -PathType Leaf
$venvInfo = if ($venvExists) { Get-VenvPackageVersions -PythonExe $VenvPython } else { $null }
$smoke = if ($venvExists) { Invoke-HighsSmokeProbe -PythonExe $VenvPython } else { $null }

if (-not $venvExists) {
    $issues.Add("未找到校准环境：$VenvPython（请运行 .\scripts\init-solver-env.ps1 初始化）")
} elseif ($null -eq $venvInfo) {
    $issues.Add(".venv-solver Python 无法正常执行：$VenvPython")
} else {
    if ($venvInfo.numpy -ne $expectedNumpy) {
        $issues.Add("numpy 版本不一致：期望 $expectedNumpy，实际 $($venvInfo.numpy)")
    }
    if ($venvInfo.scipy -ne $expectedScipy) {
        $issues.Add("scipy 版本不一致：期望 $expectedScipy，实际 $($venvInfo.scipy)")
    }
    if ($null -eq $smoke -or -not $smoke.Success) {
        $issues.Add("HiGHS LP/MIP 冒烟验证失败：$($smoke.RawOutput)")
    }
}

# JDK 探测
$jdkText = "NOT FOUND"
$jdkMajor = 0
$javaCmd = Get-Command java -ErrorAction SilentlyContinue
if ($null -ne $javaCmd) {
    $jr = Invoke-CommandCapture -FilePath $javaCmd.Source -Arguments @('-version')
    if (-not [string]::IsNullOrWhiteSpace($jr.Output)) {
        $jdkText = ($jr.Output -split "`r?`n")[0].Trim()
        if ($jdkText -match '"(\d+)(?:\.\d+)*') {
            $jdkMajor = [int]$Matches[1]
        }
    }
}
if ($jdkMajor -ne 17) {
    $warnings.Add("推荐 JDK 17（pom.xml 目标版本），当前检测：$jdkText")
}

# Maven Wrapper 探测
$mvnwCmd = Join-Path $RepoRoot 'mvnw.cmd'
$mvnwSh = Join-Path $RepoRoot 'mvnw'
$mvnwProps = Join-Path $RepoRoot '.mvn\wrapper\maven-wrapper.properties'
$mvnwSummary = if (Test-Path -LiteralPath $mvnwCmd) { "present (mvnw.cmd)" } else { "MISSING" }
if (Test-Path -LiteralPath $mvnwProps) {
    $distLine = (Get-Content -LiteralPath $mvnwProps | Where-Object { $_ -match '^distributionUrl=' } | Select-Object -First 1)
    if ($distLine -match 'apache-maven-([0-9.]+)') {
        $mvnwSummary += " [Maven $($Matches[1])]"
    }
}

# Node 探测
$nodeText = "NOT FOUND"
$nodeCmd = Get-Command node -ErrorAction SilentlyContinue
if ($null -ne $nodeCmd) {
    $nr = Invoke-CommandCapture -FilePath $nodeCmd.Source -Arguments @('-v')
    if ($nr.ExitCode -eq 0) { $nodeText = $nr.Output }
}

# data/solver/ 状态探测
$localHighsExe = Join-Path $DataSolverDir 'highs.exe'
$localHighsStatus = "absent"
if (Test-Path -LiteralPath $localHighsExe -PathType Leaf) {
    $hv = Invoke-CommandCapture -FilePath $localHighsExe -Arguments @('--version')
    $hVer = "present"
    if ($hv.Output -match 'HiGHS version\s+([0-9]+\.[0-9]+\.[0-9]+)') {
        $hVer = "HiGHS $($Matches[1])"
    }
    $localHighsStatus = "present ($hVer, 仅兜底/显式 native 时启用)"
}
$otherSolvers = @()
foreach ($binName in @('cutkernel_guillotine.exe', 'cutkernel_irregular.exe', 'packingsolver_rectangleguillotine.exe', 'packingsolver_irregular.exe')) {
    if (Test-Path -LiteralPath (Join-Path $DataSolverDir $binName) -PathType Leaf) {
        $otherSolvers += $binName
    }
}
$otherSolversText = if ($otherSolvers.Count -gt 0) { $otherSolvers -join ', ' } else { 'none' }

# 预测 HighsProcessBridge 默认命中后端
$envBackend = if ([string]::IsNullOrWhiteSpace($env:HIGHS_BACKEND)) { "auto (default)" } else { $env:HIGHS_BACKEND.Trim() }
$envHighsPath = if ([string]::IsNullOrWhiteSpace($env:HIGHS_PATH)) { "<unset>" } else { $env:HIGHS_PATH.Trim() }
$envPyPath = if ([string]::IsNullOrWhiteSpace($env:HIGHS_PYTHON_PATH)) { "<unset>" } else { $env:HIGHS_PYTHON_PATH.Trim() }

$backendModeNorm = if ([string]::IsNullOrWhiteSpace($env:HIGHS_BACKEND)) { "auto" } else { $env:HIGHS_BACKEND.Trim().ToLowerInvariant() }
$predictedBackend = "unavailable"
if ($backendModeNorm -eq "scipy" -or $backendModeNorm -eq "highs-scipy") {
    $predictedBackend = if ($venvExists -and $null -ne $smoke -and $smoke.Success) { "highs-scipy (.venv-solver)" } else { "highs-scipy (system python fallback)" }
} elseif ($backendModeNorm -eq "native" -or $backendModeNorm -eq "highs-native") {
    $predictedBackend = if (-not [string]::IsNullOrWhiteSpace($env:HIGHS_PATH)) { "highs-native ($($env:HIGHS_PATH))" } elseif (Test-Path -LiteralPath $localHighsExe) { "highs-native (data/solver/highs.exe)" } else { "unavailable (native forced but binary missing)" }
} else {
    if (-not [string]::IsNullOrWhiteSpace($env:HIGHS_PATH) -and (Test-Path -LiteralPath $env:HIGHS_PATH -PathType Leaf)) {
        $predictedBackend = "highs-native (HIGHS_PATH=$($env:HIGHS_PATH))"
        $warnings.Add("环境变量 HIGHS_PATH 已设置，将覆盖默认的 .venv-solver highs-scipy 通道。")
    } elseif ($venvExists -and $null -ne $smoke -and $smoke.Success) {
        if (-not [string]::IsNullOrWhiteSpace($env:HIGHS_PYTHON_PATH)) {
            $predictedBackend = "highs-scipy (HIGHS_PYTHON_PATH=$($env:HIGHS_PYTHON_PATH))"
            $warnings.Add("环境变量 HIGHS_PYTHON_PATH 已设置，优先级高于 .venv-solver。")
        } else {
            $predictedBackend = "highs-scipy (.venv-solver)"
        }
    } elseif (Test-Path -LiteralPath $localHighsExe) {
        $predictedBackend = "highs-native (data/solver/highs.exe fallback)"
    }
}

Write-Host ""
Write-Host "================ 跨机求解器环境指纹报告 ================" -ForegroundColor Cyan
Write-Host ("OS / Arch          : Windows ({0})" -f [System.Runtime.InteropServices.RuntimeInformation]::OSArchitecture)
Write-Host ("Action             : {0}" -f $actionTaken)
Write-Host ("JDK                : {0} (major={1}, target=17)" -f $jdkText, $jdkMajor)
Write-Host ("Maven Wrapper      : {0}" -f $mvnwSummary)
Write-Host ("Node.js            : {0}" -f $nodeText)
Write-Host ("Venv Python        : {0} (Python {1})" -f $VenvPython, $(if ($null -ne $venvInfo) { $venvInfo.python } else { "N/A" }))
Write-Host ("NumPy              : {0} (locked={1})" -f $(if ($null -ne $venvInfo) { $venvInfo.numpy } else { "N/A" }), $expectedNumpy)
Write-Host ("SciPy              : {0} (locked={1})" -f $(if ($null -ne $venvInfo) { $venvInfo.scipy } else { "N/A" }), $expectedScipy)
Write-Host ("SciPy HiGHS        : {0} (smoke={1})" -f $(if ($null -ne $smoke) { $smoke.HighsVersion } else { "N/A" }), $(if ($null -ne $smoke -and $smoke.Success) { "PASS" } else { "FAIL" }))
Write-Host ("data/solver/highs  : {0}" -f $localHighsStatus)
Write-Host ("data/solver/others : {0}" -f $otherSolversText)
Write-Host ("Env Overrides      : HIGHS_BACKEND={0} | HIGHS_PATH={1} | HIGHS_PYTHON_PATH={2}" -f $envBackend, $envHighsPath, $envPyPath)
Write-Host ("Default Backend    : {0}" -f $predictedBackend)
Write-Host "========================================================" -ForegroundColor Cyan

foreach ($w in $warnings) {
    Write-Host "[WARN] $w" -ForegroundColor Yellow
}

if ($issues.Count -gt 0) {
    foreach ($e in $issues) {
        Write-Host "[FAIL] $e" -ForegroundColor Red
    }
    exit 1
}

Write-Host "[PASS] 求解器跨机一致性环境已就绪（默认命中 $predictedBackend）。" -ForegroundColor Green
exit 0
