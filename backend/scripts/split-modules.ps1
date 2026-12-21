# 微服务拆分：把单模块 src 按域移动到 4 个 Maven 模块
# 用法: powershell -File scripts/split-modules.ps1  (在 backend 目录下执行)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$src = Join-Path $root "src\main\java\com\charles\interview\arena"
$res = Join-Path $root "src\main\resources"

function Dest($module) {
    $p = Join-Path $root "$module\src\main\java\com\charles\interview\arena"
    New-Item -ItemType Directory -Force -Path $p | Out-Null
    return $p
}
function ResDest($module) {
    $p = Join-Path $root "$module\src\main\resources"
    New-Item -ItemType Directory -Force -Path $p | Out-Null
    return $p
}
function MoveDir($from, $to) {
    if (Test-Path $from) {
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $to) | Out-Null
        Move-Item -Path $from -Destination $to
        Write-Host "moved: $from -> $to"
    } else { Write-Host "SKIP (missing): $from" }
}

$common = Dest "arena-common"
$question = Dest "arena-question-service"
$auth = Dest "arena-auth-service"
$interview = Dest "arena-interview-service"

# ---- arena-common：共享数据层 + Harness/LLM/可观测基础设施 ----
foreach ($p in @("common","config","exception","model","mapper")) { MoveDir "$src\$p" "$common\$p" }
foreach ($p in @("agent\aop","agent\llm","agent\observability","agent\harness","agent\guardrail","agent\tool\api","agent\tool\harness","agent\tool\model","agent\perception\model","agent\planning\model","agent\planning\harness","agent\runtime\state","agent\rag\model","agent\rag\event")) {
    MoveDir "$src\$p" "$common\$p"
}

# ---- arena-question-service：题库 CRUD + RAG 问答 + 判题 + FSRS 记忆 ----
foreach ($p in @("judge","memory","agent\rag\service","agent\orchestration\ask")) { MoveDir "$src\$p" "$question\$p" }
MoveDir "$src\admin" "$question\admin"
MoveDir "$src\agent\controller\AskController.java" "$question\agent\controller\AskController.java"

# ---- arena-auth-service：从 question 的 admin 中抽出用户域 ----
MoveDir "$question\admin\controller\UserController.java" "$auth\admin\controller\UserController.java"
MoveDir "$question\admin\service\UserService.java" "$auth\admin\service\UserService.java"
MoveDir "$question\admin\service\impl\UserServiceImpl.java" "$auth\admin\service\impl\UserServiceImpl.java"

# ---- arena-interview-service：剩余 agent 全部 ----
MoveDir "$src\agent" "$interview\agent"
# 旧启动类删除（各服务写自己的 Application）
Remove-Item "$src\InterviewArenaApplication.java" -ErrorAction SilentlyContinue

# ---- resources ----
$commonRes = ResDest "arena-common"; $questionRes = ResDest "arena-question-service"; $interviewRes = ResDest "arena-interview-service"; $authRes = ResDest "arena-auth-service"
MoveDir "$res\prompts" "$commonRes\prompts"
MoveDir "$res\db" "$questionRes\db"
MoveDir "$res\elasticsearch" "$questionRes\elasticsearch"
MoveDir "$res\mcp-servers.json" "$interviewRes\mcp-servers.json"
# 旧 yaml 移到 question 作底稿，其余服务基于它改写
MoveDir "$res\application.yaml" "$questionRes\application.yaml"
MoveDir "$res\application-prod.yaml" "$questionRes\application-prod.yaml"

# 清理旧 src（test 若存在则移到 question）
if (Test-Path "$root\src\test") { MoveDir "$root\src\test" "$root\arena-question-service\src\test" }
Remove-Item "$root\src" -Recurse -Force -ErrorAction SilentlyContinue
Write-Host "DONE"
