import { useEffect, useState } from "react";
import { Link, useNavigate, useParams } from "react-router";
import { Breadcrumb } from "@/components/ui/Breadcrumb";
import { Button } from "@/components/ui/Button";
import { Badge, type BadgeVariant } from "@/components/ui/Badge";
import { Select } from "@/components/ui/Select";
import { Modal } from "@/components/ui/Modal";
import { Icon } from "@/assets/icons";
import {
  ROUTES,
  studentCoursePath,
  studentDeckPath,
  studentExamPath,
  studentModulePath,
  studentTakeExamPath,
} from "@/app/routes";
import { useAuth } from "@/auth/authContext";
import { studentCourseService, type StudentCourseDetail } from "@/services/studentCourse.service";
import { useCachedQuery } from "@/hooks/useCachedQuery";
import { getApiErrorMessage } from "@/utils/apiError";
import { courseCacheKey } from "../components/courseProgress";
import {
  WEAKNESS_PERIOD_LABEL,
  getAiError,
  studentAiService,
  type ActionStep,
  type AiError,
  type CategoryBreakdown,
  type CommonMistake,
  type DifficultyBreakdown,
  type Insights,
  type Mastery,
  type ModuleInsight,
  type WeaknessPeriod,
  type WeaknessReport,
} from "@/services/studentAi.service";
import { studentPracticeExamService } from "@/services/studentPracticeExam.service";
import { studentProgressService, type SavedQuestion } from "@/services/studentProgress.service";
import { LoadError, PageTitle, STUDENT_PAGE_CLASS, formatDateTime } from "../components/studentUi";
import {
  AccuracyBar,
  AiErrorAlert,
  AiSparkle,
  QuotaLine,
  SourceBadge,
  TrendIcon,
  accuracyTone,
} from "../components/aiUi";
import { SmartPracticeModal } from "../components/SmartPracticeModal";

const PERIODS: WeaknessPeriod[] = ["LAST_7_DAYS", "LAST_30_DAYS", "ALL_TIME"];
const DEFAULT_PERIOD: WeaknessPeriod = "LAST_30_DAYS";
const FOCUS_COUNT = 3;

const QUESTION_TYPE_LABEL: Record<string, string> = {
  SINGLE_CHOICE: "Single choice",
  MULTIPLE_CHOICE: "Multiple choice",
  TRUE_FALSE: "True / false",
  FILL_BLANK: "Fill in the blank",
  MATCHING: "Matching",
  ORDERING: "Ordering",
  ESSAY: "Essay",
  DIAGRAM: "Diagram",
  DIAGRAM_ESSAY: "Diagram + Essay",
};

const DIFFICULTY_LABEL: Record<string, string> = { EASY: "Easy", MEDIUM: "Medium", HARD: "Hard" };

export const MASTERY_META: Record<Mastery, { label: string; variant: BadgeVariant }> = {
  NOT_STARTED: { label: "Not started", variant: "default" },
  WEAK: { label: "Weak", variant: "danger" },
  LEARNING: { label: "Learning", variant: "warning" },
  STRONG: { label: "Strong", variant: "info" },
  MASTERED: { label: "Mastered", variant: "success" },
};

/** The still-wrong questions of one course in the Question Notebook. */
function notebookPath(courseId: string) {
  return `${ROUTES.studentQuestionNotebook}?courseId=${encodeURIComponent(courseId)}&filter=wrong`;
}

/** Why a module needs work, from its numbers. */
function moduleReason(m: ModuleInsight) {
  if (m.answered === 0)
    return `Not practised yet — ${m.bankSize} question${m.bankSize === 1 ? "" : "s"} waiting.`;
  const parts = [`${m.accuracy}% correct on ${m.answered} question${m.answered === 1 ? "" : "s"}`];
  if (m.stillWrong > 0)
    parts.push(`${m.stillWrong} mistake${m.stillWrong === 1 ? "" : "s"} to fix`);
  if (m.bankSize > m.answered) parts.push(`${m.bankSize - m.answered} unseen`);
  return parts.join(" · ");
}

/**
 * The last AI report per (student, course, period) is kept in the browser so revisiting the page shows it
 * without calling AI-04 again — the BE has no read-only "cached report" endpoint, and an uncached call spends quota.
 */
function reportKey(userId: number | undefined, courseId: string, period: WeaknessPeriod) {
  return `student.weaknessReport.${userId ?? "anon"}.${courseId}.${period}`;
}

function readSavedReports(
  userId: number | undefined,
  courseId: string,
): Partial<Record<WeaknessPeriod, WeaknessReport>> {
  const saved: Partial<Record<WeaknessPeriod, WeaknessReport>> = {};
  for (const p of PERIODS) {
    try {
      const raw = localStorage.getItem(reportKey(userId, courseId, p));
      const report = raw ? (JSON.parse(raw) as WeaknessReport) : null;
      if (report && Array.isArray(report.categoryBreakdown) && Array.isArray(report.actionPlan))
        saved[p] = report;
    } catch {
      // Unreadable or blocked storage — that period just starts empty.
    }
  }
  return saved;
}

function saveReport(
  userId: number | undefined,
  courseId: string,
  report: WeaknessReport,
  period: WeaknessPeriod,
) {
  try {
    localStorage.setItem(reportKey(userId, courseId, period), JSON.stringify(report));
  } catch {
    // Storage full or blocked — the report still shows until the page closes.
  }
}

/** Ticks on the action plan are a per-browser convenience; the BE does not store them. */
function checklistKey(r: WeaknessReport) {
  return `student.weaknessPlan.${r.courseId}.${r.period}.${r.generatedAt ?? ""}`;
}

function readChecked(key: string): number[] {
  try {
    const v = JSON.parse(localStorage.getItem(key) ?? "[]");
    return Array.isArray(v) ? v.filter((n) => Number.isInteger(n)) : [];
  } catch {
    return [];
  }
}

/**
 * Weakness Analysis of one course, in two parts:
 *  - Your standing (GET /student/ai/insights, no AI, free): readiness, what to focus on next with direct actions,
 *    the mastery of every module, accuracy by difficulty and question type. Shown at once.
 *  - AI deep analysis (AI-04): mistake patterns and an action plan for a period, only when the student asks
 *    (an uncached report spends AI quota; the BE caches it 6 h per period; the last one is kept in the browser).
 */
export function StudentWeaknessReportPage() {
  const navigate = useNavigate();
  const { user } = useAuth();
  const userId = user?.userId;
  const { courseId = "" } = useParams<{ courseId: string }>();
  // CL-02 for the title, shared with the course page's cache, so it is usually there at once.
  const courseTitle =
    useCachedQuery<StudentCourseDetail>(courseId ? courseCacheKey.course(courseId) : null, () =>
      studentCourseService.getCourseDetail(courseId),
    ).data?.title ?? null;
  const insights = useCachedQuery<Insights>(courseId ? `student:insights:${courseId}` : null, () =>
    studentAiService.getInsights(Number(courseId)),
  );
  const [practiceOpen, setPracticeOpen] = useState(false);
  /** Set by a "Focus next" card: practise that module only. Kept in state so the modal gets a stable object. */
  const [practiceModule, setPracticeModule] = useState<{ id: number | null; name: string } | null>(
    null,
  );
  const openPractice = (module: { id: number | null; name: string } | null) => {
    setPracticeModule(module);
    setPracticeOpen(true);
  };

  return (
    <div className={`${STUDENT_PAGE_CLASS} space-y-[clamp(1.25rem,2.5vw,1.75rem)]`}>
      <Breadcrumb
        items={[
          { label: "My Courses", onClick: () => navigate(ROUTES.studentCourses) },
          { label: courseTitle ?? "Course", onClick: () => navigate(studentCoursePath(courseId)) },
          { label: "Weakness Analysis" },
        ]}
      />

      <PageTitle
        title="Weakness Analysis"
        subtitle={
          courseTitle
            ? `Where you stand in ${courseTitle} and what to practise next.`
            : "Where you stand and what to practise next."
        }
        action={
          <Button icon={<Icon.Target className="w-4 h-4" />} onClick={() => openPractice(null)}>
            Personalized Practice
          </Button>
        }
      />

      {insights.loading ? (
        <div className="card flex items-center gap-3 p-5 text-sm text-content-soft" role="status">
          <span className="w-4 h-4 border-2 border-current border-t-transparent rounded-full spinner" />
          Reading your results…
        </div>
      ) : insights.error || !insights.data ? (
        <LoadError
          message={getApiErrorMessage(insights.error, "Failed to load your results.")}
          onRetry={insights.reload}
        />
      ) : (
        <Standing insights={insights.data} courseId={courseId} onPractice={openPractice} />
      )}

      <AiAnalysis
        userId={userId}
        courseId={courseId}
        modules={insights.data?.modules ?? []}
        onPractice={openPractice}
      />

      <SmartPracticeModal
        open={practiceOpen}
        onClose={() => setPracticeOpen(false)}
        courses={[{ courseId: Number(courseId), title: courseTitle ?? "This course" }]}
        initialCourseId={Number(courseId)}
        lockCourse
        focusModule={practiceModule}
      />
    </div>
  );
}

// ------------------------------------------------------------- standing (no AI)

function Standing({
  insights: s,
  courseId,
  onPractice,
}: {
  insights: Insights;
  courseId: string;
  onPractice: (module: { id: number | null; name: string }) => void;
}) {
  const focus = s.modules.filter((m) => m.mastery !== "MASTERED").slice(0, FOCUS_COUNT);
  return (
    <div className="space-y-[clamp(1rem,2vw,1.25rem)]">
      <div className="grid grid-cols-2 gap-[clamp(0.75rem,1.5vw,1rem)] lg:grid-cols-4">
        <StatTile
          label="Readiness"
          value={`${s.readiness}%`}
          hint="Half coverage, half accuracy"
          tone={accuracyTone(s.readiness).text}
        />
        <StatTile
          label="Accuracy"
          value={`${s.accuracy}%`}
          hint={`Latest answer of ${s.answered} questions`}
          tone={accuracyTone(s.accuracy).text}
        />
        <StatTile
          label="Coverage"
          value={`${s.coverage}%`}
          hint={`${s.answered} of ${s.bankSize} bank questions seen`}
        />
        <StatTile
          label="Mistakes to fix"
          value={String(s.stillWrong)}
          hint={
            s.staleWrong > 0
              ? `${s.staleWrong} not reviewed for 7 days`
              : "Two right in a row fixes one"
          }
          tone={s.stillWrong > 0 ? "text-danger" : "text-success"}
          action={
            s.stillWrong > 0 ? (
              <Link
                to={notebookPath(courseId)}
                className="text-xs font-medium text-primary hover:underline"
              >
                Review them
              </Link>
            ) : undefined
          }
        />
      </div>

      <ReadinessSimulator insights={s} courseId={courseId} />

      {s.modules.length > 0 && <ModuleRadarChart modules={s.modules} />}

      {s.answered === 0 && (
        <p className="card p-4 text-sm text-content-soft">
          You have not answered any question of this course yet. Take an exam or a practice exam —
          this page fills in as you go.
        </p>
      )}

      {focus.length > 0 && (
        <section className="card p-[clamp(1rem,2vw,1.25rem)] space-y-3">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-base font-semibold text-content">Focus next</h2>
            <span className="text-2xs text-content-subtle">
              Ranked by accuracy, open mistakes and unseen questions
            </span>
          </div>
          <ol className="grid gap-3 md:grid-cols-3">
            {focus.map((m, i) => (
              <li
                key={m.categoryId ?? "general"}
                className="flex flex-col gap-2 rounded-[10px] border border-line p-3"
              >
                <div className="flex items-start gap-2">
                  <span className="flex h-6 w-6 flex-shrink-0 items-center justify-center rounded-full bg-primary-light text-xs font-bold text-primary">
                    {i + 1}
                  </span>
                  <div className="min-w-0 flex-1">
                    <p className="text-sm font-semibold text-content break-words">{m.name}</p>
                    <Badge size="sm" variant={MASTERY_META[m.mastery].variant}>
                      {MASTERY_META[m.mastery].label}
                    </Badge>
                  </div>
                </div>
                <p className="text-xs text-content-soft">{moduleReason(m)}</p>
                <div className="mt-auto flex flex-wrap gap-2 pt-1">
                  <Button
                    size="sm"
                    variant="outline"
                    icon={<Icon.Target className="w-3.5 h-3.5" />}
                    onClick={() => onPractice({ id: m.categoryId, name: m.name })}
                  >
                    Practice this module
                  </Button>
                  <Link
                    to={studentModulePath(courseId, m.categoryId ?? "general")}
                    className="inline-flex items-center gap-1 px-2 text-xs font-medium text-primary hover:underline"
                  >
                    Open module <Icon.ChevronRight className="w-3 h-3" />
                  </Link>
                </div>
              </li>
            ))}
          </ol>
        </section>
      )}

      <div className="grid gap-[clamp(1rem,2vw,1.25rem)] lg:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
        <MasteryMap modules={s.modules} courseId={courseId} />
        <div className="space-y-[clamp(1rem,2vw,1.25rem)] min-w-0">
          <Difficulties items={s.difficultyBreakdown} />
          <QuestionTypes items={s.questionTypeBreakdown} />
        </div>
      </div>
    </div>
  );
}

function StatTile({
  label,
  value,
  hint,
  tone = "text-content",
  action,
}: {
  label: string;
  value: string;
  hint: string;
  tone?: string;
  action?: React.ReactNode;
}) {
  return (
    <div className="card p-4 space-y-1 min-w-0">
      <p className="text-xs font-medium text-content-subtle">{label}</p>
      <p className={`text-2xl font-bold ${tone}`}>{value}</p>
      <p className="text-2xs text-content-subtle">{hint}</p>
      {action}
    </div>
  );
}

/** 0-token pure FE Readiness Simulator based on 50% coverage + 50% accuracy. */
function ReadinessSimulator({ insights: s, courseId }: { insights: Insights; courseId: string }) {
  if (s.stillWrong <= 0 || s.answered <= 0) return null;
  const currentCorrect = Math.round((s.answered * s.accuracy) / 100);
  const projectedCorrect = Math.min(s.answered, currentCorrect + s.stillWrong);
  const projectedAccuracy = Math.round((100 * projectedCorrect) / s.answered);
  const projectedReadiness = Math.min(100, Math.round(0.5 * s.coverage + 0.5 * projectedAccuracy));
  const delta = Math.max(0, projectedReadiness - s.readiness);
  if (delta <= 0) return null;

  return (
    <div className="card flex flex-wrap items-center justify-between gap-3 border-primary/30 bg-primary-light/40 px-4 py-3">
      <div className="flex items-start gap-2.5 min-w-0 flex-1">
        <Icon.TrendingUp className="w-5 h-5 mt-0.5 flex-shrink-0 text-primary" />
        <div className="min-w-0 space-y-0.5">
          <p className="text-sm font-semibold text-content">Readiness Improvement Simulator</p>
          <p className="text-xs text-content-secondary">
            If you review and fix all{" "}
            <span className="font-semibold text-content">{s.stillWrong}</span> open mistakes in your
            Question Notebook, your Readiness score will rise from{" "}
            <span className="font-semibold text-content">{s.readiness}%</span> to{" "}
            <span className="font-bold text-success-strong">{projectedReadiness}%</span>{" "}
            <span className="font-semibold text-success-strong">(+{delta}%)</span>.
          </p>
        </div>
      </div>
      <Link
        to={notebookPath(courseId)}
        className="inline-flex items-center gap-1.5 rounded-[8px] border border-primary bg-surface px-3 py-1.5 text-xs font-semibold text-primary hover:bg-primary hover:text-white transition-colors"
      >
        Open Mistake Notebook <Icon.ChevronRight className="w-3.5 h-3.5" />
      </Link>
    </div>
  );
}

/** Pure-SVG Radar Chart of module accuracy so students spot weak areas immediately. */
function ModuleRadarChart({ modules }: { modules: ModuleInsight[] }) {
  const items = modules.slice(0, 8);
  if (items.length < 3) return null;

  const size = 340;
  const cx = size / 2;
  const cy = size / 2;
  const radius = 104;
  const rings = [25, 50, 75, 100];
  const n = items.length;

  const pointAt = (index: number, pct: number) => {
    const angle = -Math.PI / 2 + (2 * Math.PI * index) / n;
    const r = (radius * Math.max(0, Math.min(100, pct))) / 100;
    return [cx + r * Math.cos(angle), cy + r * Math.sin(angle)] as const;
  };

  const dataPoints = items.map((m, i) => pointAt(i, m.answered > 0 ? m.accuracy : 0));
  const dataPolygon = dataPoints.map(([x, y]) => `${x.toFixed(1)},${y.toFixed(1)}`).join(" ");

  return (
    <section className="card p-[clamp(1rem,2vw,1.25rem)] space-y-2">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h2 className="text-base font-semibold text-content">Module Competency Radar</h2>
        <span className="text-2xs text-content-subtle">
          Accuracy (%) per module — inward dips highlight areas to prioritize
        </span>
      </div>
      <div className="flex flex-col items-center gap-4 md:flex-row md:items-center">
        <div className="w-full max-w-[340px] flex-shrink-0">
          <svg
            viewBox={`0 0 ${size} ${size}`}
            className="w-full h-auto"
            role="img"
            aria-label="Module accuracy radar chart"
          >
            {rings.map((ring) => {
              const pts = items
                .map((_, i) =>
                  pointAt(i, ring)
                    .map((v) => v.toFixed(1))
                    .join(","),
                )
                .join(" ");
              return (
                <polygon
                  key={ring}
                  points={pts}
                  fill="none"
                  stroke="currentColor"
                  className="text-line"
                  strokeWidth="1"
                />
              );
            })}
            {items.map((m, i) => {
              const [x, y] = pointAt(i, 100);
              const [lx, ly] = pointAt(i, 122);
              const shortName = m.name.length > 14 ? `${m.name.slice(0, 13)}…` : m.name;
              return (
                <g key={m.categoryId ?? `m-${i}`}>
                  <line
                    x1={cx}
                    y1={cy}
                    x2={x}
                    y2={y}
                    stroke="currentColor"
                    className="text-line"
                    strokeWidth="1"
                  />
                  <text
                    x={lx}
                    y={ly}
                    textAnchor="middle"
                    dominantBaseline="middle"
                    className="fill-content-secondary text-[10px] font-medium"
                  >
                    {shortName}
                  </text>
                </g>
              );
            })}
            <polygon
              points={dataPolygon}
              fill="rgba(37, 99, 235, 0.2)"
              stroke="#2563eb"
              strokeWidth="2"
            />
            {dataPoints.map(([x, y], i) => (
              <circle key={i} cx={x} cy={y} r="4" fill="#2563eb" stroke="#ffffff" strokeWidth="1.5">
                <title>{`${items[i].name}: ${items[i].answered > 0 ? items[i].accuracy : 0}%`}</title>
              </circle>
            ))}
          </svg>
        </div>
        <ul className="grid flex-1 gap-2 sm:grid-cols-2 w-full">
          {items.map((m) => (
            <li
              key={m.categoryId ?? m.name}
              className="flex items-center justify-between gap-2 rounded-[8px] border border-line px-3 py-2 text-xs"
            >
              <span className="truncate font-medium text-content" title={m.name}>
                {m.name}
              </span>
              <span
                className={`font-bold flex-shrink-0 ${accuracyTone(m.answered > 0 ? m.accuracy : 0).text}`}
              >
                {m.answered > 0 ? `${m.accuracy}%` : "Not started"}
              </span>
            </li>
          ))}
        </ul>
      </div>
    </section>
  );
}

function MasteryMap({ modules, courseId }: { modules: ModuleInsight[]; courseId: string }) {
  return (
    <section className="card p-[clamp(1rem,2vw,1.25rem)] space-y-3 min-w-0">
      <h2 className="text-base font-semibold text-content">Mastery by module</h2>
      {modules.length === 0 ? (
        <p className="text-sm text-content-soft">This course has no practice questions yet.</p>
      ) : (
        <ul className="divide-y divide-line">
          {modules.map((m) => (
            <li key={m.categoryId ?? "general"} className="space-y-1.5 py-3 first:pt-0 last:pb-0">
              <div className="flex flex-wrap items-center gap-2">
                <Link
                  to={studentModulePath(courseId, m.categoryId ?? "general")}
                  className="min-w-0 flex-1 text-sm font-medium text-content hover:text-primary break-words"
                >
                  {m.name}
                </Link>
                <Badge size="sm" variant={MASTERY_META[m.mastery].variant}>
                  {MASTERY_META[m.mastery].label}
                </Badge>
                {m.answered > 0 && (
                  <span className={`text-sm font-bold ${accuracyTone(m.accuracy).text}`}>
                    {m.accuracy}%
                  </span>
                )}
                <TrendIcon trend={m.trend} />
              </div>
              <AccuracyBar
                accuracy={m.answered > 0 ? m.accuracy : 0}
                label={`${m.name} accuracy`}
              />
              <p className="flex flex-wrap gap-x-3 gap-y-0.5 text-2xs text-content-subtle">
                <span>
                  Seen {m.answered}/{m.bankSize} ({m.coverage}%)
                </span>
                {m.stillWrong > 0 && <span className="text-danger">{m.stillWrong} to fix</span>}
              </p>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function Difficulties({ items }: { items: DifficultyBreakdown[] }) {
  if (items.length === 0) return null;
  return (
    <section className="card p-[clamp(1rem,2vw,1.25rem)] space-y-3">
      <h2 className="text-base font-semibold text-content">By difficulty</h2>
      <ul className="space-y-3">
        {items.map((d) => (
          <li key={d.difficulty} className="space-y-1">
            <div className="flex items-center justify-between gap-2 text-sm">
              <span className="text-content-secondary">
                {DIFFICULTY_LABEL[d.difficulty] ?? d.difficulty}{" "}
                <span className="text-2xs text-content-subtle">· {d.questionCount}</span>
              </span>
              <span className="flex items-center gap-2">
                <span className={`font-semibold ${accuracyTone(d.accuracy).text}`}>
                  {d.accuracy}%
                </span>
                <TrendIcon trend={d.trend} />
              </span>
            </div>
            <AccuracyBar accuracy={d.accuracy} label={`${d.difficulty} accuracy`} />
          </li>
        ))}
      </ul>
    </section>
  );
}

function QuestionTypes({ items }: { items: Insights["questionTypeBreakdown"] }) {
  if (items.length === 0) return null;
  return (
    <section className="card p-[clamp(1rem,2vw,1.25rem)] space-y-3">
      <h2 className="text-base font-semibold text-content">By question type</h2>
      <ul className="space-y-3">
        {items.map((t) => (
          <li key={t.questionType} className="space-y-1">
            <div className="flex items-center justify-between gap-2 text-sm">
              <span className="text-content-secondary">
                {QUESTION_TYPE_LABEL[t.questionType] ?? t.questionType}
              </span>
              <span className="flex items-center gap-2">
                <span className={`font-semibold ${accuracyTone(t.accuracy).text}`}>
                  {t.accuracy}%
                </span>
                <TrendIcon trend={t.trend} />
              </span>
            </div>
            <AccuracyBar accuracy={t.accuracy} label={`${t.questionType} accuracy`} />
          </li>
        ))}
      </ul>
    </section>
  );
}

// ------------------------------------------------------------- AI deep analysis (AI-04)

function AiAnalysis({
  userId,
  courseId,
  modules,
  onPractice,
}: {
  userId: number | undefined;
  courseId: string;
  modules: ModuleInsight[];
  onPractice: (module: { id: number | null; name: string }) => void;
}) {
  const [period, setPeriod] = useState<WeaknessPeriod>(DEFAULT_PERIOD);
  const [reports, setReports] = useState<Partial<Record<WeaknessPeriod, WeaknessReport>>>({});
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<AiError | null>(null);

  useEffect(() => {
    setReports(readSavedReports(userId, courseId));
    setError(null);
  }, [courseId, userId]);

  const report = reports[period];

  const generate = async () => {
    const id = Number(courseId);
    if (!Number.isInteger(id) || id <= 0) return;
    const p = period;
    setLoading(true);
    setError(null);
    try {
      const res = await studentAiService.getWeaknessReport(id, p);
      setReports((r) => ({ ...r, [p]: res }));
      saveReport(userId, courseId, res, p);
    } catch (err) {
      const e = getAiError(err, "Failed to build the weakness report.");
      setError(
        e.kind === "OTHER" && (e.status === 500 || e.status === null)
          ? { ...e, message: `${e.message} The AI may have timed out — please try again.` }
          : e,
      );
    } finally {
      setLoading(false);
    }
  };

  return (
    <section className="space-y-[clamp(1rem,2vw,1.25rem)]">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h2 className="flex items-center gap-2 text-lg font-semibold text-content">
            <AiSparkle /> AI deep analysis
          </h2>
          <p className="text-xs text-content-subtle">
            The AI reads your wrong answers to find the misconceptions behind them.
          </p>
        </div>
        <div className="flex w-full flex-wrap items-center gap-2 sm:w-auto">
          <Select
            className="w-full sm:w-44"
            aria-label="Period"
            options={PERIODS.map((p) => ({ value: p, label: WEAKNESS_PERIOD_LABEL[p] }))}
            value={period}
            onChange={(v) => {
              setPeriod(v as WeaknessPeriod);
              setError(null);
            }}
            disabled={loading}
          />
          <Button
            variant="outline"
            loading={loading}
            disabled={loading}
            icon={<AiSparkle />}
            onClick={generate}
          >
            {report ? "Refresh analysis" : "Analyse my mistakes"}
          </Button>
        </div>
      </div>

      {error && <AiErrorAlert error={error} />}

      {loading && !report && (
        <div className="card flex items-center gap-3 p-5 text-sm text-content-soft" role="status">
          <span className="w-4 h-4 border-2 border-current border-t-transparent rounded-full spinner" />
          The AI is analysing your mistakes. This can take up to 15 seconds…
        </div>
      )}

      {!report && !loading && !error && (
        <div className="card p-5 text-sm text-content-soft">
          Pick a period and press{" "}
          <span className="font-medium text-content">Analyse my mistakes</span>. It uses AI tokens;
          the same period is free again for 6 hours. You need at least 1 finished exam and 3 wrong
          answers in the period.
        </div>
      )}

      {report && (
        <ReportBody report={report} courseId={courseId} modules={modules} onPractice={onPractice} />
      )}
    </section>
  );
}

function ReportBody({
  report,
  courseId,
  modules,
  onPractice,
}: {
  report: WeaknessReport;
  courseId: string;
  modules: ModuleInsight[];
  onPractice: (module: { id: number | null; name: string }) => void;
}) {
  const withMistakes = report.categoryBreakdown.filter((c) => c.commonMistakes.length > 0);
  const notPracticed = report.notPracticedCategories ?? [];
  return (
    <div className="space-y-[clamp(1rem,2vw,1.25rem)]">
      <section className="card p-[clamp(1rem,2vw,1.5rem)] space-y-2">
        <div className="flex flex-wrap items-center gap-2">
          <h3 className="text-base font-semibold text-content">Summary</h3>
          <SourceBadge source={report.source} />
          {report.earlyAnalysis && (
            <Badge size="sm" variant="warning">
              Early analysis
            </Badge>
          )}
          <span className="text-2xs text-content-subtle">
            {WEAKNESS_PERIOD_LABEL[report.period] ?? report.period}
            {report.generatedAt ? ` · generated ${formatDateTime(report.generatedAt)}` : ""}
          </span>
        </div>
        <p className="text-sm text-content-secondary whitespace-pre-line">{report.summary}</p>
        <QuotaLine quota={report.quota} />
      </section>

      <div className="grid gap-[clamp(1rem,2vw,1.25rem)] lg:grid-cols-[minmax(0,2fr)_minmax(0,1fr)]">
        <section className="space-y-3 min-w-0">
          <h3 className="text-base font-semibold text-content">Mistake patterns</h3>
          {withMistakes.length === 0 ? (
            <p className="card p-5 text-sm text-content-soft">
              The AI found no recurring pattern in this period.
            </p>
          ) : (
            withMistakes.map((c) => (
              <CategoryCard key={c.categoryId} category={c} courseId={courseId} />
            ))
          )}
        </section>

        <div className="space-y-[clamp(1rem,2vw,1.25rem)] min-w-0">
          <ActionPlan
            report={report}
            courseId={courseId}
            modules={modules}
            onPractice={onPractice}
          />
          {notPracticed.length > 0 && (
            <section className="card p-[clamp(1rem,2vw,1.25rem)] space-y-2">
              <h3 className="text-base font-semibold text-content">Not practised in this period</h3>
              <ul className="flex flex-wrap gap-1.5">
                {notPracticed.map((t) => (
                  <li key={t.categoryId}>
                    <Link
                      to={studentModulePath(courseId, t.categoryId)}
                      className="inline-block rounded-full border border-line px-2.5 py-1 text-xs text-content-secondary hover:border-primary hover:text-primary"
                    >
                      {t.name}
                    </Link>
                  </li>
                ))}
              </ul>
            </section>
          )}
        </div>
      </div>
    </div>
  );
}

function CategoryCard({
  category: c,
  courseId,
}: {
  category: CategoryBreakdown;
  courseId: string;
}) {
  const navigate = useNavigate();
  const [fixingIdx, setFixingIdx] = useState<number | null>(null);
  const [fixError, setFixError] = useState<string | null>(null);
  const [selectedQuestionId, setSelectedQuestionId] = useState<number | null>(null);
  const [notebookCache, setNotebookCache] = useState<SavedQuestion[] | null>(null);
  const [loadingQuestion, setLoadingQuestion] = useState(false);
  const [questionError, setQuestionError] = useState<string | null>(null);

  const openQuestionDetail = async (qid: number) => {
    setSelectedQuestionId(qid);
    setQuestionError(null);
    if (notebookCache != null) return;
    setLoadingQuestion(true);
    try {
      const res = await studentProgressService.getSavedQuestions({
        courseId: Number(courseId),
        type: "all",
        page: 0,
        size: 100,
      });
      setNotebookCache(res.content);
    } catch (err) {
      setQuestionError(getApiErrorMessage(err, "Could not load question details."));
    } finally {
      setLoadingQuestion(false);
    }
  };

  const selectedQuestion =
    selectedQuestionId != null
      ? (notebookCache?.find((q) => q.questionId === selectedQuestionId) ?? null)
      : null;

  const fixMistake = async (m: CommonMistake, idx: number) => {
    const qIds = m.questionIds ?? [];
    if (qIds.length === 0) return;
    setFixingIdx(idx);
    setFixError(null);
    try {
      const created = await studentPracticeExamService.createFixMistake({
        courseId: Number(courseId),
        title: `Fix mistake: ${m.pattern}`.slice(0, 255),
        questionIds: qIds,
        moduleId: c.categoryId > 0 ? c.categoryId : undefined,
        targetCount: 5,
        misconceptionNote: `${m.pattern} — ${m.suggestion}`.slice(0, 500),
      });
      navigate(studentTakeExamPath(created.examId, "PRACTICE"), {
        state: { misconceptionNote: created.misconceptionNote ?? `${m.pattern} — ${m.suggestion}` },
      });
    } catch (err) {
      setFixError(
        getApiErrorMessage(err, "Could not create a mistake-fix practice exam right now."),
      );
    } finally {
      setFixingIdx(null);
    }
  };

  return (
    <article className="card p-[clamp(1rem,2vw,1.25rem)] space-y-3">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h4 className="text-sm font-semibold text-content break-words">{c.name}</h4>
        <span className="flex items-center gap-2 text-xs text-content-subtle">
          {c.correctCount}/{c.totalQuestions} correct
          <span className={`text-sm font-bold ${accuracyTone(c.accuracy).text}`}>
            {c.accuracy}%
          </span>
          <TrendIcon trend={c.trend} withLabel />
        </span>
      </div>
      <AccuracyBar accuracy={c.accuracy} label={`${c.name} accuracy`} />
      {fixError && <p className="text-xs text-danger">{fixError}</p>}
      <ul className="space-y-2">
        {c.commonMistakes.map((m, i) => (
          <li key={i} className="rounded-[10px] bg-surface-muted px-3 py-2.5 space-y-2">
            <p className="flex flex-wrap items-center gap-2 text-sm text-content">
              <Icon.AlertCircle className="w-3.5 h-3.5 text-warning flex-shrink-0" />
              <span className="font-medium break-words">{m.pattern}</span>
              <span className="text-2xs text-content-subtle">
                in {m.frequency} question{m.frequency === 1 ? "" : "s"}
              </span>
            </p>
            <p className="flex items-start gap-2 text-xs text-content-soft">
              <Icon.Lightbulb className="w-3.5 h-3.5 mt-px flex-shrink-0 text-primary" />
              <span className="break-words">{m.suggestion}</span>
            </p>
            {m.questionIds && m.questionIds.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5 pt-0.5">
                <span className="text-2xs text-content-subtle">Related questions:</span>
                {m.questionIds.slice(0, 6).map((qid) => (
                  <button
                    key={qid}
                    type="button"
                    onClick={() => openQuestionDetail(qid)}
                    className="rounded border border-line bg-surface px-1.5 py-0.5 text-2xs font-medium text-content-secondary hover:border-primary hover:text-primary cursor-pointer"
                  >
                    #{qid}
                  </button>
                ))}
              </div>
            )}
            <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
              <MistakeRef mistake={m} courseId={courseId} />
              {m.questionIds && m.questionIds.length > 0 && (
                <Button
                  size="sm"
                  variant="primary"
                  loading={fixingIdx === i}
                  disabled={fixingIdx !== null}
                  icon={<Icon.Target className="w-3.5 h-3.5" />}
                  onClick={() => fixMistake(m, i)}
                >
                  Practice 5 questions to fix this
                </Button>
              )}
            </div>
          </li>
        ))}
      </ul>

      <Modal
        open={selectedQuestionId != null}
        onClose={() => setSelectedQuestionId(null)}
        title={selectedQuestionId != null ? `Question #${selectedQuestionId}` : "Question Detail"}
        size="md"
        footer={
          <div className="flex w-full items-center justify-between gap-2">
            <Link
              to={notebookPath(courseId)}
              className="text-xs font-medium text-primary hover:underline"
            >
              Open Mistake Notebook
            </Link>
            <Button variant="outline" size="sm" onClick={() => setSelectedQuestionId(null)}>
              Close
            </Button>
          </div>
        }
      >
        {loadingQuestion ? (
          <div className="flex items-center gap-2 py-6 text-sm text-content-soft">
            <span className="w-4 h-4 border-2 border-current border-t-transparent rounded-full spinner" />
            Loading question…
          </div>
        ) : questionError ? (
          <p className="text-sm text-danger">{questionError}</p>
        ) : !selectedQuestion ? (
          <p className="text-sm text-content-soft">
            Question #{selectedQuestionId} is no longer in your Mistake Notebook (it may have been
            mastered or removed).
          </p>
        ) : (
          <div className="space-y-4">
            <div className="flex flex-wrap items-center gap-2">
              <Badge size="sm" variant="info">
                {QUESTION_TYPE_LABEL[selectedQuestion.questionType] ??
                  selectedQuestion.questionType}
              </Badge>
              {selectedQuestion.wrongCount > 0 && (
                <Badge size="sm" variant="danger">
                  Wrong {selectedQuestion.wrongCount}x
                </Badge>
              )}
            </div>
            <p className="text-sm text-content whitespace-pre-line leading-relaxed">
              {selectedQuestion.questionText}
            </p>
            {selectedQuestion.options && selectedQuestion.options.length > 0 && (
              <ul className="space-y-2">
                {selectedQuestion.options.map((opt) => {
                  const isCorrect = selectedQuestion.correctOptionIds.includes(opt.optionId);
                  return (
                    <li
                      key={opt.optionId}
                      className={`flex items-start gap-2 rounded-[8px] border px-3 py-2 text-sm ${
                        isCorrect
                          ? "border-success-line bg-success-light text-success-strong font-medium"
                          : "border-line bg-surface-muted text-content-secondary"
                      }`}
                    >
                      {isCorrect && <Icon.CheckCircle className="w-4 h-4 mt-0.5 flex-shrink-0" />}
                      <span className="break-words">{opt.optionText}</span>
                    </li>
                  );
                })}
              </ul>
            )}
          </div>
        )}
      </Modal>
    </article>
  );
}

/** The deck, exam or module the AI points to (the BE checked it exists in the course). */
function MistakeRef({ mistake: m, courseId }: { mistake: CommonMistake; courseId: string }) {
  if (m.refId == null || !m.refType || !m.refTitle) return null;
  const meta = {
    DECK: {
      to: studentDeckPath(m.refId),
      label: "Study deck",
      icon: <Icon.Layers className="w-3.5 h-3.5" />,
    },
    EXAM: {
      to: studentExamPath(m.refId),
      label: "Take exam",
      icon: <Icon.ClipboardList className="w-3.5 h-3.5" />,
    },
    MODULE: {
      to: studentModulePath(courseId, m.refId),
      label: "Open module",
      icon: <Icon.BookOpen className="w-3.5 h-3.5" />,
    },
  }[m.refType];
  if (!meta) return null;
  return (
    <Link
      to={meta.to}
      className="inline-flex items-center gap-1.5 text-xs font-medium text-primary hover:underline"
    >
      {meta.icon} {meta.label}: <span className="break-words">{m.refTitle}</span>
    </Link>
  );
}

function normalizeActionStep(raw: ActionStep | string): ActionStep {
  if (typeof raw === "string") {
    const clean = raw.replace(/^\s*\d+[.)]\s*/, "");
    return {
      stepTitle: "Study step",
      description: clean,
      actionType: "REVIEW_NOTEBOOK",
      targetId: null,
      buttonLabel: "Open Mistake Notebook",
    };
  }
  return {
    stepTitle: raw.stepTitle || "Recommended action",
    description: raw.description || "",
    actionType: raw.actionType || "REVIEW_NOTEBOOK",
    targetId: raw.targetId ?? null,
    buttonLabel: raw.buttonLabel || "Start now",
  };
}

function ActionPlan({
  report,
  courseId,
  modules,
  onPractice,
}: {
  report: WeaknessReport;
  courseId: string;
  modules: ModuleInsight[];
  onPractice: (module: { id: number | null; name: string }) => void;
}) {
  const navigate = useNavigate();
  const key = checklistKey(report);
  const [checked, setChecked] = useState<number[]>(() => readChecked(key));

  useEffect(() => setChecked(readChecked(key)), [key]);

  const toggle = (i: number) => {
    setChecked((prev) => {
      const next = prev.includes(i) ? prev.filter((n) => n !== i) : [...prev, i];
      try {
        localStorage.setItem(key, JSON.stringify(next));
      } catch {
        // Storage blocked — ticks last until the page closes.
      }
      return next;
    });
  };

  const runAction = (step: ActionStep) => {
    if (step.actionType === "PRACTICE_MODULE" && step.targetId != null) {
      const mod = modules.find((m) => m.categoryId === step.targetId);
      onPractice({ id: step.targetId, name: mod?.name ?? step.stepTitle });
      return;
    }
    if (step.actionType === "STUDY_DECK" && step.targetId != null) {
      navigate(studentDeckPath(step.targetId));
      return;
    }
    if (step.actionType === "TAKE_EXAM" && step.targetId != null) {
      navigate(studentExamPath(step.targetId));
      return;
    }
    navigate(notebookPath(courseId));
  };

  if (report.actionPlan.length === 0) return null;
  return (
    <section className="card p-[clamp(1rem,2vw,1.25rem)] space-y-3">
      <div className="flex items-center justify-between gap-2">
        <h3 className="text-base font-semibold text-content">Actionable Study Roadmap</h3>
        <span className="text-2xs text-content-subtle">
          {checked.length}/{report.actionPlan.length} done
        </span>
      </div>
      <ul className="space-y-2.5">
        {report.actionPlan.map((raw, i) => {
          const step = normalizeActionStep(raw);
          const done = checked.includes(i);
          return (
            <li key={i} className="rounded-[10px] border border-line p-3 space-y-2">
              <label className="flex items-start gap-2.5 cursor-pointer text-sm">
                <input
                  type="checkbox"
                  className="mt-1 accent-[var(--color-primary)]"
                  checked={done}
                  onChange={() => toggle(i)}
                />
                <div className="min-w-0 flex-1 space-y-0.5">
                  <p
                    className={`font-semibold ${done ? "text-content-subtle line-through" : "text-content"}`}
                  >
                    {i + 1}. {step.stepTitle}
                  </p>
                  {step.description && (
                    <p
                      className={`text-xs ${done ? "text-content-subtle line-through" : "text-content-secondary"}`}
                    >
                      {step.description}
                    </p>
                  )}
                </div>
              </label>
              <div className="pl-6">
                <Button size="sm" variant="outline" onClick={() => runAction(step)}>
                  {step.buttonLabel}
                </Button>
              </div>
            </li>
          );
        })}
      </ul>
    </section>
  );
}
