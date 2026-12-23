'use client';

import { useCallback, useEffect, useState } from 'react';
import { useRouter } from 'next/navigation';
import {
  AlertCircle,
  ExternalLink,
  GraduationCap,
  Loader2,
  RefreshCw,
  ShieldCheck,
} from 'lucide-react';
import { userApi } from '@/lib/api';
import { useUserStore } from '@/store/user';

function resolveDeepTutorOrigin(): string {
  const configured = process.env.NEXT_PUBLIC_DEEPTUTOR_ORIGIN;
  if (configured && configured.trim()) {
    return configured.replace(/\/$/, '');
  }
  if (typeof window === 'undefined') {
    return 'http://127.0.0.1:3782';
  }
  return `${window.location.protocol}//${window.location.hostname}:3782`;
}

export default function TutorPage() {
  const router = useRouter();
  const { accessToken, user } = useUserStore();

  const [iframeUrl, setIframeUrl] = useState<string>('');
  const [dtUsername, setDtUsername] = useState<string>('');
  const [loading, setLoading] = useState<boolean>(false);
  const [openingNewTab, setOpeningNewTab] = useState<boolean>(false);
  const [error, setError] = useState<string>('');
  const [iframeKey, setIframeKey] = useState<number>(0);

  const issueEmbedSession = useCallback(async () => {
    setLoading(true);
    setError('');
    try {
      const res = await userApi.deepTutorSso();
      const sso = res.data;
      if (!sso?.ticket) {
        throw new Error('未获取到 DeepTutor SSO 票据');
      }
      const origin = resolveDeepTutorOrigin();
      setDtUsername(sso.username);
      setIframeUrl(`${origin}/dt-sso/callback?ticket=${encodeURIComponent(sso.ticket)}`);
      setIframeKey((k) => k + 1);
    } catch (e: any) {
      setError(e?.message || '连接 HKUDS/DeepTutor 失败，请确认容器已启动且已完成登录');
    } finally {
      setLoading(false);
    }
  }, []);

  const openInNewTab = async () => {
    setOpeningNewTab(true);
    setError('');
    try {
      // 票据是一次性的，新窗口打开需要单独签发一张新票据
      const res = await userApi.deepTutorSso();
      const sso = res.data;
      if (!sso?.ticket) {
        throw new Error('签发新窗口 SSO 票据失败');
      }
      const origin = resolveDeepTutorOrigin();
      window.open(
        `${origin}/dt-sso/callback?ticket=${encodeURIComponent(sso.ticket)}`,
        '_blank',
        'noopener,noreferrer'
      );
    } catch (e: any) {
      setError(e?.message || '打开新窗口失败');
    } finally {
      setOpeningNewTab(false);
    }
  };

  useEffect(() => {
    if (accessToken) {
      issueEmbedSession();
    } else {
      setIframeUrl('');
      setDtUsername('');
    }
  }, [accessToken, issueEmbedSession]);

  if (!accessToken) {
    return (
      <div className="max-w-lg mx-auto my-20 p-8 rounded-2xl border border-surface-border bg-white text-center space-y-4">
        <GraduationCap className="w-10 h-10 text-accent mx-auto" />
        <h1 className="text-xl font-bold text-ink">HKUDS / DeepTutor 智能学习空间</h1>
        <p className="text-sm text-ink/60 leading-relaxed">
          DeepTutor 已接入 Interview Arena 统一网关鉴权（Token Exchange SSO）。请先登录您的平台账号，系统将自动为您分配隔离的 DeepTutor 学习空间与权限。
        </p>
        <button
          onClick={() => router.push('/login')}
          className="px-5 py-2.5 rounded-xl bg-ink text-cream text-sm font-medium hover:bg-ink/90"
        >
          去登录
        </button>
      </div>
    );
  }

  return (
    <div className="space-y-4">
      {/* 顶部统一网关状态栏 */}
      <div className="flex flex-wrap items-center justify-between gap-3 px-4 py-3 rounded-2xl border border-surface-border bg-white">
        <div className="flex items-center gap-3">
          <div className="w-9 h-9 rounded-xl bg-accent/10 text-accent flex items-center justify-center">
            <GraduationCap className="w-5 h-5" />
          </div>
          <div>
            <div className="flex items-center gap-2">
              <h1 className="text-base font-bold text-ink">HKUDS / DeepTutor 学习空间</h1>
              <span className="inline-flex items-center gap-1 px-2 py-0.5 rounded-full text-xs bg-emerald-50 text-emerald-700 border border-emerald-200">
                <ShieldCheck className="w-3.5 h-3.5" />
                统一网关 SSO 受控
              </span>
            </div>
            <p className="text-xs text-ink/55 mt-0.5">
              当前平台用户：{user?.username || '已登录'}
              {dtUsername ? ` · DeepTutor 隔离账号：${dtUsername}` : ''} · 平台登出后 DeepTutor 权限自动吊销
            </p>
          </div>
        </div>

        <div className="flex items-center gap-2">
          <button
            onClick={issueEmbedSession}
            disabled={loading}
            className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl border border-surface-border bg-white text-xs font-medium text-ink hover:bg-surface-subtle disabled:opacity-50"
          >
            <RefreshCw className={`w-3.5 h-3.5 ${loading ? 'animate-spin' : ''}`} />
            刷新会话
          </button>
          <button
            onClick={openInNewTab}
            disabled={openingNewTab || loading}
            className="inline-flex items-center gap-1.5 px-3.5 py-2 rounded-xl bg-ink text-cream text-xs font-medium hover:bg-ink/90 disabled:opacity-50"
          >
            {openingNewTab ? (
              <Loader2 className="w-3.5 h-3.5 animate-spin" />
            ) : (
              <ExternalLink className="w-3.5 h-3.5" />
            )}
            新窗口全屏打开
          </button>
        </div>
      </div>

      {error && (
        <div className="flex items-start gap-2.5 p-4 rounded-xl bg-red-50 border border-red-200 text-sm text-red-700">
          <AlertCircle className="w-4 h-4 flex-shrink-0 mt-0.5" />
          <div className="space-y-1">
            <div>{error}</div>
            <div className="text-xs text-red-600/80">
              提示：如果 DeepTutor 正在首次拉取镜像或启动，请等待约 30-60 秒后点击「刷新会话」；公网访问请确认服务器安全组已放行 3782 端口。
            </div>
          </div>
        </div>
      )}

      {/* 官方 HKUDS/DeepTutor 嵌入式工作区 */}
      <div className="relative rounded-2xl border border-surface-border bg-white overflow-hidden shadow-sm">
        {loading && !iframeUrl && (
          <div className="flex flex-col items-center justify-center h-[760px] gap-3 text-ink/60">
            <Loader2 className="w-7 h-7 animate-spin text-accent" />
            <div className="text-sm">正在通过统一网关签发 DeepTutor SSO 票据并初始化您的专属空间...</div>
          </div>
        )}

        {iframeUrl && (
          <iframe
            key={iframeKey}
            src={iframeUrl}
            title="HKUDS DeepTutor Workspace"
            className="w-full h-[calc(100vh-190px)] min-h-[720px] border-0 bg-white"
            allow="clipboard-read; clipboard-write; microphone"
          />
        )}
      </div>
    </div>
  );
}
