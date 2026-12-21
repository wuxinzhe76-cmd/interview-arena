#!/bin/bash
# 完整学习闭环：JD 入库→技能抽取→锁定目标岗位→Gap 分析→LangGraph 路径生成
B=http://127.0.0.1
TOKEN=$(curl -s -m 10 -X POST $B/api/user/login -H 'Content-Type: application/json' \
  -d '{"username":"mvp_test","password":"Mvp@2026test"}' | python3 -c "import sys,json;print(json.load(sys.stdin)['data']['accessToken'])")
AUTH="Authorization: Bearer $TOKEN"
CT="Content-Type: application/json"
echo "== 1 JD 入库 =="
JOB=$(curl -s -m 30 -X POST $B/api/job/add -H "$CT" -H "$AUTH" -d '{"title":"AI Agent 开发工程师","company":"测试科技","city":"上海","jdText":"岗位职责：负责 AI Agent 应用开发。要求：精通 Python，熟悉 LangChain/LangGraph 框架，熟悉 RAG 检索增强生成与向量数据库（Milvus/Elasticsearch），熟悉 FastAPI 后端开发，了解 Kafka 消息队列与微服务架构。"}')
echo "$JOB" | head -c 300; echo
JID=$(echo "$JOB" | python3 -c "import sys,json;d=json.load(sys.stdin)['data'];print(d.get('id') or d.get('jobId'))" 2>/dev/null)
echo "jobId=$JID"
echo "== 2 LLM 技能抽取 =="
curl -s -m 90 -X POST $B/api/job/$JID/extract -H "$AUTH" | head -c 400; echo
echo "== 3 锁定目标岗位(发 Kafka 事件) =="
curl -s -m 30 -X POST $B/api/job/target/select -H "$CT" -H "$AUTH" -d "{\"jobId\":$JID}" | head -c 300; echo
sleep 8
echo "== 4 Gap 分析 =="
curl -s -m 120 -X POST $B/api/tutor/gap/analyze -H "$CT" -H "$AUTH" -d '{}' | head -c 500; echo
echo "== 5 学习路径生成(LangGraph) =="
curl -s -m 280 -X POST $B/api/tutor/path/generate -H "$CT" -H "$AUTH" -d '{}' | head -c 600; echo
echo "== 6 当前路径 =="
curl -s -m 15 $B/api/tutor/path/current -H "$AUTH" | head -c 500; echo
echo "== DONE =="
