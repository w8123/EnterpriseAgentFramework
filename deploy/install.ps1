# ReachAI 一条命令安装（Windows，基于 Docker Desktop）。
#
#   irm https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy/install.ps1 | iex
#
# 用 irm | iex 运行时不能带参数，可以先设环境变量再运行，例如：
#   $env:REACHAI_MODE = 'server'; $env:REACHAI_PORT = '8080'; irm .../install.ps1 | iex
# 下载到本地运行时可以直接带参数：
#   .\install.ps1 -Mode server -Port 8080 -Url https://reachai.example.com -WithMilvus
#
# 装好后安装目录里有 reachai.ps1，用来管理：
#   .\reachai.ps1 status | doctor | logs [服务] | restart [服务] | stop | start
#   .\reachai.ps1 backup | restore <备份文件> [-Yes] | upgrade [版本] | version
#   .\reachai.ps1 uninstall [-KeepData | -Purge] [-Yes]   卸载；不带参数时会问要不要保留数据
#
# 重复执行是安全的：已经装过时保留 reachai.env 和数据，只更新镜像并重启。
# 如果提示“禁止运行脚本”，先执行：Set-ExecutionPolicy -Scope Process Bypass
param(
    [Parameter(Position = 0)][string]$Command = 'install',
    [Parameter(Position = 1)][string]$Name,
    [string]$Mode = $(if ($env:REACHAI_MODE) { $env:REACHAI_MODE } else { 'local' }),
    [string]$Dir = $(if ($env:REACHAI_DIR) { $env:REACHAI_DIR } else { '' }),
    [int]$Port = $(if ($env:REACHAI_PORT) { [int]$env:REACHAI_PORT } else { 8080 }),
    [string]$Url = $env:REACHAI_URL,
    [string]$Version = $(if ($env:REACHAI_VERSION) { $env:REACHAI_VERSION } else { 'dev' }),
    [string]$Registry = $(if ($env:REACHAI_IMAGE_REGISTRY) { $env:REACHAI_IMAGE_REGISTRY } else { 'ghcr.io/w8123' }),
    [switch]$WithMilvus = ($env:REACHAI_WITH_MILVUS -eq 'true'),
    [switch]$NoPull,
    [switch]$Follow,
    [switch]$KeepData,
    [switch]$Purge,
    [switch]$Yes
)
$ErrorActionPreference = 'Stop'
$VersionFromArgs = $PSBoundParameters.ContainsKey('Version')
$RegistryFromArgs = $PSBoundParameters.ContainsKey('Registry')
$SourceUrl = if ($env:REACHAI_SOURCE_URL) { $env:REACHAI_SOURCE_URL } else { 'https://raw.githubusercontent.com/w8123/EnterpriseAgentFramework/main/deploy' }
$Utf8 = New-Object System.Text.UTF8Encoding($false)

function Say([string]$Text) { Write-Host $Text }
function Step([string]$Text) { Write-Host ''; Write-Host "==> $Text" -ForegroundColor Cyan }
function Warn([string]$Text) { Write-Host $Text -ForegroundColor Yellow }
function Fail([string]$Text) { Write-Host $Text -ForegroundColor Red; exit 1 }

function Random-Secret([int]$Bytes = 16) {
    $buffer = New-Object byte[] $Bytes
    [System.Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($buffer)
    return ($buffer | ForEach-Object { $_.ToString('x2') }) -join ''
}

# 安装目录：命令行 > 脚本所在目录（已安装的 reachai.ps1）> 默认 %USERPROFILE%\reachai
if (-not $Dir) {
    if ($PSCommandPath -and (Test-Path (Join-Path (Split-Path $PSCommandPath) 'reachai.env'))) { $Dir = Split-Path $PSCommandPath }
    else { $Dir = Join-Path $HOME 'reachai' }
}
$Dir = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Dir)
$EnvFile = Join-Path $Dir 'reachai.env'

function Get-EnvValue([string]$Key, [string]$File = $EnvFile) {
    if (-not (Test-Path -LiteralPath $File)) { return '' }
    $value = ''
    foreach ($line in [System.IO.File]::ReadAllLines($File)) {
        if ($line -match "^\s*(?:export\s+)?$Key\s*=(.*)$") { $value = $Matches[1].Trim() }
    }
    if ($value -match '^"([^"]*)"\s*(?:#.*)?$' -or $value -match "^'([^']*)'\s*(?:#.*)?$") { return $Matches[1] }
    return ($value -replace '\s+#.*$', '').Trim()
}

function Set-EnvValue([string]$Key, [string]$Value, [string]$File = $EnvFile) {
    $lines = [System.Collections.Generic.List[string]]([System.IO.File]::ReadAllLines($File))
    $found = $false
    for ($i = 0; $i -lt $lines.Count; $i++) {
        if ($lines[$i] -match "^\s*(?:export\s+)?$Key\s*=") { $lines[$i] = "$Key=$Value"; $found = $true }
    }
    if (-not $found) { $lines.Add("$Key=$Value") }
    # 不带 BOM 的 UTF-8：docker compose 读带 BOM 的文件会把第一个变量名读错
    [System.IO.File]::WriteAllLines($File, $lines, $Utf8)
}

function Compose {
    Push-Location $Dir
    try {
        & docker compose --env-file reachai.env @args
        if ($LASTEXITCODE -ne 0) { throw "docker compose $($args -join ' ') 失败" }
    } finally { Pop-Location }
}

function Ask([string]$Prompt, [string]$Default) {
    if ($env:REACHAI_YES -eq 'true') { return $Default }
    $answer = Read-Host "$Prompt [$Default]"
    if ([string]::IsNullOrWhiteSpace($answer)) { return $Default }
    return $answer.Trim()
}

function Check-Docker {
    Step '检查 Docker'
    if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
        Fail '没有找到 Docker。请先安装并打开 Docker Desktop：https://www.docker.com/products/docker-desktop/ ，然后重新运行这条命令'
    }
    & docker info *> $null
    if ($LASTEXITCODE -ne 0) { Fail 'Docker Desktop 没有在运行。请打开 Docker Desktop，等它显示 Engine running 后重新运行' }
    $composeVersion = (& docker compose version --short 2>$null)
    if ($LASTEXITCODE -ne 0 -or -not $composeVersion) { Fail '缺少 docker compose（v2），请升级 Docker Desktop' }
    $parts = $composeVersion.TrimStart('v').Split('.')
    if ([int]$parts[0] -lt 2 -or ([int]$parts[0] -eq 2 -and [int]$parts[1] -lt 24)) {
        Fail "docker compose 版本太旧（$composeVersion），需要 2.24 或更新，请升级 Docker Desktop"
    }
    Say "Docker 已就绪，compose $composeVersion"
}

function Fetch([string]$FileName, [string]$Target) {
    $local = if ($PSCommandPath) { Join-Path (Split-Path $PSCommandPath) $FileName } else { '' }
    if ($local -and (Test-Path $local) -and ((Resolve-Path $local).Path -ne (Resolve-Path -LiteralPath $Target -ErrorAction SilentlyContinue).Path)) {
        Copy-Item $local $Target -Force; return
    }
    try {
        [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
        Invoke-WebRequest -UseBasicParsing -Uri "$SourceUrl/$FileName" -OutFile $Target
    } catch { Fail "下载 $FileName 失败，请检查网络能否访问 $SourceUrl" }
}

function Memory-Mb {
    try { return [int]((Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory / 1MB) } catch { return 8192 }
}

function Tune-Memory {
    # Docker Desktop 的内存上限通常是电脑内存的一半，按一半来算
    $mem = [int]((Memory-Mb) / 2)
    if ($mem -lt 3500) { $heap = @(256, 384, 256, 448, 448); Warn "Docker 可用内存约 ${mem}MB，偏小，会按最省内存的方式启动。可以在 Docker Desktop 设置里调大内存。" }
    elseif ($mem -lt 7000) { $heap = @(384, 512, 384, 640, 640) }
    else { $heap = @(512, 768, 512, 1024, 1024) }
    $names = @('MODEL', 'KNOWLEDGE', 'CAPABILITY', 'RUNTIME', 'CONTROL')
    for ($i = 0; $i -lt 5; $i++) {
        $min = if ($i -eq 0 -or $i -eq 2) { 96 } else { 128 }
        Set-EnvValue "REACHAI_JAVA_OPTS_$($names[$i])" "-Xms${min}m -Xmx$($heap[$i])m -XX:+UseSerialGC"
    }
}

function Install-ReachAI {
    Say "ReachAI 安装（$(if ($Mode -eq 'server') { '服务器模式' } else { '本机试用模式' })）"
    Check-Docker
    Step "准备安装目录 $Dir"
    New-Item -ItemType Directory -Force -Path (Join-Path $Dir 'data'), (Join-Path $Dir 'backups') | Out-Null
    Fetch 'docker-compose.yml' (Join-Path $Dir 'docker-compose.yml')
    Fetch 'milvus-embedEtcd.yaml' (Join-Path $Dir 'milvus-embedEtcd.yaml')
    Fetch 'install.ps1' (Join-Path $Dir 'reachai.ps1')
    $firstInstall = -not (Test-Path $EnvFile)
    if ($firstInstall) {
        Fetch 'reachai.env.example' $EnvFile
        Step '生成配置'
        if ($Mode -eq 'server') {
            $Port = [int](Ask '访问端口' "$Port")
            if (-not $Url) { $Url = Ask '浏览器访问 ReachAI 的地址（有域名就填域名）' "http://$($env:COMPUTERNAME):$Port" }
        }
        if (-not $Url) { $Url = "http://localhost:$Port" }
        Set-EnvValue 'REACHAI_BOOTSTRAP_ADMIN_PASSWORD' (Random-Secret 8)
        Set-EnvValue 'AI_MYSQL_PASSWORD' (Random-Secret)
        Set-EnvValue 'REACHAI_MYSQL_ROOT_PASSWORD' (Random-Secret)
        Set-EnvValue 'REACHAI_PUBLIC_URL' $Url.TrimEnd('/')
        Set-EnvValue 'REACHAI_PORT' "$Port"
        Set-EnvValue 'REACHAI_VERSION' $Version
        Set-EnvValue 'REACHAI_IMAGE_REGISTRY' $Registry.TrimEnd('/')
        Set-EnvValue 'REACHAI_INSTALL_MODE' $Mode
        Set-EnvValue 'REACHAI_BIND' $(if ($Mode -eq 'server') { '0.0.0.0' } else { '127.0.0.1' })
        if ($Mode -ne 'server') { Set-EnvValue 'RUNTIME_HTTP_EGRESS_ALLOW_PRIVATE' 'true' }
        Set-EnvValue 'COMPOSE_PROFILES' $(if ($WithMilvus) { 'mysql,milvus' } else { 'mysql' })
        Tune-Memory
    } else {
        Say '已经装过，保留数据及未指定的配置'
        if ($VersionFromArgs) { Set-EnvValue 'REACHAI_VERSION' $Version }
        if ($RegistryFromArgs) { Set-EnvValue 'REACHAI_IMAGE_REGISTRY' $Registry.TrimEnd('/') }
    }
    if (-not $NoPull) {
        Step '下载镜像（第一次需要几分钟）'
        try { Compose pull --quiet } catch { Fail "镜像下载失败：检查网络能否访问 $(Get-EnvValue 'REACHAI_IMAGE_REGISTRY')，或用 -Registry 换一个镜像地址" }
    }
    Step '启动 ReachAI（第一次启动会自动建表，约 1～2 分钟）'
    try { Compose up -d --remove-orphans --wait --wait-timeout 600 }
    catch { Compose ps; Fail "有服务没有按时就绪，运行 $Dir\reachai.ps1 doctor 查看原因" }

    Write-Host ''
    Write-Host 'ReachAI 已经装好' -ForegroundColor Green
    Say "  访问地址：$(Get-EnvValue 'REACHAI_PUBLIC_URL')"
    Say '  管理员：  admin'
    if ($firstInstall) { Say "  初始密码：$(Get-EnvValue 'REACHAI_BOOTSTRAP_ADMIN_PASSWORD')   （也保存在 $EnvFile，建议登录后修改）" }
    else { Say '  密码：    沿用原来的密码' }
    Say ''
    Say '下一步：登录后打开「开始使用」，按提示接入模型、接入业务系统、发布给员工。'
    Say ''
    Say "常用命令（在 $Dir 里运行）："
    Say '  .\reachai.ps1 status     查看各服务状态'
    Say '  .\reachai.ps1 doctor     体检，出问题时先跑它'
    Say '  .\reachai.ps1 logs       查看日志'
    Say '  .\reachai.ps1 backup     备份数据库、密钥和制品'
    Say '  .\reachai.ps1 restore    从备份包恢复'
    Say '  .\reachai.ps1 upgrade    升级到最新版本'
    Say '  .\reachai.ps1 version    查看当前镜像版本'
    Say '  .\reachai.ps1 uninstall  卸载（会问要不要保留数据）'
}

function Service-Name([string]$Short) {
    if (-not $Short) { return @() }
    if (@('model', 'knowledge', 'capability', 'runtime', 'document', 'control', 'web', 'sandbox') -contains $Short) { return @("reachai-$Short") }
    return @($Short)
}

$ArtifactFolders = @('knowledge-artifacts', 'skill-artifacts', 'plugins', 'runtime-skill-sandbox-admin')

function Get-DataRoot {
    $path = Get-EnvValue 'REACHAI_DATA_DIR'
    if ($null -ne $env:REACHAI_DATA_DIR) { $path = $env:REACHAI_DATA_DIR }
    if (-not $path) { $path = 'data' }
    if ($path.Contains('$')) { throw 'REACHAI_DATA_DIR 请使用实际路径，不能包含未解析的变量。' }
    return [IO.Path]::GetFullPath([IO.Path]::Combine($Dir, $path))
}

function Assert-Deployment {
    if (-not (Test-Path -LiteralPath $EnvFile -PathType Leaf)) { throw '缺少 reachai.env' }
    if ((Get-EnvValue 'COMPOSE_PROFILES').Contains('$')) { throw '请在 COMPOSE_PROFILES 中填写实际组件名，再执行备份或恢复。' }
    foreach ($key in @('REACHAI_VERSION', 'REACHAI_IMAGE_REGISTRY', 'AI_MYSQL_DATABASE', 'COMPOSE_PROFILES', 'REACHAI_PROJECT_NAME')) {
        $override = [Environment]::GetEnvironmentVariable($key, 'Process')
        if ($null -ne $override -and $override -cne (Get-EnvValue $key)) {
            throw "环境变量 $key 覆盖了 reachai.env，请先核对目标并清除冲突。"
        }
    }
}

function Get-DatabaseMode([string]$File = $EnvFile) {
    if ((Get-EnvValue 'COMPOSE_PROFILES' $File) -match '(^|,)\s*mysql\s*(,|$)') { return 'mysql' }
    if ((Get-EnvValue 'REACHAI_DB_TYPE' $File) -eq 'dm') { return 'external-dm' }
    return 'external-mysql'
}

function Get-BackupHashes([string]$Folder) {
    $hashes = [ordered]@{}
    $hash = [Security.Cryptography.SHA256]::Create()
    try {
        foreach ($file in (Get-ChildItem -LiteralPath $Folder -File -Recurse -Force | Sort-Object FullName)) {
            $path = $file.FullName.Substring($Folder.Length + 1).Replace('\', '/')
            if ($path -eq 'manifest.json') { continue }
            $stream = [IO.File]::OpenRead($file.FullName)
            try { $hashes[$path] = [BitConverter]::ToString($hash.ComputeHash($stream)).Replace('-', '') }
            finally { $stream.Dispose() }
        }
    } finally { $hash.Dispose() }
    return $hashes
}

function Assert-Backup([string]$Folder, [switch]$Creating) {
    $snapshot = Join-Path $Folder 'reachai.env'
    $manifestPath = Join-Path $Folder 'manifest.json'
    $mode = Get-DatabaseMode
    $required = @('reachai.env')
    if ($mode -eq 'mysql') { $required += 'reach_ai.sql' }
    if ((Get-EnvValue 'REACHAI_BOOTSTRAP_GENERATE_SECRETS') -ne 'false') {
        if (Test-Path -LiteralPath (Join-Path $Folder 'secrets.properties')) { $required += 'secrets.properties' }
        else { $required += 'data\secrets.properties' }
    }
    foreach ($name in $required) {
        $item = Get-Item -LiteralPath (Join-Path $Folder $name) -ErrorAction SilentlyContinue
        if (-not $item -or $item.PSIsContainer -or $item.Length -eq 0) { throw "备份缺少文件或文件为空：$name" }
    }
    if ((Get-DatabaseMode $snapshot) -ne $mode) { throw '备份与当前数据库类型不一致，已停止。' }
    foreach ($key in @('REACHAI_VERSION', 'REACHAI_BOOTSTRAP_GENERATE_SECRETS', 'AI_MYSQL_DATABASE', 'REACHAI_DB_SCHEMA')) {
        if ((Get-EnvValue $key $snapshot) -cne (Get-EnvValue $key)) {
            throw "备份与当前配置的 $key 不一致。请先核对并准备旧版配置和镜像。"
        }
    }
    if (-not (Test-Path -LiteralPath $manifestPath)) {
        if ($Creating) { throw '未生成备份清单' }
        Warn '旧备份没有校验清单，请确认来源及数据库和镜像版本。'
        return
    }
    $manifest = [IO.File]::ReadAllText($manifestPath) | ConvertFrom-Json
    $actual = Get-BackupHashes $Folder
    if ($manifest.format -ne 1 -or $manifest.database -ne $mode -or
        @($manifest.files.PSObject.Properties).Count -ne $actual.Count) { throw '备份清单不匹配' }
    foreach ($entry in $manifest.files.PSObject.Properties) {
        if ($actual[$entry.Name] -ne $entry.Value) { throw "备份校验失败：$($entry.Name)" }
    }
    if (-not $Creating) {
        $registry = Get-EnvValue 'REACHAI_IMAGE_REGISTRY'; if (-not $registry) { $registry = 'ghcr.io/w8123' }
        $version = Get-EnvValue 'REACHAI_VERSION'; if (-not $version) { $version = 'dev' }
        foreach ($image in $manifest.images.PSObject.Properties) {
            if ($image.Name -notin @('server', 'web')) { throw '未知镜像类型' }
            $id = & docker image inspect --format '{{.Id}}' "$registry/reachai-$($image.Name)-public:$version"
            if ($LASTEXITCODE -ne 0 -or $id -cne $image.Value) { throw "请先准备与备份一致的 $($image.Name) 镜像，ID 为 $($image.Value)" }
        }
    }
}

function Backup-ReachAI {
    Assert-Deployment
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $dataDir = Get-DataRoot
    $stamp = (Get-Date -Format 'yyyyMMdd-HHmmss') + '-' + (Random-Secret 4)
    $work = Join-Path $Dir "backups\tmp-$stamp"
    $archive = Join-Path $Dir "backups\reachai-$stamp.zip"
    $pending = "$archive.partial"
    New-Item -ItemType Directory -Path $work | Out-Null
    try {
        $mode = Get-DatabaseMode
        if ($mode -eq 'mysql') {
            Say '备份数据库...'
            # 为每次导出使用单独的文件，检查复制结果后再清理容器。
            $remote = "/tmp/reachai-$stamp.sql"
            try {
                Compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump -uroot --single-transaction --routines --triggers --default-character-set=utf8mb4 --databases "$MYSQL_DATABASE" > "$1"' _ $remote | Out-Null
                Compose cp "mysql:$remote" (Join-Path $work 'reach_ai.sql') | Out-Null
                if ((Get-Item -LiteralPath (Join-Path $work 'reach_ai.sql')).Length -eq 0) { throw '数据库导出为空' }
            } finally {
                Compose exec -T mysql rm -f $remote | Out-Null
            }
        } else { Say '外部数据库请另行备份。这里只备份密钥、配置和制品文件。' }
        Copy-Item -LiteralPath $EnvFile -Destination (Join-Path $work 'reachai.env')
        $secrets = Join-Path $dataDir 'secrets.properties'
        if (Test-Path -LiteralPath $secrets) { Copy-Item -LiteralPath $secrets -Destination $work }
        foreach ($artifactDir in $ArtifactFolders) {
            $srcDir = Join-Path $dataDir $artifactDir
            if (Test-Path -LiteralPath $srcDir) {
                $dstParent = Join-Path $work 'data'
                New-Item -ItemType Directory -Force -Path $dstParent | Out-Null
                Copy-Item -LiteralPath $srcDir -Destination $dstParent -Recurse -Force
            }
        }
        $images = @{}
        foreach ($service in @('control', 'web')) {
            $container = Compose ps -q "reachai-$service"
            if (-not $container) { Warn "$service 未运行，无法记录该镜像 ID。"; continue }
            $id = & docker inspect --format '{{.Image}}' $container
            if ($LASTEXITCODE -ne 0 -or $id -notmatch '^sha256:[a-f0-9]{64}$') { throw '运行镜像 ID 读取失败' }
            if ($service -eq 'control') { $images.server = $id } else { $images.web = $id }
        }
        $manifest = @{format=1; database=$mode; images=$images; files=(Get-BackupHashes $work)}
        [IO.File]::WriteAllText((Join-Path $work 'manifest.json'), ($manifest | ConvertTo-Json -Depth 4), $Utf8)
        [IO.Compression.ZipFile]::CreateFromDirectory($work, $pending)
        Remove-Item -LiteralPath $work -Recurse -Force
        [IO.Compression.ZipFile]::ExtractToDirectory($pending, $work)
        Assert-Backup $work -Creating
        [IO.File]::Move($pending, $archive)
    } finally {
        if (Test-Path -LiteralPath $work) { Remove-Item -LiteralPath $work -Recurse -Force }
        if (Test-Path -LiteralPath $pending) { Remove-Item -LiteralPath $pending -Force }
    }
    Say "已备份到 $archive"
    Say '里面有数据库密码和密钥，请放到安全的地方，建议另外拷一份到别的机器。'
    Get-ChildItem -LiteralPath (Join-Path $Dir 'backups') -Filter 'reachai-*.zip' -File |
        Sort-Object LastWriteTime -Descending | Select-Object -Skip 10 |
        Remove-Item -Force -ErrorAction SilentlyContinue
    return $archive
}

function Restore-ReachAI {
    Assert-Deployment
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    if (-not $Name -or -not (Test-Path -LiteralPath $Name -PathType Leaf)) {
        Fail "用法：.\reachai.ps1 restore <备份文件.zip> [-Yes]（备份在 $Dir\backups）"
    }
    if (-not $Yes -and $env:REACHAI_YES -ne 'true') {
        $answer = Read-Host '恢复会覆盖当前的数据库和密钥，继续吗？(y/n)'
        if (@('y', 'Y', 'yes') -notcontains $answer) { Say '已取消'; return }
    }
    $archivePath = (Resolve-Path -LiteralPath $Name).Path
    $stamp = [Guid]::NewGuid().ToString('N')
    $work = Join-Path ([System.IO.Path]::GetTempPath()) "reachai-restore-$stamp"
    $dataDir = Get-DataRoot
    New-Item -ItemType Directory -Path $work | Out-Null
    try {
        [IO.Compression.ZipFile]::ExtractToDirectory($archivePath, $work)
        Assert-Backup $work
        Say "恢复目录：$dataDir"
        $stopServices = @('reachai-model', 'reachai-knowledge', 'reachai-capability', 'reachai-runtime', 'reachai-control', 'reachai-web')
        if ((Get-EnvValue 'COMPOSE_PROFILES') -match '(^|,)document(,|$)') { $stopServices += 'reachai-document' }
        Compose stop @stopServices
        New-Item -ItemType Directory -Force -Path $dataDir | Out-Null
        $extractedSecrets = if (Test-Path -LiteralPath (Join-Path $work 'secrets.properties')) { Join-Path $work 'secrets.properties' }
                            elseif (Test-Path -LiteralPath (Join-Path $work 'data\secrets.properties')) { Join-Path $work 'data\secrets.properties' }
                            else { '' }
        if ($extractedSecrets) {
            Copy-Item -LiteralPath $extractedSecrets -Destination (Join-Path $dataDir 'secrets.properties') -Force
        }
        foreach ($artifactDir in $ArtifactFolders) {
            $srcDir = Join-Path $work "data\$artifactDir"
            if (Test-Path -LiteralPath $srcDir) {
                $dstDir = Join-Path $dataDir $artifactDir
                New-Item -ItemType Directory -Force -Path $dstDir | Out-Null
                Get-ChildItem -LiteralPath $srcDir -Force | ForEach-Object {
                    Copy-Item -LiteralPath $_.FullName -Destination $dstDir -Recurse -Force
                }
            }
        }
        $sqlFile = Join-Path $work 'reach_ai.sql'
        if ((Get-DatabaseMode) -eq 'mysql') {
            Say '恢复数据库...'
            Compose up -d --wait mysql
            $remote = "/tmp/reachai-$stamp.sql"
            try {
                Compose cp $sqlFile "mysql:$remote" | Out-Null
                Compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql -uroot --default-character-set=utf8mb4 < "$1"' _ $remote
            } finally { Compose exec -T mysql rm -f $remote | Out-Null }
        }
        Compose up -d --wait
        Say '已恢复。reachai.env 没有覆盖，备份包里的那份可以手动对照。'
    } finally {
        if (Test-Path -LiteralPath $work) {
            Remove-Item -LiteralPath $work -Recurse -Force -ErrorAction SilentlyContinue
        }
    }
}

function Version-ReachAI {
    $ver = Get-EnvValue 'REACHAI_VERSION'
    if (-not $ver) { $ver = 'dev' }
    $reg = Get-EnvValue 'REACHAI_IMAGE_REGISTRY'
    if (-not $reg) { $reg = 'ghcr.io/w8123' }
    Say "镜像版本：$ver"
    $info = & docker inspect --format '{{index .Config.Labels "org.opencontainers.image.version"}} {{.Created}}' "$reg/reachai-server-public:$ver" 2>$null
    if ($LASTEXITCODE -eq 0 -and $info) { Say "镜像构建：$info" }
}

function Doctor-ReachAI {
    Say "ReachAI 体检（$Dir）"
    $problems = 0
    $secrets = Join-Path (Get-DataRoot) 'secrets.properties'
    if (Test-Path -LiteralPath $secrets -PathType Leaf) { Say "  ✓ 密钥文件 $secrets 存在" }
    elseif ((Get-EnvValue 'REACHAI_BOOTSTRAP_GENERATE_SECRETS') -ne 'false') {
        Say "  ! 未找到密钥文件 $secrets，请先核对数据目录和密钥配置。"
    }
    & docker info *> $null
    if ($LASTEXITCODE -eq 0) { Say '  ✓ Docker 正在运行' } else { Say '  ✗ Docker Desktop 没有运行：请打开它'; $problems++ }
    Push-Location $Dir
    try { $rows = & docker compose --env-file reachai.env ps -a --format '{{.Service}}|{{.State}}|{{.Health}}' } finally { Pop-Location }
    foreach ($row in $rows) {
        $service, $state, $health = $row.Split('|')
        if ($state -ne 'running') { Say "  ✗ $service 没有运行（$state）：运行 .\reachai.ps1 logs $($service -replace '^reachai-', '')"; $problems++ }
        elseif ($health -eq 'unhealthy') { Say "  ✗ $service 健康检查失败：运行 .\reachai.ps1 logs $($service -replace '^reachai-', '')"; $problems++ }
        elseif ($health -eq 'starting') { Say "  ! $service 正在启动，稍等一两分钟" }
        else { Say "  ✓ $service 正常" }
    }
    $port = Get-EnvValue 'REACHAI_PORT'
    try { Invoke-WebRequest -UseBasicParsing -TimeoutSec 5 "http://127.0.0.1:$port/" | Out-Null; Say "  ✓ http://127.0.0.1:$port 可以打开" }
    catch { Say "  ✗ http://127.0.0.1:$port 打不开：检查 reachai-web 是否运行、端口是否被占用"; $problems++ }
    if ($problems -eq 0) { Write-Host '没有发现问题。更详细的检查在管理台「开始使用 → 系统体检」。' -ForegroundColor Green }
    else { Write-Host "发现 $problems 个问题，按上面的提示处理。" -ForegroundColor Red }
}

function Uninstall-ReachAI {
    & docker info *> $null
    if ($LASTEXITCODE -ne 0) { Fail 'Docker Desktop 没有运行，没法删除容器。请先打开它' }
    if ($Yes -and -not ($KeepData -or $Purge)) { Fail '-Yes 需要和 -KeepData 或 -Purge 一起用，说清楚要不要保留数据' }
    $project = Get-EnvValue 'REACHAI_PROJECT_NAME'; if (-not $project) { $project = 'reachai' }
    $registry = Get-EnvValue 'REACHAI_IMAGE_REGISTRY'; if (-not $registry) { $registry = 'ghcr.io/w8123' }
    $dataPaths = @('data', 'mysql', 'milvus', 'redis', 'backups') | ForEach-Object { Join-Path $Dir $_ } | Where-Object { Test-Path $_ }
    Say "卸载 ReachAI（$Dir）"
    Say '会删除：所有 ReachAI 容器、网络和镜像'
    $purgeAll = [bool]$Purge
    if (-not ($KeepData -or $Purge)) {
        Say '你的数据（数据库、密钥、上传的文件、备份）在：'
        $dataPaths | ForEach-Object { Say "  $_" }
        $answer = Read-Host '要保留这些数据吗？保留的话以后重新运行 install.ps1 可以接着用。(y=保留 / n=全部删除) [y]'
        $purgeAll = @('n', 'N', 'no', '否') -contains $answer
    }
    if ($purgeAll -and -not $Yes) {
        Warn "还会删除整个安装目录 $Dir，包括数据库和密钥，无法恢复。"
        if ((Read-Host '确认全部删除请输入 delete') -ne 'delete') { Say '已取消，什么都没删'; return }
        if ((Test-Path $EnvFile) -and ((Get-EnvValue 'COMPOSE_PROFILES') -match '(^|,)mysql(,|$)')) {
            if (@('n', 'N', 'no', '否') -notcontains (Read-Host '删除前先导出一份备份到上一级目录吗？(y/n) [y]')) {
                $archive = Backup-ReachAI
                $outside = Join-Path (Split-Path $Dir) (Split-Path $archive -Leaf)
                [IO.File]::Move($archive, $outside)
                Say "已导出最后一份备份：$outside（里面有密码和密钥，不需要了就删掉）"
            }
        }
    }
    if ((Test-Path $EnvFile) -and (Test-Path (Join-Path $Dir 'docker-compose.yml'))) {
        $env:COMPOSE_PROFILES = 'mysql,milvus,redis,sandbox,document'
        Push-Location $Dir
        try { & docker compose --env-file reachai.env down --remove-orphans --volumes --timeout 30 *> $null } finally { Pop-Location; Remove-Item Env:COMPOSE_PROFILES }
    }
    # 兜底：按项目标签清理
    $ids = & docker ps -aq --filter "label=com.docker.compose.project=$project"; if ($ids) { & docker rm -f $ids *> $null }
    $ids = & docker network ls -q --filter "label=com.docker.compose.project=$project"; if ($ids) { & docker network rm $ids *> $null }
    Say '  ✓ 已停止并删除所有容器和网络'
    $ids = @(& docker image ls -q "$registry/reachai-server-public") + @(& docker image ls -q "$registry/reachai-web-public") + @(& docker image ls -q "$registry/reachai-sandbox") + @(& docker image ls -q "$registry/reachai-sandbox-office") + @(& docker image ls -q "$registry/reachai-sandbox-full") | Where-Object { $_ } | Sort-Object -Unique
    if ($ids) { & docker image rm -f $ids *> $null; Say '  ✓ 已删除 ReachAI 镜像' }
    if ($purgeAll) {
        $profiles = ",$(Get-EnvValue 'COMPOSE_PROFILES'),"
        foreach ($pair in @(@('mysql', 'mysql:8.0'), @('milvus', 'milvusdb/milvus:v2.4.4'), @('redis', 'redis:7-alpine'))) {
            if ($profiles -notlike "*,$($pair[0]),*") { continue }
            & docker image inspect $pair[1] *> $null
            if ($LASTEXITCODE -ne 0) { continue }
            & docker image rm $pair[1] *> $null
            if ($LASTEXITCODE -eq 0) { Say "  ✓ 已删除镜像 $($pair[1])" } else { Say "  ! 镜像 $($pair[1]) 还有别的容器在用，保留" }
        }
        # 脚本自己也在安装目录里，先离开再删
        Set-Location (Split-Path $Dir)
        Remove-Item -Recurse -Force $Dir
        Write-Host 'ReachAI 已经卸载干净。' -ForegroundColor Green
    } else {
        Write-Host "ReachAI 已经卸载，数据保留在 $Dir。" -ForegroundColor Green
        Say "以后想接着用：重新运行 install.ps1 -Dir $Dir；想彻底删掉：$Dir\reachai.ps1 uninstall -Purge"
    }
    Say 'Docker Desktop 本身没有卸载（别的程序可能也在用）。'
}

switch ($Command) {
    'install' { Install-ReachAI }
    'status' { Compose ps }
    'doctor' { Doctor-ReachAI }
    'logs' { $extra = @('--tail', '200'); if ($Follow) { $extra += '--follow' }; Compose logs @extra @(Service-Name $Name) }
    'restart' { Compose up -d --force-recreate --wait @(Service-Name $Name) }
    'stop' { Compose stop }
    'start' { Compose up -d --wait }
    'backup' { Backup-ReachAI | Out-Null }
    'restore' { Restore-ReachAI }
    'upgrade' {
        if ($Name -and $Name -cnotmatch '^[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,127}$') { throw '无效镜像标签' }
        if ($Name -and $env:REACHAI_VERSION -and $Name -cne $env:REACHAI_VERSION) { throw '请先清除环境变量 REACHAI_VERSION' }
        Backup-ReachAI | Out-Null
        $pending = "$EnvFile.$([Guid]::NewGuid().ToString('N'))"
        try {
            if ($Name) {
                Copy-Item -LiteralPath $EnvFile -Destination $pending
                Set-EnvValue 'REACHAI_VERSION' $Name $pending
                Push-Location $Dir
                try {
                    & docker compose --env-file $pending pull --quiet
                    if ($LASTEXITCODE -ne 0) { throw '下载新镜像失败，保留原配置。' }
                } finally { Pop-Location }
                [IO.File]::Replace($pending, $EnvFile, "$pending.old")
                Remove-Item -LiteralPath "$pending.old" -Force
            } else { Compose pull --quiet }
        } finally {
            if (Test-Path -LiteralPath $pending) { Remove-Item -LiteralPath $pending -Force }
        }
        Compose up -d --remove-orphans --wait --wait-timeout 600
        Doctor-ReachAI
    }
    'version' { Version-ReachAI }
    'uninstall' { Uninstall-ReachAI }
    default { Fail "不认识的命令：$Command（可用：install status doctor logs restart stop start backup restore upgrade version uninstall）" }
}
