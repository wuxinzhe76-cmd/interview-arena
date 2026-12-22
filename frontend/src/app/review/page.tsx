'use client';

import { useEffect, useState } from 'react';
import Link from 'next/link';
import { useRouter } from 'next/navigation';
import { useUserStore } from '@/store/user';
import { memoryApi } from '@/lib/api';
import type {
  CardDetailVO, HeatmapDay, MemoryStats, TodayReviewItem,
  ReviewSessionQuestionVO, ReviewSessionAnswerVO,
} from '@/types';
import {
  CalendarClock, Flame, Loader2, Timer, TrendingUp, ChevronDown, ChevronUp,
  BellRing, Sparkles, Send, CheckCircle2, X,
} from 'lucide-react';

const STATE_LABEL: Record<number, string> = { 0: '新学', 1: '学习中', 2: '复习中', 3: '重学中' };

/** 记忆曲线 SVG（未来 30 天留存率，90% 目标线） */
function CurveChart({ detail }: { detail: CardDetailVO }) {
  const curve = detail.curve || [];
  if (curve.length === 0) return <p className="text-xs text-ink/40 py-2">暂无曲线数据</p>;
  const W = 320, H = 120, PAD = 10;
  const maxDay = curve[curve.length - 1].dayOffset || 30;
  const x = (d: number) => PAD + (d / maxDay) * (W - PAD * 2);
  const y = (r: number) => H - PAD - (r / 100) * (H - PAD * 2);
  const points = curve.map((p) => `${x(p.dayOffset).toFixed(1)},${y(p.retentionPercent).toFixed(1)}`).join(' ');
  return (
    <svg viewBox={`0 0 ${W} ${H}`} className="w-full max-w-md">
      {/* 90% 目标留存线 */}
      <line x1={PAD} y1={y(90)} x2={W - PAD} y2={y(90)} stroke="#2563EB" strokeDasharray="4 3" strokeWidth="1" opacity="0.5" />
      <text x={W - PAD - 26} y={y(90) - 4} fontSize="8" fill="#2563EB" opacity="0.7">90%</text>
      <polyline points={points} fill="none" stroke="#1A1A1A" strokeWidth="1.8" strokeLinejoin="round" />
      <text x={PAD} y={H - 1} fontSize="8" fill="#1A1A1A" opacity="0.4">今天</text>
      <text x={W - PAD - 20} y={H - 1} fontSize="8" fill="#1A1A1A" opacity="0.4">{maxDay}天后</text>
    </svg>
  );
}

/** GitHub 式复习热力图（近 365 天，7 行 × N 周列） */
function Heatmap({ days }: { days: HeatmapDay[] }) {
  const color = (c: number) =>
    c === 0 ? 'bg-surface-subtle' : c <= 2 ? 'bg-green-200' : c <= 5 ? 'bg-green-400' : 'bg-green-600';
  // 按周分组：第一列从首个日期所在周的周一开始补空
  const cells: (HeatmapDay | null)[] = [];
  if (days.length > 0) {
    const first = new Date(days[0].date + 'T00:00:00');
    const lead = (first.getDay() + 6) % 7; // 周一=0
    for (let i = 0; i < lead; i++) cells.push(null);
    cells.push(...days);
  }
  return (
    <div className="overflow-x-auto pb-1">
      <div className="grid grid-rows-7 grid-flow-col gap-[3px] w-max">
        {cells.map((d, i) =>
          d ? (
            <div key={d.date} title={`${d.date} · 复习 ${d.count} 次`}
              className={`w-[11px] h-[11px] rounded-[3px] ${color(d.count)}`} />
          ) : (
            <div key={`empty-${i}`} className="w-[11px] h-[11px]" />
          )
        )}
      </div>
      <div className="flex items-center gap-1.5 mt-2 text-xs text-ink/40">
        <span>少</span>
        <div className="w-[11px] h-[11px] rounded-[3px] bg-surface-subtle" />
        <div className="w-[11px] h-[11px] rounded-[3px] bg-green-200" />
        <div className="w-[11px] h-[11px] rounded-[3px] bg-green-400" />
        <div className="w-[11px] h-[11px] rounded-[3px] bg-green-600" />
        <span>多</span>
      </div>
    </div>
  );
}

export default function ReviewCenterPage() {
  const router = useRouter();
  const { accessToken } = useUserStore();
  const [loading, setLoading] = useState(true);
  const [stats, setStats] = useState<MemoryStats | null>(null);
  const [today, setToday] = useState<TodayReviewItem[]>([]);
  const [heatmap, setHeatmap] = useState<HeatmapDay[]>([]);
  const [expanded, setExpanded] = useState<number | null>(null);
  const [details, setDetails] = useState<Record<number, CardDetailVO>>({});
  const [dailyTime, setDailyTime] = useState('20:00');
  const [savingTime, setSavingTime] = useState(false);
  const [timeSaved, setTimeSaved] = useState(false);

  // 复习 Agent 连续会话状态（里程碑 B）
  const [reviewSessionId, setReviewSessionId] = useState<string | null>(null);
  const [currentReviewQ, setCurrentReviewQ] = useState<ReviewSessionQuestionVO | null>(null);
  const [reviewAnswer, setReviewAnswer] = useState('');
  const [reviewBusy, setReviewBusy] = useState(false);
  const [reviewFeedback, setReviewFeedback] = useState<ReviewSessionAnswerVO | null>(null);
  const [reviewStartTs, setReviewStartTs] = useState<number>(Date.now());
  const [reviewErr, setReviewErr] = useState('');

  useEffect(() => {
    if (!accessToken) {
      router.push('/login');
      return;
    }
    (async () => {
      try {
        const [s, t, h] = await Promise.all([
          memoryApi.stats(), memoryApi.todayReview(), memoryApi.heatmap(365),
        ]);
        setStats(s.data);
        setToday(t.data);
        setHeatmap(h.data);
        // 进入复习页即清除红点提醒
        memoryApi.ackReminder().catch(() => {});
      } catch (err) {
        console.error(err);
      } finally {
        setLoading(false);
      }
    })();
  }, [accessToken, router]);

  const toggleExpand = async (questionId: number) => {
    if (expanded === questionId) {
      setExpanded(null);
      return;
    }
    setExpanded(questionId);
    if (!details[questionId]) {
      try {
        const res = await memoryApi.cardDetail(questionId);
        setDetails((prev) => ({ ...prev, [questionId]: res.data }));
      } catch (err) {
        console.error(err);
      }
    }
  };

  const saveSchedule = async () => {
    setSavingTime(true);
    setTimeSaved(false);
    try {
      await memoryApi.scheduleConfig(dailyTime);
      setTimeSaved(true);
    } catch (err) {
      console.error(err);
    } finally {
      setSavingTime(false);
    }
  };

  const startAgentReview = async () => {
    setReviewBusy(true);
    setReviewErr('');
    setReviewFeedback(null);
    setReviewAnswer('');
    try {
      const res = await memoryApi.startReviewSession(10);
      if (res.code === 0 && res.data && !res.data.empty && res.data.currentQuestion) {
        setReviewSessionId(res.data.sessionId);
        setCurrentReviewQ(res.data.currentQuestion);
        setReviewStartTs(Date.now());
      } else {
        setReviewErr('今日暂无到期复习项');
      }
    } catch (e: any) {
      setReviewErr(e.message || '启动复习会话失败');
    } finally {
      setReviewBusy(false);
    }
  };

  const submitAgentAnswer = async () => {
    if (!reviewSessionId || !reviewAnswer.trim()) return;
    setReviewBusy(true);
    setReviewErr('');
    const elapsed = Math.max(1, Math.round((Date.now() - reviewStartTs) / 1000));
    try {
      const res = await memoryApi.answerReviewSession({
        sessionId: reviewSessionId,
        answer: reviewAnswer.trim(),
        durationSeconds: elapsed,
      });
      if (res.code === 0 && res.data) {
        setReviewFeedback(res.data);
        setReviewAnswer('');
        if (res.data.completed) {
          setCurrentReviewQ(null);
          // 刷新统计与队列
          const [s, t] = await Promise.all([memoryApi.stats(), memoryApi.todayReview()]);
          setStats(s.data);
          setToday(t.data);
        } else if (res.data.nextQuestion) {
          setCurrentReviewQ(res.data.nextQuestion);
          setReviewStartTs(Date.now());
        }
      } else {
        setReviewErr(res.message || '提交失败');
      }
    } catch (e: any) {
      setReviewErr(e.message || '提交失败');
    } finally {
      setReviewBusy(false);
    }
  };

  const closeAgentReview = () => {
    setReviewSessionId(null);
    setCurrentReviewQ(null);
    setReviewFeedback(null);
    setReviewErr('');
  };

  const fmtTotal = (s: number) =>
    s >= 3600 ? `${(s / 3600).toFixed(1)} 小时` : `${Math.floor(s / 60)} 分钟`;

  if (!accessToken || loading) {
    return <div className="p-12 text-center text-ink/40"><Loader2 className="w-5 h-5 animate-spin inline mr-2" />加载中...</div>;
  }

  return (
    <div className="animate-fade-in max-w-5xl mx-auto">
      <div className="flex items-center justify-between mb-6">
        <h1 className="font-display text-3xl font-bold">复习中心</h1>
        <div className="flex items-center gap-3">
          {today.length > 0 && !reviewSessionId && (
            <button
              onClick={startAgentReview}
              disabled={reviewBusy}
              className="inline-flex items-center gap-1.5 px-4 py-2 rounded-xl bg-ink text-cream text-sm font-medium hover:bg-ink/90 disabled:opacity-50"
            >
              {reviewBusy ? <Loader2 className="w-4 h-4 animate-spin" /> : <Sparkles className="w-4 h-4" />}
              开始今日复习（AI 变式追问）
            </button>
          )}
          <Link href="/problems" className="text-sm text-accent hover:text-accent-dark">去题库 →</Link>
        </div>
      </div>

      {/* 复习 Agent 连续会话面板（里程碑 B） */}
      {reviewErr && (
        <div className="mb-4 px-4 py-2.5 rounded-xl bg-red-50 border border-red-200 text-sm text-red-600">
          {reviewErr}
        </div>
      )}
      {reviewSessionId && (
        <div className="mb-6 bg-white rounded-2xl border-2 border-accent/40 p-6 space-y-4">
          <div className="flex items-center justify-between border-b border-surface-border pb-3">
            <div className="flex items-center gap-2">
              <Sparkles className="w-4 h-4 text-accent" />
              <span className="font-bold text-sm">复习 Agent 连续会话（防背位置变式提问 + FSRS 自动调期）</span>
            </div>
            <button onClick={closeAgentReview} className="p-1 rounded-lg hover:bg-surface-subtle">
              <X className="w-4 h-4 text-ink/50" />
            </button>
          </div>

          {reviewFeedback && (
            <div className="p-4 rounded-xl bg-surface-subtle/70 border border-surface-border space-y-2 text-xs">
              <div className="flex items-center justify-between font-bold text-sm">
                <span>上题得分：{reviewFeedback.evaluation.score} 分</span>
                <span className="text-accent">下次复习：+{reviewFeedback.evaluation.intervalDays} 天</span>
              </div>
              <p className="text-ink/80">{reviewFeedback.evaluation.feedback}</p>
              <div className="flex flex-wrap gap-1.5">
                {(reviewFeedback.evaluation.hitPoints || []).map((p, i) => (
                  <span key={`h-${i}`} className="px-2 py-0.5 rounded-full bg-green-50 text-green-700 border border-green-200">✓ {p}</span>
                ))}
                {(reviewFeedback.evaluation.missingPoints || []).map((p, i) => (
                  <span key={`m-${i}`} className="px-2 py-0.5 rounded-full bg-amber-50 text-amber-700 border border-amber-200">缺口：{p}</span>
                ))}
              </div>
            </div>
          )}

          {currentReviewQ ? (
            <div className="space-y-3">
              <div className="flex items-center justify-between text-xs text-ink/50">
                <span>进度：{currentReviewQ.index} / {currentReviewQ.total}</span>
                <span>原题：{currentReviewQ.originalTitle}</span>
              </div>
              <div className="p-4 rounded-xl bg-accent-light/50 border border-accent/20 text-sm font-medium leading-relaxed">
                {currentReviewQ.variantPrompt}
              </div>
              <textarea
                value={reviewAnswer}
                onChange={(e) => setReviewAnswer(e.target.value)}
                rows={4}
                placeholder="用自己的话作答，AI 将按核心考点评分并更新你的 FSRS 遗忘曲线..."
                className="w-full px-4 py-3 rounded-xl border border-surface-border bg-surface-subtle text-sm resize-none"
              />
              <button
                onClick={submitAgentAnswer}
                disabled={reviewBusy || !reviewAnswer.trim()}
                className="inline-flex items-center gap-1.5 px-5 py-2.5 rounded-xl bg-ink text-cream text-sm font-medium disabled:opacity-50"
              >
                {reviewBusy ? <Loader2 className="w-4 h-4 animate-spin" /> : <Send className="w-4 h-4" />}
                提交并进入下一题
              </button>
            </div>
          ) : (
            <div className="py-6 text-center space-y-2">
              <CheckCircle2 className="w-8 h-8 text-green-600 mx-auto" />
              <div className="font-bold">今日复习会话已全部完成！</div>
              <p className="text-xs text-ink/60">
                共完成 {reviewFeedback?.completedCount ?? 0} 题，本场平均分 {reviewFeedback?.avgScore ?? 0} 分，FSRS 曲线已更新。
              </p>
            </div>
          )}
        </div>
      )}

      {/* 统计卡片 */}
      <div className="grid grid-cols-2 lg:grid-cols-4 gap-3 mb-6">
        {[
          { icon: CalendarClock, label: '今日已复习', value: `${stats?.todayCount ?? 0} 题` },
          { icon: Flame, label: '连续复习', value: `${stats?.streakDays ?? 0} 天` },
          { icon: Timer, label: '累计时长', value: fmtTotal(stats?.totalSeconds ?? 0) },
          { icon: TrendingUp, label: '今日待复习', value: `${today.length} 题` },
        ].map((c) => (
          <div key={c.label} className="bg-white rounded-2xl border border-surface-border px-5 py-4">
            <p className="text-xs text-ink/50 flex items-center gap-1.5"><c.icon className="w-3.5 h-3.5" />{c.label}</p>
            <p className="text-2xl font-bold mt-1.5">{c.value}</p>
          </div>
        ))}
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-3 gap-4">
        {/* 今日复习队列 */}
        <div className="lg:col-span-2 bg-white rounded-2xl border border-surface-border overflow-hidden">
          <div className="px-6 py-3 border-b border-surface-border font-medium text-sm text-ink/70">
            今日复习队列（逾期优先）
          </div>
          {today.length === 0 ? (
            <div className="px-6 py-10 text-center text-sm text-ink/40">
              今天没有到期复习项。去题库浏览或提交答案，系统会自动安排复习
            </div>
          ) : (
            <ul className="divide-y divide-surface-border">
              {today.map((item) => (
                <li key={item.questionId}>
                  <div className="px-6 py-3 flex items-center gap-3">
                    <button onClick={() => toggleExpand(item.questionId)}
                      className="flex-1 flex items-center gap-3 text-left min-w-0">
                      {expanded === item.questionId
                        ? <ChevronUp className="w-4 h-4 text-ink/40 shrink-0" />
                        : <ChevronDown className="w-4 h-4 text-ink/40 shrink-0" />}
                      <span className="text-sm font-medium truncate">{item.title}</span>
                      {item.overdue && (
                        <span className="shrink-0 px-2 py-0.5 rounded-full text-xs bg-red-50 text-red-600 border border-red-200">逾期</span>
                      )}
                      <span className="shrink-0 px-2 py-0.5 rounded-full text-xs bg-surface-subtle text-ink/50">
                        {STATE_LABEL[item.state] || '新学'} · {item.reps} 次
                      </span>
                    </button>
                    <Link href={`/problems/${item.questionId}`}
                      className="shrink-0 px-3 py-1.5 rounded-lg bg-ink text-cream text-xs font-medium hover:bg-ink/90">
                      去复习
                    </Link>
                  </div>
                  {expanded === item.questionId && (
                    <div className="px-6 pb-4 animate-fade-in">
                      {details[item.questionId] ? (
                        <div className="grid grid-cols-1 sm:grid-cols-2 gap-4">
                          <div>
                            <p className="text-xs text-ink/50 mb-1">记忆曲线（未来 30 天留存率）</p>
                            <CurveChart detail={details[item.questionId]} />
                          </div>
                          <div>
                            <p className="text-xs text-ink/50 mb-1">最近复习记录</p>
                            <ul className="space-y-1.5">
                              {(details[item.questionId].recentLogs || []).slice(0, 5).map((l) => (
                                <li key={l.attemptId} className="text-xs text-ink/60 flex items-center gap-2">
                                  <span className="text-ink/40">{new Date(l.createdAt).toLocaleDateString('zh-CN')}</span>
                                  <span className={`px-1.5 py-0.5 rounded border ${
                                    l.rating >= 3 ? 'bg-green-50 text-green-700 border-green-200' : 'bg-amber-50 text-amber-700 border-amber-200'
                                  }`}>
                                    {['', '忘了', '模糊', '掌握', '秒答'][l.rating]}
                                  </span>
                                  <span className="text-ink/40">{l.triggerSource === 'SUBMIT_ANSWER' ? '作答' : l.triggerSource === 'MARK_MEMORIZED' ? '标记背诵' : '复习'}</span>
                                </li>
                              ))}
                              {(details[item.questionId].recentLogs || []).length === 0 && (
                                <li className="text-xs text-ink/40">暂无记录</li>
                              )}
                            </ul>
                          </div>
                        </div>
                      ) : (
                        <p className="text-xs text-ink/40"><Loader2 className="w-3 h-3 animate-spin inline mr-1" />加载曲线...</p>
                      )}
                    </div>
                  )}
                </li>
              ))}
            </ul>
          )}
        </div>

        {/* 右栏：提醒设置 + 热力图 */}
        <div className="space-y-4">
          <div className="bg-white rounded-2xl border border-surface-border px-6 py-5">
            <p className="font-medium text-sm text-ink/70 flex items-center gap-2 mb-3">
              <BellRing className="w-4 h-4" /> 每日复习提醒
            </p>
            <div className="flex items-center gap-2">
              <input type="time" value={dailyTime} onChange={(e) => { setDailyTime(e.target.value); setTimeSaved(false); }}
                className="flex-1 rounded-lg border border-surface-border bg-surface-subtle/40 px-3 py-2 text-sm focus:outline-none focus:border-accent/50" />
              <button onClick={saveSchedule} disabled={savingTime}
                className="px-4 py-2 rounded-lg bg-ink text-cream text-sm font-medium hover:bg-ink/90 disabled:opacity-50">
                {savingTime ? <Loader2 className="w-4 h-4 animate-spin" /> : '保存'}
              </button>
            </div>
            <p className="text-xs text-ink/40 mt-2">
              {timeSaved ? '✓ 已保存，到点导航栏亮红点提醒' : '到点后导航栏「复习中心」亮红点（第一期不做强制跳转）'}
            </p>
          </div>

          <div className="bg-white rounded-2xl border border-surface-border px-6 py-5">
            <p className="font-medium text-sm text-ink/70 mb-3">复习热力图（近一年）</p>
            <Heatmap days={heatmap} />
          </div>
        </div>
      </div>
    </div>
  );
}
