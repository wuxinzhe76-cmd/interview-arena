#!/bin/bash
# Interview Arena 微服务 MVP 端到端验证（在服务器执行）
B=http://127.0.0.1
echo "== 1 容器状态 =="
docker compose -f /root/interview-arena/docker-compose.yml ps --format '{{.Name}} | {{.Status}}'
echo "== 2 Nacos 注册列表 =="
curl -s -m 5 "$B:8848/nacos/v1/ns/service/list?pageNo=1&pageSize=20"; echo
echo "== 3 公网健康检查(nginx->gateway->question) =="
curl -s -m 10 $B/api/health | head -c 250; echo
echo "== 4 注册 =="
PHONE="139$(shuf -i 10000000-99999999 -n 1)"
curl -s -m 10 -X POST $B/api/user/register -H 'Content-Type: application/json' \
  -d "{\"username\":\"mvp_test\",\"password\":\"Mvp@2026test\",\"email\":\"mvp@test.com\",\"phone\":\"$PHONE\"}" | head -c 250; echo
echo "== 5 登录 =="
LOGIN=$(curl -s -m 10 -X POST $B/api/user/login -H 'Content-Type: application/json' \
  -d '{"username":"mvp_test","password":"Mvp@2026test"}')
echo "$LOGIN" | head -c 300; echo
TOKEN=$(echo "$LOGIN" | python3 -c "import sys,json;print(json.load(sys.stdin)['data']['accessToken'])" 2>/dev/null)
echo "TOKEN_LEN=${#TOKEN}"
echo "== 6 题库列表(带鉴权) =="
curl -s -m 10 -X POST $B/api/question/list/page/vo -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" -d '{"current":1,"pageSize":3}' | head -c 300; echo
echo "== 7 面试启动(mode=2 全库随机, LLM 首题) =="
curl -s -m 90 -X POST $B/api/interview/start -H 'Content-Type: application/json' \
  -H "Authorization: Bearer $TOKEN" -d '{"mode":2}' | head -c 600; echo
echo "== 8 招聘服务(经网关) =="
curl -s -m 10 $B/api/job/target/current -H "Authorization: Bearer $TOKEN" | head -c 250; echo
echo "== 9 HKUDS/DeepTutor SSO 票据(经网关) =="
curl -s -m 15 -X POST $B/api/user/deeptutor/sso -H "Authorization: Bearer $TOKEN" | head -c 250; echo
echo "== 10 Kafka arena.* topics =="
docker exec agent-insight-kafka kafka-topics --bootstrap-server localhost:9092 --list 2>/dev/null | grep arena
echo "== DONE =="
