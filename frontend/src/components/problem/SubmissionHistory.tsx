'use client';

import { useEffect, useState } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { memoryApi } from '@/lib/api';
import { useUserStore } from '@/store/user';
import type { ReviewAttemptVO } from '@/types';
import { History, ChevronDown, ChevronUp, Loader2 } from 'lucide-react';

const RATING_LABEL: Record<number, { text: string; cls: string }> = {
  1: { text: '忘了', cls: 'bg-red-50 text-red-700 border-red-200' },
  2: { text: '模糊', cls: 'bg-amber-50 text-amber-700 border-amber-200' },
  3: { text: '掌握', cls: 'bg-green-50 text-green-700 border-green-200' },
  4: { text: '秒答', cls: 'bg-accent-light text-accent-dark border-blue-200' },
};

/**
 * 历史作答回看（只展示最近 5 次提交）：答案原文 + AI 点评全文 + 评级 + 耗时
 * 数据源：review_attempt_log 不可变流水（trigger_source=SUBMIT_ANSWER）
 */
export function SubmissionHistory({ questionId, refreshKey }: { questionId: number; refreshKey: number }) {
  const { accessToken } = useUserStore();
  const [logs, setLogs] = useState<ReviewAttemptVO[]>([]);
  const [loading, setLoading] = useState(true);
  const [openId, setOpenId] = useState<string | null>(null);

  useEffect(() => {
    if (!accessToken) {
      setLoading(false);
      return;
    }
    setLoading(true);
    memoryApi.cardDetail(questionId)
      .then((res) => setLogs(res.data.submitLogs || []))
      .catch(() => setLogs([]))
      .finally(() => setLoading(false));
  }, [questionId, refreshKey, accessToken]);

  if (!accessToken || (!loading && logs.length === 0)) return null;

  return (
    <div className="bg-white rounded-2xl border border-surface-border overflow-hidden mb-4">
      <div className="px-6 py-3 border-b border-surface-border flex items-center justify-between">
        <span className="font-medium text-sm text-ink/70 flex items-center gap-2">
          <History className="w-4 h-4" />
          历史作答与 AI 点评
        </span>
        <span className="text-xs text-ink/40">最近 {logs.length} 次提交</span>
      </div>
      {loading ? (
        <div className="px-6 py-6 text-center text-sm text-ink/40">
          <Loader2 className="w-4 h-4 animate-spin inline mr-2" />加载中...
        </div>
      ) : (
        <ul className="divide-y divide-surface-border">
          {logs.map((log) => {
            const rating = RATING_LABEL[log.rating];
            const open = openId === log.attemptId;
            return (
              <li key={log.attemptId}>
                <button
                  onClick={() => setOpenId(open ? null : log.attemptId)}
                  className="w-full px-6 py-3 flex items-center gap-3 text-left hover:bg-surface-subtle/50 transition-colors"
                >
                  {open ? <ChevronUp className="w-4 h-4 text-ink/40 shrink-0" /> : <ChevronDown className="w-4 h-4 text-ink/40 shrink-0" />}
                  <span className="text-xs text-ink/50 shrink-0">
                    {new Date(log.createdAt).toLocaleString('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })}
                  </span>
                  {rating && (
                    <span className={`shrink-0 px-2 py-0.5 rounded-full text-xs border ${rating.cls}`}>{rating.text}</span>
                  )}
                  <span className="text-xs text-ink/40 shrink-0">
                    用时 {log.durationSeconds >= 60 ? `${Math.floor(log.durationSeconds / 60)}分${log.durationSeconds % 60}秒` : `${log.durationSeconds}秒`}
                  </span>
                  <span className="text-sm text-ink/60 truncate">{log.aiFeedback || '（无点评）'}</span>
                </button>
                {open && (
                  <div className="px-6 pb-5 space-y-3 animate-fade-in">
                    <div>
                      <p className="text-xs font-medium text-ink/50 mb-1.5">我的答案</p>
                      <div className="rounded-xl bg-surface-subtle/50 border border-surface-border px-4 py-3 text-sm text-ink/80 whitespace-pre-wrap leading-relaxed">
                        {log.userAnswer || '（空）'}
                      </div>
                    </div>
                    <div>
                      <p className="text-xs font-medium text-ink/50 mb-1.5">AI 点评</p>
                      <div className="prose prose-sm max-w-none text-ink/80 leading-relaxed">
                        <ReactMarkdown remarkPlugins={[remarkGfm]}>{log.aiFeedback || '（无点评）'}</ReactMarkdown>
                      </div>
                    </div>
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      )}
    </div>
  );
}
