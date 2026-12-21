# 第二轮下沉：问答链路依赖的 Agent 基础设施移入 arena-common
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $PSScriptRoot
$iv = Join-Path $root "arena-interview-service\src\main\java\com\charles\interview\arena\agent"
$q = Join-Path $root "arena-question-service\src\main\java\com\charles\interview\arena\agent"
$c = Join-Path $root "arena-common\src\main\java\com\charles\interview\arena\agent"

function MoveDir($from, $to) {
    if (Test-Path $from) {
        New-Item -ItemType Directory -Force -Path (Split-Path -Parent $to) | Out-Null
        Move-Item -Path $from -Destination $to
        Write-Host "moved: $from"
    } else { Write-Host "SKIP: $from" }
}

MoveDir "$iv\orchestration\react" "$c\orchestration\react"
MoveDir "$iv\perception\PerceptionService.java" "$c\perception\PerceptionService.java"
foreach ($p in @("intent","normalization","parsing","validation")) { MoveDir "$iv\perception\$p" "$c\perception\$p" }
foreach ($p in @("episodic","semantic","retrieval")) { MoveDir "$iv\memory\$p" "$c\memory\$p" }
MoveDir "$iv\tool\impl\WebSearchTool.java" "$c\tool\impl\WebSearchTool.java"
MoveDir "$q\rag\service\SemanticCache.java" "$c\rag\service\SemanticCache.java"
Write-Host "DONE"
