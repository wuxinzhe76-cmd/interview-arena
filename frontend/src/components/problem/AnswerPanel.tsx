'use client';

import { useEffect, useRef, useState } from 'react';
import Link from 'next/link';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { memoryApi } from '@/lib/api';
import { useUserStore } from '@/store/user';
import type { SubmitAnswerResult } from '@/types';
import { Loader2, Send, Sparkles, CalendarClock, CheckCircle2, AlertTriangle } from 'lucide-react';

const RATING_CONFIG: Record<number, { label: string; cls: string }> = {
  1: { label: '忘了 · 6小时后再测', cls: 'bg-red-50 text-red-700 border-red-200' },
  2: { label: '模糊 · 需加强', cls: 'bg-amber-50 text-amber-700 border-amber-200' },
  3: { label: '掌握 · 按计划复习', cls: 'bg-green-50 text-green-700 border-green-200' },
  4: { label: '秒答 · 间隔拉长', cls: 'bg-accent-light text-accent-dark border-blue-200' },
};

/**
 * 八股作答面板（面试鸭式：先自己答 → 提交 → AI 分析建议 → FSRS 排期）
 * 计时从首次输入开始，提交时把真实耗时带给后端（复习时长统计口径）。
 */
export function AnswerPanel({ questionId, onSubmitted }: { questionId: number; onSubmitted?: () => void }) {
  const { accessToken } = useUserStore();
  const [answer, setAnswer] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [result, setResult] = useState<SubmitAnswerResult | null>(null);
  const [error, setError] = useState('');
  const [elapsed, setElapsed] = useState(0);
  const startRef = useRef<number | null>(null);

  // 计时器：首次输入启动，每秒刷新显示
  useEffect(() => {
    const timer = setInterval(() => {
      if (startRef.current != null) {
        setElapsed(Math.floor((Date.now() - startRef.current) / 1000));
      }
    }, 1000);
    return () => clearInterval(timer);
  }, []);

  const handleChange = (value: string) => {
    if (startRef.current == null && value.length > 0) {
      startRef.current = Date.now();
    }
    setAnswer(value);
  };

  const handleSubmit = async () => {
    if (!answer.trim() || submitting) return;
    setSubmitting(true);
    setError('');
    try {
      const durationSeconds = startRef.current != null
        ? Math.floor((Date.now() - startRef.current) / 1000) : 0;
      const res = await memoryApi.submitAnswer({ questionId, answer, durationSeconds });
      setResult(res.data);
      onSubmitted?.();
    } catch (err: any) {
      setError(err.message || '提交失败，请重试');
    } finally {
      setSubmitting(false);
    }
  };

  const fmtDuration = (s: number) =>
    s >= 60 ? `${Math.floor(s / 60)}分${s % 60}秒` : `${s}秒`;

  if (!accessToken) {
    return (
      <div className="bg-white rounded-2xl border border-surface-border px-6 py-5 mb-4 text-center">
        <p className="text-sm text-ink/60 mb-3">登录后提交自己的答案，获得 AI 点评与记忆曲线排期</p>
        <Link href="/login" className="inline-block px-4 py-2 rounded-xl bg-ink text-cream text-sm font-medium hover:bg-ink/90">
          去登录
        </Link>
      </div>
    );
  }

  return (
    <div className="mb-4 space-y-4">
      {/* 作答窗口 */}
      <div className="bg-white rounded-2xl border border-surface-border overflow-hidden">
        <div className="px-6 py-3 border-b border-surface-border flex items-center justify-between">
          <span className="font-medium text-sm text-ink/70 flex items-center gap-2">
            <Send className="w-4 h-4" />
            我的作答
          </span>
          <span className="text-xs text-ink/40">
            {elapsed > 0 ? `已用时 ${fmtDuration(elapsed)}` : '先自己答，再看参考答案'}
          </span>
        </div>
        <div className="px-6 py-4">
          <textarea
            value={answer}
            onChange={(e) => handleChange(e.target.value)}
            placeholder="凭记忆写下你的答案（提交后 AI 会对照考点评分并给出建议）..."
            rows={6}
            maxLength={20000}
            className="w-full resize-y rounded-xl border border-surface-border bg-surface-subtle/40 px-4 py-3 text-sm leading-relaxed focus:outline-none focus:border-accent/50 focus:bg-white transition-colors"
          />
          <div className="mt-3 flex items-center justify-between">
            <span className="text-xs text-ink/40">{answer.length} / 20000 字</span>
            <button
              onClick={handleSubmit}
              disabled={submitting || !answer.trim()}
              className="inline-flex items-center gap-1.5 px-5 py-2 rounded-xl bg-ink text-cream text-sm font-medium hover:bg-ink/90 transition-colors disabled:opacity-50"
            >
              {submitting ? <><Loader2 className="w-4 h-4 animate-spin" /> AI 评分中...</> : <><Sparkles className="w-4 h-4" /> 提交并获取 AI 分析</>}
            </button>
          </div>
          {error && <p className="mt-2 text-sm text-red-600">{error}</p>}
        </div>
      </div>

      {/* AI 分析结果 */}
      {result && (
        <div className="bg-white rounded-2xl border border-surface-border overflow-hidden animate-slide-up">
          <div className="px-6 py-3 border-b border-surface-border flex items-center justify-between">
            <span className="font-medium text-sm text-ink/70 flex items-center gap-2">
              <Sparkles className="w-4 h-4 text-accent" />
              AI 分析
            </span>
            <span className={`px-2.5 py-0.5 rounded-full text-xs font-medium border ${RATING_CONFIG[result.rating]?.cls || ''}`}>
              {RATING_CONFIG[result.rating]?.label || '已评估'}
            </span>
          </div>
          <div className="px-6 py-5 space-y-4">
            {/* 分数 */}
            <div className="flex items-center gap-4">
              <div className={`w-16 h-16 rounded-2xl flex items-center justify-center text-2xl font-bold border ${
                result.score >= 90 ? 'bg-accent-light text-accent-dark border-blue-200'
                : result.score >= 70 ? 'bg-green-50 text-green-700 border-green-200'
                : result.score >= 40 ? 'bg-amber-50 text-amber-700 border-amber-200'
                : 'bg-red-50 text-red-700 border-red-200'
              }`}>
                {result.score}
              </div>
              <div className="text-sm text-ink/60">
                <p>对照核心考点的命中得分</p>
                <p className="flex items-center gap-1 mt-1 text-ink/50">
                  <CalendarClock className="w-3.5 h-3.5" />
                  {result.rating === 1
                    ? '6 小时后安排重测'
                    : `下次复习：${new Date(result.nextReviewAt).toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })}（约 ${result.intervalDays} 天后）`}
                </p>
              </div>
            </div>

            {/* 点评 */}
            <div className="prose prose-sm max-w-none text-ink/80 leading-relaxed">
              <ReactMarkdown remarkPlugins={[remarkGfm]}>{result.feedback}</ReactMarkdown>
            </div>

            {/* 命中 / 缺口 */}
            {(result.hitPoints.length > 0 || result.missingPoints.length > 0) && (
              <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
                {result.hitPoints.length > 0 && (
                  <div className="rounded-xl bg-green-50/60 border border-green-100 px-4 py-3">
                    <p className="text-xs font-medium text-green-700 flex items-center gap-1 mb-2">
                      <CheckCircle2 className="w-3.5 h-3.5" /> 答对的要点
                    </p>
                    <div className="flex flex-wrap gap-1.5">
                      {result.hitPoints.map((p, i) => (
                        <span key={i} className="px-2 py-0.5 rounded-md bg-white text-xs text-green-700 border border-green-200">{p}</span>
                      ))}
                    </div>
                  </div>
                )}
                {result.missingPoints.length > 0 && (
                  <div className="rounded-xl bg-amber-50/60 border border-amber-100 px-4 py-3">
                    <p className="text-xs font-medium text-amber-700 flex items-center gap-1 mb-2">
                      <AlertTriangle className="w-3.5 h-3.5" /> 关键缺口
                    </p>
                    <div className="flex flex-wrap gap-1.5">
                      {result.missingPoints.map((p, i) => (
                        <span key={i} className="px-2 py-0.5 rounded-md bg-white text-xs text-amber-700 border border-amber-200">{p}</span>
                      ))}
                    </div>
                  </div>
                )}
              </div>
            )}

            <p className="text-xs text-ink/40">
              本次作答已记入记忆曲线 · 可在<Link href="/review" className="text-accent hover:underline mx-1">复习中心</Link>查看排期与统计
            </p>
          </div>
        </div>
      )}
    </div>
  );
}
