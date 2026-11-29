import { useEffect, useRef, useState } from "react";
import { useNavigate } from "react-router";
import { Modal } from "@/components/ui/Modal";
import { Button } from "@/components/ui/Button";
import { Input } from "@/components/ui/Input";
import { Select } from "@/components/ui/Select";
import { SearchableSelect } from "@/components/ui/SearchableSelect";
import { MultiSelect } from "@/components/ui/MultiSelect";
import { Tabs } from "@/components/ui/Tabs";
import { Badge } from "@/components/ui/Badge";
import { Alert } from "@/components/ui/Alert";
import { Icon } from "@/assets/icons";
import { studentTakeExamPath } from "@/app/routes";
import { getApiErrorMessage } from "@/utils/apiError";
import { studentCourseService, type MyCourse } from "@/services/studentCourse.service";
import {
  SMART_MINUTES,
  SMART_QUESTIONS,
  getAiError,
  studentAiService,
  type AiError,
  type CategoryAccuracy,
  type SmartPracticeStarted,
  type SmartPracticeStatus,
} from "@/services/studentAi.service";
import {
  PRACTICE_MINUTES,
  PRACTICE_QUESTIONS,
  getPracticeError,
  studentPracticeExamService,
  type PracticeDifficulty,
  type PracticeExamType,
} from "@/services/studentPracticeExam.service";
import { AiErrorAlert, AiSparkle, accuracyTone } from "./aiUi";
import { MaterialQuizModal } from "./MaterialQuizModal";
import { TakeModePicker } from "./TakeModeModal";
import type { TakeAs } from "../examModes";

const DEFAULT_POLL_MS = 2000;

/** AI tab on; a module-focused open (Focus next) still starts on Random, since AI-01 has no focusModuleId. */
const AI_ENABLED = true;

export type SmartPracticeMode = "AI" | "RANDOM";

const MODE_TABS: Record<SmartPracticeMode, string> = {
  AI: "AI Smart Practice",
  RANDOM: "Custom Practice",
};
const MODE_BY_TAB: Record<string, SmartPracticeMode> = {
  "AI Smart Practice": "AI",
  "Custom Practice": "RANDOM",
};

const AI_PROMPT_CHIPS: { label: string; prompt: string }[] = [
  {
    label: "🎯 Fix recurring mistakes",
    prompt: "Focus on questions I repeatedly get wrong and concepts I often confuse.",
  },
  {
    label: "📉 Focus on weakest modules",
    prompt: "Prioritize questions from my lowest-accuracy modules for the fastest improvement.",
  },
  {
    label: "⚖️ Comprehensive pre-exam review",
    prompt:
      "Build a balanced review exam covering key modules and mixed difficulties before the test.",
  },
  {
    label: "🚀 Challenge with hard questions",
    prompt: "Prioritize Medium to Hard scenario-based questions to push my score higher.",
  },
];

type Phase = "form" | "processing" | "completed" | "failed";

/** Custom Practice: CUSTOM = pick modules or all modules from the course bank; MATERIAL = upload material to AI-generate a quiz. */
type Allocation = "CUSTOM" | "MATERIAL";

const ALLOCATIONS: {
  value: Allocation;
  title: string;
  description: string;
  icon: React.ReactNode;
}[] = [
  {
    value: "CUSTOM",
    title: "Choose modules",
    description:
      "Random questions from the course bank; pick the modules and how many questions each gives.",
    icon: <Icon.Shuffle className="w-5 h-5" />,
  },
  {
    value: "MATERIAL",
    title: "Upload material (AI Quiz)",
    description:
      "Upload lecture notes or slides (PDF / DOCX) and let AI generate multiple-choice questions.",
    icon: <Icon.Upload className="w-5 h-5" />,
  },
];

const EXAM_TYPE_OPTIONS: { value: PracticeExamType; label: string }[] = [
  { value: "QUIZ", label: "Quiz" },
  { value: "ESSAY", label: "Essay" },
  { value: "CODE", label: "Code" },
];

const DIFFICULTY_OPTIONS: { value: "" | PracticeDifficulty; label: string }[] = [
  { value: "", label: "Any difficulty" },
  { value: "EASY", label: "Easy" },
  { value: "MEDIUM", label: "Medium" },
  { value: "HARD", label: "Hard" },
];

/** Free-text guidance the student gives the AI (sent as `context`). */
const AI_CONTEXT_MAX = 500;
/** Length of the practice exam name — the `title` column is VARCHAR(255). */
const TITLE_MAX = 255;

const limitsOf = (mode: SmartPracticeMode) =>
  mode === "AI"
    ? { questions: SMART_QUESTIONS, minutes: SMART_MINUTES }
    : { questions: PRACTICE_QUESTIONS, minutes: PRACTICE_MINUTES };

/**
 * Create Practice Exam — a practice exam the student builds for one course. Two ways to pick the questions:
 *
 *  - AI (AI-01 + AI-02): the AI picks questions from the student's weak modules. The modal shows the
 *    analysis from the 202 response, polls the job, and offers "Start practice" when the exam is ready.
 *  - Random (PQ-01): random PUBLISHED questions of the course, optionally filtered by module and
 *    difficulty. The exam is created at once and the student goes straight to it.
 *
 * Both open the take screen in practice mode (each answer can be checked right away).
 * `lockCourse` (course detail page) fixes the course to `initialCourseId` and hides the course picker.
 */
export function SmartPracticeModal({
  open,
  onClose,
  courses,
  initialCourseId,
  initialMode = "AI",
  lockCourse = false,
  focusModule = null,
}: {
  open: boolean;
  onClose: () => void;
  courses: Pick<MyCourse, "courseId" | "title">[];
  initialCourseId?: number | null;
  initialMode?: SmartPracticeMode;
  lockCourse?: boolean;
  /** Personalized practice of this one module only (id null = the course questions outside any module). */
  focusModule?: { id: number | null; name: string } | null;
}) {
  const navigate = useNavigate();
  const startMode: SmartPracticeMode = AI_ENABLED && !focusModule ? initialMode : "RANDOM";
  const [mode, setMode] = useState<SmartPracticeMode>(startMode);
  /** Random: take the new exam as an Exam (timed) or as Practice (each answer checked at once). */
  const [takeAs, setTakeAs] = useState<TakeAs>("PRACTICE");
  const [minutes, setMinutes] = useState(String(PRACTICE_MINUTES.default));
  const [courseId, setCourseId] = useState("");
  const [title, setTitle] = useState("");
  const [questionCount, setQuestionCount] = useState("");
  const [touched, setTouched] = useState(false);
  // AI only
  const [aiContext, setAiContext] = useState("");

  // Random only
  const [examType, setExamType] = useState<PracticeExamType>("QUIZ");
  const [difficulty, setDifficulty] = useState<"" | PracticeDifficulty>("");
  const [moduleIds, setModuleIds] = useState<string[]>([]);
  /** Questions wanted per picked module, by module id (typed text, validated below). */
  const [moduleCounts, setModuleCounts] = useState<Record<string, string>>({});
  const [modules, setModules] = useState<{ value: string; label: string }[]>([]);
  const [modulesError, setModulesError] = useState<string | null>(null);
  const [loadingModules, setLoadingModules] = useState(false);
  const [randomError, setRandomError] = useState<string | null>(null);
  const [allocation, setAllocation] = useState<Allocation>("CUSTOM");
  const [materialLocked, setMaterialLocked] = useState(false);
  /** The module this practice is limited to; the student can widen it back to the whole course. */
  const [focus, setFocus] = useState<{ id: number | null; name: string } | null>(null);

  const [phase, setPhase] = useState<Phase>("form");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<AiError | null>(null);
  const [started, setStarted] = useState<SmartPracticeStarted | null>(null);
  const [result, setResult] = useState<SmartPracticeStatus | null>(null);
  const pollTimer = useRef<number | null>(null);
  /** Job being polled; a reply for any other job (or after close) is dropped. */
  const activeJob = useRef<string | null>(null);

  const stopPolling = () => {
    activeJob.current = null;
    if (pollTimer.current != null) window.clearTimeout(pollTimer.current);
    pollTimer.current = null;
  };

  const resetCounts = (m: SmartPracticeMode) => {
    // Both tabs start empty: the student types the count, "Max …" is only the placeholder.
    setQuestionCount("");
  };

  // Fresh form each time the modal opens; stop polling when it closes.
  useEffect(() => {
    if (!open) {
      stopPolling();
      return;
    }
    const preset =
      initialCourseId != null && courses.some((c) => c.courseId === initialCourseId)
        ? initialCourseId
        : courses[0]?.courseId;
    setCourseId(preset != null ? String(preset) : "");
    setMode(startMode);
    setTakeAs("PRACTICE");
    setMinutes(String(PRACTICE_MINUTES.default));
    setTitle(focusModule ? `${focusModule.name} practice`.slice(0, TITLE_MAX) : "");
    setFocus(focusModule);
    resetCounts(startMode);
    setExamType("QUIZ");
    setDifficulty("");
    setModuleIds([]);
    setModuleCounts({});
    setAllocation("CUSTOM");
    setMaterialLocked(false);
    setAiContext("");
    setTouched(false);
    setPhase("form");
    setBusy(false);
    setError(null);
    setRandomError(null);
    setStarted(null);
    setResult(null);
  }, [open, initialCourseId, startMode, courses, focusModule]);

  useEffect(() => stopPolling, []);

  // Modules of the course — the "category" filter of PQ-01.
  useEffect(() => {
    setModuleIds([]);
    setModuleCounts({});
    setModules([]);
    setModulesError(null);
    if (!open || mode !== "RANDOM" || !courseId) return;
    let cancelled = false;
    setLoadingModules(true);
    studentCourseService
      .getCourseDetail(Number(courseId))
      .then((d) => {
        if (cancelled) return;
        setModules(
          [...(d.modules ?? [])]
            .sort((a, b) => a.orderIndex - b.orderIndex)
            .map((m) => ({ value: String(m.moduleId), label: m.title })),
        );
      })
      .catch((err) => {
        if (!cancelled) setModulesError(getApiErrorMessage(err, "Failed to load the modules."));
      })
      .finally(() => {
        if (!cancelled) setLoadingModules(false);
      });
    return () => {
      cancelled = true;
    };
  }, [open, mode, courseId]);

  const changeMode = (m: SmartPracticeMode) => {
    if (m === mode) return;
    setMode(m);
    resetCounts(m);
    setTouched(false);
    setError(null);
    setRandomError(null);
  };

  const poll = (jobId: string) => {
    studentAiService
      .getSmartPractice(jobId)
      .then(({ status, retryAfterMs }) => {
        if (activeJob.current !== jobId) return;
        if (status.status === "PROCESSING") {
          pollTimer.current = window.setTimeout(() => poll(jobId), retryAfterMs ?? DEFAULT_POLL_MS);
          return;
        }
        setResult(status);
        setPhase(status.status === "COMPLETED" && status.examId != null ? "completed" : "failed");
      })
      .catch((err) => {
        if (activeJob.current !== jobId) return;
        setError(getAiError(err, "Lost track of the practice exam job."));
        setPhase("failed");
      });
  };

  const limits = limitsOf(mode);
  const isMaterial = mode === "RANDOM" && !focus && allocation === "MATERIAL";
  // Random with modules picked: the count is set per module and the total is their sum.
  const perModule = mode === "RANDOM" && !focus && allocation === "CUSTOM" && moduleIds.length > 0;
  const moduleCountErrors: Record<string, string | undefined> = {};
  for (const id of moduleIds) {
    const raw = moduleCounts[id] ?? "";
    const n = Number(raw);
    moduleCountErrors[id] = !raw.trim()
      ? "Required"
      : Number.isInteger(n) && n >= 1
        ? undefined
        : "At least 1";
  }
  const moduleTotal = moduleIds.reduce((sum, id) => sum + (Number(moduleCounts[id]) || 0), 0);
  const countNum = perModule ? moduleTotal : Number(questionCount);
  // Practice is untimed: the student sets no limit, the BE (which still wants one) gets the longest it allows.
  // Taken as an exam, the student's duration is the timer.
  const timedRandom = mode === "RANDOM" && takeAs === "EXAM";
  const minutesNum = timedRandom ? Number(minutes) : limits.minutes.max;
  const errors = {
    minutes:
      !timedRandom ||
      (Number.isInteger(minutesNum) &&
        minutesNum >= limits.minutes.min &&
        minutesNum <= limits.minutes.max)
        ? undefined
        : `Enter ${limits.minutes.min} – ${limits.minutes.max} minutes.`,
    title: title.trim() ? undefined : "Enter a name for the practice exam.",
    course: courseId ? undefined : "Select a course.",
    count: perModule
      ? Object.values(moduleCountErrors).some(Boolean)
        ? "Enter a question count for every module."
        : moduleTotal <= limits.questions.max
          ? undefined
          : `The modules add up to ${moduleTotal}; at most ${limits.questions.max} questions.`
      : !questionCount.trim()
        ? "Enter the number of questions."
        : Number.isInteger(countNum) &&
            countNum >= limits.questions.min &&
            countNum <= limits.questions.max
          ? undefined
          : mode === "RANDOM"
            ? `Enter at most ${limits.questions.max} questions.`
            : `Enter ${limits.questions.min} – ${limits.questions.max} questions.`,
  };
  const invalid = Boolean(errors.title || errors.course || errors.count || errors.minutes);

  const generateAi = async () => {
    setBusy(true);
    setError(null);
    try {
      const job = await studentAiService.startSmartPractice({
        courseId: Number(courseId),
        questionCount: countNum,
        durationMinutes: minutesNum,
        examType,
        context: aiContext.trim() || undefined,
        title: title.trim(),
      });
      setStarted(job);
      setPhase("processing");
      activeJob.current = job.jobId;
      poll(job.jobId);
    } catch (err) {
      setError(getAiError(err, "Failed to start the practice exam."));
    } finally {
      setBusy(false);
    }
  };

  const generateRandom = async () => {
    setBusy(true);
    setRandomError(null);
    try {
      const created = await studentPracticeExamService.create({
        courseId: Number(courseId),
        questionCount: countNum,
        durationMinutes: minutesNum,
        examType,
        categoryIds: focus
          ? focus.id != null
            ? [focus.id]
            : undefined
          : moduleIds.length > 0
            ? moduleIds.map(Number)
            : undefined,
        moduleQuestionCounts: perModule
          ? moduleIds.map((id) => ({
              categoryId: Number(id),
              questionCount: Number(moduleCounts[id]),
            }))
          : undefined,
        difficulty: difficulty || undefined,
        title: title.trim(),
        mode: takeAs,
      });
      onClose();
      navigate(studentTakeExamPath(created.examId, takeAs));
    } catch (err) {
      setRandomError(getPracticeError(err, "Failed to create the practice exam.", modules));
      setBusy(false);
    }
  };

  const generate = () => {
    setTouched(true);
    if (invalid) return;
    if (mode === "AI") generateAi();
    else generateRandom();
  };

  const backToForm = () => {
    stopPolling();
    setPhase("form");
    setError(null);
    setStarted(null);
    setResult(null);
  };

  const startPractice = () => {
    if (result?.examId == null) return;
    onClose();
    navigate(studentTakeExamPath(result.examId));
  };

  const footer =
    phase === "form" ? (
      <Button
        loading={busy}
        disabled={busy || courses.length === 0 || (touched && invalid)}
        icon={mode === "AI" ? <AiSparkle /> : <Icon.Zap className="w-4 h-4" />}
        onClick={generate}
      >
        {mode === "AI" ? "Generate" : "Generate and Start"}
      </Button>
    ) : phase === "completed" ? (
      <Button icon={<Icon.ChevronRight className="w-4 h-4" />} onClick={startPractice}>
        Start practice
      </Button>
    ) : phase === "failed" ? (
      <Button variant="outline" icon={<Icon.RefreshCw className="w-4 h-4" />} onClick={backToForm}>
        Try again
      </Button>
    ) : null;

  return (
    <Modal
      open={open}
      onClose={() => !busy && !materialLocked && onClose()}
      dismissible={!busy && !materialLocked}
      title="Personalized Practice"
      size="lg"
      footer={isMaterial ? undefined : footer}
      description={
        phase === "form" &&
        (mode === "AI"
          ? "The AI looks at the questions you got wrong in a course and builds a practice exam focused on your weak modules (about 70 % weak, 20 % medium, 10 % strong). You need at least 1 finished exam in the course."
          : isMaterial
            ? "Upload your lecture notes or slides as PDF / DOCX and the AI writes multiple-choice questions from them. Longer files use more of your AI quota."
            : focus
              ? `Questions from ${focus.name} only. Practice exams do not count towards your course progress.`
              : "Random questions from the course question bank, from all modules or the modules you pick. Practice exams do not count towards your course progress.")
      }
      error={
        isMaterial
          ? undefined
          : mode === "RANDOM"
            ? randomError && <Alert type="error" message={randomError} />
            : error && <AiErrorAlert error={error} />
      }
    >
      <div className="space-y-5">
        {phase === "form" && (
          <>
            {AI_ENABLED && (
              <div className="flex flex-wrap items-center gap-3">
                <Tabs
                  tabs={Object.values(MODE_TABS)}
                  active={MODE_TABS[mode]}
                  onChange={(t) => !materialLocked && changeMode(MODE_BY_TAB[t])}
                />
              </div>
            )}
            {mode === "RANDOM" && (
              <div className="space-y-1.5">
                <span className="block text-sm font-medium text-content-secondary">
                  Questions from
                </span>
                {focus ? (
                  <div className="flex flex-wrap items-center gap-3 rounded-[12px] border border-primary bg-primary-light px-3 py-3">
                    <Icon.Target className="w-5 h-5 flex-shrink-0 text-primary" />
                    <span className="min-w-0 flex-1 text-sm">
                      <span className="block font-semibold text-content break-words">
                        {focus.name}
                      </span>
                      <span className="block text-xs text-content-soft">
                        Questions drawn from this module only.
                      </span>
                    </span>
                    <button
                      type="button"
                      onClick={() => setFocus(null)}
                      className="text-xs font-medium text-primary hover:underline"
                    >
                      Whole course instead
                    </button>
                  </div>
                ) : (
                  <AllocationPicker
                    value={allocation}
                    onChange={(v) => !materialLocked && setAllocation(v)}
                  />
                )}
              </div>
            )}
            {isMaterial ? (
              <MaterialQuizModal
                open={open}
                embedded
                onClose={onClose}
                courses={courses}
                initialCourseId={courseId ? Number(courseId) : null}
                onLockedChange={setMaterialLocked}
              />
            ) : courses.length === 0 ? (
              <p className="text-sm text-content-soft">
                Enroll in a course first to create a practice exam.
              </p>
            ) : (
              <div className="grid gap-x-6 gap-y-5 sm:grid-cols-2">
                <div className="min-w-0 sm:col-span-2">
                  <Input
                    label="Name"
                    required
                    maxLength={TITLE_MAX}
                    value={title}
                    onChange={(e) => setTitle(e.target.value)}
                    placeholder="e.g. Chapter 3 review"
                    error={touched ? errors.title : undefined}
                  />
                </div>
                {!lockCourse && (
                  <div className="min-w-0 sm:col-span-2">
                    <SearchableSelect
                      label="Course"
                      options={courses.map((c) => ({ value: String(c.courseId), label: c.title }))}
                      value={courseId}
                      onChange={setCourseId}
                      placeholder="Choose a course"
                      searchPlaceholder="Search courses…"
                      emptyText="No courses found"
                      error={touched ? errors.course : undefined}
                    />
                  </div>
                )}
                <div className="min-w-0 sm:col-span-2">
                  <Select
                    label="Exam Type"
                    options={EXAM_TYPE_OPTIONS}
                    value={examType}
                    onChange={(v) => setExamType(v as PracticeExamType)}
                  />
                </div>
                <div className="min-w-0 sm:col-span-2">
                  <Input
                    label="Question Count"
                    type="number"
                    inputMode="numeric"
                    min={limits.questions.min}
                    max={limits.questions.max}
                    value={perModule ? String(moduleTotal) : questionCount}
                    onChange={(e) => setQuestionCount(e.target.value)}
                    // With modules picked the total is the sum of their counts, set below.
                    disabled={perModule}
                    // The maximum is shown as the placeholder rather than a hint.
                    placeholder={`Max ${limits.questions.max}`}
                    error={touched ? errors.count : undefined}
                  />
                  {perModule && (
                    <p className="mt-1 text-xs text-content-subtle">
                      Total of the per-module counts below.
                    </p>
                  )}
                </div>
                {mode === "AI" && (
                  <div className="min-w-0 flex flex-col gap-2 sm:col-span-2">
                    <span className="text-sm font-medium text-content-secondary">
                      Context for the AI (optional)
                    </span>
                    <div className="flex flex-wrap gap-1.5">
                      {AI_PROMPT_CHIPS.map((chip) => {
                        const active = aiContext.trim() === chip.prompt;
                        return (
                          <button
                            key={chip.label}
                            type="button"
                            onClick={() => setAiContext(chip.prompt)}
                            className={`rounded-full border px-2.5 py-1 text-xs font-medium transition-colors ${
                              active
                                ? "border-primary bg-primary-light text-primary"
                                : "border-line bg-surface text-content-secondary hover:border-primary/60 hover:bg-surface-hover"
                            }`}
                          >
                            {chip.label}
                          </button>
                        );
                      })}
                    </div>
                    <textarea
                      rows={3}
                      maxLength={AI_CONTEXT_MAX}
                      value={aiContext}
                      onChange={(e) => setAiContext(e.target.value)}
                      placeholder="e.g. Focus on chapter 3, I keep mixing up joins and subqueries. More scenario-based questions please."
                      className="w-full rounded-[10px] border border-line bg-surface p-3 text-sm text-content placeholder:text-content-placeholder focus:border-brand-600 focus:outline-none focus:ring-2 focus:ring-brand-600/20"
                    />
                    <span className="flex justify-between gap-2 text-xs text-content-subtle">
                      <span>
                        Pick a quick goal above or describe what you want the AI to focus on.
                      </span>
                      <span className="flex-shrink-0">
                        {aiContext.length}/{AI_CONTEXT_MAX}
                      </span>
                    </span>
                  </div>
                )}
                {mode === "RANDOM" && (
                  <>
                    <div className="min-w-0 space-y-1.5 sm:col-span-2">
                      <span className="block text-sm font-medium text-content-secondary">
                        Take as
                      </span>
                      <TakeModePicker value={takeAs} onChange={setTakeAs} />
                    </div>
                    {takeAs === "EXAM" && (
                      <div className="min-w-0 sm:col-span-2">
                        <Input
                          label="Duration (minutes)"
                          type="number"
                          inputMode="numeric"
                          min={limits.minutes.min}
                          max={limits.minutes.max}
                          value={minutes}
                          onChange={(e) => setMinutes(e.target.value)}
                          error={touched ? errors.minutes : undefined}
                        />
                      </div>
                    )}
                    <div className="min-w-0 sm:col-span-2">
                      <Select
                        label="Difficulty"
                        options={DIFFICULTY_OPTIONS}
                        value={difficulty}
                        onChange={(v) => setDifficulty(v as "" | PracticeDifficulty)}
                      />
                    </div>
                    {!focus && (
                      <div className="min-w-0 space-y-1.5 sm:col-span-2">
                        <MultiSelect
                          label="Modules (optional)"
                          placeholder={
                            loadingModules
                              ? "Loading modules…"
                              : modules.length === 0
                                ? "No module in this course"
                                : "All modules"
                          }
                          options={modules}
                          value={moduleIds}
                          onChange={setModuleIds}
                          disabled={loadingModules || modules.length === 0}
                          searchable
                          searchPlaceholder="Search modules…"
                        />
                        {modulesError ? (
                          <p className="text-xs text-danger">{modulesError}</p>
                        ) : (
                          <p className="text-xs text-content-subtle">
                            Leave empty to draw from every module of the course, or pick modules to
                            set how many questions each one gives.
                          </p>
                        )}
                        {perModule && (
                          <>
                            <p className="mt-3 text-xs font-medium text-content-secondary">
                              Questions from each module
                            </p>
                            <ul className="mt-1.5 divide-y divide-line rounded-[10px] border border-line">
                              {moduleIds.map((id) => {
                                const err = touched ? moduleCountErrors[id] : undefined;
                                const moduleName =
                                  modules.find((m) => m.value === id)?.label ?? `module ${id}`;
                                return (
                                  <li key={id} className="flex items-center gap-3 px-3 py-2">
                                    <span
                                      className="min-w-0 flex-1 truncate text-sm text-content"
                                      title={moduleName}
                                    >
                                      {moduleName}
                                    </span>
                                    {err && <span className="text-xs text-danger">{err}</span>}
                                    <input
                                      type="number"
                                      inputMode="numeric"
                                      min={1}
                                      max={limits.questions.max}
                                      aria-label={`Questions from ${moduleName}`}
                                      value={moduleCounts[id] ?? ""}
                                      onChange={(e) =>
                                        setModuleCounts((prev) => ({
                                          ...prev,
                                          [id]: e.target.value,
                                        }))
                                      }
                                      placeholder="1"
                                      className={`w-20 rounded-[8px] border bg-surface px-2 py-1 text-right text-sm text-content focus:outline-none focus:ring-2 focus:ring-brand-600/20 ${
                                        err ? "border-danger" : "border-line focus:border-brand-600"
                                      }`}
                                    />
                                  </li>
                                );
                              })}
                            </ul>
                          </>
                        )}
                      </div>
                    )}
                  </>
                )}
              </div>
            )}
          </>
        )}

        {phase !== "form" && started?.analysis && <AnalysisSummary analysis={started.analysis} />}

        {phase === "processing" && (
          <div
            className="flex items-center gap-3 rounded-[10px] bg-primary-light px-4 py-3 text-sm text-brand-ink"
            role="status"
          >
            <span className="w-4 h-4 border-2 border-current border-t-transparent rounded-full spinner" />
            The AI is picking your questions…
          </div>
        )}

        {phase === "completed" && result && (
          <div className="space-y-3.5 rounded-[12px] border border-success-line bg-success-light px-4 py-3.5">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <p className="flex items-center gap-2 text-sm font-semibold text-success-strong">
                <Icon.CheckCircle className="w-4 h-4" /> Your practice exam is ready
              </p>
              {(result.earlyAnalysis || started?.earlyAnalysis) && (
                <Badge size="sm" variant="warning">
                  Early analysis
                </Badge>
              )}
            </div>
            <div className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-content-soft">
              {result.questionCount != null && <span>{result.questionCount} questions</span>}
              {result.estimatedDifficulty && <span>Difficulty: {result.estimatedDifficulty}</span>}
            </div>
            {result.selectionReason && (
              <div className="rounded-[10px] border border-line bg-surface px-3 py-2.5 space-y-1">
                <p className="flex items-center gap-1.5 text-xs font-semibold text-primary">
                  <AiSparkle /> AI Strategy Blueprint
                </p>
                <p className="text-xs text-content-secondary leading-relaxed">
                  {result.selectionReason}
                </p>
              </div>
            )}
            {result.strategyBreakdown && (
              <div className="space-y-1.5">
                <div className="flex h-2.5 w-full overflow-hidden rounded-full bg-surface-muted">
                  {result.strategyBreakdown.weakPercent > 0 && (
                    <div
                      className="bg-danger"
                      style={{ width: `${result.strategyBreakdown.weakPercent}%` }}
                      title={`Weak: ${result.strategyBreakdown.weakPercent}%`}
                    />
                  )}
                  {result.strategyBreakdown.developingPercent > 0 && (
                    <div
                      className="bg-warning"
                      style={{ width: `${result.strategyBreakdown.developingPercent}%` }}
                      title={`Developing: ${result.strategyBreakdown.developingPercent}%`}
                    />
                  )}
                  {result.strategyBreakdown.strongPercent > 0 && (
                    <div
                      className="bg-success"
                      style={{ width: `${result.strategyBreakdown.strongPercent}%` }}
                      title={`Strong: ${result.strategyBreakdown.strongPercent}%`}
                    />
                  )}
                </div>
                <div className="flex flex-wrap gap-x-4 gap-y-1 text-2xs text-content-soft">
                  <span className="inline-flex items-center gap-1">
                    <span className="h-2 w-2 rounded-full bg-danger" />{" "}
                    {result.strategyBreakdown.weakPercent}% Weak
                  </span>
                  <span className="inline-flex items-center gap-1">
                    <span className="h-2 w-2 rounded-full bg-warning" />{" "}
                    {result.strategyBreakdown.developingPercent}% Developing
                  </span>
                  <span className="inline-flex items-center gap-1">
                    <span className="h-2 w-2 rounded-full bg-success" />{" "}
                    {result.strategyBreakdown.strongPercent}% Strong
                  </span>
                </div>
              </div>
            )}
            {result.focusAreas && result.focusAreas.length > 0 && (
              <div className="flex flex-wrap gap-1.5">
                {result.focusAreas.map((a) => (
                  <Badge key={a} size="sm" variant="info">
                    {a}
                  </Badge>
                ))}
              </div>
            )}
          </div>
        )}

        {phase === "failed" && !error && (
          <Alert
            type="error"
            message="The AI could not build the practice exam. Your tokens were refunded — please try again."
          />
        )}
      </div>
    </Modal>
  );
}

function AnalysisSummary({
  analysis,
}: {
  analysis: NonNullable<SmartPracticeStarted["analysis"]>;
}) {
  return (
    <div className="space-y-3">
      <p className="text-sm text-content-soft">
        Based on <span className="font-semibold text-content">{analysis.totalAttempts}</span>{" "}
        finished exams:
      </p>
      <div className="grid gap-4 sm:grid-cols-2">
        <CategoryList
          title="Focus on"
          items={analysis.weakCategories}
          empty="No weak modules found."
        />
        <CategoryList
          title="Already strong"
          items={analysis.strongCategories}
          empty="No strong modules yet."
        />
      </div>
    </div>
  );
}

function CategoryList({
  title,
  items,
  empty,
}: {
  title: string;
  items: CategoryAccuracy[];
  empty: string;
}) {
  return (
    <div className="min-w-0 space-y-1.5">
      <h3 className="text-xs font-semibold uppercase tracking-wide text-content-subtle">{title}</h3>
      {items.length === 0 ? (
        <p className="text-xs text-content-subtle">{empty}</p>
      ) : (
        <ul className="space-y-1">
          {items.map((c) => (
            <li key={c.categoryId} className="flex items-center justify-between gap-2 text-sm">
              <span className="truncate text-content">{c.name}</span>
              <span className={`flex-shrink-0 font-semibold ${accuracyTone(c.accuracy).text}`}>
                {c.accuracy}%
              </span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

function AllocationPicker({
  value,
  onChange,
}: {
  value: Allocation;
  onChange: (value: Allocation) => void;
}) {
  return (
    <div role="radiogroup" aria-label="Questions from" className="grid gap-2 sm:grid-cols-2">
      {ALLOCATIONS.map((a) => {
        const selected = value === a.value;
        return (
          <button
            key={a.value}
            type="button"
            role="radio"
            aria-checked={selected}
            onClick={() => onChange(a.value)}
            className={`flex items-start gap-3 rounded-[12px] border px-3 py-3 text-left transition-colors focus-visible:outline-2 focus-visible:outline-primary ${
              selected ? "border-primary bg-primary-light" : "border-line hover:bg-surface-hover"
            }`}
          >
            <span
              className={`mt-0.5 flex-shrink-0 ${selected ? "text-primary" : "text-content-subtle"}`}
            >
              {a.icon}
            </span>
            <span className="min-w-0">
              <span className="block text-sm font-semibold text-content">{a.title}</span>
              <span className="mt-0.5 block text-xs text-content-soft">{a.description}</span>
            </span>
          </button>
        );
      })}
    </div>
  );
}
