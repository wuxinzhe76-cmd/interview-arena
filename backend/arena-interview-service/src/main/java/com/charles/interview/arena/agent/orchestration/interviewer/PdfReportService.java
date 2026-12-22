package com.charles.interview.arena.agent.orchestration.interviewer;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.stereotype.Service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.charles.interview.arena.mapper.InterviewRecordMapper;
import com.charles.interview.arena.mapper.InterviewReportMapper;
import com.charles.interview.arena.mapper.InterviewSessionMapper;
import com.charles.interview.arena.model.entity.InterviewRecord;
import com.charles.interview.arena.model.entity.InterviewReport;
import com.charles.interview.arena.model.entity.InterviewSession;
import com.charles.interview.arena.model.enums.InterviewModeEnum;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 面试评估报告生成与持久化服务（V10 interview_report 闭环）
 * <p>
 * 流程：加载会话与对话记录 -> LLM 生成结构化 JSON 评估 -> 写入 interview_report 表 ->
 * 更新 interview_session(status=2, score=overallScore)。
 * 超时（60s）或 LLM 异常时自动降级保存基础复盘报告，确保前端永不无限等待。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PdfReportService {

    private final InterviewSessionMapper sessionMapper;
    private final InterviewRecordMapper recordMapper;
    private final InterviewReportMapper reportMapper;
    private final ChatClient chatClient;
    private final ObjectMapper objectMapper;

    private static final long GENERATE_TIMEOUT_SECONDS = 60;

    private static final String REPORT_SYSTEM_PROMPT = """
            你是一位资深大厂技术面试评估专家。请基于候选人的完整面试问答记录，输出严格的 JSON（不要 Markdown 代码块包裹），字段如下：
            {
              "overallScore": 0到100的整数,
              "summary": "100字以内的总体评价",
              "strengths": ["优势1", "优势2"],
              "weaknesses": ["薄弱点1", "薄弱点2"],
              "suggestions": ["可落地改进建议1", "可落地改进建议2"],
              "learningPath": ["建议优先补强主题1", "建议优先补强主题2", "建议优先补强主题3"]
            }
            """;

    /**
     * 生成并持久化面试报告（带 60s 超时控制）
     */
    public String generateReportPdf(Long sessionId) {
        log.info("开始生成并持久化面试报告: sessionId={}, 超时={}s", sessionId, GENERATE_TIMEOUT_SECONDS);
        try {
            CompletableFuture<String> future = CompletableFuture
                    .supplyAsync(() -> doGenerateAndSave(sessionId));
            return future.get(GENERATE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            log.error("报告生成超时（{}s），落库降级报告: sessionId={}", GENERATE_TIMEOUT_SECONDS, sessionId);
            return saveFallbackReport(sessionId, "AI 评估超时，已生成基础复盘记录");
        } catch (Exception e) {
            log.error("报告生成异常，落库降级报告: sessionId={}, err={}", sessionId, e.getMessage());
            return saveFallbackReport(sessionId, "AI 评估暂不可用，已生成基础复盘记录");
        }
    }

    private String doGenerateAndSave(Long sessionId) {
        InterviewSession session = sessionMapper.selectById(sessionId);
        if (session == null) {
            log.error("面试会话不存在: sessionId={}", sessionId);
            return null;
        }
        List<InterviewRecord> records = recordMapper.selectList(
                new LambdaQueryWrapper<InterviewRecord>()
                        .eq(InterviewRecord::getSessionId, sessionId)
                        .orderByAsc(InterviewRecord::getRoundNum, InterviewRecord::getId));

        ParsedReport parsed = evaluateWithLlm(records);
        String markdown = buildMarkdownReport(session, records, parsed);
        persistReport(session, parsed, markdown);
        return "db://interview_report/" + sessionId;
    }

    private ParsedReport evaluateWithLlm(List<InterviewRecord> records) {
        String transcript = records.stream()
                .map(r -> ("assistant".equals(r.getRole()) ? "面试官" : "候选人") + ": " + r.getContent())
                .reduce("", (a, b) -> a + b + "\n");
        try {
            String raw = chatClient.prompt()
                    .system(REPORT_SYSTEM_PROMPT)
                    .user("以下是完整面试对话记录：\n" + transcript)
                    .call()
                    .content();
            return parseEvaluationJson(raw);
        } catch (Exception e) {
            log.warn("LLM 结构化评估失败，使用默认降级评分: {}", e.getMessage());
            return new ParsedReport(
                    65,
                    "已完成本轮模拟面试，建议结合问答记录重点复盘追问环节暴露的底层原理细节。",
                    List.of("具备基本技术表达与问题拆解思路"),
                    List.of("部分底层原理与边界场景回答深度不足"),
                    List.of("针对本场追问问题整理标准答题框架", "结合 FSRS 复习中心定期巩固薄弱点"),
                    List.of("核心原理复盘", "线上故障排查案例整理"));
        }
    }

    private ParsedReport parseEvaluationJson(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalStateException("LLM 返回空评估");
        }
        String cleaned = raw.trim();
        if (cleaned.startsWith("```")) {
            int firstNewline = cleaned.indexOf('\n');
            if (firstNewline > 0) {
                cleaned = cleaned.substring(firstNewline + 1);
            }
            if (cleaned.endsWith("```")) {
                cleaned = cleaned.substring(0, cleaned.length() - 3);
            }
            cleaned = cleaned.trim();
        }
        try {
            JsonNode node = objectMapper.readTree(cleaned);
            int score = Math.max(0, Math.min(100, node.path("overallScore").asInt(70)));
            String summary = node.path("summary").asText("本次面试已完成综合评估。");
            return new ParsedReport(
                    score,
                    summary,
                    toStringList(node.path("strengths")),
                    toStringList(node.path("weaknesses")),
                    toStringList(node.path("suggestions")),
                    toStringList(node.path("learningPath")));
        } catch (Exception e) {
            log.warn("评估 JSON 解析失败，降级使用原文作为摘要: {}", e.getMessage());
            String trimmed = cleaned.length() > 300 ? cleaned.substring(0, 300) : cleaned;
            return new ParsedReport(70, trimmed, List.of(), List.of(), List.of(), List.of());
        }
    }

    private List<String> toStringList(JsonNode arrayNode) {
        List<String> list = new ArrayList<>();
        if (arrayNode != null && arrayNode.isArray()) {
            for (JsonNode item : arrayNode) {
                String text = item.asText("").trim();
                if (!text.isEmpty()) {
                    list.add(text);
                }
            }
        }
        return list;
    }

    private String buildMarkdownReport(InterviewSession session, List<InterviewRecord> records, ParsedReport parsed) {
        InterviewModeEnum modeEnum = InterviewModeEnum.fromValue(session.getMode());
        String modeLabel = modeEnum != null ? modeEnum.getMessage() : "模拟面试";

        StringBuilder md = new StringBuilder();
        md.append("# AI 面试综合评估报告\n\n");
        md.append("- **面试时间**：").append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))).append("\n");
        md.append("- **面试模式**：").append(modeLabel).append("\n");
        md.append("- **综合评分**：**").append(parsed.overallScore()).append(" / 100**\n");
        md.append("- **问答记录数**：").append(records.size()).append("\n\n");
        md.append("## 总体评价\n\n").append(parsed.summary()).append("\n\n");

        if (!parsed.strengths().isEmpty()) {
            md.append("## 亮点与优势\n\n");
            parsed.strengths().forEach(s -> md.append("- ").append(s).append("\n"));
            md.append("\n");
        }
        if (!parsed.weaknesses().isEmpty()) {
            md.append("## 薄弱点暴露\n\n");
            parsed.weaknesses().forEach(w -> md.append("- ").append(w).append("\n"));
            md.append("\n");
        }
        if (!parsed.suggestions().isEmpty()) {
            md.append("## 改进建议\n\n");
            parsed.suggestions().forEach(s -> md.append("- ").append(s).append("\n"));
            md.append("\n");
        }
        if (!parsed.learningPath().isEmpty()) {
            md.append("## 推荐补弱路径\n\n");
            for (int i = 0; i < parsed.learningPath().size(); i++) {
                md.append(i + 1).append(". ").append(parsed.learningPath().get(i)).append("\n");
            }
            md.append("\n");
        }
        md.append("---\n\n## 面试问答回放\n\n");
        for (InterviewRecord record : records) {
            String role = "assistant".equals(record.getRole()) ? "面试官" : "候选人";
            md.append("### [").append(role).append("] 第 ").append(record.getRoundNum()).append(" 轮\n")
                    .append(record.getContent()).append("\n\n");
        }
        return md.toString();
    }

    private void persistReport(InterviewSession session, ParsedReport parsed, String markdown) {
        InterviewReport existing = reportMapper.selectOne(
                new LambdaQueryWrapper<InterviewReport>()
                        .eq(InterviewReport::getSessionId, session.getId()));
        InterviewReport report = existing != null ? existing : new InterviewReport();
        report.setSessionId(session.getId());
        report.setUserId(session.getUserId());
        report.setMode(session.getMode());
        report.setOverallScore(parsed.overallScore());
        report.setSummary(parsed.summary());
        report.setStrengthsJson(toJsonQuietly(parsed.strengths()));
        report.setWeaknessesJson(toJsonQuietly(parsed.weaknesses()));
        report.setSuggestionsJson(toJsonQuietly(parsed.suggestions()));
        report.setLearningPathJson(toJsonQuietly(parsed.learningPath()));
        report.setMarkdownContent(markdown);

        if (existing == null) {
            reportMapper.insert(report);
        } else {
            reportMapper.updateById(report);
        }

        // 更新会话状态为 2（已生成报告）并回写综合分
        session.setStatus(2);
        session.setScore(parsed.overallScore());
        sessionMapper.updateById(session);
        log.info("面试报告已入库并更新会话状态: sessionId={}, score={}", session.getId(), parsed.overallScore());
    }

    private String saveFallbackReport(Long sessionId, String summary) {
        try {
            InterviewSession session = sessionMapper.selectById(sessionId);
            if (session == null) {
                return null;
            }
            List<InterviewRecord> records = recordMapper.selectList(
                    new LambdaQueryWrapper<InterviewRecord>()
                            .eq(InterviewRecord::getSessionId, sessionId)
                            .orderByAsc(InterviewRecord::getRoundNum, InterviewRecord::getId));
            ParsedReport fallback = new ParsedReport(
                    60, summary, List.of(), List.of("建议手动复盘下方对话记录"), List.of(), List.of());
            String md = buildMarkdownReport(session, records, fallback);
            persistReport(session, fallback, md);
            return "db://interview_report/" + sessionId + "#fallback";
        } catch (Exception e) {
            log.error("降级报告落库也失败: sessionId={}, err={}", sessionId, e.getMessage());
            return null;
        }
    }

    private String toJsonQuietly(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            return "[]";
        }
    }

    private record ParsedReport(
            int overallScore,
            String summary,
            List<String> strengths,
            List<String> weaknesses,
            List<String> suggestions,
            List<String> learningPath) {}
}
