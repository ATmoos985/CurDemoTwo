<#
.SYNOPSIS
    一键在 Windows 上配置、编译、测试并安装 CutDemoTwo 自主可控 C++20 二维内核 (cutkernel_guillotine 与 cutkernel_irregular)。

.DESCRIPTION
    1. 自动探测 Visual Studio 2019/2022 BuildTools (vswhere.exe + vcvars64.bat)
    2. 自动探测 CMake (>= 3.20，回退 CLion 自带版本) 与 Ninja (回退 CLion 自带版本)
    3. 配置并构建 Release + 静态运行时 (/MT) 到 data/solver-build/native-kernel-win
    4. 编译 cutkernel_guillotine、cutkernel_guillotine_tests、cutkernel_irregular 与 cutkernel_irregular_tests，并依次运行单元测试
    5. 测试通过后安装 cutkernel_guillotine.exe 与 cutkernel_irregular.exe 至 data/solver/
       并复制 nlohmann/json 与 Clipper2 许可证至 data/solver/licenses/

.PARAMETER SkipTests
    跳过编译后的 C++ 单元测试运行（不建议在正式构建时开启）。

.PARAMETER Clean
    构建前清空 data/solver-build/native-kernel-win 重新配置。

.PARAMETER Jobs
    并行编译线程数（默认自动取逻辑 CPU 核心数）。
#>
[CmdletBinding()]
param(
    [switch]$SkipTests,
    [switch]$Clean,
    [int]$Jobs = 0
)

$ErrorActionPreference = 'Stop'
if ([Console]::OutputEncoding -ne [System.Text.UTF8Encoding]::new($false)) {
    [Console]::OutputEncoding = [System.Text.UTF8Encoding]::new($false)
}

$RepoRoot = (Resolve-Path -LiteralPath (Join-Path $PSScriptRoot '..')).Path
$SourceDir = Join-Path $RepoRoot 'native-kernel'
$BuildDir = Join-Path $RepoRoot 'data\solver-build\native-kernel-win'
$InstallDir = Join-Path $RepoRoot 'data\solver'
$LicenseDir = Join-Path $InstallDir 'licenses'
$TargetGuillotineExe = Join-Path $InstallDir 'cutkernel_guillotine.exe'
$TargetIrregularExe = Join-Path $InstallDir 'cutkernel_irregular.exe'
$SourceNlohmannLicense = Join-Path $SourceDir 'third_party\nlohmann\LICENSE.MIT'
$TargetNlohmannLicense = Join-Path $LicenseDir 'LICENSE-nlohmann-json.MIT'
$SourceClipperLicense = Join-Path $SourceDir 'third_party\clipper2\LICENSE'
$TargetClipperLicense = Join-Path $LicenseDir 'LICENSE-clipper2.txt'

function Write-Step([string]$Message) {
    Write-Host "[cutkernel-build] $Message" -ForegroundColor Cyan
}

function Find-VsVars64 {
    $programFilesX86 = ${env:ProgramFiles(x86)}
    $vswhereCandidates = @(
        (Join-Path $programFilesX86 'Microsoft Visual Studio\Installer\vswhere.exe'),
        (Join-Path $env:ProgramFiles 'Microsoft Visual Studio\Installer\vswhere.exe')
    ) | Where-Object { $_ -and (Test-Path -LiteralPath $_) }

    $installPaths = @()
    foreach ($vswhere in $vswhereCandidates) {
        $found = & $vswhere -all -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -sort -property installationPath 2>$null
        if ($LASTEXITCODE -eq 0 -and $found) {
            $installPaths += ($found | Where-Object { $_ -and (Test-Path -LiteralPath $_) })
        }
    }

    $fallbackRoots = @(
        'C:\Program Files\Microsoft Visual Studio\2022\BuildTools',
        'C:\Program Files\Microsoft Visual Studio\2022\Community',
        'C:\Program Files\Microsoft Visual Studio\2022\Professional',
        'C:\Program Files\Microsoft Visual Studio\2022\Enterprise',
        'C:\Program Files (x86)\Microsoft Visual Studio\2019\BuildTools',
        'C:\Program Files (x86)\Microsoft Visual Studio\2019\Community',
        'C:\Program Files (x86)\Microsoft Visual Studio\2019\Professional',
        'C:\Program Files (x86)\Microsoft Visual Studio\2019\Enterprise'
    )
    foreach ($root in $fallbackRoots) {
        if ((Test-Path -LiteralPath $root) -and ($installPaths -notcontains $root)) {
            $installPaths += $root
        }
    }

    foreach ($vsPath in $installPaths) {
        $vcvars = Join-Path $vsPath 'VC\Auxiliary\Build\vcvars64.bat'
        if (Test-Path -LiteralPath $vcvars) {
            return $vcvars
        }
    }
    return $null
}

function Import-VcVarsEnvironment([string]$VcVarsBat) {
    Write-Step "导入 MSVC x64 编译环境: $VcVarsBat"
    $tempCmd = "call `"$VcVarsBat`" >nul && set"
    $envLines = & cmd.exe /d /s /c $tempCmd
    if ($LASTEXITCODE -ne 0) {
        throw "执行 vcvars64.bat 失败，退出码：$LASTEXITCODE"
    }
    foreach ($line in $envLines) {
        $eqIdx = $line.IndexOf('=')
        if ($eqIdx -gt 0) {
            $name = $line.Substring(0, $eqIdx)
            $val = $line.Substring($eqIdx + 1)
            [Environment]::SetEnvironmentVariable($name, $val, 'Process')
        }
    }
}

function Get-CMakeVersion([string]$CMakePath) {
    $verOut = & $CMakePath --version 2>$null
    if ($LASTEXITCODE -ne 0 -or -not $verOut) {
        return $null
    }
    $firstLine = ($verOut | Select-Object -First 1)
    if ($firstLine -match 'cmake version (\d+\.\d+\.\d+)') {
        return [Version]$Matches[1]
    }
    return $null
}

function Find-CMake {
    $candidates = @()
    $cmd = Get-Command cmake -ErrorAction SilentlyContinue
    if ($cmd) { $candidates += $cmd.Source }
    $candidates += @(
        'F:\Soft\Clion\CLion 2025.1.1\bin\cmake\win\x64\bin\cmake.exe',
        (Join-Path $env:ProgramFiles 'CMake\bin\cmake.exe')
    )
    $clionGlobs = Get-ChildItem -Path 'F:\Soft\Clion\*\bin\cmake\win\x64\bin\cmake.exe', 'C:\Program Files\JetBrains\*\bin\cmake\win\x64\bin\cmake.exe' -ErrorAction SilentlyContinue
    if ($clionGlobs) { $candidates += $clionGlobs.FullName }

    foreach ($path in ($candidates | Select-Object -Unique)) {
        if (-not $path -or -not (Test-Path -LiteralPath $path)) { continue }
        $ver = Get-CMakeVersion -CMakePath $path
        if ($ver -and $ver -ge [Version]'3.20.0') {
            return @{ Path = $path; Version = $ver }
        }
    }
    return $null
}

function Find-Ninja {
    $candidates = @()
    $cmd = Get-Command ninja -ErrorAction SilentlyContinue
    if ($cmd) { $candidates += $cmd.Source }
    $candidates += @(
        'F:\Soft\Clion\CLion 2025.1.1\bin\ninja\win\x64\ninja.exe'
    )
    $clionGlobs = Get-ChildItem -Path 'F:\Soft\Clion\*\bin\ninja\win\x64\ninja.exe', 'C:\Program Files\JetBrains\*\bin\ninja\win\x64\ninja.exe' -ErrorAction SilentlyContinue
    if ($clionGlobs) { $candidates += $clionGlobs.FullName }

    foreach ($path in ($candidates | Select-Object -Unique)) {
        if ($path -and (Test-Path -LiteralPath $path)) {
            return $path
        }
    }
    return $null
}

function Resolve-BuiltBinary([string]$BaseBuildDir, [string]$ExeName) {
    $direct = Join-Path $BaseBuildDir $ExeName
    if (Test-Path -LiteralPath $direct) { return $direct }
    $releaseSub = Join-Path (Join-Path $BaseBuildDir 'Release') $ExeName
    if (Test-Path -LiteralPath $releaseSub) { return $releaseSub }
    throw "未找到编译产物：$ExeName（已检查 $direct 与 $releaseSub）"
}

if (-not (Test-Path -LiteralPath (Join-Path $SourceDir 'CMakeLists.txt'))) {
    throw "未找到 native-kernel/CMakeLists.txt：$SourceDir"
}

$vcvars = Find-VsVars64
if (-not $vcvars) {
    throw "未探测到 Visual Studio 2019/2022 C++ BuildTools (vcvars64.bat)。请安装 VS C++ 桌面开发工具。"
}
Import-VcVarsEnvironment -VcVarsBat $vcvars

$cmakeInfo = Find-CMake
if (-not $cmakeInfo) {
    throw "未探测到 CMake (>= 3.20)。请安装 CMake 或确认 CLion CMake 路径存在。"
}
$cmakeExe = $cmakeInfo.Path
Write-Step "使用 CMake $($cmakeInfo.Version): $cmakeExe"

$ninjaExe = Find-Ninja
if ($ninjaExe) {
    Write-Step "使用 Ninja 构建器: $ninjaExe"
} else {
    Write-Step "未探测到 Ninja，将使用 CMake 默认 Visual Studio 生成器"
}

if ($Clean -and (Test-Path -LiteralPath $BuildDir)) {
    Write-Step "清理旧构建目录: $BuildDir"
    Remove-Item -LiteralPath $BuildDir -Recurse -Force
}

$cacheFile = Join-Path $BuildDir 'CMakeCache.txt'
if ($ninjaExe -and (Test-Path -LiteralPath $cacheFile)) {
    $cacheContent = Get-Content -LiteralPath $cacheFile -Raw
    if ($cacheContent -notmatch 'CMAKE_GENERATOR:INTERNAL=Ninja') {
        Write-Step "检测到生成器变更，清理旧缓存以切换至 Ninja: $BuildDir"
        Remove-Item -LiteralPath $BuildDir -Recurse -Force
    }
}

New-Item -ItemType Directory -Path $BuildDir -Force | Out-Null

$configureArgs = @(
    '-S', $SourceDir,
    '-B', $BuildDir,
    '-DCMAKE_BUILD_TYPE=Release',
    '-DCMAKE_MSVC_RUNTIME_LIBRARY=MultiThreaded'
)
if ($ninjaExe) {
    $configureArgs += @(
        '-G', 'Ninja',
        "-DCMAKE_MAKE_PROGRAM=$ninjaExe",
        '-DCMAKE_CXX_COMPILER=cl'
    )
}

Write-Step "配置 CMake (Release, 静态运行时 /MT) -> $BuildDir"
& $cmakeExe @configureArgs
if ($LASTEXITCODE -ne 0) {
    throw "CMake 配置失败，退出码：$LASTEXITCODE"
}

$parallelJobs = if ($Jobs -gt 0) { $Jobs } else { [Math]::Max(2, [Environment]::ProcessorCount) }
$targets = @('cutkernel_guillotine', 'cutkernel_guillotine_tests', 'cutkernel_multibin_tests', 'cutkernel_orthogonal_tests', 'cutkernel_irregular', 'cutkernel_irregular_tests', 'cutkernel_multibin_irregular_tests')
$buildArgs = @(
    '--build', $BuildDir,
    '--target'
) + $targets + @(
    '--parallel', "$parallelJobs"
)
if (-not $ninjaExe) {
    $buildArgs += @('--config', 'Release')
}

Write-Step "编译 $($targets -join '、') (并行度=$parallelJobs)"
& $cmakeExe @buildArgs
if ($LASTEXITCODE -eq 0) {
    # continue
} else {
    throw "CMake 编译失败，退出码：$LASTEXITCODE"
}

$builtGuillotineSolver = Resolve-BuiltBinary -BaseBuildDir $BuildDir -ExeName 'cutkernel_guillotine.exe'
$builtGuillotineTests = Resolve-BuiltBinary -BaseBuildDir $BuildDir -ExeName 'cutkernel_guillotine_tests.exe'
$builtMultiBinTests = Resolve-BuiltBinary -BaseBuildDir $BuildDir -ExeName 'cutkernel_multibin_tests.exe'
$builtOrthogonalTests = Resolve-BuiltBinary -BaseBuildDir $BuildDir -ExeName 'cutkernel_orthogonal_tests.exe'
$builtIrregularSolver = Resolve-BuiltBinary -BaseBuildDir $BuildDir -ExeName 'cutkernel_irregular.exe'
$builtIrregularTests = Resolve-BuiltBinary -BaseBuildDir $BuildDir -ExeName 'cutkernel_irregular_tests.exe'
$builtMultiBinIrregularTests = Resolve-BuiltBinary -BaseBuildDir $BuildDir -ExeName 'cutkernel_multibin_irregular_tests.exe'

if ($SkipTests) {
    Write-Step "已开启 -SkipTests，跳过运行 C++ 单元测试"
} else {
    foreach ($testItem in @(
        @{ Name = 'cutkernel_guillotine_tests.exe'; Path = $builtGuillotineTests },
        @{ Name = 'cutkernel_multibin_tests.exe'; Path = $builtMultiBinTests },
        @{ Name = 'cutkernel_orthogonal_tests.exe'; Path = $builtOrthogonalTests },
        @{ Name = 'cutkernel_irregular_tests.exe'; Path = $builtIrregularTests },
        @{ Name = 'cutkernel_multibin_irregular_tests.exe'; Path = $builtMultiBinIrregularTests }
    )) {
        Write-Step "运行 C++ 单元测试 ($($testItem.Name)): $($testItem.Path)"
        & $testItem.Path
        if ($LASTEXITCODE -ne 0) {
            throw "$($testItem.Name) 单元测试失败，退出码：$LASTEXITCODE；中止安装。"
        }
        Write-Step "$($testItem.Name) 单元测试通过 (退出码 0)"
    }
}

New-Item -ItemType Directory -Path $InstallDir -Force | Out-Null
New-Item -ItemType Directory -Path $LicenseDir -Force | Out-Null

foreach ($binaryItem in @(
    @{ Src = $builtGuillotineSolver; Dst = $TargetGuillotineExe },
    @{ Src = $builtIrregularSolver; Dst = $TargetIrregularExe }
)) {
    Copy-Item -LiteralPath $binaryItem.Src -Destination $binaryItem.Dst -Force
    Write-Step "已安装内核可执行文件: $($binaryItem.Dst)"
}

foreach ($licenseItem in @(
    @{ Src = $SourceNlohmannLicense; Dst = $TargetNlohmannLicense },
    @{ Src = $SourceClipperLicense; Dst = $TargetClipperLicense }
)) {
    if (-not (Test-Path -LiteralPath $licenseItem.Src)) {
        throw "未找到第三方许可证文件：$($licenseItem.Src)"
    }
    Copy-Item -LiteralPath $licenseItem.Src -Destination $licenseItem.Dst -Force
    Write-Step "已安装第三方许可证: $($licenseItem.Dst)"
}

Write-Step "构建与安装完成！"
