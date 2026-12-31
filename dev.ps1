# ReachAI 本地开发一条命令启动（Windows PowerShell 5.1 / PowerShell 7）。
#
#   .\dev.ps1 up [-Build] [-NoFront]   启动 MySQL（Docker）、核心服务、已启用的文档服务和管理端
#   .\dev.ps1 down [-All]              停止服务；-All 连 Docker 里的 MySQL 一起停
#   .\dev.ps1 status                   查看各服务状态
#   .\dev.ps1 logs <model|knowledge|capability|document|runtime|control|sandbox|front>
#
# 第一次运行会从 reachai.env.example 生成 reachai.env，并随机生成数据库密码。
# up 核对源码、运行副本和数据库计划。空库仍由服务初始化，已有开发库先备份再执行受管增量。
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

$DbKeys = @('AI_MYSQL_HOST','AI_MYSQL_PORT','AI_MYSQL_DATABASE','AI_MYSQL_USER','AI_MYSQL_PASSWORD','AI_MYSQL_URL',
    'REACHAI_DB_TYPE','REACHAI_DB_URL','REACHAI_DB_HOST','REACHAI_DB_PORT','REACHAI_DB_SCHEMA','REACHAI_DB_USER','REACHAI_DB_PASSWORD',
    'SPRING_DATASOURCE_URL','SPRING_DATASOURCE_USERNAME','SPRING_DATASOURCE_PASSWORD')

function Uses-LocalSidecarSandbox($Values) {
    $backend = if ($Values['REACHAI_SKILL_SANDBOX_BACKEND']) { $Values['REACHAI_SKILL_SANDBOX_BACKEND'].Trim().ToLower() } else { '' }
    if ($backend -in @('', 'disabled', 'opensandbox')) { return $false }
    if ($backend -ne 'sidecar') { Fail 'REACHAI_SKILL_SANDBOX_BACKEND 只接受 disabled、sidecar 或 opensandbox' }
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
        if ($text.StartsWith('export ')) { $text = $text.Substring(7).Trim() }
        $index = $text.IndexOf('=')
        if ($index -le 0) { continue }
        $value = $text.Substring($index + 1).Trim()
        if ($value.Length -ge 2 -and ($value[0] -eq '"' -or $value[0] -eq "'") -and $value[-1] -eq $value[0]) {
            $value = $value.Substring(1, $value.Length - 2)
        } else { $value = ($value -split ' #', 2)[0].Trim() }
        if ($value) { $values[$text.Substring(0, $index).Trim()] = $value }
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
    if ($Values['SPRING_DATASOURCE_URL'] -or $Values['AI_MYSQL_URL']) { return $true }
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

function Read-DevConfig {
    $values = Read-Config
    if ($values['REACHAI_DEV_USE_FILE_DATA_SOURCES'] -ne 'true') {
        foreach ($key in $script:DbKeys) {
            $value = [Environment]::GetEnvironmentVariable($key, 'Process')
            if ($value) { $values[$key] = $value }
        }
    }
    return $values
}

function Ensure-Config {
    if (-not (Test-Path $Config)) {
        Copy-Item (Join-Path $Root 'reachai.env.example') $Config
        Say '已生成配置文件 reachai.env'
    }
    $values = Read-DevConfig
    $javaOptions = @($env:REACHAI_JAVA_OPTS, $env:JAVA_TOOL_OPTIONS, $env:JDK_JAVA_OPTIONS, $env:_JAVA_OPTIONS) -join ' '
    if ($javaOptions -match '-D(spring[._]datasource[._]|AI_MYSQL_|REACHAI_DB_|spring\.application\.json=)' -or
        $env:SPRING_APPLICATION_JSON -match 'datasource|AI_MYSQL_|REACHAI_DB_') {
        Fail '数据库工具无法核对 Java 启动选项中的连接覆盖。请改用 reachai.env 或对应的数据库环境变量。'
    }
    if (-not $values['AI_MYSQL_PASSWORD'] -and (Uses-BundledMysql $values)) {
        Set-ConfigValue 'AI_MYSQL_PASSWORD' (Random-Secret)
        Set-ConfigValue 'REACHAI_MYSQL_ROOT_PASSWORD' (Random-Secret)
        Say '已为本机 MySQL 生成数据库密码（写在 reachai.env）'
        $values = Read-DevConfig
    }
    if (-not $values['SPRING_DATASOURCE_PASSWORD'] -and -not $values['REACHAI_DB_PASSWORD'] -and -not $values['AI_MYSQL_PASSWORD']) { Fail '请在 reachai.env 或进程环境中配置数据库密码' }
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
    $script:ComposeMysql = $true
    Say 'MySQL 已就绪'
}

function Jar-Of([string]$Service) { Join-Path $Root "services/reachai-$Service-service/target/reachai-$Service-service-1.0.0-SNAPSHOT.jar" }

function Get-BuildInputs {
    $json = & python -B (Join-Path $Root 'scripts/dev/build_fingerprint.py')
    if ($LASTEXITCODE -ne 0 -or !$json) { Fail '无法读取构建输入，请检查 Python 3 和源码目录。' }
    return ($json | ConvertFrom-Json)
}

function Get-JarHashes {
    $hashes = @{}
    foreach ($service in $Services) {
        $path = Jar-Of $service
        if (Test-Path -LiteralPath $path) { $hashes[$service] = (Get-FileHash -LiteralPath $path).Hash }
    }
    return $hashes
}

function Ensure-Build($Inputs, $Previous, [switch]$Retry) {
    $jars = Get-JarHashes
    $backend = ($Build -and !$Retry) -or $Inputs.backend -ne $Previous.backend
    foreach ($service in $Services) {
        if (!$jars[$service] -or $jars[$service] -ne $Previous.jars.$service) { $backend = $true }
    }
    if ($backend) {
        if (-not (Get-Command mvn.cmd -ErrorAction SilentlyContinue)) { Fail '请安装 Maven 和 JDK 17。' }
        Say '正在清理并构建后端（源码、构建输入或 JAR 变化，首次启动或指定了 -Build）...'
        & mvn.cmd -q -B '-DskipTests' clean install | Out-Host
        if ($LASTEXITCODE -ne 0) { Fail '后端构建失败，未切换运行中的服务。' }
        $jars = Get-JarHashes
        if ($jars.Count -ne $Services.Count) { Fail '后端构建产物不完整。' }
    } else { Say '后端源码和构建产物未变。' }

    $front = $Previous.front
    $dependencies = $Previous.dependencies
    $rebuildFront = $false
    if (!$NoFront -and (Get-Command node -ErrorAction SilentlyContinue)) {
        Push-Location (Join-Path $Root 'ai-admin-front')
        try {
            $install = !(Test-Path 'node_modules/vite/bin/vite.js') -or ($dependencies -and $dependencies -ne $Inputs.dependencies)
            $rebuildFront = ($Build -and !$Retry) -or $install -or $front -ne $Inputs.front -or
                !(Test-Path 'dist/index.html') -or !(Test-Path 'dist-sdk/embed-chat/reachai-chat-embed.umd.js') -or
                !(Test-Path 'dist-sdk/documents/reachai-documents.umd.js')
            if ($install) {
                Say '安装管理端依赖...'
                & npm.cmd ci --no-audit --no-fund *> (Join-Path $Logs 'front-install.log')
                if ($LASTEXITCODE -ne 0) { Fail 'npm ci 失败，请查看 .reachai\logs\front-install.log' }
            }
            if ($rebuildFront) {
                Say '正在构建管理端和嵌入 SDK...'
                & npm.cmd run build *> (Join-Path $Logs 'front-build.log')
                if ($LASTEXITCODE -ne 0) { Fail '管理端构建失败，请查看 .reachai\logs\front-build.log' }
                $front = $Inputs.front
                $dependencies = $Inputs.dependencies
            } else { Say '管理端构建输入未变。' }
        } finally { Pop-Location }
    }
    $result = @{ backend = $Inputs.backend; jars = $jars; front = $front; dependencies = $dependencies;
        restartBackend = $backend; restartFront = $rebuildFront }
    if ($backend -or $rebuildFront) {
        $after = Get-BuildInputs
        if ($Inputs.backend -ne $after.backend -or (!$NoFront -and $Inputs.front -ne $after.front)) {
            if ($Retry) { Fail '构建期间源码持续变化，未切换服务。请在修改完成后重新运行 up。' }
            Say '构建期间源码发生变化，重新构建有变化的部分...'
            $result = Ensure-Build $after $result -Retry
            $result.restartBackend = $backend -or $result.restartBackend
            $result.restartFront = $rebuildFront -or $result.restartFront
        }
    }
    return $result
}

function Get-DatabasePlan([string]$ExportFile) {
    [string[]]$action = if ($ExportFile) { @('export', $ExportFile) } else { 'plan' }
    $lines = @(& java '-Dfile.encoding=UTF-8' '-Dloader.main=com.enterprise.ai.database.DatabaseCommand' -cp (Jar-Of 'control') org.springframework.boot.loader.launch.PropertiesLauncher @action)
    $code = $LASTEXITCODE
    $summary = $lines | Where-Object { $_ -match '^(mysql|dm) .* pending=' } | Select-Object -First 1
    Say "数据库检查：$summary"
    if ($code -ne 0 -or $summary -notmatch '^(mysql|dm) .+ (READY|EMPTY|PENDING) +(\S+) -> (\d{8}\.\d{2}) +pending=') {
        $lines | Select-Object -First 12 | Out-Host
        Fail '数据库结构或版本检查未通过，未执行升级。请核对 sql/README.md。'
    }
    $plan = [PSCustomObject]@{ vendor = $Matches[1]; state = $Matches[2]; current = $Matches[3]; target = $Matches[4]; digest = '' }
    if ($plan.state -eq 'PENDING') {
        $hash = $lines | Where-Object { $_ -match '^plan-sha256 ' } | Select-Object -First 1
        if ($hash -notmatch '^plan-sha256 ([0-9a-f]{64})$') { Fail '缺少数据库升级计划摘要。' }
        $plan.digest = $Matches[1]
    }
    return $plan
}

function Invoke-DevBackup($Plan, [switch]$Check) {
    if ($Plan.vendor -ne 'mysql') { Fail '达梦库请按 sql/README.md 完成专用备份与升级。' }
    $options = @($Plan.current)
    if ($Check) { $options += '--check' }
    if ($script:ComposeMysql) { $options += '--compose' }
    $result = & python -B (Join-Path $Root 'scripts/dev/backup_mysql.py') @options
    if ($LASTEXITCODE -ne 0) { Fail '数据库备份检查失败，未执行升级。' }
    return $result
}

function Update-DevDatabase($Plan) {
    $dir = Invoke-DevBackup $Plan
    if (!$dir -or !(Test-Path -LiteralPath (Join-Path $dir 'backup.json'))) { Fail '未找到备份清单，已停止升级。' }
    Say "已备份到 $dir"
    $checked = Get-DatabasePlan (Join-Path $dir 'upgrade.sql')
    if ($checked.state -ne 'PENDING' -or $checked.digest -ne $Plan.digest) { Fail '数据库目标或升级计划有变，已停止。' }
    Say "正在升级数据库到 $($Plan.target)..."
    & java '-Dfile.encoding=UTF-8' '-Dloader.main=com.enterprise.ai.database.DatabaseCommand' -cp (Jar-Of 'control') org.springframework.boot.loader.launch.PropertiesLauncher apply $Plan.digest --backup-confirmed | Out-Host
    if ($LASTEXITCODE -ne 0) { Fail "升级中断，服务保持停止。请核对已执行的 DDL 和备份 $dir" }
    $after = Get-DatabasePlan
    if ($after.state -ne 'READY' -or $after.current -ne $Plan.target) { Fail "升级后数据库未就绪，请核对备份 $dir" }
}

function Pid-File([string]$Service) { Join-Path $Pids "$Service.pid" }

function Running([string]$Service) {
    $file = Pid-File $Service
    if (-not (Test-Path $file)) { return $false }
    return [bool](Get-Process -Id ([int](Get-Content $file)) -ErrorAction SilentlyContinue)
}

function Start-ReachAiService([string]$Service, $Values, [string]$ExpectedHash) {
    if (Running $Service) { Say "  $Service 已在运行"; return }
    if (Port-Open $Ports[$Service]) { Fail "端口 $($Ports[$Service]) 已被占用，$Service 无法启动。请先停掉占用它的程序" }
    $options = @(if ($env:REACHAI_JAVA_OPTS) { $env:REACHAI_JAVA_OPTS -split '\s+' } else { '-Xmx512m' })
    $java = if ($Values['REACHAI_DEV_JAVA_HOME']) { Join-Path $Values['REACHAI_DEV_JAVA_HOME'] 'bin\java.exe' } else { 'java' }
    $stagedJar = Join-Path $Pids "$Service.jar"
    Copy-Item -Force (Jar-Of $Service) $stagedJar
    if ((Get-FileHash -LiteralPath $stagedJar).Hash -ne $ExpectedHash) { Fail "$Service 运行副本与构建结果不一致。" }
    $process = Start-Process $java -ArgumentList ($options + @('-jar', "`"$stagedJar`"")) -WindowStyle Hidden -PassThru `
        -RedirectStandardOutput (Join-Path $Logs "$Service.log") -RedirectStandardError (Join-Path $Logs "$Service.err.log")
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
        Fail "记录的 sandbox 进程 $recordedPid 未监听端口 $port"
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
    $cli = Join-Path $Root 'workers\sandbox-worker\src\cli.mjs'
    $process = Start-Process node -ArgumentList @("`"$cli`"") -WorkingDirectory (Join-Path $Root 'workers/sandbox-worker') `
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

    # 直接运行 vite，记下的就是它自己的进程号，down 时能停干净。
    $vite = Join-Path $front 'node_modules\vite\bin\vite.js'
    $process = Start-Process node -ArgumentList @("`"$vite`"", '--host', '127.0.0.1', '--port', "$($Ports['front'])", '--strictPort') -WorkingDirectory $front `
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

# 停服前一次性核对所有 PID、启动命令和监听者。不能只凭可能已被复用的 PID 杀进程。
function Assert-ManagedProcesses($Names) {
    $script:Managed = @{}
    $listeners = Get-NetTCPConnection -State Listen
    $processes = Get-CimInstance Win32_Process -Filter "Name='java.exe' OR Name='node.exe'"
    foreach ($s in $Names) {
        $file = Pid-File $s
        $owners = @($listeners | Where-Object LocalPort -eq $Ports[$s] | Select-Object -ExpandProperty OwningProcess -Unique)
        if (!(Running $s)) {
            if ($owners.Count) { Fail "端口 $($Ports[$s]) 有非本脚本进程，未停止服务，请先核对 $s。" }
            continue
        }
        $recorded = [int](Get-Content -LiteralPath $file)
        $p = $processes | Where-Object ProcessId -eq $recorded
        $cmd = $p.CommandLine
        if ($s -eq 'sandbox') {
            $cli = [regex]::Escape((Join-Path $Root 'workers\sandbox-worker\src\cli.mjs'))
            $ours = $p.Name -eq 'node.exe' -and $cmd -match ('\s"?' + $cli + '"?\s*$') -and
                $owners -contains $recorded -and [Math]::Abs(((Get-Item $file).LastWriteTime - $p.CreationDate).TotalSeconds) -lt 60
        } elseif ($s -eq 'front') {
            $vite = [regex]::Escape((Join-Path $Root 'ai-admin-front\node_modules\vite\bin\vite.js'))
            $ours = $p.Name -eq 'node.exe' -and $cmd -match ('\s"?' + $vite + '"?\s+--host 127\.0\.0\.1 --port 5200 --strictPort\s*$') -and
                $owners -contains $recorded -and [Math]::Abs(((Get-Item $file).LastWriteTime - $p.CreationDate).TotalSeconds) -lt 60
        } else {
            $jar = [regex]::Escape((Join-Path $Pids "$s.jar"))
            $ours = $p.Name -eq 'java.exe' -and $cmd -match ('\s-jar\s+"?' + $jar + '"?(?:\s|$)')
        }
        if (!$ours -or ($owners.Count -and ($owners.Count -ne 1 -or $owners[0] -ne $recorded))) {
            Fail "无法确认 $s 的进程归属，未停止服务。请核对 PID $recorded 和端口 $($Ports[$s])。"
        }
        $script:Managed[$s] = $p
    }
}

function Stop-ManagedService([string]$Service) {
    $record = $script:Managed[$Service]
    if (!$record) { return }
    $process = Get-Process -Id $record.ProcessId -ErrorAction SilentlyContinue
    if ($process) {
        if ([Math]::Abs(($process.StartTime - $record.CreationDate).TotalMilliseconds) -gt 5) { Fail "$Service 进程已变化，已停止切换。" }
        $process.Kill()
        if (!$process.WaitForExit(15000)) { Fail "$Service 未停止。" }
        Say "已停止 $Service"
    }
    Remove-Item -LiteralPath (Pid-File $Service) -ErrorAction SilentlyContinue
}

function Test-StagedJars($Hashes) {
    foreach ($s in $Services) {
        if (!(Running $s)) { continue }
        $copy = Join-Path $Pids "$s.jar"
        if (!(Test-Path -LiteralPath $copy) -or (Get-FileHash -LiteralPath $copy).Hash -ne $Hashes[$s] -or
            (Get-Item -LiteralPath $copy).LastWriteTime -gt $script:Managed[$s].CreationDate) {
            Say "$s 正在运行旧包，将重启后端。"
            return $false
        }
    }
    return $true
}

function Get-LaunchConfigHash {
    # 也捕获由系统环境覆盖的连接配置，不把明文写进构建记录。
    $settings = @((Get-FileHash -LiteralPath $Config).Hash, $env:REACHAI_HOME, $env:REACHAI_JAVA_OPTS)
    foreach ($name in $script:DbKeys) { $settings += [Environment]::GetEnvironmentVariable($name, 'Process') }
    $sha = [Security.Cryptography.SHA256]::Create()
    try { return [Convert]::ToBase64String($sha.ComputeHash([Text.Encoding]::UTF8.GetBytes(($settings | ConvertTo-Json -Compress)))) }
    finally { $sha.Dispose() }
}

function Up {
    New-Item -ItemType Directory -Force $Logs, $Pids | Out-Null
    $values = Ensure-Config
    $configHash = (Get-FileHash -LiteralPath $Config).Hash
    Select-LocalServices $values
    $localSandbox = Uses-LocalSidecarSandbox $values
    if ($localSandbox) { $Ports['sandbox'] = Local-SandboxPort $values }
    if ($values['REACHAI_DEV_JAVA_HOME']) {
        $env:JAVA_HOME = $values['REACHAI_DEV_JAVA_HOME']
        $env:Path = (Join-Path $env:JAVA_HOME 'bin') + ';' + $env:Path
    }
    if (!(Get-Command java -ErrorAction SilentlyContinue)) { Fail '没有找到 Java。请安装 JDK 17' }
    if (!(Get-Command python -ErrorAction SilentlyContinue)) { Fail '没有找到 Python 3。' }
    $cache = Join-Path $Pids 'build.json'
    $previous = $null
    if (Test-Path -LiteralPath $cache) {
        try { $previous = Get-Content -Raw -Encoding UTF8 -LiteralPath $cache | ConvertFrom-Json }
        catch { Say '构建记录损坏，将重新构建。' }
    }
    $inputs = Get-BuildInputs
    $next = Ensure-Build $inputs $previous
    if ((Get-FileHash -LiteralPath $Config).Hash -ne $configHash) { Fail '构建期间 reachai.env 变更，已取消切换。' }
    Set-DevDataSources $values
    Ensure-Mysql $values
    $plan = Get-DatabasePlan
    $upgrade = $plan.state -eq 'PENDING'
    if ($upgrade) { Invoke-DevBackup $plan -Check | Out-Null }
    $names = @($Services)
    if (!$NoFront) { $names += 'front' }
    if ($localSandbox -and (Running 'sandbox')) { $names += 'sandbox' }
    if ($Services -notcontains 'document' -and (Running 'document')) { $names += 'document' }
    Assert-ManagedProcesses $names
    $next.config = Get-LaunchConfigHash
    $restart = $next.restartBackend -or $upgrade -or $plan.state -eq 'EMPTY' -or
        $previous.config -ne $next.config -or !(Test-StagedJars $next.jars)
    if (!$NoFront -and $next.restartFront) { Stop-ManagedService 'front' }
    if ($restart) {
        foreach ($s in 'control','runtime','document','capability','knowledge','model') { Stop-ManagedService $s }
    } elseif ($Services -notcontains 'document') { Stop-ManagedService 'document' }
    if ($upgrade) {
        foreach ($s in $Services) {
            if (Port-Open $Ports[$s]) { Fail "$s 端口仍在使用，未执行升级。" }
        }
        Update-DevDatabase $plan
    }
    Say '启动服务...'
    Start-Sandbox $values
    foreach ($service in $Services) { Start-ReachAiService $service $values $next.jars[$service] }
    foreach ($service in $Services) { Wait-Healthy $service }
    if ($plan.state -eq 'EMPTY' -and (Get-DatabasePlan).state -ne 'READY') { Fail '空库初始化后未就绪。' }
    Start-Front
    $next.Remove('restartBackend')
    $next.Remove('restartFront')
    $next | ConvertTo-Json | Set-Content -LiteralPath $cache -Encoding UTF8
    if (!$NoFront -and (Running 'front')) { Say 'ReachAI 已启动：http://localhost:5200' }
    Say '日志在 .reachai\logs，停止用 .\dev.ps1 down'
}

function Down {
    $values = if (Test-Path -LiteralPath $Config) { Read-Config } else { @{} }
    $Ports['sandbox'] = Local-SandboxPort $values
    if ($values['REACHAI_DOCUMENT_PORT']) { $Ports['document'] = [int]$values['REACHAI_DOCUMENT_PORT'] }
    $names = @('front', 'sandbox', 'document') + $Services
    $runningNames = @($names | Where-Object { Running $_ })
    if ($runningNames.Count) {
        Assert-ManagedProcesses $runningNames
        foreach ($service in $runningNames) { Stop-ManagedService $service }
    }
    foreach ($service in $names) {
        if (!(Running $service)) { Remove-Item -LiteralPath (Pid-File $service) -ErrorAction SilentlyContinue }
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

# 让服务、数据库工具、备份程序和 Compose 使用同一组有效配置。
function Set-DevDataSources($Values) {
    $preferFile = $Values['REACHAI_DEV_USE_FILE_DATA_SOURCES'] -eq 'true'
    foreach ($key in $script:DbKeys) {
        # PowerShell 7.5+ 的空字符串会传给 Spring，覆盖 application.yml 中的数据源默认值。
        if ($Values[$key]) { [Environment]::SetEnvironmentVariable($key, $Values[$key], 'Process') }
        else { Remove-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue }
    }
    if ($preferFile) {
        foreach ($key in $Values.Keys) {
            if ($key -match '^(MILVUS_(HOST|PORT|USERNAME|PASSWORD)|RUNTIME_SESSION_MEMORY_(REDIS_URI|STATE_STORE))$') {
                Remove-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue
            }
        }
    }
    if ($Values['REACHAI_BOOTSTRAP_GENERATE_SECRETS'] -and !$env:REACHAI_BOOTSTRAP_GENERATE_SECRETS) {
        $env:REACHAI_BOOTSTRAP_GENERATE_SECRETS = $Values['REACHAI_BOOTSTRAP_GENERATE_SECRETS']
    }
    if ($Values['REACHAI_DEV_AUTO_UPGRADE_TARGET']) { $env:REACHAI_DEV_AUTO_UPGRADE_TARGET = $Values['REACHAI_DEV_AUTO_UPGRADE_TARGET'] }
    else { Remove-Item -LiteralPath Env:REACHAI_DEV_AUTO_UPGRADE_TARGET -ErrorAction SilentlyContinue }
    if ($Values['REACHAI_DEV_MYSQLDUMP']) { $env:REACHAI_DEV_MYSQLDUMP = $Values['REACHAI_DEV_MYSQLDUMP'] }
}

function Invoke-DevCommand {
    New-Item -ItemType Directory -Force $Pids | Out-Null
    try { $lock = [IO.File]::Open((Join-Path $Pids 'dev.lock'), 'OpenOrCreate', 'ReadWrite', 'None') }
    catch { Fail '无法获取本地启停锁，请检查是否已有 dev.ps1 正在运行。' }
    $saved = @{}
    foreach ($item in Get-ChildItem Env:) { $saved[$item.Name] = $item.Value }
    Push-Location $Root
    try {
        if ($Command -eq 'up') { Up } else { Down }
    } finally {
        Pop-Location
        foreach ($key in @($saved.Keys) + @(Get-ChildItem Env: | Select-Object -ExpandProperty Name) | Select-Object -Unique) {
            if ($key -match '^(Path|JAVA_HOME|AI_MYSQL_.*|SPRING_DATASOURCE_.*|REACHAI_.*|MILVUS_.*|RUNTIME_SESSION_MEMORY_.*)$') {
                if ($saved.ContainsKey($key)) { [Environment]::SetEnvironmentVariable($key, $saved[$key], 'Process') }
                else { Remove-Item -LiteralPath "Env:$key" -ErrorAction SilentlyContinue }
            }
        }
        $lock.Dispose()
    }
}

switch ($Command) {
    'up' { Invoke-DevCommand }
    'down' { Invoke-DevCommand }
    'status' { Status }
    'logs' {
        if (-not $Name) { Fail '用法：.\dev.ps1 logs <服务名>' }
        Get-Content (Join-Path $Logs "$Name.log") -Tail 200 -Wait
    }
    default { Get-Content $PSCommandPath -TotalCount 9 | Select-Object -Skip 1; exit 1 }
}
