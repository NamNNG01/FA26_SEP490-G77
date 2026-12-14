import { apiClient } from "./axios";
import { assertApiResponse } from "./api";
import type { ApiResponse } from "@/types/api";
import { serverErrorMessage } from "@/utils/apiError";

/**
 * StudentAiService — AI personalization (Deadline1 §25, StudentPersonalizationController).
 *
 *   POST /api/v1/student/ai/smart-practice           (AI-01) — 202, starts a job
 *   GET  /api/v1/student/ai/smart-practice/{jobId}   (AI-02) — poll, Retry-After while PROCESSING
 *   GET  /api/v1/student/ai/recommendations          (AI-03) — sync, cached 1h
 *   POST /api/v1/student/ai/weakness-report          (AI-04) — sync, cached 6h
 *   GET  /api/v1/student/ai/insights?courseId=       — per-module standing, no AI, free on every call
 *
 * "Category" in these bodies is a module of the course (a course has one category; modules are its topics).
 * Errors: 403 not enrolled, 422 INSUFFICIENT_DATA, 429 QUOTA_EXCEEDED — read them with getAiError().
 * Calls use the raw client (not `api`) to read the Retry-After header and to raise the timeout.
 */

/** AI calls run up to the BE's 15 s AI timeout, so give them more room than the default client timeout. */
const AI_TIMEOUT_MS = 45000;

export const SMART_QUESTIONS = { min: 1, max: 100, default: 15 };
export const SMART_MINUTES = { min: 1, max: 180, default: 30 };

export type AiTrend = "IMPROVING" | "STABLE" | "DECLINING";
export type AiPriority = "HIGH" | "MEDIUM" | "LOW";
export type AiSource = "GENERATED" | "CACHED";

export interface AiQuotaLeft {
  freeRemaining: number;
  planRemaining: number;
  planEndDate: string | null;
}

// ------------------------------------------------------------- AI-01 / AI-02

export interface SmartPracticeRequest {
  courseId: number;
  questionCount?: number;
  durationMinutes?: number;
  examType?: "QUIZ" | "ESSAY" | "CODE";
  /** Free-text guidance for the AI (focus topics, weak points, question style). */
  context?: string;
  /** Name the student gives the practice exam; blank falls back to "Smart practice exam". */
  title?: string;
}

export interface CategoryAccuracy {
  categoryId: number;
  name: string;
  accuracy: number;
  questionCount: number;
}

export interface StrategyBreakdown {
  weakPercent: number;
  developingPercent: number;
  strongPercent: number;
}

export interface SmartPracticeStarted {
  jobId: string;
  status: SmartJobStatus;
  earlyAnalysis?: boolean;
  analysis: {
    totalAttempts: number;
    weakCategories: CategoryAccuracy[];
    strongCategories: CategoryAccuracy[];
  } | null;
}

export type SmartJobStatus = "PROCESSING" | "COMPLETED" | "FAILED";

export interface SmartPracticeStatus {
  jobId: string;
  status: SmartJobStatus;
  examId: number | null;
  questionCount: number | null;
  focusAreas: string[] | null;
  estimatedDifficulty: string | null;
  selectionReason?: string | null;
  strategyBreakdown?: StrategyBreakdown | null;
  earlyAnalysis?: boolean;
}

// ------------------------------------------------------------- AI-03

export type RecommendationType = "FLASHCARD_DECK" | "EXAM" | "REVIEW_SESSION" | "WEAK_TOPIC";

export interface Recommendation {
  type: RecommendationType;
  refId: number | null;
  title: string;
  reason: string;
  priority: AiPriority;
}

export interface Recommendations {
  generatedAt: string | null;
  source: AiSource;
  courseId: number;
  overallReadiness: number;
  strengths: { categoryId: number; name: string; accuracy: number; trend: AiTrend }[];
  weaknesses: {
    categoryId: number;
    name: string;
    accuracy: number;
    trend: AiTrend;
    priority: AiPriority;
  }[];
  recommendations: Recommendation[];
  /** Set when there is too little data (recommendations is then empty). */
  message: string | null;
  quota: AiQuotaLeft | null;
}

// ------------------------------------------------------------- AI-04

export type WeaknessPeriod = "LAST_3_DAYS" | "LAST_7_DAYS";

export const WEAKNESS_PERIOD_LABEL: Record<WeaknessPeriod, string> = {
  LAST_3_DAYS: "Last 3 days",
  LAST_7_DAYS: "Last 7 days",
};

export interface CommonMistake {
  pattern: string;
  frequency: number;
  suggestion: string;
  questionIds?: number[];
  /** Course resource the suggestion points to (checked to exist by the BE); all null when none fits. */
  refType?: "DECK" | "EXAM" | "MODULE" | null;
  refId?: number | null;
  refTitle?: string | null;
}

export interface CategoryBreakdown {
  categoryId: number;
  name: string;
  totalQuestions: number;
  correctCount: number;
  accuracy: number;
  trend: AiTrend;
  enoughData?: boolean;
  commonMistakes: CommonMistake[];
}

export type ActionStepType = "PRACTICE_MODULE" | "REVIEW_NOTEBOOK" | "STUDY_DECK" | "TAKE_EXAM";

export interface ActionStep {
  stepTitle: string;
  description: string;
  actionType: ActionStepType;
  targetId: number | null;
  buttonLabel: string;
}

export interface WeaknessReport {
  generatedAt: string | null;
  source: AiSource;
  courseId: number;
  period: WeaknessPeriod;
  summary: string;
  categoryBreakdown: CategoryBreakdown[];
  questionTypeBreakdown: { questionType: string; accuracy: number; trend: AiTrend }[];
  difficultyBreakdown?: DifficultyBreakdown[];
  notPracticedCategories?: { categoryId: number; name: string }[];
  actionPlan: (ActionStep | string)[];
  quota: AiQuotaLeft | null;
  earlyAnalysis?: boolean;
}

export interface DifficultyBreakdown {
  difficulty: string;
  accuracy: number;
  questionCount: number;
  trend: AiTrend;
}

// ------------------------------------------------------------- insights (no AI)

export type Mastery = "NOT_STARTED" | "WEAK" | "LEARNING" | "STRONG" | "MASTERED";

/** One module over the course's practice bank; counts are distinct questions by their latest answer. */
export interface ModuleInsight {
  /** null = course questions outside any module ("General"). */
  categoryId: number | null;
  name: string;
  bankSize: number;
  answered: number;
  correctCount: number;
  accuracy: number;
  /** Share of the bank answered at least once. */
  coverage: number;
  trend: AiTrend;
  /** Mistake-notebook questions not fixed yet (2 right in a row fixes one). */
  stillWrong: number;
  mastery: Mastery;
  /** 10..100 — higher = practise sooner; the weight a personalized practice exam splits by. */
  priority: number;
}

export interface Insights {
  courseId: number;
  finishedAttempts: number;
  /** Half coverage + half accuracy. */
  readiness: number;
  accuracy: number;
  coverage: number;
  answered: number;
  bankSize: number;
  stillWrong: number;
  /** Still-wrong questions not practised for 7 days. */
  staleWrong: number;
  /** Highest priority first. */
  modules: ModuleInsight[];
  difficultyBreakdown: DifficultyBreakdown[];
  questionTypeBreakdown: { questionType: string; accuracy: number; trend: AiTrend }[];
}

// ------------------------------------------------------------- errors

export type AiError =
  | {
      kind: "QUOTA_EXCEEDED";
      message: string;
      estimatedTokens: number | null;
      availableTokens: number | null;
    }
  | { kind: "INSUFFICIENT_DATA"; message: string }
  | { kind: "OTHER"; message: string; status: number | null };

type ErrorBody = {
  message?: string;
  data?: { code?: string; estimatedTokens?: number; availableTokens?: number } | null;
};

/** Turns an AI call failure into what the screen shows (429 → quota numbers, 422 → "do more exams"). */
export function getAiError(error: unknown, fallback: string): AiError {
  const res = (error as { response?: { status?: number; data?: ErrorBody } } | null)?.response;
  const body = res?.data;
  // A @Valid 400 carries the real reasons in `data`, not in its generic message.
  const message =
    serverErrorMessage(body)?.trim() || (error as { message?: string } | null)?.message || fallback;
  const code = body?.data?.code;
  if (res?.status === 429 || code === "QUOTA_EXCEEDED") {
    return {
      kind: "QUOTA_EXCEEDED",
      message,
      estimatedTokens: body?.data?.estimatedTokens ?? null,
      availableTokens: body?.data?.availableTokens ?? null,
    };
  }
  if (code === "INSUFFICIENT_DATA") return { kind: "INSUFFICIENT_DATA", message };
  return { kind: "OTHER", message: res ? message : fallback, status: res?.status ?? null };
}

// ------------------------------------------------------------- calls

export const studentAiService = {
  async startSmartPractice(body: SmartPracticeRequest): Promise<SmartPracticeStarted> {
    const res = await apiClient.post<ApiResponse<SmartPracticeStarted>>(
      "/student/ai/smart-practice",
      body,
      { timeout: AI_TIMEOUT_MS },
    );
    return assertApiResponse(res.data).data;
  },

  /** AI-02. `retryAfterMs` comes from the Retry-After header (set only while PROCESSING). */
  async getSmartPractice(
    jobId: string,
  ): Promise<{ status: SmartPracticeStatus; retryAfterMs: number | null }> {
    const res = await apiClient.get<ApiResponse<SmartPracticeStatus>>(
      `/student/ai/smart-practice/${encodeURIComponent(jobId)}`,
    );
    const seconds = Number(res.headers["retry-after"]);
    return {
      status: assertApiResponse(res.data).data,
      retryAfterMs: Number.isFinite(seconds) && seconds > 0 ? seconds * 1000 : null,
    };
  },

  async getRecommendations(courseId: number): Promise<Recommendations> {
    const res = await apiClient.get<ApiResponse<Recommendations>>(
      `/student/ai/recommendations?courseId=${courseId}`,
      {
        timeout: AI_TIMEOUT_MS,
      },
    );
    return assertApiResponse(res.data).data;
  },

  async getInsights(courseId: number): Promise<Insights> {
    const res = await apiClient.get<ApiResponse<Insights>>(
      `/student/ai/insights?courseId=${courseId}`,
    );
    return assertApiResponse(res.data).data;
  },

  async getWeaknessReport(courseId: number, period: WeaknessPeriod): Promise<WeaknessReport> {
    const res = await apiClient.post<ApiResponse<WeaknessReport>>(
      "/student/ai/weakness-report",
      { courseId, period },
      { timeout: AI_TIMEOUT_MS },
    );
    return assertApiResponse(res.data).data;
  },
};
