'use client';

import { useEffect, useRef, useState } from 'react';
import { useRouter } from 'next/navigation';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { useUserStore } from '@/store/user';
import { tutorApi } from '@/lib/api';
import type {
  GapReportVO, KnowledgeGraphVO, LearningPathVO,
  TutorLessonAnswerVO, TutorLessonStartVO,
} from '@/types';
import {
  GraduationCap, Sparkles, BookOpen, Send, Loader2, CheckCircle2,
  AlertCircle, Network, MessageSquare, RefreshCw, Play,
} from 'lucide-react';

export default function TutorPage() {
  const router = useRouter();
  const { accessToken } = useUserStore();
  const [tab, setTab] = useState<'path' | 'lesson' | 'chat' | 'graph'>('path');
  const [loading, setLoading] = useState(true);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');

  const [gap, setGap] = useState<GapReportVO | null>(null);
  const [path, setPath] = useState<LearningPathVO | null>(null);

  // LangGraph 互动学习状态
  const [lesson, setLesson] = useState<TutorLessonStartVO | null>(null);
  const [lessonAnswer, setLessonAnswer] = useState('');
  const [lessonEval, setLessonEval] = useState<TutorLessonAnswerVO | null>(null);

  // SSE 答疑状态
  const [chatQuestion, setChatQuestion] = useState('');
  const [chatTopic, setChatTopic] = useState('');
  const [chatOutput, setChatOutput] = useState('');
  const [chatSources, setChatSources] = useState<{ docId?: number; title?: string }[]>([]);
  const [chatStreaming, setChatStreaming] = useState(false);
  const abortRef = useRef<{ abort: () => void } | null>(null);

  // 知识图谱状态
  const [graphTopic, setGraphTopic] = useState('Java');
  const [graph, setGraph] = useState<KnowledgeGraphVO | null>(null);

  const loadData = async () => {
    setLoading(true);
    setError('');
    try {
      const [gRes, pRes] = await Promise.all([
        tutorApi.latestGap().catch(() => ({ code: 0, data: null, message: '' })),
        tutorApi.currentPath().catch(() => ({ code: 0, data: null, message: '' })),
      ]);
      setGap(gRes.data || null);
      setPath(pRes.data || null);
    } catch (e: any) {
      setError(e.message || '加载 DeepTutor 数据失败');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (!accessToken) {
      router.push('/login');
      return;
    }
    loadData();
    return () => abortRef.current?.abort();
  }, [accessToken, router]);

  const handleAnalyzeGap = async () => {
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const res = await tutorApi.analyzeGap();
      if (res.code === 0) {
        setGap(res.data);
        setNotice('已完成目标岗位 Skill Gap 分析');
      } else {
        setError(res.message || 'Gap 分析失败，请先在「岗位匹配」锁定目标岗位');
      }
    } catch (e: any) {
      setError(e.message || 'Gap 分析失败，请先在「岗位匹配」锁定目标岗位');
    } finally {
      setBusy(false);
    }
  };

  const handleGeneratePath = async () => {
    setBusy(true);
    setError('');
    setNotice('');
    try {
      const res = await tutorApi.generatePath(gap?.id);
      if (res.code === 0) {
        setPath(res.data);
        setNotice('已生成个性化学习路径');
      } else {
        setError(res.message || '生成学习路径失败');
      }
    } catch (e: any) {
      setError(e.message || '生成学习路径失败');
    } finally {
      setBusy(false);
    }
  };

  const handleStartLesson = async (pathItemId?: number, knowledgePoint?: string, topic?: string) => {
    setBusy(true);
    setError('');
    setLessonEval(null);
    setLessonAnswer('');
    try {
      const res = await tutorApi.startLesson(pathItemId ? { pathItemId } : { knowledgePoint, topic });
      if (res.code === 0) {
        setLesson(res.data);
        setTab('lesson');
      } else {
        setError(res.message || '启动学习会话失败');
      }
    } catch (e: any) {
      setError(e.message || '启动学习会话失败');
    } finally {
      setBusy(false);
    }
  };

  const handleSubmitLessonAnswer = async () => {
    if (!lesson || !lessonAnswer.trim()) return;
    setBusy(true);
    setError('');
    try {
      const res = await tutorApi.answerLesson({ sessionId: lesson.sessionId, answer: lessonAnswer.trim() });
      if (res.code === 0) {
        setLessonEval(res.data);
        setLessonAnswer('');
        if (!res.data.completed && res.data.nextLesson && res.data.nextQuiz) {
          setLesson({
            ...lesson,
            lesson: res.data.nextLesson,
            quiz: res.data.nextQuiz,
            rounds: res.data.rounds,
          });
        } else if (res.data.completed) {
          setNotice('本知识点已结业！已发送 Kafka 事件自动为你生成 FSRS 复习卡');
          loadData();
        }
      } else {
        setError(res.message || '提交测验失败');
      }
    } catch (e: any) {
      setError(e.message || '提交测验失败');
    } finally {
      setBusy(false);
    }
  };

  const handleChat = (e: React.FormEvent) => {
    e.preventDefault();
    if (!chatQuestion.trim() || chatStreaming) return;
    abortRef.current?.abort();
    setChatOutput('');
    setChatSources([]);
    setChatStreaming(true);
    setError('');
    abortRef.current = tutorApi.chatStream(chatQuestion.trim(), chatTopic.trim() || undefined, {
      onSources: (s) => setChatSources(s),
      onDelta: (d) => setChatOutput((prev) => prev + d),
      onDone: () => setChatStreaming(false),
      onError: (msg) => {
        setError(msg);
        setChatStreaming(false);
      },
    });
  };

  const handleLoadGraph = async () => {
    if (!graphTopic.trim()) return;
    setBusy(true);
    setError('');
    try {
      const res = await tutorApi.getGraph(graphTopic.trim());
      if (res.code === 0) setGraph(res.data);
      else setError(res.message || '加载知识图谱失败');
    } catch (e: any) {
      setError(e.message || '加载知识图谱失败');
    } finally {
      setBusy(false);
    }
  };

  if (loading) {
    return (
      <div className="min-h-[60vh] flex items-center justify-center">
        <Loader2 className="w-6 h-6 animate-spin text-accent" />
      </div>
    );
  }

  return (
    <div className="max-w-6xl mx-auto px-6 py-8 space-y-6 animate-fade-in">
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <div className="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-accent-light text-accent-dark text-xs font-medium mb-2">
            <GraduationCap className="w-3.5 h-3.5" /> Python LangGraph 互动学习服务
          </div>
          <h1 className="font-display text-2xl font-bold">DeepTutor 智能补弱与精讲</h1>
          <p className="text-sm text-ink/60 mt-1">
            基于目标 JD Skill Gap 生成定制路径 → LangGraph 精讲测验补弱循环 → 结业自动写入题库 FSRS 复习队列
          </p>
        </div>
        <div className="flex items-center gap-2">
          <button
            onClick={handleAnalyzeGap}
            disabled={busy}
            className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl border border-surface-border bg-white text-sm font-medium hover:bg-surface-subtle disabled:opacity-50"
          >
            <RefreshCw className={`w-4 h-4 ${busy ? 'animate-spin' : ''}`} /> 重新分析 Gap
          </button>
          <button
            onClick={handleGeneratePath}
            disabled={busy}
            className="inline-flex items-center gap-1.5 px-4 py-2 rounded-xl bg-ink text-cream text-sm font-medium hover:bg-ink/90 disabled:opacity-50"
          >
            <Sparkles className="w-4 h-4" /> 生成/刷新学习路径
          </button>
        </div>
      </div>

      {error && (
        <div className="flex items-center gap-2 p-3 rounded-xl bg-red-50 border border-red-200 text-sm text-red-600">
          <AlertCircle className="w-4 h-4 flex-shrink-0" /> {error}
        </div>
      )}
      {notice && (
        <div className="flex items-center gap-2 p-3 rounded-xl bg-green-50 border border-green-200 text-sm text-green-700">
          <CheckCircle2 className="w-4 h-4 flex-shrink-0" /> {notice}
        </div>
      )}

      {/* Tab 导航 */}
      <div className="flex flex-wrap gap-2 border-b border-surface-border pb-2">
        {[
          { key: 'path', label: 'Gap 与学习路径', icon: BookOpen },
          { key: 'lesson', label: 'LangGraph 互动精讲', icon: GraduationCap },
          { key: 'chat', label: 'SSE 资料答疑', icon: MessageSquare },
          { key: 'graph', label: '知识图谱', icon: Network },
        ].map((t) => {
          const Icon = t.icon;
          return (
            <button
              key={t.key}
              onClick={() => setTab(t.key as any)}
              className={`inline-flex items-center gap-1.5 px-4 py-2 rounded-xl text-sm font-medium transition-colors ${
                tab === t.key ? 'bg-ink text-cream' : 'text-ink/60 hover:bg-surface-subtle'
              }`}
            >
              <Icon className="w-4 h-4" /> {t.label}
            </button>
          );
        })}
      </div>

      {/* Tab 1: Gap & 学习路径 */}
      {tab === 'path' && (
        <div className="grid grid-cols-1 lg:grid-cols-3 gap-6">
          <div className="bg-white border border-surface-border rounded-2xl p-5 space-y-4">
            <div className="font-medium text-sm">最新 Skill Gap 报告</div>
            {!gap ? (
              <p className="text-xs text-ink/50">暂无 Gap 报告。请先在「岗位匹配」锁定目标岗位，然后点击右上角「重新分析 Gap」。</p>
            ) : (
              <>
                <div className="text-3xl font-bold text-accent">{Math.round(gap.score)} 分</div>
                <div>
                  <div className="text-xs text-ink/50 mb-1.5">待补弱 Gap（{gap.gapSkills?.length || 0}）</div>
                  <div className="flex flex-wrap gap-1.5">
                    {(gap.gapSkills || []).map((g, i) => (
                      <span key={i} className="px-2.5 py-0.5 rounded-full bg-amber-50 text-amber-700 border border-amber-200 text-xs">
                        {g.name}
                      </span>
                    ))}
                  </div>
                </div>
                <div>
                  <div className="text-xs text-ink/50 mb-1.5">已覆盖技能（{gap.coveredSkills?.length || 0}）</div>
                  <div className="flex flex-wrap gap-1.5">
                    {(gap.coveredSkills || []).map((c, i) => (
                      <span key={i} className="px-2.5 py-0.5 rounded-full bg-green-50 text-green-700 border border-green-200 text-xs">
                        {c}
                      </span>
                    ))}
                  </div>
                </div>
              </>
            )}
          </div>

          <div className="lg:col-span-2 bg-white border border-surface-border rounded-2xl p-5 space-y-4">
            <div className="flex items-center justify-between">
              <div className="font-medium text-sm">{path?.title || '定制学习路径'}</div>
              {path?.progress && (
                <span className="text-xs text-ink/60">
                  进度 {path.progress.learned} / {path.progress.total}
                </span>
              )}
            </div>
            {!path || !path.items?.length ? (
              <div className="py-10 text-center text-sm text-ink/50">
                暂无活跃学习路径，点击右上角「生成/刷新学习路径」即可按先修依赖自动编排。
              </div>
            ) : (
              <div className="space-y-2.5">
                {path.items.map((item) => (
                  <div
                    key={item.id}
                    className="flex items-center justify-between gap-3 p-3.5 rounded-xl border border-surface-border bg-surface-subtle/40"
                  >
                    <div className="min-w-0">
                      <div className="flex items-center gap-2">
                        <span className="text-xs font-mono text-ink/40">#{item.seq}</span>
                        <span className="font-medium text-sm">{item.knowledgePoint}</span>
                        <span className="px-2 py-0.5 rounded bg-white border border-surface-border text-xs text-ink/60">
                          {item.topic}
                        </span>
                        {item.status === 'learned' && (
                          <span className="text-xs text-green-600 font-medium">已结业 ({item.score ?? 0}分)</span>
                        )}
                      </div>
                      {item.reason && <div className="text-xs text-ink/50 mt-1">{item.reason}</div>}
                    </div>
                    <button
                      onClick={() => handleStartLesson(item.id)}
                      disabled={busy}
                      className="flex-shrink-0 inline-flex items-center gap-1 px-3 py-1.5 rounded-lg bg-ink text-cream text-xs font-medium hover:bg-ink/90 disabled:opacity-50"
                    >
                      <Play className="w-3 h-3" /> {item.status === 'learned' ? '再学一次' : '开始精讲'}
                    </button>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      )}

      {/* Tab 2: LangGraph 互动精讲 */}
      {tab === 'lesson' && (
        <div className="bg-white border border-surface-border rounded-2xl p-6 space-y-5">
          {!lesson ? (
            <div className="text-center py-10 space-y-3">
              <p className="text-sm text-ink/60">请从「Gap 与学习路径」选择一个知识点开始精讲，或直接体验热门专题：</p>
              <div className="flex flex-wrap justify-center gap-2">
                {['Redis 持久化与高可用', 'Kafka 零拷贝与消息不丢失', 'JVM GC 调优实战'].map((kp) => (
                  <button
                    key={kp}
                    onClick={() => handleStartLesson(undefined, kp, 'Java后端')}
                    disabled={busy}
                    className="px-3.5 py-2 rounded-xl border border-surface-border text-xs font-medium hover:border-accent"
                  >
                    {kp}
                  </button>
                ))}
              </div>
            </div>
          ) : (
            <>
              <div className="flex items-center justify-between border-b border-surface-border pb-3">
                <div>
                  <span className="text-xs text-accent font-medium">{lesson.topic}</span>
                  <h2 className="font-bold text-lg">{lesson.knowledgePoint}</h2>
                </div>
                <span className="text-xs px-3 py-1 rounded-full bg-surface-subtle">第 {lesson.rounds + 1} 轮</span>
              </div>

              {lesson.outline?.length > 0 && (
                <div className="flex flex-wrap gap-1.5">
                  {lesson.outline.map((o, i) => (
                    <span key={i} className="px-2.5 py-1 rounded-lg bg-surface-subtle text-xs text-ink/70">
                      {i + 1}. {o}
                    </span>
                  ))}
                </div>
              )}

              <div className="prose prose-sm max-w-none bg-cream/60 rounded-xl p-5 border border-surface-border">
                <ReactMarkdown remarkPlugins={[remarkGfm]}>{lesson.lesson}</ReactMarkdown>
              </div>

              {lessonEval && (
                <div className={`p-4 rounded-xl border text-sm ${
                  lessonEval.evaluation.passed
                    ? 'bg-green-50 border-green-200 text-green-800'
                    : 'bg-amber-50 border-amber-200 text-amber-800'
                }`}>
                  <div className="font-bold">
                    测验评分：{lessonEval.evaluation.score} 分 · {lessonEval.evaluation.passed ? '通过结业' : '触发补弱循环，已为你重讲薄弱点'}
                  </div>
                  <p className="mt-1 text-xs">{lessonEval.evaluation.feedback}</p>
                </div>
              )}

              {!lessonEval?.completed && (
                <div className="space-y-3 border-t border-surface-border pt-4">
                  <div className="font-medium text-sm text-accent">随堂测验：{lesson.quiz?.question}</div>
                  <textarea
                    value={lessonAnswer}
                    onChange={(e) => setLessonAnswer(e.target.value)}
                    rows={4}
                    placeholder="输入你的理解（达标 ≥60 分即结业并自动推送至 FSRS 复习队列；未达标将自动针对薄弱点重讲）..."
                    className="w-full px-4 py-3 rounded-xl border border-surface-border bg-surface-subtle text-sm resize-none"
                  />
                  <button
                    onClick={handleSubmitLessonAnswer}
                    disabled={busy || !lessonAnswer.trim()}
                    className="inline-flex items-center gap-1.5 px-5 py-2.5 rounded-xl bg-ink text-cream text-sm font-medium disabled:opacity-50"
                  >
                    {busy ? <Loader2 className="w-4 h-4 animate-spin" /> : <Send className="w-4 h-4" />}
                    提交测验答案
                  </button>
                </div>
              )}
            </>
          )}
        </div>
      )}

      {/* Tab 3: SSE 答疑 */}
      {tab === 'chat' && (
        <div className="bg-white border border-surface-border rounded-2xl p-6 space-y-4">
          <form onSubmit={handleChat} className="flex flex-wrap gap-2">
            <input
              value={chatTopic}
              onChange={(e) => setChatTopic(e.target.value)}
              placeholder="专题过滤（可选，如 Kafka）"
              className="w-44 px-3 py-2.5 rounded-xl border border-surface-border bg-surface-subtle text-sm"
            />
            <input
              value={chatQuestion}
              onChange={(e) => setChatQuestion(e.target.value)}
              placeholder="向 DeepTutor 提问开源资料与面试考点（SSE 流式输出）..."
              className="flex-1 min-w-[240px] px-4 py-2.5 rounded-xl border border-surface-border bg-surface-subtle text-sm"
            />
            <button
              type="submit"
              disabled={chatStreaming || !chatQuestion.trim()}
              className="inline-flex items-center gap-1.5 px-5 py-2.5 rounded-xl bg-ink text-cream text-sm font-medium disabled:opacity-50"
            >
              {chatStreaming ? <Loader2 className="w-4 h-4 animate-spin" /> : <Send className="w-4 h-4" />}
              发送
            </button>
          </form>
          {chatSources.length > 0 && (
            <div className="flex flex-wrap gap-1.5 text-xs text-ink/60">
              <span>引用资料：</span>
              {chatSources.map((s, i) => (
                <span key={i} className="px-2 py-0.5 rounded bg-surface-subtle">{s.title || `文档 #${s.docId}`}</span>
              ))}
            </div>
          )}
          {chatOutput && (
            <div className="prose prose-sm max-w-none bg-cream/50 rounded-xl p-5 border border-surface-border">
              <ReactMarkdown remarkPlugins={[remarkGfm]}>{chatOutput}</ReactMarkdown>
            </div>
          )}
        </div>
      )}

      {/* Tab 4: 知识图谱 */}
      {tab === 'graph' && (
        <div className="bg-white border border-surface-border rounded-2xl p-6 space-y-4">
          <div className="flex gap-2">
            <input
              value={graphTopic}
              onChange={(e) => setGraphTopic(e.target.value)}
              placeholder="输入专题名，如 Java / Redis / Kafka"
              className="px-4 py-2 rounded-xl border border-surface-border bg-surface-subtle text-sm"
            />
            <button
              onClick={handleLoadGraph}
              disabled={busy}
              className="px-4 py-2 rounded-xl bg-ink text-cream text-sm font-medium"
            >
              查询图谱
            </button>
          </div>
          {!graph || !graph.nodes?.length ? (
            <p className="text-sm text-ink/50">暂无该专题图谱节点，可先导入学习资料并构建知识图谱。</p>
          ) : (
            <div className="space-y-4">
              <div className="grid grid-cols-1 sm:grid-cols-2 md:grid-cols-3 gap-3">
                {graph.nodes.map((n) => (
                  <div key={n.id} className="p-3.5 rounded-xl border border-surface-border bg-surface-subtle/40">
                    <div className="font-medium text-sm">{n.name}</div>
                    {n.description && <div className="text-xs text-ink/60 mt-1">{n.description}</div>}
                  </div>
                ))}
              </div>
              {graph.edges?.length > 0 && (
                <div className="text-xs text-ink/60 space-y-1 border-t border-surface-border pt-3">
                  <div className="font-medium text-ink/80">先修 / 关联边（{graph.edges.length}）</div>
                  {graph.edges.map((e, i) => {
                    const fromNode = graph.nodes.find((n) => n.id === e.from)?.name || e.from;
                    const toNode = graph.nodes.find((n) => n.id === e.to)?.name || e.to;
                    return (
                      <div key={i}>
                        {fromNode} <span className="text-accent">──({e.relation})──▶</span> {toNode}
                      </div>
                    );
                  })}
                </div>
              )}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
