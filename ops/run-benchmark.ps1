param(
    [switch]$SkipSeed,
    [switch]$KeepData
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot

function Invoke-MySqlFile([string]$sqlFile) {
    cmd /c "docker exec -i -e MYSQL_PWD=root hebao-mysql mysql --default-character-set=utf8mb4 -uroot hebao < `"$sqlFile`""
    if ($LASTEXITCODE -ne 0) {
        throw "Failed executing SQL file: $sqlFile"
    }
}

function Remove-K6MinioObjects {
    $validUids = @(docker exec -e MYSQL_PWD=root hebao-mysql mysql -N -B -uroot hebao -e "SELECT id FROM app_user WHERE username NOT LIKE 'k6_emp_%'") |
        ForEach-Object { $_.Trim() } | Where-Object { $_ -match '^\d+$' }
    if ($validUids.Count -eq 0) {
        return
    }
    docker exec hebao-minio sh -c "mc alias set local http://127.0.0.1:9000 hebao hebao-secret >/dev/null 2>&1" | Out-Null
    $dirs = @(docker exec hebao-minio sh -c "mc ls local/hebao/invoices/ 2>/dev/null")
    foreach ($line in $dirs) {
        if ($line -match '\s(\d+)/\s*$') {
            $dirUid = $Matches[1]
            if ($validUids -notcontains $dirUid) {
                docker exec hebao-minio sh -c "mc rm --recursive --force local/hebao/invoices/$dirUid/ >/dev/null 2>&1" | Out-Null
            }
        }
    }
}

Write-Host '=== [1/4] 清理残留压测数据并注入 5,000 笔基准单据与 20 个压测账号 ==='
Remove-K6MinioObjects
Invoke-MySqlFile "$PSScriptRoot\benchmark-cleanup.sql"
if (-not $SkipSeed) {
    Invoke-MySqlFile "$PSScriptRoot\benchmark-seed.sql"
}
# 清理驾驶舱短缓存与压测账号限流键，确保从真实 5,000+ 数据量冷/温启动测量
docker exec hebao-redis redis-cli --scan --pattern "cache:dashboard:*" | ForEach-Object { if ($_) { docker exec hebao-redis redis-cli DEL $_ | Out-Null } }
docker exec hebao-redis redis-cli --scan --pattern "cache:risk_graph:*" | ForEach-Object { if ($_) { docker exec hebao-redis redis-cli DEL $_ | Out-Null } }
docker exec -e MYSQL_PWD=root hebao-mysql mysql -uroot hebao -e "SELECT COUNT(*) AS benchmark_total_claims FROM expense_claim; SELECT COUNT(*) AS benchmark_total_invoices FROM invoice; SELECT COUNT(*) AS benchmark_writers FROM app_user WHERE username LIKE 'k6_emp_%';"

Write-Host '=== [2/4] 启动 Docker grafana/k6 执行 60s 纯业务读写混合压测（峰值 30 VU） ==='
docker run --rm --add-host=host.docker.internal:host-gateway -v "${repoRoot}/ops:/ops:ro" grafana/k6:latest run -e BASE_URL=http://host.docker.internal:8080 /ops/loadtest.js
$k6Exit = $LASTEXITCODE

if (-not $KeepData) {
    Write-Host '=== [3/4] 等待异步识票队列消费完毕并无痕清理压测数据 ==='
    Start-Sleep -Seconds 4
    Remove-K6MinioObjects
    Invoke-MySqlFile "$PSScriptRoot\benchmark-cleanup.sql"
    # 清理 MongoDB 中无对应 MySQL 单据的孤立压测审计文档（通过 stdin 传入避免 PowerShell 转义 $nin）
    $validIds = (docker exec -e MYSQL_PWD=root hebao-mysql mysql -N -B -uroot hebao -e "SELECT id FROM expense_claim") -join ","
    if ($validIds) {
        $mongoScript = 'const ids=[' + $validIds + ']; db.invoice_recognition.deleteMany({claimId:{$nin:ids}}); db.risk_audit_snapshot.deleteMany({claimId:{$nin:ids}});'
        $mongoScript | docker exec -i hebao-mongo mongosh --quiet hebao | Out-Null
    }
    # 清理缓存与当日单号 Redis 键使驾驶舱与指标立即恢复干净基线
    docker exec hebao-redis redis-cli --scan --pattern "cache:dashboard:*" | ForEach-Object { if ($_) { docker exec hebao-redis redis-cli DEL $_ | Out-Null } }
    docker exec hebao-redis redis-cli --scan --pattern "cache:risk_graph:*" | ForEach-Object { if ($_) { docker exec hebao-redis redis-cli DEL $_ | Out-Null } }
    docker exec hebao-redis redis-cli --scan --pattern "claim:no:*" | ForEach-Object { if ($_) { docker exec hebao-redis redis-cli DEL $_ | Out-Null } }
    Write-Host '=== [4/4] 验证在线业务库已恢复干净状态 ==='
    docker exec -e MYSQL_PWD=root hebao-mysql mysql -uroot hebao -e "SELECT COUNT(*) AS clean_claims FROM expense_claim; SELECT COUNT(*) AS clean_users FROM app_user;"
}

exit $k6Exit
