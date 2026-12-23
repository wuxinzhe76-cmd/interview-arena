#!/bin/bash
# 闭环验证：面试答题→结束→报告事件→招聘服务反哺；DeepTutor 统一网关 SSO 票据签发
B=http://127.0.0.1
TOKEN=$(curl -s -m 10 -X POST $B/api/user/login -H 'Content-Type: application/json' \
  -d '{"username":"mvp_test","password":"Mvp@2026test"}' | python3 -c "import sys,json;print(json.load(sys.stdin)['data']['accessToken'])")
AUTH="Authorization: Bearer $TOKEN"
echo "== 1 面试启动 =="
START=$(curl -s -m 90 -X POST $B/api/interview/start -H 'Content-Type: application/json' -H "$AUTH" -d '{"mode":2}')
SID=$(echo "$START" | python3 -c "import sys,json;print(json.load(sys.stdin)['data']['sessionId'])" 2>/dev/null)
echo "sessionId=$SID"
echo "== 2 答题(LLM 评估+追问) =="
curl -s -m 150 -X POST $B/api/interview/answer -H 'Content-Type: application/json' -H "$AUTH" \
  -d "{\"sessionId\":$SID,\"answer\":\"JDK是Java开发工具包，包含javac编译器等开发工具并内含JRE；JRE是运行环境，只有JVM和核心类库。开发要装JDK因为需要编译源码，运行jar只需JRE因为字节码已编译好。\"}" | head -c 400; echo
echo "== 3 结束面试(触发报告事件) =="
curl -s -m 60 -X POST $B/api/interview/end/$SID -H "$AUTH" | head -c 300; echo
sleep 10
echo "== 4 面试服务报告消费日志 =="
docker logs --tail 80 arena-interview-service 2>&1 | grep -E "报告|记忆整合|PDF|consolidate" | tail -4
echo "== 5 Job 反哺日志 =="
docker logs --tail 80 arena-job-service 2>&1 | grep -iE "report|匹配|match" | tail -3
echo "== 6 HKUDS/DeepTutor SSO 票据签发 =="
curl -s -m 20 -X POST $B/api/user/deeptutor/sso -H 'Content-Type: application/json' -H "$AUTH" | head -c 300; echo
echo "== DONE =="
