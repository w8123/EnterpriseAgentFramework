# ReachAI 本地开发一条命令启动（Windows PowerShell 5.1 / PowerShell 7）。
#
#   .\dev.ps1 up [-Build] [-NoFront]   启动 MySQL（Docker）、核心服务、已启用的文档服务和管理端
#   .\dev.ps1 down [-All]              停止服务；-All 连 Docker 里的 MySQL 一起停
#   .\dev.ps1 status                   查看各服务状态
#   .\dev.ps1 logs <model|knowledge|capability|document|runtime|control|sandbox|front>
#
# 第一次运行会从 reachai.env.example 生成 reachai.env，并随机生成数据库密码。
# 空库自动建表、密钥自动生成，都由服务启动时自己完成，这个脚本只负责按顺序拉起进程。
# 如果提示“禁止运行脚本”，先执行：Set-ExecutionPolicy -Scope Process Bypass
param(
    [Parameter(Position = 0)][string]$Command = 'up',
    [Parameter(Position = 1)][string]$Name,
    [switch]$Build,
    [switch]$NoFront,
    [switch]$All
)
$ErrorActionPreference = 'Stop'

$Root = $PSScriptRoot
$Config = Join-Path $Root 'reachai.env'
$State = Join-Path $Root '.reachai'
$Logs = Join-Path $State 'logs'
$Pids = Join-Path $State 'run'
$Services = @('model', 'knowledge', 'capability', 'runtime', 'control')
$Ports = @{ model = 18601; knowledge = 18602; control = 18603; runtime = 18604; capability = 18605; document = 18609; sandbox = 18608; front = 5200 }

function Uses-LocalSidecarSandbox($Values) {
    $backend = if ($Values['REACHAI_SKILL_SANDBOX_BACKEND']) { $Values['REACHAI_SKILL_SANDBOX_BACKEND'].Trim().ToLower() } else { '' }
    if ($backend -ne 'sidecar' -and $backend -ne 'http' -and $backend -ne 'sidecar-http') { return $false }
    $url = if ($Values['REACHAI_SKILL_SANDBOX_URL']) { $Values['REACHAI_SKILL_SANDBOX_URL'].Trim() } else { 'http://localhost:18608' }
    return $url -match '^http://(127\.0\.0\.1|localhost)(:(\d+))?(/|$)'
}

function Local-SandboxPort($Values) {
    $url = if ($Values['REACHAI_SKILL_SANDBOX_URL']) { $Values['REACHAI_SKILL_SANDBOX_URL'].Trim() } else { 'http://localhost:18608' }
    if ($url -match '^http://(127\.0\.0\.1|localhost):(\d+)(/|$)') { return [int]$Matches[2] }
    return 18608
}

function Say([string]$Text) { Write-Host $Text }
function Fail([string]$Text) { Write-Host $Text -ForegroundColor Red; exit 1 }

function Health-Url([string]$Service) {
    if ($Service -eq 'knowledge') { return 'http://127.0.0.1:18602/ai/actuator/health' }
    return "http://127.0.0.1:$($Ports[$Service])/actuator/health"
}

function Random-Secret {
    $bytes = New-Object byte[] 16
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($bytes)
    return ($bytes | ForEach-Object { $_.ToString('x2') }) -join ''
}

function Read-Config {
    $values = @{}
    foreach ($line in [System.IO.File]::ReadAllLines($Config)) {
        $text = $line.Trim()
        if ($text -eq '' -or $text.StartsWith('#')) { continue }
        $index = $text.IndexOf('=')
        if ($index -le 0) { continue }
        $values[$text.Substring(0, $index).Trim()] = $text.Substring($index + 1).Trim().Trim('"', "'")
    }
    return $values
}

function Set-ConfigValue([string]$Key, [string]$Value) {
    $lines = [System.Collections.Generic.List[string]]([System.IO.File]::ReadAllLines($Config))
    $found = $false
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match "^$Key=") { $lines[$i] = "$Key=$Value"; $found = $true }
    }
    if (-not $found) { $lines.Add("$Key=$Value") }
    # 不带 BOM 的 UTF-8，Docker Compose 和服务都能直接读。
    [System.IO.File]::WriteAllLines($Config, $lines, (New-Object System.Text.UTF8Encoding $false))
}

function Uses-ExternalDatabase($Values) {
    foreach ($key in 'TYPE','URL','HOST','PORT','SCHEMA','USER','PASSWORD') {
        if ($Values["REACHAI_DB_$key"]) { return $true }
    }
    return $false
}

function Uses-BundledMysql($Values) {
    if (Uses-ExternalDatabase $Values) { return $false }
    $hostName = if ($Values['AI_MYSQL_HOST']) { $Values['AI_MYSQL_HOST'] } else { 'localhost' }
    return $hostName -eq 'localhost' -or $hostName -eq '127.0.0.1'
}

function Ensure-Config {
    if (-not (Test-Path $Config)) {
        Copy-Item (Join-Path $Root 'reachai.env.example') $Config
        Say '已生成配置文件 reachai.env'
    }
    $values = Read-Config
    if (-not $values['AI_MYSQL_PASSWORD'] -and (Uses-BundledMysql $values)) {
        Set-ConfigValue 'AI_MYSQL_PASSWORD' (Random-Secret)
        Set-ConfigValue 'REACHAI_MYSQL_ROOT_PASSWORD' (Random-Secret)
        Say '已为本机 MySQL 生成数据库密码（写在 reachai.env）'
        $values = Read-Config
    }
    if (-not $values['REACHAI_DB_PASSWORD'] -and -not $values['AI_MYSQL_PASSWORD']) { Fail '请在 reachai.env 中填写 REACHAI_DB_PASSWORD 或 MySQL 的 AI_MYSQL_PASSWORD' }
    $dataHome = if ($values['REACHAI_HOME']) { $values['REACHAI_HOME'] } elseif ($env:REACHAI_HOME) { $env:REACHAI_HOME } else { $State }
    $env:REACHAI_HOME = $dataHome
    $env:REACHAI_CONFIG_FILE = $Config
    return $values
}

function Port-Open([int]$Port) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $task = $client.ConnectAsync('127.0.0.1', $Port)
        return $task.Wait(500) -and $client.Connected
    } catch { return $false } finally { $client.Dispose() }
}

function Port-OwnedBy([int]$Port, [int]$ProcessId) {
    return [bool](Get-NetTCPConnection -LocalPort $Port -State Listen -ErrorAction SilentlyContinue |
        Where-Object { $_.OwningProcess -eq $ProcessId } | Select-Object -First 1)
}

function Compose {
    & docker compose --env-file $Config -f (Join-Path $Root 'deploy/docker-compose.infra.yml') @args
}

function Ensure-Mysql($Values) {
    if (Uses-ExternalDatabase $Values) {
        Say '使用外部数据库，启动时按连接核对产品和版本'
        return
    }
    $port = if ($Values['AI_MYSQL_PORT']) { [int]$Values['AI_MYSQL_PORT'] } else { 3306 }
    if (-not (Uses-BundledMysql $Values)) { Say "使用你配置的 MySQL：$($Values['AI_MYSQL_HOST']):$port"; return }
    if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
        if (Port-Open $port) { Say "本机 $port 端口已有 MySQL，直接使用"; return }
        Fail '没有找到 Docker。请安装 Docker Desktop，或在 reachai.env 里填写你自己的 MySQL 地址和密码'
    }
    $running = (Compose ps --status running mysql 2>$null) -match 'mysql'
    if ((Port-Open $port) -and -not $running) {
        $database = if ($Values['AI_MYSQL_DATABASE']) { $Values['AI_MYSQL_DATABASE'] } else { 'reach_ai' }
        Say "本机 $port 端口已有 MySQL，直接使用（数据库 $database 需已存在）"
        return
    }
    Say '启动 MySQL（Docker）...'
    Compose up -d mysql | Out-Null
    if ($LASTEXITCODE -ne 0) { Fail 'MySQL 容器启动失败，请确认 Docker Desktop 已运行' }
    $waited = 0
    while ($true) {
        Compose exec -T mysql mysqladmin ping -h 127.0.0.1 -uroot "-p$($Values['REACHAI_MYSQL_ROOT_PASSWORD'])" --silent 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { break }
        $waited += 2
        if ($waited -gt 120) { Fail 'MySQL 两分钟内没有就绪，请查看：docker compose -f deploy/docker-compose.infra.yml logs mysql' }
        Start-Sleep -Seconds 2
    }
    Say 'MySQL 已就绪'
}

function Jar-Of([string]$Service) { Join-Path $Root "services/reachai-$Service-service/target/reachai-$Service-service-1.0.0-SNAPSHOT.jar" }

function Ensure-Build {
    $missing = $Services | Where-Object { -not (Test-Path (Jar-Of $_)) }
    if ($missing -or $Build) {
        if (-not (Get-Command mvn -ErrorAction SilentlyContinue)) { Fail '没有找到 Maven（mvn），无法编译。请安装 JDK 17 和 Maven' }
        Say '编译后端（第一次需要几分钟）...'
        Push-Location $Root
        try { & mvn -q -B -DskipTests install } finally { Pop-Location }
        if ($LASTEXITCODE -ne 0) { Fail '编译失败，请查看上面的 Maven 输出' }
    }
}

function Pid-File([string]$Service) { Join-Path $Pids "$Service.pid" }

function Running([string]$Service) {
    $file = Pid-File $Service
    if (-not (Test-Path $file)) { return $false }
    return [bool](Get-Process -Id ([int](Get-Content $file)) -ErrorAction SilentlyContinue)
}

function Start-ReachAiService([string]$Service, $Values) {
    if (Running $Service) { Say "  $Service 已在运行"; return }
    if (Port-Open $Ports[$Service]) { Fail "端口 $($Ports[$Service]) 已被占用，$Service 无法启动。请先停掉占用它的程序" }
    $options = @(if ($env:REACHAI_JAVA_OPTS) { $env:REACHAI_JAVA_OPTS -split '\s+' } else { '-Xmx512m' })
    $java = if ($Values['REACHAI_DEV_JAVA_HOME']) { Join-Path $Values['REACHAI_DEV_JAVA_HOME'] 'bin\java.exe' } else { 'java' }
    $saved = @{}
    try {
        # 仅显式启用时，让本项目的数据源配置优先于其他项目留下的用户环境变量。
        if ($Values['REACHAI_DEV_USE_FILE_DATA_SOURCES'] -eq 'true') {
            foreach ($key in $Values.Keys) {
                if ($key -notmatch '^(REACHAI_DB_(TYPE|HOST|PORT|SCHEMA|USER|PASSWORD|URL)|AI_MYSQL_(HOST|PORT|DATABASE|USER|PASSWORD|URL)|MILVUS_(HOST|PORT|USERNAME|PASSWORD)|RUNTIME_SESSION_MEMORY_(REDIS_URI|STATE_STORE))$') { continue }
                if (Test-Path -LiteralPath "Env:$key") {
                    $saved[$key] = [Environment]::GetEnvironmentVariable($key, 'Process')
                    Remove-Item -LiteralPath "Env:$key"
                }
            }
        }
        $process = Start-Process $java -ArgumentList ($options + @('-jar', "`"$(Jar-Of $Service)`"")) -WindowStyle Hidden -PassThru `
            -RedirectStandardOutput (Join-Path $Logs "$Service.log") -RedirectStandardError (Join-Path $Logs "$Service.err.log")
    } finally {
        foreach ($key in $saved.Keys) { [Environment]::SetEnvironmentVariable($key, $saved[$key], 'Process') }
    }
    Set-Content (Pid-File $Service) $process.Id
}

function Wait-Healthy([string]$Service) {
    $waited = 0
    while ($true) {
        try { Invoke-WebRequest (Health-Url $Service) -UseBasicParsing -TimeoutSec 2 | Out-Null; break } catch { }
        if (-not (Running $Service)) {
            Say "$Service 启动失败，日志最后几行："
            Get-Content (Join-Path $Logs "$Service.log") -Tail 30
            exit 1
        }
        $waited += 2
        if ($waited -gt 240) { Fail "$Service 4 分钟内没有就绪，请查看 .reachai\logs\$Service.log" }
        Start-Sleep -Seconds 2
    }
    Say "  $Service 已就绪（端口 $($Ports[$Service])）"
}

function Start-Sandbox($Values) {
    if (-not (Uses-LocalSidecarSandbox $Values)) { return }
    if (-not (Get-Command node -ErrorAction SilentlyContinue)) { Say '没有找到 Node.js，跳过本机 sandbox-worker'; return }
    $port = Local-SandboxPort $Values
    $Ports['sandbox'] = $port
    if (Running 'sandbox') {
        $recordedPid = [int](Get-Content (Pid-File 'sandbox'))
        if (Port-OwnedBy $port $recordedPid) { Say "  sandbox 已在运行（端口 $port）"; return }
    }
    if (Port-Open $port) { Say "  sandbox 端口 $port 已有服务监听，直接复用"; return }
    $cacheDir = Join-Path $State 'sandbox-cache'
    $workDir = Join-Path $State 'sandbox-runs'
    New-Item -ItemType Directory -Force $cacheDir, $workDir | Out-Null
    $env:REACHAI_SANDBOX_HOST = '127.0.0.1'
    $env:REACHAI_SANDBOX_PORT = "$port"
    $env:REACHAI_SANDBOX_SECRET = if ($Values['REACHAI_SANDBOX_SECRET']) { $Values['REACHAI_SANDBOX_SECRET'] } elseif ($Values['REACHAI_SKILL_SANDBOX_SECRET']) { $Values['REACHAI_SKILL_SANDBOX_SECRET'] } else { '' }
    $env:REACHAI_SANDBOX_ALLOWED_RUNTIMES = if ($Values['REACHAI_SKILL_SANDBOX_ALLOWED_RUNTIMES']) { $Values['REACHAI_SKILL_SANDBOX_ALLOWED_RUNTIMES'] } else { 'python,node,shell' }
    $env:REACHAI_SANDBOX_MAX_CONCURRENCY = if ($Values['REACHAI_SANDBOX_MAX_CONCURRENCY']) { $Values['REACHAI_SANDBOX_MAX_CONCURRENCY'] } else { '8' }
    $env:REACHAI_SANDBOX_CACHE_DIR = $cacheDir
    $env:REACHAI_SANDBOX_WORK_DIR = $workDir
    $process = Start-Process node -ArgumentList @('src/cli.mjs') -WorkingDirectory (Join-Path $Root 'workers/sandbox-worker') `
        -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $Logs 'sandbox.log') -RedirectStandardError (Join-Path $Logs 'sandbox.err.log')
    Set-Content (Pid-File 'sandbox') $process.Id
    $waited = 0
    while ($true) {
        try { Invoke-WebRequest "http://127.0.0.1:$port/healthz" -UseBasicParsing -TimeoutSec 2 | Out-Null; break } catch { }
        if (-not (Running 'sandbox')) { Say 'sandbox 启动失败，日志最后几行：'; Get-Content (Join-Path $Logs 'sandbox.err.log') -Tail 30; exit 1 }
        $waited += 1
        if ($waited -gt 30) { Fail 'sandbox 30 秒内没有就绪，请查看 .reachai\logs\sandbox.log' }
        Start-Sleep -Seconds 1
    }
    Say "  sandbox 已就绪（端口 $port）"
}

function Start-Front {
    if ($NoFront) { return }
    if (-not (Get-Command node -ErrorAction SilentlyContinue)) { Say '没有找到 Node.js，跳过管理端。安装 Node.js 20+ 后重新运行即可'; return }
    if (Running 'front') {
        $recordedPid = [int](Get-Content (Pid-File 'front'))
        if (Port-OwnedBy $Ports['front'] $recordedPid) { Say '  管理端已在运行'; return }
        Fail "记录的管理端进程 $recordedPid 未监听端口 $($Ports['front'])；请核对现有进程后重试"
    }
    if (Port-Open $Ports['front']) { Fail "端口 $($Ports['front']) 已被占用，管理端无法启动。请先核对占用进程" }
    $front = Join-Path $Root 'ai-admin-front'
    if (-not (Test-Path (Join-Path $front 'node_modules'))) {
        Say '安装管理端依赖（第一次需要一两分钟）...'
        Push-Location $front
        try { & npm ci --no-audit --no-fund *> (Join-Path $Logs 'front-install.log') } finally { Pop-Location }
        if ($LASTEXITCODE -ne 0) { Fail 'npm ci 失败，请查看 .reachai\logs\front-install.log' }
    }
    # 直接运行 vite，记下的就是它自己的进程号，down 时能停干净。
    $process = Start-Process node -ArgumentList @('node_modules/vite/bin/vite.js', '--host', '127.0.0.1', '--port', "$($Ports['front'])", '--strictPort') -WorkingDirectory $front `
        -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $Logs 'front.log') -RedirectStandardError (Join-Path $Logs 'front.err.log')
    Set-Content (Pid-File 'front') $process.Id
    $waited = 0
    while (-not (Port-OwnedBy $Ports['front'] $process.Id)) {
        if (-not (Running 'front')) { Say '管理端启动失败，日志最后几行：'; Get-Content (Join-Path $Logs 'front.err.log') -Tail 30; exit 1 }
        $waited += 1
        if ($waited -gt 60) { Fail '管理端一分钟内没有就绪，请查看 .reachai\logs\front.log' }
        Start-Sleep -Seconds 1
    }
    Say "  管理端已就绪（端口 $($Ports['front'])）"
}

function Select-LocalServices($Values) {
    $script:Services = @('model', 'knowledge', 'capability')
    if ($Values['REACHAI_DOCUMENT_ENABLED'] -eq 'true') {
        $url = if ($Values['REACHAI_DOCUMENT_SERVICE_URL']) { [uri]$Values['REACHAI_DOCUMENT_SERVICE_URL'] } else { [uri]'http://localhost:18609' }
        if ($url.IsLoopback) {
            if ($Values['REACHAI_DOCUMENT_PORT']) { $Ports['document'] = [int]$Values['REACHAI_DOCUMENT_PORT'] }
            if ($url.Port -ne $Ports['document']) { Fail '请将 REACHAI_DOCUMENT_SERVICE_URL 与 REACHAI_DOCUMENT_PORT 配置为相同的本机端口' }
            $script:Services += 'document'
        }
    }
    $script:Services += @('runtime', 'control')
}

function Up {
    if (-not (Get-Command java -ErrorAction SilentlyContinue)) { Fail '没有找到 Java。请安装 JDK 17' }
    New-Item -ItemType Directory -Force $Logs, $Pids | Out-Null
    $values = Ensure-Config
    Select-LocalServices $values
    Ensure-Mysql $values
    Ensure-Build
    Say '启动服务...'
    Start-Sandbox $values
    foreach ($service in $Services) { Start-ReachAiService $service $values }
    foreach ($service in $Services) { Wait-Healthy $service }
    Start-Front
    Say ''
    Say 'ReachAI 已启动：http://localhost:5200  账号 admin，密码见 reachai.env 的 REACHAI_BOOTSTRAP_ADMIN_PASSWORD（默认 admin123）'
    Say '日志在 .reachai\logs，停止用 .\dev.ps1 down'
}

function Down {
    foreach ($service in @('front', 'sandbox', 'document') + $Services) {
        if (Running $service) {
            Stop-Process -Id ([int](Get-Content (Pid-File $service))) -Force -ErrorAction SilentlyContinue
            Say "已停止 $service"
        }
        Remove-Item (Pid-File $service) -ErrorAction SilentlyContinue
    }
    if ($All -and (Test-Path $Config)) { Compose stop mysql 2>$null | Out-Null; Say '已停止 MySQL' }
}

function Status {
    $cfgValues = if (Test-Path $Config) { Read-Config } else { @{} }
    Select-LocalServices $cfgValues
    $extra = if (Uses-LocalSidecarSandbox $cfgValues) { $Ports['sandbox'] = (Local-SandboxPort $cfgValues); @('sandbox', 'front') } else { @('front') }
    foreach ($service in $Services + $extra) {
        $state = '未运行'
        if (Running $service) {
            $state = '启动中或异常'
            if ($service -eq 'front') {
                if (Port-OwnedBy $Ports['front'] ([int](Get-Content (Pid-File 'front')))) { $state = '运行中' }
                elseif (Port-Open $Ports['front']) { $state = '进程与端口不一致' }
            } elseif ($service -eq 'sandbox') {
                try { Invoke-WebRequest "http://127.0.0.1:$($Ports['sandbox'])/healthz" -UseBasicParsing -TimeoutSec 2 | Out-Null; $state = '运行中' } catch { }
            } else { try { Invoke-WebRequest (Health-Url $service) -UseBasicParsing -TimeoutSec 2 | Out-Null; $state = '运行中' } catch { } }
        } elseif (($service -eq 'front' -or $service -eq 'sandbox') -and (Port-Open $Ports[$service])) {
            $state = '端口有服务（非脚本进程）'
        }
        Say ('  {0,-11} {1,-6} {2}' -f $service, $Ports[$service], $state)
    }
}

switch ($Command) {
    'up' { Up }
    'down' { Down }
    'status' { Status }
    'logs' {
        if (-not $Name) { Fail '用法：.\dev.ps1 logs <服务名>' }
        Get-Content (Join-Path $Logs "$Name.log") -Tail 200 -Wait
    }
    default { Get-Content $PSCommandPath -TotalCount 9 | Select-Object -Skip 1; exit 1 }
}
