// 后端返回的统一响应格式
export interface BaseResponse<T> {
  code: number;
  message: string;
  data: T;
}

export interface UserVO {
  id: number;
  username: string;
  nickname?: string;
  avatar?: string;
  role?: string;
}

export interface LoginVO {
  accessToken: string;
  refreshToken: string;
  userInfo: UserVO;
}

export interface QuestionVO {
  id: number;
  title: string;
  content?: string;
  answer?: string;
  tags?: string[];
  type?: string;
  difficulty?: string;
  template?: string;
  timeLimit?: number;
  memoryLimit?: number;
  acceptedCount?: number;
  submissionCount?: number;
  acceptanceRate?: number;
  reviewCount?: number;
  mastered?: boolean;
  userId?: number;
  createTime?: string;
  updateTime?: string;
}

export interface TestCase {
  id: number;
  questionId: number;
  input: string;
  output: string;
  isExample: number;
  score: number;
}

export interface Page<T> {
  records: T[];
  total: number;
  size: number;
  current: number;
  pages: number;
}

export interface QuestionQueryDTO {
  title?: string;
  tags?: string[];
  type?: string;
  difficulty?: string;
  current: number;
  pageSize: number;
}

export interface QuestionBankVO {
  id: number;
  title: string;
  description?: string;
  picture?: string;
  userId?: number;
  createTime?: string;
  updateTime?: string;
}

export interface QuestionBankQueryDTO {
  title?: string;
  current: number;
  pageSize: number;
}

export interface SubmissionVO {
  id: number;
  questionId: number;
  userId: number;
  languageCode: string;
  code: string;
  status: string;
  executionTime?: number;
  executionMemory?: number;
  totalTestCase?: number;
  passedTestCase?: number;
  errorMessage?: string;
  createTime?: string;
  updateTime?: string;
}

export interface QuestionSubmitDTO {
  questionId: number;
  languageCode: string;
  code: string;
}

// ========== RAG ==========
export interface SourceQuestion {
  questionId: number;
  title: string;
}

export interface RagChatResponse {
  answer: string;
  sourceQuestions: SourceQuestion[];
  cacheHit: boolean;
}

// ========== AI 面试 ==========
export interface InterviewStartDTO {
  mode: number; // 1-指定题库, 2-大厂随机, 3-JD+简历压测, 4-简历+FSRS查漏
  bankId?: number;
}

export interface InterviewAnswerDTO {
  sessionId: string;
  answer: string;
}

export interface InterviewStartVO {
  sessionId: string;
  openingQuestion: string;
  strategySummary?: string;
  focusTopics?: string[];
}

export interface InterviewAnswerVO {
  replyToUser: string;
  actionDirective: string; // DEEP_DIVE / NEXT_QUESTION / END_INTERVIEW
  currentTopicMastery: number;
  isEnded: boolean;
}

export interface InterviewReportVO {
  sessionId: string;
  mode: number;
  status: number; // 0-进行中 1-生成中 2-已就绪
  overallScore?: number;
  summary?: string;
  strengths: string[];
  weaknesses: string[];
  suggestions: string[];
  learningPath: string[];
  markdownContent?: string;
  createTime?: string;
}

export interface InterviewSessionVO {
  sessionId: string;
  mode: number;
  modeName: string;
  bankId?: number;
  status: number;
  score?: number;
  createTime?: string;
}

// ========== Quick Ask ==========
export interface QuickAskDTO {
  query: string;
}

export interface QuickAskResponse {
  answer: string;
  sourceQuestions: SourceQuestion[];
  webSources: string[];
  cacheHit: boolean;
  canSaveToKb: boolean;
}

export interface SaveToKbDTO {
  question: string;
  answer: string;
}

// ========== 学习行为记忆（FSRS） ==========
export interface MemoryCardVO {
  id: number;
  userId: number;
  questionId: number;
  topicTag: string;
  state: number; // 0-New 1-Learning 2-Review 3-Relearning
  stability: number;
  difficulty: number;
  reps: number;
  lapses: number;
  lastRating?: number;
  lastReviewAt?: string;
  nextReviewAt: string;
  totalReviewSeconds: number;
}

export interface CurvePoint {
  dayOffset: number;
  retentionPercent: number;
}

export interface ReviewAttemptVO {
  attemptId: string;
  questionId: number;
  triggerSource: string;
  userAnswer?: string;
  aiFeedback?: string;
  rating: number;
  durationSeconds: number;
  stabilityAfter: number;
  createdAt: string;
}

export interface CardDetailVO {
  card: MemoryCardVO | null;
  curve: CurvePoint[];
  recentLogs: ReviewAttemptVO[];
  /** 最近 5 次提交答案流水（含答案原文 + AI 点评） */
  submitLogs: ReviewAttemptVO[];
}

export interface SubmitAnswerResult {
  attemptId: string;
  score: number;
  rating: number; // 1-Again 2-Hard 3-Good 4-Easy
  feedback: string;
  hitPoints: string[];
  missingPoints: string[];
  intervalDays: number;
  nextReviewAt: string;
  stability: number;
}

export interface TodayReviewItem {
  questionId: number;
  title: string;
  topicTag: string;
  nextReviewAt: string;
  state: number;
  reps: number;
  lapses: number;
  stability: number;
  overdue: boolean;
}

export interface MemoryStats {
  todayCount: number;
  streakDays: number;
  totalSeconds: number;
  last7Trend: { date: string; count: number; avgRating: number }[];
}

export interface HeatmapDay {
  date: string;
  count: number;
}

export interface ReminderVO {
  pending: boolean;
  dueCount: number;
}

// ========== 复习 Agent 连续会话 ==========
export interface ReviewSessionQuestionVO {
  questionId: number;
  originalTitle: string;
  variantPrompt: string;
  index: number;
  total: number;
}

export interface ReviewSessionStartVO {
  sessionId: string | null;
  total: number;
  currentQuestion: ReviewSessionQuestionVO | null;
  empty: boolean;
}

export interface ReviewSessionAnswerVO {
  sessionId: string;
  evaluation: SubmitAnswerResult;
  completed: boolean;
  completedCount: number;
  total: number;
  avgScore: number;
  nextQuestion: ReviewSessionQuestionVO | null;
}

// ========== 招聘服务 (arena-job-service) ==========
export interface JdSkill {
  name: string;
  level: string;
  weight: number;
}

export interface JobVO {
  id: number;
  source?: string;
  sourceUrl?: string;
  title: string;
  company: string;
  city: string;
  salaryMin?: number;
  salaryMax?: number;
  experience?: string;
  education?: string;
  jdText: string;
  skills: JdSkill[];
  status: number;
  createTime?: string;
}

export interface ResumeVO {
  id: number;
  userId: number;
  name: string;
  rawText: string;
  skills: string[];
  projects: any[];
  education?: string;
  yearsExp?: number;
  createTime?: string;
}

export interface TargetJobPayload {
  job: JobVO;
  skills: JdSkill[];
  resumeSkills: string[];
  resumeProjects: any[];
}

export interface JobMatchResult {
  jobId: number;
  resumeId?: number;
  matchScore: number;
  coverage?: number;
  semantic?: number | null;
  coveredSkills?: string[];
  gapSkills?: JdSkill[];
}

// ========== DeepTutor 学习服务 (arena-deeptutor-service) ==========
export interface GapReportVO {
  id: number;
  userId: number;
  jobId?: number;
  gapSkills: JdSkill[];
  coveredSkills: string[];
  score: number;
  createTime?: string;
}

export interface LearningPathItemVO {
  id: number;
  seq: number;
  knowledgePoint: string;
  topic: string;
  reason?: string;
  status: 'pending' | 'learning' | 'learned';
  score?: number;
  learnedAt?: string;
}

export interface LearningPathVO {
  id: number;
  userId: number;
  jobId?: number;
  gapReportId?: number;
  title: string;
  status: string;
  progress: { learned: number; total: number };
  items: LearningPathItemVO[];
  createTime?: string;
}

export interface TutorLessonStartVO {
  sessionId: string;
  knowledgePoint: string;
  topic: string;
  outline: string[];
  lesson: string;
  quiz: { question: string };
  rounds: number;
}

export interface TutorLessonAnswerVO {
  sessionId: string;
  evaluation: { score: number; passed: boolean; feedback: string; weakPoints?: string[] };
  completed: boolean;
  rounds: number;
  nextLesson?: string;
  nextQuiz?: { question: string };
}

export interface KnowledgeGraphVO {
  topic: string;
  nodes: { id: number; name: string; description?: string }[];
  edges: { from: number; to: number; relation: string }[];
}
