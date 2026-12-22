'use client';

import { useState, useRef, useEffect, Suspense } from 'react';
import { useRouter, useSearchParams } from 'next/navigation';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { useUserStore } from '@/store/user';
import { interviewApi } from '@/lib/api';
import type { InterviewReportVO, InterviewSessionVO } from '@/types';
import {
  Brain, Send, Square, Loader2, MessageCircle, User,
  TrendingUp, CheckCircle2, AlertCircle, ArrowLeft, Target, Sparkles, History, FileText,
} from 'lucide-react';

interface ChatMessage {
  role: 'interviewer' | 'user';
  content: string;
  mastery?: number;
  directive?: string;
}

const MODE_OPTIONS = [
  { mode: 3, title: 'JD + 简历实战压测', desc: '基于目标岗位 Skill Gap 与简历项目深挖', badge: '推荐' },
  { mode: 4, title: '简历 + FSRS 查漏', desc: '顽固薄弱点 > FSRS 逾期题 > 简历高频八股', badge: '闭环' },
  { mode: 2, title: '大厂随机模拟', desc: '全题库随机抽题与多轮追问', badge: '' },
  { mode: 1, title: '指定题库突击', desc: '选择特定题库 ID 定向练习', badge: '' },
];

function InterviewPageInner() {
  const router = useRouter();
  const searchParams = useSearchParams();
  const { accessToken } = useUserStore();
  const [phase, setPhase] = useState<'config' | 'interview' | 'ended'>('config');
  const [mode, setMode] = useState<number>(3);
  const [bankId, setBankId] = useState<number | undefined>(undefined);
  const [sessionId, setSessionId] = useState<string | null>(null);
  const [strategySummary, setStrategySummary] = useState<string>('');
  const [focusTopics, setFocusTopics] = useState<string[]>([]);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [answer, setAnswer] = useState('');
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [mastery, setMastery] = useState<number | null>(null);

  // 报告与历史
  const [report, setReport] = useState<InterviewReportVO | null>(null);
  const [reportLoading, setReportLoading] = useState(false);
  const [history, setHistory] = useState<InterviewSessionVO[]>([]);
  const scrollRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const paramMode = Number(searchParams.get('mode'));
    if ([1, 2, 3, 4].includes(paramMode)) {
      setMode(paramMode);
    }
  }, [searchParams]);

  useEffect(() => {
    if (!accessToken) {
      router.push('/login');
      return;
    }
    interviewApi.history().then((res) => {
      if (res.code === 0 && res.data) setHistory(res.data);
    }).catch(() => {});
  }, [accessToken, router]);

  useEffect(() => {
    scrollRef.current?.scrollTo({ top: scrollRef.current.scrollHeight, behavior: 'smooth' });
  }, [messages]);

  // 面试结束后轮询拉取持久化报告（最多轮询 12 次 × 3s = 36s）
  useEffect(() => {
    if (phase !== 'ended' || !sessionId) return;
    let cancelled = false;
    let attempts = 0;
    const poll = async () => {
      setReportLoading(true);
      try {
        const res = await interviewApi.report(sessionId);
        if (cancelled) return;
        if (res.code === 0 && res.data) {
          setReport(res.data);
          if (res.data.status === 2) {
            setReportLoading(false);
            return;
          }
        }
      } catch { /* ignore */ }
      attempts += 1;
      if (!cancelled && attempts < 12) {
        setTimeout(poll, 3000);
      } else if (!cancelled) {
        setReportLoading(false);
      }
    };
    poll();
    return () => { cancelled = true; };
  }, [phase, sessionId]);

  const handleStart = async () => {
    setLoading(true);
    setError('');
    setReport(null);
    try {
      const res = await interviewApi.start({ mode, bankId });
      if (res.code === 0 && res.data) {
        setSessionId(String(res.data.sessionId));
        setStrategySummary(res.data.strategySummary || '');
        setFocusTopics(res.data.focusTopics || []);
        setMessages([{ role: 'interviewer', content: res.data.openingQuestion }]);
        setPhase('interview');
      } else {
        setError(res.message || '启动面试失败');
      }
    } catch (e: any) {
      setError(e.message || '网络错误');
    } finally {
      setLoading(false);
    }
  };

  const handleAnswer = async () => {
    if (!answer.trim() || !sessionId) return;
    const userAnswer = answer.trim();
    setAnswer('');
    setMessages(prev => [...prev, { role: 'user', content: userAnswer }]);
    setLoading(true);
    setError('');
    try {
      const res = await interviewApi.answer({ sessionId, answer: userAnswer });
      if (res.code === 0 && res.data) {
        const data = res.data;
        setMastery(data.currentTopicMastery);
        setMessages(prev => [...prev, {
          role: 'interviewer',
          content: data.replyToUser,
          mastery: data.currentTopicMastery,
          directive: data.actionDirective,
        }]);
        if (data.isEnded) {
          setPhase('ended');
        }
      } else {
        setError(res.message || '提交回答失败');
      }
    } catch (e: any) {
      setError(e.message || '网络错误');
    } finally {
      setLoading(false);
    }
  };

  const handleEnd = async () => {
    if (!sessionId) return;
    setLoading(true);
    try {
      await interviewApi.end(sessionId);
      setPhase('ended');
    } catch (e: any) {
      setError(e.message || '结束面试失败');
    } finally {
      setLoading(false);
    }
  };

  const openHistoryReport = (sid: string) => {
    setSessionId(String(sid));
    setMessages([]);
    setReport(null);
    setPhase('ended');
  };

  const directiveLabel = (d?: string) => {
    switch (d) {
      case 'DEEP_DIVE': return '深度追问';
      case 'NEXT_QUESTION': return '下一题';
      case 'END_INTERVIEW': return '面试结束';
      default: return '';
    }
  };

  const masteryColor = (m: number) =>
    m >= 80 ? 'bg-green-500' : m >= 60 ? 'bg-amber-500' : 'bg-red-500';

  // ========== 配置阶段 ==========
  if (phase === 'config') {
    return (
      <div className="animate-fade-in max-w-5xl mx-auto px-6 py-10 grid grid-cols-1 lg:grid-cols-3 gap-6">
        <div className="lg:col-span-2">
          <div className="mb-6">
            <div className="inline-flex items-center gap-2 px-3.5 py-1 rounded-full bg-accent-light mb-3">
              <Brain className="w-4 h-4 text-accent" />
              <span className="text-xs font-medium text-accent-dark">AI 模拟面试 · 双模式策略 + Harness 护栏</span>
            </div>
            <h1 className="font-display text-3xl font-bold mb-2">选择你的模拟面试模式</h1>
            <p className="text-sm text-ink/60">融合目标岗位 JD、简历项目与 FSRS 遗忘曲线，实时评估并生成结构化评估报告</p>
          </div>

          <div className="bg-white border border-surface-border rounded-2xl p-6 space-y-5">
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              {MODE_OPTIONS.map((opt) => (
                <button
                  key={opt.mode}
                  onClick={() => setMode(opt.mode)}
                  className={`p-4 rounded-xl border-2 text-left transition-all ${
                    mode === opt.mode
                      ? 'border-accent bg-accent-light'
                      : 'border-surface-border hover:border-ink/20'
                  }`}
                >
                  <div className="flex items-center justify-between mb-1">
                    <span className="font-medium text-sm">{opt.title}</span>
                    {opt.badge && (
                      <span className="px-2 py-0.5 rounded-full bg-white text-accent text-[11px] font-medium">
                        {opt.badge}
                      </span>
                    )}
                  </div>
                  <div className="text-xs text-ink/60">{opt.desc}</div>
                </button>
              ))}
            </div>

            {mode === 1 && (
              <div>
                <label className="block text-sm font-medium text-ink/80 mb-2">题库 ID</label>
                <input
                  type="number"
                  value={bankId ?? ''}
                  onChange={e => setBankId(e.target.value ? Number(e.target.value) : undefined)}
                  placeholder="输入题库 ID"
                  className="w-full px-4 py-2.5 rounded-xl border border-surface-border bg-surface-subtle focus:outline-none focus:border-accent"
                />
              </div>
            )}

            {error && (
              <div className="flex items-center gap-2 text-sm text-red-600 bg-red-50 rounded-lg px-3 py-2">
                <AlertCircle className="w-4 h-4 flex-shrink-0" />
                <span>{error}</span>
              </div>
            )}

            <button
              onClick={handleStart}
              disabled={loading}
              className="w-full py-3 rounded-xl bg-ink text-cream font-medium hover:bg-ink/90 transition-all disabled:opacity-50 flex items-center justify-center gap-2"
            >
              {loading ? <><Loader2 className="w-4 h-4 animate-spin" /> 正在装配面试上下文...</> : <>开始模拟面试</>}
            </button>
          </div>
        </div>

        {/* 历史面试列表 */}
        <div className="bg-white border border-surface-border rounded-2xl p-5 space-y-3 h-fit">
          <div className="flex items-center gap-2 font-medium text-sm">
            <History className="w-4 h-4 text-accent" /> 最近面试与报告
          </div>
          {history.length === 0 ? (
            <p className="text-xs text-ink/50 py-4">暂无历史面试记录</p>
          ) : (
            <div className="space-y-2 max-h-[420px] overflow-y-auto">
              {history.map((h) => (
                <button
                  key={h.sessionId}
                  onClick={() => openHistoryReport(h.sessionId)}
                  className="w-full text-left p-3 rounded-xl border border-surface-border hover:border-accent/40 hover:bg-surface-subtle/50 transition-all"
                >
                  <div className="flex items-center justify-between text-xs font-medium">
                    <span>{h.modeName}</span>
                    <span className={h.status === 2 ? 'text-green-600' : 'text-ink/40'}>
                      {h.status === 2 ? `${h.score ?? '-'} 分` : h.status === 1 ? '生成中' : '进行中'}
                    </span>
                  </div>
                  <div className="text-[11px] text-ink/40 mt-1">
                    {h.createTime ? new Date(h.createTime).toLocaleString() : `会话 #${h.sessionId}`}
                  </div>
                </button>
              ))}
            </div>
          )}
        </div>
      </div>
    );
  }

  // ========== 面试进行中 / 已结束报告展示 ==========
  return (
    <div className="animate-fade-in flex flex-col h-[calc(100vh-4rem)]">
      {/* 顶部状态栏 */}
      <div className="border-b border-surface-border bg-white px-6 py-3 flex items-center justify-between">
        <div className="flex items-center gap-3">
          <button
            onClick={() => setPhase('config')}
            className="p-1.5 rounded-lg hover:bg-surface-subtle transition-colors"
          >
            <ArrowLeft className="w-4 h-4 text-ink/60" />
          </button>
          <div className="flex items-center gap-2">
            <div className="w-8 h-8 rounded-lg bg-accent-light flex items-center justify-center">
              <Brain className="w-4 h-4 text-accent" />
            </div>
            <div>
              <div className="text-sm font-medium">AI 模拟面试</div>
              <div className="text-xs text-ink/50">
                {strategySummary || (phase === 'ended' ? '已结束' : `会话 #${sessionId}`)}
              </div>
            </div>
          </div>
        </div>

        <div className="flex items-center gap-4">
          {mastery !== null && (
            <div className="flex items-center gap-2 px-3 py-1.5 rounded-full bg-surface-subtle">
              <TrendingUp className="w-4 h-4 text-accent" />
              <span className="text-xs font-medium">掌握度 {mastery}</span>
              <div className="w-16 h-1.5 rounded-full bg-ink/10 overflow-hidden">
                <div className={`h-full ${masteryColor(mastery)}`} style={{ width: `${Math.min(100, mastery)}%` }} />
              </div>
            </div>
          )}
          {phase === 'interview' && (
            <button
              onClick={handleEnd}
              disabled={loading}
              className="flex items-center gap-1.5 px-4 py-1.5 rounded-lg border border-red-200 text-red-600 text-sm font-medium hover:bg-red-50 disabled:opacity-50"
            >
              <Square className="w-3.5 h-3.5" /> 结束面试
            </button>
          )}
        </div>
      </div>

      {/* 对话 & 报告区域 */}
      <div ref={scrollRef} className="flex-1 overflow-y-auto px-6 py-6 bg-cream">
        <div className="max-w-3xl mx-auto space-y-4">
          {focusTopics.length > 0 && phase === 'interview' && (
            <div className="flex flex-wrap items-center gap-1.5 px-4 py-2.5 rounded-xl bg-white border border-surface-border text-xs">
              <Target className="w-3.5 h-3.5 text-accent" />
              <span className="text-ink/60">本场重点考察：</span>
              {focusTopics.map((t, i) => (
                <span key={i} className="px-2 py-0.5 rounded-full bg-accent-light text-accent-dark">{t}</span>
              ))}
            </div>
          )}

          {messages.map((msg, i) => (
            <div key={i} className={`flex gap-3 ${msg.role === 'user' ? 'flex-row-reverse' : ''}`}>
              <div className={`flex-shrink-0 w-9 h-9 rounded-lg flex items-center justify-center ${
                msg.role === 'interviewer' ? 'bg-accent-light' : 'bg-ink'
              }`}>
                {msg.role === 'interviewer'
                  ? <Brain className="w-5 h-5 text-accent" />
                  : <User className="w-5 h-5 text-cream" />}
              </div>
              <div className={`max-w-[80%] ${msg.role === 'user' ? 'items-end' : 'items-start'} flex flex-col gap-1`}>
                {msg.directive && (
                  <div className="flex items-center gap-1.5">
                    {msg.directive === 'END_INTERVIEW'
                      ? <CheckCircle2 className="w-3.5 h-3.5 text-green-600" />
                      : <MessageCircle className="w-3.5 h-3.5 text-accent" />}
                    <span className="text-xs font-medium text-ink/50">
                      {directiveLabel(msg.directive)}
                      {msg.mastery !== undefined && msg.mastery > 0 && ` · 掌握度 ${msg.mastery}`}
                    </span>
                  </div>
                )}
                <div className={`px-4 py-3 rounded-2xl ${
                  msg.role === 'interviewer'
                    ? 'bg-white border border-surface-border rounded-tl-sm'
                    : 'bg-ink text-cream rounded-tr-sm'
                }`}>
                  <div className="text-sm leading-relaxed whitespace-pre-wrap">{msg.content}</div>
                </div>
              </div>
            </div>
          ))}

          {loading && (
            <div className="flex gap-3">
              <div className="flex-shrink-0 w-9 h-9 rounded-lg bg-accent-light flex items-center justify-center">
                <Brain className="w-5 h-5 text-accent" />
              </div>
              <div className="px-4 py-3 rounded-2xl bg-white border border-surface-border rounded-tl-sm flex items-center gap-1.5">
                <Loader2 className="w-4 h-4 animate-spin text-accent" />
                <span className="text-xs text-ink/50">面试官评估中...</span>
              </div>
            </div>
          )}

          {/* 面试评估报告卡片 */}
          {phase === 'ended' && (
            <div className="bg-white border border-surface-border rounded-2xl p-6 space-y-5 mt-4">
              <div className="flex items-center justify-between border-b border-surface-border pb-4">
                <div className="flex items-center gap-2">
                  <FileText className="w-5 h-5 text-accent" />
                  <h2 className="font-display text-lg font-bold">AI 面试综合评估报告</h2>
                </div>
                {report?.status === 2 && report.overallScore !== undefined && (
                  <div className="px-4 py-1.5 rounded-full bg-accent-light text-accent-dark font-bold">
                    综合评分 {report.overallScore} / 100
                  </div>
                )}
              </div>

              {reportLoading && report?.status !== 2 ? (
                <div className="py-10 text-center space-y-2">
                  <Loader2 className="w-6 h-6 animate-spin text-accent mx-auto" />
                  <p className="text-sm text-ink/60">Kafka 消费者正在异步生成评估报告并整合语义记忆，请稍候...</p>
                </div>
              ) : report?.status === 2 ? (
                <div className="space-y-4">
                  {report.summary && (
                    <div className="p-4 rounded-xl bg-surface-subtle text-sm text-ink/80">{report.summary}</div>
                  )}
                  <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                    {report.strengths?.length > 0 && (
                      <div className="p-4 rounded-xl bg-green-50 border border-green-200">
                        <div className="text-xs font-bold text-green-800 mb-2">亮点与优势</div>
                        <ul className="list-disc list-inside text-xs text-green-800 space-y-1">
                          {report.strengths.map((s, i) => <li key={i}>{s}</li>)}
                        </ul>
                      </div>
                    )}
                    {report.weaknesses?.length > 0 && (
                      <div className="p-4 rounded-xl bg-amber-50 border border-amber-200">
                        <div className="text-xs font-bold text-amber-800 mb-2">薄弱点暴露（已反哺 DeepTutor）</div>
                        <ul className="list-disc list-inside text-xs text-amber-800 space-y-1">
                          {report.weaknesses.map((w, i) => <li key={i}>{w}</li>)}
                        </ul>
                      </div>
                    )}
                  </div>
                  {report.learningPath?.length > 0 && (
                    <div className="p-4 rounded-xl border border-surface-border">
                      <div className="text-xs font-bold text-ink/80 mb-2 flex items-center gap-1">
                        <Sparkles className="w-3.5 h-3.5 text-accent" /> 推荐补弱方向
                      </div>
                      <div className="flex flex-wrap gap-2">
                        {report.learningPath.map((lp, i) => (
                          <span key={i} className="px-2.5 py-1 rounded-full bg-accent-light text-accent-dark text-xs">
                            {i + 1}. {lp}
                          </span>
                        ))}
                      </div>
                    </div>
                  )}
                  {report.markdownContent && (
                    <details className="border border-surface-border rounded-xl p-4">
                      <summary className="text-xs font-medium cursor-pointer text-ink/70">展开完整 Markdown 评估与对话回放</summary>
                      <div className="prose prose-sm max-w-none mt-3">
                        <ReactMarkdown remarkPlugins={[remarkGfm]}>{report.markdownContent}</ReactMarkdown>
                      </div>
                    </details>
                  )}
                </div>
              ) : (
                <p className="text-sm text-ink/60 text-center py-6">报告正在后台生成中，稍后可在历史面试列表查看。</p>
              )}

              <div className="flex justify-end gap-2 pt-2">
                <button
                  onClick={() => router.push('/tutor')}
                  className="px-4 py-2 rounded-xl border border-surface-border text-sm font-medium hover:bg-surface-subtle"
                >
                  去 DeepTutor 补弱
                </button>
                <button
                  onClick={() => setPhase('config')}
                  className="px-5 py-2 rounded-xl bg-ink text-cream text-sm font-medium hover:bg-ink/90"
                >
                  返回面试大厅
                </button>
              </div>
            </div>
          )}
        </div>
      </div>

      {/* 输入区域 */}
      {phase === 'interview' && (
        <div className="border-t border-surface-border bg-white px-6 py-4">
          <div className="max-w-3xl mx-auto">
            {error && (
              <div className="flex items-center gap-2 text-sm text-red-600 bg-red-50 rounded-lg px-3 py-2 mb-3">
                <AlertCircle className="w-4 h-4 flex-shrink-0" />
                <span>{error}</span>
              </div>
            )}
            <div className="flex gap-3 items-end">
              <textarea
                value={answer}
                onChange={e => setAnswer(e.target.value)}
                onKeyDown={e => {
                  if (e.key === 'Enter' && !e.shiftKey) {
                    e.preventDefault();
                    handleAnswer();
                  }
                }}
                placeholder="输入你的回答... (Enter 发送, Shift+Enter 换行)"
                rows={2}
                disabled={loading}
                className="flex-1 px-4 py-3 rounded-xl border border-surface-border bg-surface-subtle focus:outline-none focus:border-accent resize-none disabled:opacity-50"
              />
              <button
                onClick={handleAnswer}
                disabled={loading || !answer.trim()}
                className="flex-shrink-0 w-12 h-12 rounded-xl bg-ink text-cream flex items-center justify-center hover:bg-ink/90 disabled:opacity-30"
              >
                {loading ? <Loader2 className="w-5 h-5 animate-spin" /> : <Send className="w-5 h-5" />}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

export default function InterviewPage() {
  return (
    <Suspense fallback={<div className="min-h-[60vh] flex items-center justify-center"><Loader2 className="w-6 h-6 animate-spin text-accent" /></div>}>
      <InterviewPageInner />
    </Suspense>
  );
}
