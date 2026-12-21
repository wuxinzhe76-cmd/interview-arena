#!/bin/bash
# 内部契约直连测试（从 Python 容器发起，绕过网关）
docker exec -i arena-job-service python - <<'PY'
import httpx
h = {'X-Internal-Token': 'arena-internal-2026'}
base = 'http://arena-question-service:8082'
r = httpx.post(base + '/api/internal/question/pick', json={'mode': 2, 'excludeIds': []}, headers=h, timeout=20)
print('PICK:', r.status_code, r.text[:300])
r2 = httpx.post(base + '/api/internal/retrieval/hybrid', json={'query': 'Redis 持久化', 'topK': 3}, headers=h, timeout=30)
print('RETRIEVAL:', r2.status_code, r2.text[:300])
PY
