param(
    [int]$Port = 8080,
    [string]$BindAddress = '127.0.0.1',
    [string]$AuthSecret = $env:CUTDEMO_AUTH_SECRET,
    [string]$JarPath = '',
    [switch]$BuildIfMissing,
    [switch]$Background
)

$ErrorActionPreference = 'Stop'
$RepoRoot = [System.IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))

if ([string]::IsNullOrWhiteSpace($JarPath)) {
    $targetDir = Join-Path $RepoRoot 'target'
    if (Test-Path -LiteralPath $targetDir) {
        $latestJar = Get-ChildItem -LiteralPath $targetDir -Filter '*.jar' -File |
            Where-Object { $_.Name -notlike '*.original' -and $_.Name -notlike '*-sources.jar' -and $_.Name -notlike '*-javadoc.jar' } |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1
        if ($latestJar) {
            $JarPath = $latestJar.FullName
        }
    }
}

if ([string]::IsNullOrWhiteSpace($JarPath) -or -not (Test-Path -LiteralPath $JarPath)) {
    if ($BuildIfMissing) {
        Write-Host '[CutPlan] 未找到成品 JAR，正在执行 .\mvnw.cmd package -DskipTests ...' -ForegroundColor Yellow
        Push-Location $RepoRoot
        try {
            & (Join-Path $RepoRoot 'mvnw.cmd') package -DskipTests
            if ($LASTEXITCODE -ne 0) {
                throw "Maven 打包失败，退出码：$LASTEXITCODE"
            }
        } finally {
            Pop-Location
        }
        $latestJar = Get-ChildItem -LiteralPath (Join-Path $RepoRoot 'target') -Filter '*.jar' -File |
            Where-Object { $_.Name -notlike '*.original' -and $_.Name -notlike '*-sources.jar' -and $_.Name -notlike '*-javadoc.jar' } |
            Sort-Object LastWriteTime -Descending |
            Select-Object -First 1
        if (-not $latestJar) {
            throw '打包完成但未在 target/ 找到可执行 JAR。'
        }
        $JarPath = $latestJar.FullName
    } else {
        throw "未在 target/ 找到可执行 JAR。请先运行 .\mvnw.cmd package -DskipTests，或追加 -BuildIfMissing 参数。"
    }
}

# 检查端口是否已被占用，避免端口冲突
$existingConn = Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
if ($existingConn) {
    throw "端口 $Port 已被进程 PID=$($existingConn.OwningProcess) 占用，请先停止旧进程或通过 -Port 指定其他端口。"
}

if ([string]::IsNullOrWhiteSpace($AuthSecret)) {
    $bytes = New-Object byte[] 32
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    $AuthSecret = [System.Convert]::ToBase64String($bytes)
}

Write-Host ''
Write-Host '====================================================================' -ForegroundColor Cyan
Write-Host '  CutPlan 企业 5 角色认证模式启动脚本 (ENTERPRISE RBAC)' -ForegroundColor Cyan
Write-Host '====================================================================' -ForegroundColor Cyan
Write-Host "  JAR 路径   : $JarPath"
Write-Host "  监听地址   : http://${BindAddress}:${Port}/app/"
Write-Host "  API 文档   : http://${BindAddress}:${Port}/api-v2/openapi.json"
Write-Host "  健康探针   : http://${BindAddress}:${Port}/api/v2/health"
Write-Host '  认证模式   : cutdemo.auth.enabled=true (HMAC-SHA256 + PBKDF2)'
Write-Host ''
Write-Host '  预置 6 角色演示账号（仅首次空库自动播种；已改密则以库内为准）：' -ForegroundColor Green
Write-Host '    1. admin     / admin123      -> ADMIN     (系统管理员：全权限 + 用户/全站Agent/审计)'
Write-Host '    2. planner   / planner123    -> PLANNER   (排程计划员：建单/排产/选定/个人Agent自助)'
Write-Host '    3. operator  / operator123   -> OPERATOR  (裁床操作员：只读 + 开工/完工报工)'
Write-Host '    4. inspector / inspector123  -> INSPECTOR (质检员：只读 + 验布打标/放行/复检处置)'
Write-Host '    5. warehouse / warehouse123  -> WAREHOUSE (仓管员：只读 + 入库/领退/移库/盘点/报废)'
Write-Host '    6. demo      / demo123       -> DEMO      (演示专员：精简展示模式，仅显示宣传页与示例沙盒)'
Write-Host '====================================================================' -ForegroundColor Cyan
Write-Host ''

$env:CUTDEMO_AUTH_ENABLED = 'true'
$env:CUTDEMO_AUTH_SECRET = $AuthSecret
$env:PORT = "$Port"
$env:SERVER_ADDRESS = $BindAddress

if ($Background) {
    $logsDir = Join-Path $RepoRoot 'logs'
    New-Item -ItemType Directory -Path $logsDir -Force | Out-Null
    $outLog = Join-Path $logsDir "enterprise-auth-$Port.out.log"
    $errLog = Join-Path $logsDir "enterprise-auth-$Port.err.log"
    $proc = Start-Process -FilePath 'java' `
        -ArgumentList @('-Xmx256m', '-jar', $JarPath) `
        -WorkingDirectory $RepoRoot `
        -RedirectStandardOutput $outLog `
        -RedirectStandardError $errLog `
        -PassThru
    Write-Host "[CutPlan] 已在后台启动服务，PID=$($proc.Id)" -ForegroundColor Green
    Write-Host "  标准输出日志：$outLog"
    Write-Host "  标准错误日志：$errLog"
    Write-Host "  停止服务命令：Stop-Process -Id $($proc.Id)"
} else {
    Write-Host '[CutPlan] 正在前台启动服务（按 Ctrl+C 停止）...' -ForegroundColor Green
    Push-Location $RepoRoot
    try {
        & java -Xmx256m -jar $JarPath
    } finally {
        Pop-Location
    }
}
