import { api, assertApiResponse } from "./api";
import { apiClient } from "./axios";
import type { ApiResponse } from "@/types/api";
import type { PageResponse } from "./course.service";

/**
 * StudentAttemptService — exam detail and exam-taking for learners.
 *
 * Endpoints (StudentExamController, StudentAttemptController, StudentAiController):
 *   GET  /api/v1/student/exams/{examId}                      (EX-01) — detail + my stats + actions
 *   POST /api/v1/student/exams/{examId}/attempts             (SA-01) — start (409 if one is in progress)
 *   GET  /api/v1/student/attempts/{attemptId}                (SA-02) — reload paper + drafts
 *   PUT  /api/v1/student/attempts/{attemptId}/answers        (SA-03) — save drafts, ≤ 50 per call
 *   POST /api/v1/student/attempts/{attemptId}/submit         (SA-04)
 *   GET  /api/v1/student/attempts/{attemptId}/result         (SA-05)
 *   GET  /api/v1/student/exams/{examId}/attempts             (SA-06) — history, newest first
 *   POST /api/v1/student/attempts/{attemptId}/explanations:batch (SE-01) — stored explanations (free) / AI for missing ones
 *   POST /api/v1/student/attempts/{attemptId}/questions/{questionId}/deep-explanation (SE-03) — Deep AI Explanation, spends AI tokens
 */

export type QuestionType =
  | "SINGLE_CHOICE"
  | "MULTIPLE_CHOICE"
  | "TRUE_FALSE"
  | "MATCHING"
  | "FILL_BLANK"
  | "ORDERING"
  | "ESSAY"
  | "CODE"
  | "DIAGRAM"
  | "DIAGRAM_ESSAY";

/** Essay-like types are graded against a rubric (by the AI worker), not auto-graded. */
export const RUBRIC_TYPES: ReadonlySet<string> = new Set(["ESSAY", "DIAGRAM", "DIAGRAM_ESSAY"]);

/**
 * `response` payload per question type (BE AnswerResponseValidator):
 *   SINGLE_CHOICE / TRUE_FALSE / MULTIPLE_CHOICE → { selectedOptionIds: number[] }
 *   MATCHING    → { matches: { left, right }[] }
 *   FILL_BLANK  → { blanks: { "1": "...", ... } }   — keys are the {{n}} placeholders
 *   ORDERING    → { orderedOptionIds: number[] }    — every option exactly once
 *   ESSAY / CODE → { text }
 *   DIAGRAM     → { drawioXml }
 */
export interface AnswerResponse {
  selectedOptionIds?: number[];
  matches?: { left: string; right: string }[];
  blanks?: Record<string, string>;
  orderedOptionIds?: number[];
  text?: string;
  /** CODE: the language `text` is written in (CD-06 id), kept with the draft so a reload grades it in that language. */
  language?: string;
  drawioXml?: string;
}

export interface AttemptOption {
  optionId: number;
  optionText: string;
  /** Only filled on the result (SA-05); null while taking the exam. */
  isCorrectAnswer: boolean | null;
}

export interface AttemptQuestion {
  questionId: number;
  orderIndex: number;
  questionType: QuestionType;
  content: string;
  options: AttemptOption[] | null;
  matching: { lefts: string[]; rights: string[] } | null;
  maxPoints: number | null;
  answerSpace: {
    maxLength: number | null;
    minWords?: number | null;
    maxWords?: number | null;
  } | null;
  /**
   * Practice attempts only (PRACTICE, PRACTICE_EXAM, SMART_PRACTICE, MATERIAL_QUIZ), auto-graded types only: the answer,
   * revealed as soon as the student answers. Never sent for an exam.
   */
  key?: {
    correctOptionIds: number[];
    correctAnswer: ResultQuestion["correctAnswer"];
    explanation: string | null;
  } | null;
  /** The question group (reading passage); null for a standalone question. */
  group?: { groupId: number; title: string | null; passageText: string | null } | null;
}

/** SA-01 / SA-02 */
export interface AttemptSession {
  attemptId: number;
  examId: number;
  title: string;
  status: string;
  startTime: string;
  deadlineAt: string;
  serverTime: string;
  maxScore: number | null;
  questions: AttemptQuestion[];
  /** Exam.mode of the attempt — EXAM, PRACTICE, PRACTICE_EXAM, SMART_PRACTICE, MATERIAL_QUIZ, CONTEST. */
  examMode?: string | null;
  /** Student choice for self-made attempts ("EXAM" | "PRACTICE") persisted server-side. */
  takeAs?: string | null;
  /** SA-02 only. */
  answers:
    | {
        questionId: number;
        draftSeq: number | null;
        response: AnswerResponse | null;
        /** Practice: the stored verdict once the answer was checked (SA-09) and locked; absent otherwise. */
        check?: {
          supported: boolean;
          isCorrect: boolean | null;
          correctOptionIds: number[];
          correctAnswer: ResultQuestion["correctAnswer"];
          explanation: string | null;
        } | null;
      }[]
    | null;
}

export interface DraftEntry {
  questionId: number;
  seq: number;
  response: AnswerResponse | null;
}

/** SA-03 */
export interface DraftSaved {
  saved: { questionId: number; draftSeq: number }[];
  rejected: { questionId: number; reason: string; detail: string }[];
  deadlineAt: string;
}

/** SA-04 */
export interface AttemptSubmitted {
  attemptId: number;
  status: string;
  totalScore: number | null;
  pendingPoints: number | null;
  maxScore: number | null;
  autoSubmitted: boolean;
  submittedAt: string;
}

export interface ResultCriterion {
  criterionId: string;
  name: string;
  maxPoints: number | null;
  points: number | null;
  feedback: string | null;
}

export interface ResultQuestion {
  questionId: number;
  orderIndex: number;
  questionType: QuestionType;
  content: string;
  options: AttemptOption[] | null;
  yourResponse: AnswerResponse | null;
  isCorrect: boolean | null;
  maxPoints: number | null;
  scoreEarned: number | null;
  weight: number | null;
  /** AUTO, PENDING_AI, AI_GRADED, … */
  gradingStatus: string | null;
  gradingError: string | null;
  criteria: ResultCriterion[] | null;
  overallFeedback: string | null;
  explanation: { text: string; source: string | null } | null;
  /** SE-03 answer already bought for this attempt — shown again without spending tokens. */
  deepExplanation?: { text: string } | null;
  /**
   * Module the question belongs to — not sent by SA-05 yet
   * (docs/notes/student-result-module-be-gap.md); the per-module score shows once it is.
   */
  moduleId?: number | null;
  moduleName?: string | null;
  /**
   * Key of ORDERING / MATCHING / FILL_BLANK (their options carry no
   * `isCorrectAnswer`). FILL_BLANK `blanks`: placeholder number → accepted spellings.
   */
  correctAnswer?: {
    orderedOptionIds?: number[] | null;
    pairs?: { left: string; right: string }[] | null;
    blanks?: Record<string, string[]> | null;
  } | null;
  /** The reading passage the attempt froze with the question, as in AttemptQuestion; null for a standalone question. */
  group?: AttemptQuestion["group"];
}

/** SA-05 */
export interface AttemptResult {
  attemptId: number;
  examTitle: string;
  status: string;
  totalScore: number | null;
  pendingPoints: number | null;
  maxScore: number | null;
  submittedAt: string | null;
  autoSubmitted: boolean | null;
  questions: ResultQuestion[];
  /** Exam.mode of the attempt, as in AttemptSession. */
  examMode?: string | null;
}

/** SA-06 */
export interface AttemptHistoryItem {
  attemptId: number;
  status: string;
  totalScore: number | null;
  pendingPoints: number | null;
  maxScore: number | null;
  startTime: string;
  submittedAt: string | null;
  autoSubmitted: boolean | null;
}

/** EX-01 */
export interface StudentExamDetail {
  examId: number;
  courseId: number;
  courseTitle: string;
  title: string;
  description: string | null;
  durationMinutes: number | null;
  maxScore: number | null;
  questionCount: number;
  publishedAt: string | null;
  myStats: {
    attemptCount: number;
    bestScore: number | null;
    lastSubmittedAt: string | null;
    lastAttemptId: number | null;
  } | null;
  actions: {
    canStart: boolean;
    activeAttemptId: number | null;
    canViewHistory: boolean;
    reason: string | null;
  } | null;
}

/** SE-01 */
export interface ExplanationBatch {
  items: {
    questionId: number;
    explanation: string | null;
    source: string | null;
    reason: string | null;
  }[];
}

/**
 * SE-03 / MP-10 — Deep AI Explanation (Report-3 "Deep AI Explanation / Re-evaluation"): the AI looks at
 * the student's own answer and explains it in depth. Spends AI tokens; 429 QUOTA_EXCEEDED when short.
 */
export interface DeepExplanation {
  questionId: number;
  explanation: string;
  tokensUsed: number | null;
  /** Tokens left after this call (free + plan); null when the BE does not say. */
  remainingTokens: number | null;
}

/** SQ-01 — AI token quota (free monthly allowance + an active plan's balance). */
export interface AiQuota {
  timezone: string;
  free: { monthlyLimit: number; usedThisMonth: number; remaining: number; resetAt: string };
  plan: {
    planName: string;
    tokenLimit: number;
    tokenUsed: number;
    remaining: number;
    startDate: string;
    endDate: string;
  } | null;
  expiredPlan: { planName: string; endDate: string } | null;
  reservedPending: number;
}

/** SA-03 / SA-04 accept at most this many answers per call. */
export const DRAFT_BATCH_LIMIT = 50;

type AxiosLikeError = { response?: { status?: number; data?: { data?: unknown } } };

export const studentAttemptService = {
  /** EX-01 */
  async getExamDetail(examId: number | string): Promise<StudentExamDetail> {
    const res = await api.get<ApiResponse<StudentExamDetail>>(`/student/exams/${examId}`);
    return res.data;
  },

  /**
   * SA-01. When an attempt is already running the BE answers 409 with its id —
   * resume that one (SA-02) instead of failing, so "Start" is always safe.
   */
  async start(examId: number | string): Promise<AttemptSession> {
    try {
      const idempotencyKey =
        typeof globalThis.crypto?.randomUUID === "function"
          ? globalThis.crypto.randomUUID()
          : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
      const res = await apiClient.post<ApiResponse<AttemptSession>>(
        `/student/exams/${examId}/attempts`,
        undefined,
        { headers: { "Idempotency-Key": idempotencyKey } },
      );
      return assertApiResponse(res.data).data;
    } catch (err) {
      const e = err as AxiosLikeError;
      const active =
        e.response?.status === 409
          ? (e.response.data?.data as { activeAttemptId?: number } | undefined)
          : undefined;
      if (active?.activeAttemptId) return studentAttemptService.get(active.activeAttemptId);
      throw err;
    }
  },

  /** SA-02 */
  async get(attemptId: number | string): Promise<AttemptSession> {
    const res = await api.get<ApiResponse<AttemptSession>>(`/student/attempts/${attemptId}`);
    return res.data;
  },

  /** SA-03 — callers chunk to DRAFT_BATCH_LIMIT. */
  async saveDrafts(attemptId: number | string, answers: DraftEntry[]): Promise<DraftSaved> {
    const res = await api.request<ApiResponse<DraftSaved>>({
      method: "put",
      url: `/student/attempts/${attemptId}/answers`,
      data: { answers },
    });
    return res.data;
  },

  /** SA-04 — drafts are flushed through SA-03 first, so the body stays empty. */
  async submit(attemptId: number | string): Promise<AttemptSubmitted> {
    const res = await api.post<ApiResponse<AttemptSubmitted>>(
      `/student/attempts/${attemptId}/submit`,
      {},
    );
    return res.data;
  },

  /**
   * Deletes an IN_PROGRESS attempt and its drafts — "Delete attempt" on the
   * take screen's exit dialog.
   * ponytail: proposed endpoint, not in the BE yet (docs/notes/student-delete-attempt-be-gap.md).
   */
  async deleteAttempt(attemptId: number | string): Promise<void> {
    await api.request<ApiResponse<null>>({
      method: "delete",
      url: `/student/attempts/${attemptId}`,
    });
  },

  /** SA-05 */
  async getResult(attemptId: number | string): Promise<AttemptResult> {
    const res = await api.get<ApiResponse<AttemptResult>>(`/student/attempts/${attemptId}/result`);
    return res.data;
  },

  /** SA-06 */
  async getHistory(
    examId: number | string,
    page = 0,
    size = 20,
  ): Promise<PageResponse<AttemptHistoryItem>> {
    const res = await api.get<ApiResponse<PageResponse<AttemptHistoryItem>>>(
      `/student/exams/${examId}/attempts?page=${page}&size=${size}`,
    );
    return res.data;
  },

  /** SA-06, every page — newest first. */
  async getAllHistory(examId: number | string): Promise<AttemptHistoryItem[]> {
    const items: AttemptHistoryItem[] = [];
    for (let page = 0; ; page++) {
      const res = await studentAttemptService.getHistory(examId, page, 100);
      items.push(...res.content);
      if (res.last || res.content.length === 0) return items;
    }
  },

  /**
   * SE-02 — asks the AI to grade the essay / code / diagram answers of a
   * submitted attempt. The worker never picks up PENDING_AI answers on its
   * own, so the result page must call this. No ids = every answer still
   * PENDING_AI or FAILED. Errors: 402 QUOTA_EXCEEDED, 409 NOTHING_TO_GRADE.
   */
  async requestGrading(attemptId: number | string): Promise<void> {
    await api.post<ApiResponse<unknown>>(`/student/attempts/${attemptId}/grading`, {});
  },

  /** SE-01 — 1 to 20 question ids. */
  async explain(attemptId: number | string, questionIds: number[]): Promise<ExplanationBatch> {
    const res = await api.post<ApiResponse<ExplanationBatch>>(
      `/student/attempts/${attemptId}/explanations:batch`,
      {
        questionIds,
      },
    );
    return res.data;
  },

  /** SE-03 — the AI can take a while: give it the same room as other AI calls. */
  async deepExplain(attemptId: number | string, questionId: number): Promise<DeepExplanation> {
    const res = await api.request<ApiResponse<DeepExplanation>>({
      method: "post",
      url: `/student/attempts/${attemptId}/questions/${questionId}/deep-explanation`,
      data: {},
      timeout: 60000,
    });
    return res.data;
  },

  /** SQ-01 */
  async getAiQuota(): Promise<AiQuota> {
    const res = await api.get<ApiResponse<AiQuota>>("/student/me/ai-quota");
    return res.data;
  },
};
