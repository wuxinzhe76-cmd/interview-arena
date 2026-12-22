'use client';

import { useEffect, useState } from 'react';
import { useRouter } from 'next/navigation';
import { useUserStore } from '@/store/user';
import { jobApi } from '@/lib/api';
import type { JobMatchResult, JobVO, ResumeVO, TargetJobPayload } from '@/types';
import {
  Briefcase, FileText, Target, Sparkles, Plus, Globe, CheckCircle2,
  Loader2, AlertCircle, ArrowRight, RefreshCw,
} from 'lucide-react';

export default function JobsPage() {
  const router = useRouter();
  const { accessToken } = useUserStore();
  const [tab, setTab] = useState<'jobs' | 'resume' | 'match'>('jobs');
  const [loading, setLoading] = useState(true);
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');

  const [jobs, setJobs] = useState<JobVO[]>([]);
  const [target, setTarget] = useState<TargetJobPayload | null>(null);
  const [resume, setResume] = useState<ResumeVO | null>(null);
  const [matchResult, setMatchResult] = useState<JobMatchResult | null>(null);

  // 录入 JD 表单
  const [title, setTitle] = useState('');
  const [company, setCompany] = useState('');
  const [city, setCity] = useState('北京');
  const [jdText, setJdText] = useState('');
  const [crawlUrl, setCrawlUrl] = useState('');

  // 简历表单
  const [resumeName, setResumeName] = useState('我的主简历');
  const [resumeText, setResumeText] = useState('');

  const loadAll = async () => {
    setLoading(true);
    setError('');
    try {
      const [jobsRes, targetRes, resumeRes] = await Promise.all([
        jobApi.listPage({ current: 1, pageSize: 20 }),
        jobApi.currentTarget().catch(() => ({ code: 0, data: null, message: '' })),
        jobApi.latestResume().catch(() => ({ code: 0, data: null, message: '' })),
      ]);
      setJobs(jobsRes.data?.records || []);
      setTarget(targetRes.data || null);
      setResume(resumeRes.data || null);
      if (resumeRes.data?.rawText) {
        setResumeText(resumeRes.data.rawText);
        setResumeName(resumeRes.data.name || '我的主简历');
      }
    } catch (e: any) {
      setError(e.message || '加载招聘数据失败');
    } finally {
      setLoading(false);
    }
  };

  useEffect(() => {
    if (!accessToken) {
      router.push('/login');
      return;
    }
    loadAll();
  }, [accessToken, router]);

  const handleAddJob = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!title.trim() || jdText.trim().length < 10) {
      setError('请填写岗位标题和至少 10 字的 JD 描述');
      return;
    }
    setSubmitting(true);
    setError('');
    setNotice('');
    try {
      const res = await jobApi.add({ title: title.trim(), company: company.trim(), city: city.trim(), jdText: jdText.trim() });
      if (res.code === 0) {
        setNotice(`岗位「${res.data.title}」已入库并完成技能抽取`);
        setTitle('');
        setCompany('');
        setJdText('');
        await loadAll();
      } else {
        setError(res.message || '录入失败');
      }
    } catch (e: any) {
      setError(e.message || '录入失败');
    } finally {
      setSubmitting(false);
    }
  };

  const handleCrawl = async () => {
    if (!crawlUrl.trim()) return;
    setSubmitting(true);
    setError('');
    setNotice('');
    try {
      const res = await jobApi.submitCrawl(crawlUrl.trim());
      if (res.code === 0) {
        setNotice(`已提交合规采集任务 #${res.data.taskId}（校验 SSRF + robots.txt），完成后自动入库`);
        setCrawlUrl('');
      } else {
        setError(res.message || '提交采集失败');
      }
    } catch (e: any) {
      setError(e.message || '提交采集失败');
    } finally {
      setSubmitting(false);
    }
  };

  const handleSaveResume = async (e: React.FormEvent) => {
    e.preventDefault();
    if (resumeText.trim().length < 20) {
      setError('简历内容至少 20 字');
      return;
    }
    setSubmitting(true);
    setError('');
    setNotice('');
    try {
      const res = await jobApi.addResume({ name: resumeName.trim(), rawText: resumeText.trim() });
      if (res.code === 0) {
        setResume(res.data);
        setNotice('简历已保存并完成技能与项目结构化解析');
      } else {
        setError(res.message || '简历解析失败');
      }
    } catch (e: any) {
      setError(e.message || '简历解析失败');
    } finally {
      setSubmitting(false);
    }
  };

  const handleSelectTarget = async (jobId: number) => {
    setSubmitting(true);
    setError('');
    setNotice('');
    try {
      const res = await jobApi.selectTarget(jobId);
      if (res.code === 0) {
        setNotice(`已锁定目标岗位「${res.data.jobTitle}」，已触发 Kafka 事件驱动 DeepTutor 更新学习路径`);
        await loadAll();
      } else {
        setError(res.message || '锁定失败');
      }
    } catch (e: any) {
      setError(e.message || '锁定失败');
    } finally {
      setSubmitting(false);
    }
  };

  const handleMatch = async (jobId: number) => {
    setSubmitting(true);
    setError('');
    try {
      const res = await jobApi.match({ jobId, resumeId: resume?.id });
      if (res.code === 0) {
        setMatchResult(res.data);
        setTab('match');
      } else {
        setError(res.message || '匹配计算失败（请先保存简历）');
      }
    } catch (e: any) {
      setError(e.message || '匹配计算失败（请先保存简历）');
    } finally {
      setSubmitting(false);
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
      {/* 顶部闭环引导栏 */}
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div>
          <div className="inline-flex items-center gap-2 px-3 py-1 rounded-full bg-accent-light text-accent-dark text-xs font-medium mb-2">
            <Briefcase className="w-3.5 h-3.5" /> 求职闭环起点 · Python 招聘服务
          </div>
          <h1 className="font-display text-2xl font-bold">目标岗位与简历匹配</h1>
          <p className="text-sm text-ink/60 mt-1">
            录入目标 JD → 解析简历 → 计算 Skill Gap → 锁定目标岗位驱动 DeepTutor 与 JD 模拟面试
          </p>
        </div>
        <button
          onClick={loadAll}
          className="inline-flex items-center gap-1.5 px-3 py-2 rounded-xl border border-surface-border bg-white text-sm hover:bg-surface-subtle"
        >
          <RefreshCw className="w-4 h-4" /> 刷新
        </button>
      </div>

      {/* 当前目标岗位卡片 */}
      {target?.job && (
        <div className="bg-white border-2 border-accent/40 rounded-2xl p-5 flex flex-wrap items-center justify-between gap-4">
          <div>
            <div className="flex items-center gap-2 text-xs text-accent font-medium mb-1">
              <Target className="w-4 h-4" /> 当前已锁定目标岗位
            </div>
            <div className="text-lg font-bold">
              {target.job.company ? `${target.job.company} · ` : ''}{target.job.title}
              {target.job.city && <span className="ml-2 text-xs font-normal text-ink/50">{target.job.city}</span>}
            </div>
            <div className="flex flex-wrap gap-1.5 mt-2">
              {(target.skills || []).slice(0, 8).map((s, i) => (
                <span key={i} className="px-2.5 py-0.5 rounded-full bg-accent-light text-accent-dark text-xs">
                  {s.name} · 权重{s.weight}
                </span>
              ))}
            </div>
          </div>
          <div className="flex items-center gap-2">
            <button
              onClick={() => router.push('/tutor')}
              className="inline-flex items-center gap-1.5 px-4 py-2 rounded-xl border border-surface-border bg-white text-sm font-medium hover:bg-surface-subtle"
            >
              去 DeepTutor 补弱 <ArrowRight className="w-4 h-4" />
            </button>
            <button
              onClick={() => router.push('/interview?mode=3')}
              className="inline-flex items-center gap-1.5 px-4 py-2 rounded-xl bg-ink text-cream text-sm font-medium hover:bg-ink/90"
            >
              <Sparkles className="w-4 h-4" /> 开启 JD+简历模拟面试
            </button>
          </div>
        </div>
      )}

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

      {/* Tab 切换 */}
      <div className="flex gap-2 border-b border-surface-border pb-2">
        {[
          { key: 'jobs', label: `岗位库 (${jobs.length})`, icon: Briefcase },
          { key: 'resume', label: resume ? '我的简历（已解析）' : '上传/粘贴简历', icon: FileText },
          { key: 'match', label: '匹配度与 Skill Gap', icon: Sparkles },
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

      {/* Tab 1: 岗位库 */}
      {tab === 'jobs' && (
        <div className="grid grid-cols-1 lg:grid-cols-3 gap-6">
          <div className="space-y-4">
            <form onSubmit={handleAddJob} className="bg-white border border-surface-border rounded-2xl p-5 space-y-3">
              <div className="flex items-center gap-2 font-medium text-sm">
                <Plus className="w-4 h-4 text-accent" /> 手动录入目标岗位 JD
              </div>
              <input
                value={title}
                onChange={(e) => setTitle(e.target.value)}
                placeholder="岗位名称，如：Java 后端工程师（AI方向）"
                className="w-full px-3 py-2 rounded-xl border border-surface-border text-sm bg-surface-subtle"
              />
              <div className="grid grid-cols-2 gap-2">
                <input
                  value={company}
                  onChange={(e) => setCompany(e.target.value)}
                  placeholder="公司名称"
                  className="px-3 py-2 rounded-xl border border-surface-border text-sm bg-surface-subtle"
                />
                <input
                  value={city}
                  onChange={(e) => setCity(e.target.value)}
                  placeholder="城市"
                  className="px-3 py-2 rounded-xl border border-surface-border text-sm bg-surface-subtle"
                />
              </div>
              <textarea
                value={jdText}
                onChange={(e) => setJdText(e.target.value)}
                rows={5}
                placeholder="粘贴完整 JD 岗位要求，入库后自动由 LLM 抽取技能树并同步 ES..."
                className="w-full px-3 py-2 rounded-xl border border-surface-border text-sm bg-surface-subtle resize-none"
              />
              <button
                type="submit"
                disabled={submitting}
                className="w-full py-2.5 rounded-xl bg-ink text-cream text-sm font-medium hover:bg-ink/90 disabled:opacity-50"
              >
                {submitting ? '抽取技能树中...' : '录入并抽取技能树'}
              </button>
            </form>

            <div className="bg-white border border-surface-border rounded-2xl p-5 space-y-3">
              <div className="flex items-center gap-2 font-medium text-sm">
                <Globe className="w-4 h-4 text-accent" /> 合规 URL 异步采集（ARQ）
              </div>
              <input
                value={crawlUrl}
                onChange={(e) => setCrawlUrl(e.target.value)}
                placeholder="https://... 公开招聘页 URL"
                className="w-full px-3 py-2 rounded-xl border border-surface-border text-sm bg-surface-subtle"
              />
              <button
                onClick={handleCrawl}
                disabled={submitting || !crawlUrl.trim()}
                className="w-full py-2 rounded-xl border border-surface-border text-sm font-medium hover:bg-surface-subtle disabled:opacity-50"
              >
                提交采集队列
              </button>
            </div>
          </div>

          <div className="lg:col-span-2 space-y-3">
            {jobs.length === 0 ? (
              <div className="bg-white border border-surface-border rounded-2xl p-10 text-center text-ink/50 text-sm">
                暂无岗位，请在左侧录入第一条目标岗位 JD
              </div>
            ) : (
              jobs.map((job) => {
                const isTarget = target?.job?.id === job.id;
                return (
                  <div key={job.id} className="bg-white border border-surface-border rounded-2xl p-5 space-y-3">
                    <div className="flex items-start justify-between gap-4">
                      <div>
                        <div className="font-bold text-base">
                          {job.title}
                          {job.company && <span className="ml-2 text-sm font-normal text-ink/60">· {job.company}</span>}
                        </div>
                        <div className="text-xs text-ink/50 mt-0.5">
                          {job.city || '不限城市'} · {job.experience || '经验不限'} · {job.education || '学历不限'}
                        </div>
                      </div>
                      <div className="flex items-center gap-2">
                        <button
                          onClick={() => handleMatch(job.id)}
                          disabled={submitting}
                          className="px-3 py-1.5 rounded-lg border border-surface-border text-xs font-medium hover:bg-surface-subtle"
                        >
                          匹配度分析
                        </button>
                        <button
                          onClick={() => handleSelectTarget(job.id)}
                          disabled={submitting || isTarget}
                          className={`px-3 py-1.5 rounded-lg text-xs font-medium ${
                            isTarget
                              ? 'bg-green-50 text-green-700 border border-green-200'
                              : 'bg-ink text-cream hover:bg-ink/90'
                          }`}
                        >
                          {isTarget ? '已锁定目标' : '锁定目标岗位'}
                        </button>
                      </div>
                    </div>
                    <p className="text-xs text-ink/70 line-clamp-2 whitespace-pre-wrap">{job.jdText}</p>
                    {job.skills && job.skills.length > 0 && (
                      <div className="flex flex-wrap gap-1.5">
                        {job.skills.slice(0, 10).map((s, idx) => (
                          <span key={idx} className="px-2 py-0.5 rounded-md bg-surface-subtle text-xs text-ink/70">
                            {s.name} ({s.level})
                          </span>
                        ))}
                      </div>
                    )}
                  </div>
                );
              })
            )}
          </div>
        </div>
      )}

      {/* Tab 2: 简历解析 */}
      {tab === 'resume' && (
        <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
          <form onSubmit={handleSaveResume} className="bg-white border border-surface-border rounded-2xl p-5 space-y-3">
            <div className="font-medium text-sm">粘贴或更新简历文本</div>
            <input
              value={resumeName}
              onChange={(e) => setResumeName(e.target.value)}
              placeholder="简历名称"
              className="w-full px-3 py-2 rounded-xl border border-surface-border text-sm bg-surface-subtle"
            />
            <textarea
              value={resumeText}
              onChange={(e) => setResumeText(e.target.value)}
              rows={12}
              placeholder="粘贴你的技术栈、实习经历、项目经历（至少 20 字），后端自动抽取技能与项目要点..."
              className="w-full px-3 py-2 rounded-xl border border-surface-border text-sm bg-surface-subtle resize-none"
            />
            <button
              type="submit"
              disabled={submitting}
              className="w-full py-2.5 rounded-xl bg-ink text-cream text-sm font-medium hover:bg-ink/90 disabled:opacity-50"
            >
              {submitting ? 'AI 解析中...' : '保存并解析简历'}
            </button>
          </form>

          <div className="bg-white border border-surface-border rounded-2xl p-5 space-y-4">
            <div className="font-medium text-sm">结构化解析结果</div>
            {!resume ? (
              <p className="text-sm text-ink/50">尚未上传简历，保存后将展示抽取的技能标签与项目经历。</p>
            ) : (
              <>
                <div className="text-xs text-ink/50">
                  简历：{resume.name} · 学历：{resume.education || '未识别'} · 经验：{resume.yearsExp ?? 0} 年
                </div>
                <div>
                  <div className="text-xs font-medium text-ink/60 mb-2">已识别技能（{resume.skills?.length || 0}）</div>
                  <div className="flex flex-wrap gap-1.5">
                    {(resume.skills || []).map((sk, i) => (
                      <span key={i} className="px-2.5 py-1 rounded-full bg-accent-light text-accent-dark text-xs">
                        {sk}
                      </span>
                    ))}
                  </div>
                </div>
                <div>
                  <div className="text-xs font-medium text-ink/60 mb-2">核心项目（{resume.projects?.length || 0}）</div>
                  <div className="space-y-2">
                    {(resume.projects || []).map((p: any, i: number) => (
                      <div key={i} className="p-3 rounded-xl bg-surface-subtle text-xs">
                        <div className="font-medium">{typeof p === 'string' ? p : p.name}</div>
                        {typeof p !== 'string' && (p.summary || p.description) && (
                          <div className="text-ink/60 mt-1">{p.summary || p.description}</div>
                        )}
                      </div>
                    ))}
                  </div>
                </div>
              </>
            )}
          </div>
        </div>
      )}

      {/* Tab 3: 匹配度与 Gap */}
      {tab === 'match' && (
        <div className="bg-white border border-surface-border rounded-2xl p-6 space-y-5">
          {!matchResult ? (
            <div className="text-center py-8 text-sm text-ink/50">
              请在「岗位库」点击任意岗位的「匹配度分析」，计算你的简历与 JD 技能覆盖率及缺口。
            </div>
          ) : (
            <>
              <div className="flex flex-wrap items-center justify-between gap-4 border-b border-surface-border pb-4">
                <div>
                  <div className="text-xs text-ink/50">综合匹配分（70% 技能加权覆盖 + 30% 语义相似度）</div>
                  <div className="text-4xl font-bold text-accent mt-1">{Math.round(matchResult.matchScore)} 分</div>
                </div>
                <div className="flex gap-2">
                  <button
                    onClick={() => handleSelectTarget(matchResult.jobId)}
                    className="px-4 py-2 rounded-xl bg-ink text-cream text-sm font-medium"
                  >
                    锁定为目标岗位
                  </button>
                  <button
                    onClick={() => router.push('/interview?mode=3')}
                    className="px-4 py-2 rounded-xl border border-accent text-accent text-sm font-medium"
                  >
                    按此 Gap 开启模拟面试
                  </button>
                </div>
              </div>

              <div className="grid grid-cols-1 md:grid-cols-2 gap-4">
                <div className="p-4 rounded-xl bg-green-50/70 border border-green-200">
                  <div className="text-sm font-medium text-green-800 mb-2">已覆盖技能</div>
                  <div className="flex flex-wrap gap-1.5">
                    {(matchResult.coveredSkills || []).map((s, i) => (
                      <span key={i} className="px-2.5 py-1 rounded-full bg-white text-green-700 text-xs border border-green-200">
                        {s}
                      </span>
                    ))}
                  </div>
                </div>
                <div className="p-4 rounded-xl bg-amber-50/70 border border-amber-200">
                  <div className="text-sm font-medium text-amber-800 mb-2">Skill Gap（建议优先补弱）</div>
                  <div className="flex flex-wrap gap-1.5">
                    {(matchResult.gapSkills || []).map((g, i) => (
                      <span key={i} className="px-2.5 py-1 rounded-full bg-white text-amber-700 text-xs border border-amber-200">
                        {g.name} · 权重{g.weight}
                      </span>
                    ))}
                  </div>
                </div>
              </div>
            </>
          )}
        </div>
      )}
    </div>
  );
}
