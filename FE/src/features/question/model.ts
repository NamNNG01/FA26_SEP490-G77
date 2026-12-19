import { QUESTION_METADATA_KEYS } from "@/services/question.service";
import type {
  AnswerOption,
  FillBlankAnswerKey,
  ImportBlock,
  ImportedQuestionData,
  MatchingAnswerKey,
  OrderingAnswerKey,
  QuestionCreateRequest,
  QuestionAiDraft,
  QuestionDetail,
  QuestionDifficulty,
  QuestionType,
  QuestionUpdateRequest,
} from "@/services/question.service";
import { hasDiagramContent, plantUmlToDrawioXml } from "./diagram";
import { defaultCodeTemplate, splitTemplate } from "@/utils/codeTemplate";

/**
 * Editor-side model for one question. It keeps every type's fields side by
 * side so switching the Type dropdown back and forth doesn't lose input; only
 * the fields of the selected type are validated and sent to the backend.
 */

/**
 * Types the editor offers — all the ones QuestionValidator accepts. DIAGRAM and
 * DIAGRAM_ESSAY send their draw.io XML in questionMetadata.drawioXml; ORDERING sends keyed
 * options plus answerKey.correctOrder; CODE sends `codeConfig` (languages, template, limits) and `testCases`.
 */
export type EditableQuestionType = QuestionType;

export const QUESTION_TYPE_OPTIONS: { label: string; value: EditableQuestionType }[] = [
  { label: "Single Choice", value: "SINGLE_CHOICE" },
  { label: "Multiple Choice", value: "MULTIPLE_CHOICE" },
  { label: "True / False", value: "TRUE_FALSE" },
  { label: "Matching", value: "MATCHING" },
  { label: "Fill in the Blank", value: "FILL_BLANK" },
  { label: "Ordering", value: "ORDERING" },
  { label: "Essay", value: "ESSAY" },
  { label: "Code", value: "CODE" },
  { label: "Diagram", value: "DIAGRAM" },
  { label: "Diagram + Essay", value: "DIAGRAM_ESSAY" },
];

/**
 * Types the AI can draft (AI-01). ORDERING drafts arrive as keyed options plus
 * answerKey.correctOrder (see fromDetail) — the backend needs an ordering prompt
 * for them (docs/notes).
 */
export const AI_QUESTION_TYPE_OPTIONS = QUESTION_TYPE_OPTIONS as {
  label: string;
  value: QuestionType;
}[];

/**
 * A question group holds exactly one kind (QuestionTypeUtil): every choice /
 * blank / matching / ordering type is a QUIZ, the others are their own kind.
 */
export type GroupKind = "QUIZ" | "ESSAY" | "CODE" | "DIAGRAM" | "DIAGRAM_ESSAY";

const QUIZ_TYPES: QuestionType[] = [
  "SINGLE_CHOICE",
  "MULTIPLE_CHOICE",
  "TRUE_FALSE",
  "MATCHING",
  "FILL_BLANK",
  "ORDERING",
];

export const GROUP_KIND_LABELS: Record<GroupKind, string> = {
  QUIZ: "Quiz",
  ESSAY: "Essay",
  CODE: "Code",
  DIAGRAM: "Diagram",
  DIAGRAM_ESSAY: "Diagram + Essay",
};

/** Kinds a new group can be created with. */
export const GROUP_KIND_OPTIONS: { label: string; value: GroupKind; hint: string }[] = [
  {
    label: "Quiz",
    value: "QUIZ",
    hint: "Single choice, multiple choice, true/false, matching, fill in the blank, ordering",
  },
  { label: "Essay", value: "ESSAY", hint: "Written answers graded by a rubric" },
  { label: "Code", value: "CODE", hint: "Programs graded by running test cases" },
  { label: "Diagram", value: "DIAGRAM", hint: "Diagram answers graded by a rubric" },
  {
    label: "Diagram + Essay",
    value: "DIAGRAM_ESSAY",
    hint: "A diagram with a written explanation, graded by a rubric",
  },
];

export function kindOf(type: string | null | undefined): GroupKind | null {
  if (!type) return null;
  if (QUIZ_TYPES.includes(type as QuestionType)) return "QUIZ";
  return type === "ESSAY" || type === "CODE" || type === "DIAGRAM" || type === "DIAGRAM_ESSAY"
    ? type
    : null;
}

export const asGroupKind = (v: string | null | undefined): GroupKind | null =>
  v === "QUIZ" || v === "ESSAY" || v === "CODE" || v === "DIAGRAM" || v === "DIAGRAM_ESSAY"
    ? v
    : null;

/** The editor's types a group of `kind` accepts (all of them when the kind is not set). */
export const typesOfKind = (kind: GroupKind | null): EditableQuestionType[] =>
  QUESTION_TYPE_OPTIONS.map((o) => o.value).filter((t) => !kind || kindOf(t) === kind);

/** QuestionValidator's drawioXml limit (500 KB, counted in UTF-8 bytes). */
export const MAX_DRAWIO_XML_BYTES = 512000;

/** Types graded by a rubric whose total is sent as defaultPoints (E-11: DIAGRAM like ESSAY). */
export const RUBRIC_TYPES: EditableQuestionType[] = ["ESSAY", "DIAGRAM", "DIAGRAM_ESSAY"];

/** Types whose model answer is a draw.io diagram (questionMetadata.drawioXml, required by QuestionValidator). */
export const hasModelDiagram = (type: string) => type === "DIAGRAM" || type === "DIAGRAM_ESSAY";

/** Types that support optional essay word limits in questionMetadata (minWords / maxWords). */
export const hasWordLimits = (type: string) => type === "ESSAY" || type === "DIAGRAM_ESSAY";

/** QuestionValidator limits. */
export const MAX_CONTENT_LENGTH = 10000;
export const MAX_SKILL_TAG_LENGTH = 100;
export const MIN_OPTIONS = 2;
export const MAX_OPTIONS = 10;

/** CODE limits (Piston sandbox; the BE caps a run at 30 s). */
export const CODE_LANGUAGE_OPTIONS = [
  { value: "JAVA", label: "Java" },
  { value: "PYTHON", label: "Python" },
  { value: "C", label: "C" },
  { value: "CPP", label: "C++" },
];
export const CODE_TIME_LIMIT_MS = { min: 100, max: 30000, default: 5000 };
export const CODE_MEMORY_LIMIT_KB = { min: 16384, max: 524288, default: 262144 };
export const MAX_TEST_CASES = 50;
/** Same 100 KB as a student's source code (CD-04 / CD-05), counted in UTF-8 bytes. */
export const MAX_CODE_TEXT_BYTES = 100 * 1024;

export const DIFFICULTY_OPTIONS: { label: string; value: QuestionDifficulty }[] = [
  { label: "Easy", value: "EASY" },
  { label: "Medium", value: "MEDIUM" },
  { label: "Hard", value: "HARD" },
];

export interface OptionDraft {
  key: string;
  optionId?: number | null;
  text: string;
  isCorrect: boolean;
}

export interface PairDraft {
  key: string;
  left: string;
  right: string;
}

export interface BlankDraft {
  /** Alternatives separated by ";" — e.g. "colour; color". */
  accepted: string;
  caseSensitive: boolean;
}

export interface OrderItemDraft {
  /** Also sent as the option `key` that correctOrder refers to. */
  key: string;
  optionId?: number | null;
  text: string;
}

/** One ESSAY rubric criterion. Weight is a positive numeric allocation. */
export interface RubricCriterionDraft {
  key: string;
  name: string;
  weight: string;
  /** What earns the points — guidance for graders (and AI grading). */
  descriptors: string;
}

/** One CODE test case; the first public one is the sample students see. */
export interface TestCaseDraft {
  key: string;
  testCaseId?: number | null;
  input: string;
  expectedOutput: string;
  hidden: boolean;
}

/** CODE settings — numbers kept as text while typing. */
export interface CodeDraft {
  languages: string[];
  template: string;
  timeLimitMs: string;
  memoryLimitKb: string;
  testCases: TestCaseDraft[];
}

export interface QuestionDraft {
  key: string;
  questionId?: number;
  lockVersion?: number | null;
  /** Rationale shown to students during review (ai_explanation). */
  explanation: string;
  /** Kept in questionMetadata.skillTag. */
  skillTag: string;
  groupId: number | null;
  /** Original questionMetadata, so saving keeps keys the editor doesn't know about. */
  metadata: Record<string, unknown>;
  type: EditableQuestionType;
  difficulty: QuestionDifficulty | "";
  content: string;
  /** SINGLE_CHOICE / MULTIPLE_CHOICE / TRUE_FALSE */
  options: OptionDraft[];
  /** MATCHING */
  pairs: PairDraft[];
  /** FILL_BLANK — keyed by the n in {{n}} */
  blanks: Record<number, BlankDraft>;
  /** ORDERING — items in their correct order. */
  ordering: OrderItemDraft[];
  /** DIAGRAM — model answer as draw.io XML, plus an SVG snapshot for previews. */
  diagramXml: string;
  diagramSvg: string;
  /** ESSAY / DIAGRAM grading rubric; empty = no rubric. */
  rubric: RubricCriterionDraft[];
  rubricNotes: string;
  /** ESSAY / DIAGRAM_ESSAY optional word limits (questionMetadata.minWords / maxWords). */
  minWords: string;
  maxWords: string;
  /** CODE — graded only by its test cases: all pass = full points. */
  code: CodeDraft;
  /** Drafted by AI-03 and accepted into the form. */
  fromAi?: boolean;
  /**
   * FE only: the manager asked the AI to write this explanation. It is queued (AI-04) right
   * after the question is saved, so nobody waits on the AI while editing.
   */
  explanationRequested?: boolean;
  /** A Q-09 import block the backend couldn't read — shown on the question until dismissed. */
  importIssue?: ImportIssue;
}

export interface ImportIssue {
  /** Block number in the file (1-based). */
  block: number;
  /** Line the block starts at (0 = unknown). */
  line: number;
  errors: { line: number; message: string }[];
}

let seq = 0;
export const newKey = (prefix = "k") =>
  `${prefix}-${Date.now().toString(36)}-${(seq++).toString(36)}`;

export const optionLabel = (i: number) => String.fromCharCode(65 + i);

const emptyOptions = (): OptionDraft[] =>
  [0, 1, 2, 3].map((i) => ({ key: newKey("opt"), text: "", isCorrect: i === 0 }));

const trueFalseOptions = (): OptionDraft[] => [
  { key: newKey("opt"), text: "True", isCorrect: true },
  { key: newKey("opt"), text: "False", isCorrect: false },
];

const emptyPairs = (): PairDraft[] =>
  [0, 1].map(() => ({ key: newKey("pair"), left: "", right: "" }));

const emptyOrdering = (): OrderItemDraft[] =>
  [0, 1, 2].map(() => ({ key: newKey("ord"), text: "" }));

export const emptyCriterion = (): RubricCriterionDraft => ({
  key: newKey("crit"),
  name: "",
  weight: "",
  descriptors: "",
});

export const emptyTestCase = (hidden = false): TestCaseDraft => ({
  key: newKey("tc"),
  input: "",
  expectedOutput: "",
  hidden,
});

/** A new CODE question: the first language with its sample template, the default limits, a public (sample) and a hidden test case. */
const emptyCode = (): CodeDraft => ({
  languages: [CODE_LANGUAGE_OPTIONS[0].value],
  template: defaultCodeTemplate(CODE_LANGUAGE_OPTIONS[0].value),
  timeLimitMs: String(CODE_TIME_LIMIT_MS.default),
  memoryLimitKb: String(CODE_MEMORY_LIMIT_KB.default),
  testCases: [emptyTestCase(), emptyTestCase(true)],
});

/**
 * CODE settings read back from storage (a saved create draft): fields that are
 * there and well-formed are kept, anything missing or malformed gets its default.
 */
export function normalizeCode(raw: unknown): CodeDraft {
  const base = emptyCode();
  const c = raw && typeof raw === "object" ? (raw as Partial<CodeDraft>) : {};
  const testCases = Array.isArray(c.testCases)
    ? c.testCases
        .filter((t): t is TestCaseDraft => Boolean(t) && typeof t === "object")
        .map((t) => ({
          ...t,
          key: typeof t.key === "string" ? t.key : newKey("tc"),
          input: typeof t.input === "string" ? t.input : "",
          expectedOutput: typeof t.expectedOutput === "string" ? t.expectedOutput : "",
          hidden: Boolean(t.hidden),
        }))
    : base.testCases;
  return {
    languages: Array.isArray(c.languages)
      ? c.languages.filter((l) => typeof l === "string")
      : base.languages,
    template: typeof c.template === "string" ? c.template : base.template,
    timeLimitMs: typeof c.timeLimitMs === "string" ? c.timeLimitMs : base.timeLimitMs,
    memoryLimitKb: typeof c.memoryLimitKb === "string" ? c.memoryLimitKb : base.memoryLimitKb,
    testCases,
  };
}

export function emptyDraft(): QuestionDraft {
  return {
    key: newKey("q"),
    explanation: "",
    skillTag: "",
    groupId: null,
    metadata: {},
    type: "SINGLE_CHOICE",
    difficulty: "MEDIUM",
    content: "",
    options: emptyOptions(),
    pairs: emptyPairs(),
    blanks: {},
    ordering: emptyOrdering(),
    diagramXml: "",
    diagramSvg: "",
    rubric: [],
    rubricNotes: "",
    minWords: "",
    maxWords: "",
    code: emptyCode(),
  };
}

/**
 * A new, unsaved copy of a question (Duplicate): fresh keys everywhere, and no
 * saved ids, so it is created as a question of its own.
 */
export function copyDraft(q: QuestionDraft): QuestionDraft {
  return {
    ...q,
    key: newKey("q"),
    questionId: undefined,
    lockVersion: undefined,
    fromAi: undefined,
    importIssue: undefined,
    metadata: { ...q.metadata },
    options: q.options.map((o) => ({ ...o, key: newKey("opt"), optionId: undefined })),
    pairs: q.pairs.map((p) => ({ ...p, key: newKey("pair") })),
    blanks: Object.fromEntries(Object.entries(q.blanks).map(([n, b]) => [n, { ...b }])),
    ordering: q.ordering.map((o) => ({ ...o, key: newKey("ord"), optionId: undefined })),
    rubric: q.rubric.map((c) => ({ ...c, key: newKey("crit") })),
    code: {
      ...q.code,
      languages: [...q.code.languages],
      testCases: q.code.testCases.map((t) => ({ ...t, key: newKey("tc"), testCaseId: undefined })),
    },
  };
}

const isTrueFalseSet = (options: OptionDraft[]) =>
  options.length === 2 && options[0].text === "True" && options[1].text === "False";

/** Switch type, reshaping options where the two types disagree about them. */
export function changeType(q: QuestionDraft, type: EditableQuestionType): QuestionDraft {
  let options = q.options;
  if (type === "TRUE_FALSE" && !isTrueFalseSet(options)) {
    options = trueFalseOptions();
  } else if (q.type === "TRUE_FALSE" && (type === "SINGLE_CHOICE" || type === "MULTIPLE_CHOICE")) {
    options = emptyOptions();
  } else if (type === "SINGLE_CHOICE" && options.filter((o) => o.isCorrect).length !== 1) {
    // Single choice allows exactly one key: keep the first one marked (or A).
    const first = Math.max(
      0,
      options.findIndex((o) => o.isCorrect),
    );
    options = options.map((o, i) => ({ ...o, isCorrect: i === first }));
  }
  // A new essay / diagram starts with one criterion to fill in; removing it saves the question without a rubric.
  const startsRubric =
    RUBRIC_TYPES.includes(type) &&
    !RUBRIC_TYPES.includes(q.type) &&
    q.rubric.length === 0 &&
    !q.rubricNotes;
  const rubric = startsRubric ? [emptyCriterion()] : q.rubric;
  return { ...q, type, options, rubric };
}

/** Distinct {{n}} markers in the order they appear. */
export function blankIndexes(content: string): number[] {
  const seen: number[] = [];
  for (const m of content.matchAll(/\{\{(\d+)\}\}/g)) {
    const n = Number(m[1]);
    if (!seen.includes(n)) seen.push(n);
  }
  return seen;
}

export const nextBlankIndex = (content: string) => Math.max(0, ...blankIndexes(content)) + 1;

const splitAccepted = (s: string) =>
  s
    .split(";")
    .map((a) => a.trim())
    .filter(Boolean);

// ---- Validation -----------------------------------------------------------

export interface QuestionErrors {
  /** Shown under the type / skill tag row. */
  type?: string;
  difficulty?: string;
  content?: string;
  answers?: string;
}

/** Same text once whitespace and case are ignored (QuestionValidator's duplicate check). */
const normalize = (s: string) => s.trim().toLowerCase().replace(/\s+/g, " ");
const hasDuplicates = (texts: string[]) => new Set(texts.map(normalize)).size !== texts.length;

export function validateDraft(q: QuestionDraft): QuestionErrors {
  const errors: QuestionErrors = {};
  if (!q.difficulty) errors.difficulty = "Difficulty is required (EASY, MEDIUM, or HARD).";
  if (q.content.trim() === "") errors.content = "Question text is required.";
  else if (q.content.trim().length > MAX_CONTENT_LENGTH)
    errors.content = `Question text can be at most ${MAX_CONTENT_LENGTH.toLocaleString()} characters.`;
  if (q.skillTag.trim().length > MAX_SKILL_TAG_LENGTH)
    errors.type = `Skill tag can be at most ${MAX_SKILL_TAG_LENGTH} characters.`;

  switch (q.type) {
    case "SINGLE_CHOICE":
    case "MULTIPLE_CHOICE": {
      const correct = q.options.filter((o) => o.isCorrect).length;
      if (q.options.length < MIN_OPTIONS)
        errors.answers = `Add at least ${MIN_OPTIONS} answer options.`;
      else if (q.options.length > MAX_OPTIONS)
        errors.answers = `A question can have at most ${MAX_OPTIONS} options.`;
      else if (q.options.some((o) => o.text.trim() === ""))
        errors.answers = "Fill in every option or remove the empty ones.";
      else if (hasDuplicates(q.options.map((o) => o.text)))
        errors.answers = "Options must be different from each other.";
      else if (q.type === "SINGLE_CHOICE" && correct !== 1)
        errors.answers = "Mark exactly one correct answer.";
      else if (q.type === "MULTIPLE_CHOICE" && correct < 2)
        errors.answers = "Mark at least two correct answers — use Single Choice for one.";
      else if (q.type === "MULTIPLE_CHOICE" && correct === q.options.length)
        errors.answers = "Leave at least one option incorrect.";
      break;
    }
    case "TRUE_FALSE":
      if (q.options.length !== 2 || q.options.filter((o) => o.isCorrect).length !== 1)
        errors.answers = "Choose whether the statement is true or false.";
      break;
    case "MATCHING": {
      const filled = q.pairs.filter((p) => p.left.trim() || p.right.trim());
      if (filled.length < 2) errors.answers = "Add at least two matching pairs.";
      else if (filled.some((p) => !p.left.trim() || !p.right.trim()))
        errors.answers = "Every pair needs both a left and a right item.";
      else if (hasDuplicates(filled.map((p) => p.left)))
        errors.answers = "Left items must be unique.";
      else if (hasDuplicates(filled.map((p) => p.right)))
        errors.answers = "Right items must be unique.";
      break;
    }
    case "FILL_BLANK": {
      const indexes = blankIndexes(q.content);
      if (indexes.length === 0)
        errors.answers = 'Add at least one blank, e.g. "The capital of France is {{1}}."';
      else {
        const missing = indexes.filter(
          (n) => splitAccepted(q.blanks[n]?.accepted ?? "").length === 0,
        );
        if (missing.length)
          errors.answers = `Enter an accepted answer for blank ${missing.map((n) => `{{${n}}}`).join(", ")}.`;
      }
      break;
    }
    case "ORDERING": {
      const filled = q.ordering.filter((o) => o.text.trim());
      if (filled.length < MIN_OPTIONS)
        errors.answers = `Add at least ${MIN_OPTIONS} items to order.`;
      else if (q.ordering.length > MAX_OPTIONS)
        errors.answers = `A question can have at most ${MAX_OPTIONS} items.`;
      else if (filled.length !== q.ordering.length)
        errors.answers = "Fill in every item or remove the empty ones.";
      else if (hasDuplicates(filled.map((o) => o.text)))
        errors.answers = "Items must be different from each other.";
      break;
    }
    case "DIAGRAM":
    case "DIAGRAM_ESSAY": {
      const xml = q.diagramXml.trim();
      const { error } = rubricTotal(q.rubric);
      if (!hasDiagramContent(xml)) errors.answers = "Draw the model answer diagram.";
      else if (!/^<(mxfile|mxGraphModel)\b/i.test(xml))
        errors.answers = "The diagram isn’t valid draw.io XML — open it in draw.io and save again.";
      else if (new TextEncoder().encode(xml).length > MAX_DRAWIO_XML_BYTES)
        errors.answers =
          "The diagram is too large (max 500 KB) — simplify it or remove embedded images.";
      // Like an essay, the written part can't be graded without criteria.
      else if (q.type === "DIAGRAM_ESSAY" && q.rubric.length === 0)
        errors.answers = ESSAY_RUBRIC_REQUIRED;
      else if (q.type === "DIAGRAM_ESSAY" && wordLimitError(q.minWords, q.maxWords))
        errors.answers = wordLimitError(q.minWords, q.maxWords);
      else if (error) errors.answers = error;
      break;
    }
    case "ESSAY": {
      const { error } = rubricTotal(q.rubric);
      const wlError = wordLimitError(q.minWords, q.maxWords);
      if (q.rubric.length === 0) errors.answers = ESSAY_RUBRIC_REQUIRED;
      else if (wlError) errors.answers = wlError;
      else if (error) errors.answers = error;
      break;
    }
    case "CODE": {
      const error = codeError(q.code);
      if (error) errors.answers = error;
      break;
    }
  }
  return errors;
}

const bytes = (s: string) => new TextEncoder().encode(s).length;

/** First problem of a CODE question's settings, or undefined. */
export function codeError(c: CodeDraft | undefined): string | undefined {
  // Safeguard only — every draft source fills `code`; restored drafts go through normalizeCode.
  if (!c) return "The code settings are missing — choose a language and add test cases.";
  if (c.languages.length !== 1) return "Choose one language.";
  if (bytes(c.template) > MAX_CODE_TEXT_BYTES) return "The starter code can be at most 100 KB.";
  if (/STUDENT CODE (START|END)/.test(c.template) && !splitTemplate(c.template))
    return "The starter code needs a STUDENT CODE START line followed by a STUDENT CODE END line.";
  const time = Number(c.timeLimitMs);
  if (!Number.isInteger(time) || time < CODE_TIME_LIMIT_MS.min || time > CODE_TIME_LIMIT_MS.max)
    return `Time limit must be a whole number from ${CODE_TIME_LIMIT_MS.min} to ${CODE_TIME_LIMIT_MS.max} ms.`;
  const memory = Number(c.memoryLimitKb);
  if (
    !Number.isInteger(memory) ||
    memory < CODE_MEMORY_LIMIT_KB.min ||
    memory > CODE_MEMORY_LIMIT_KB.max
  )
    return `Memory limit must be a whole number from ${CODE_MEMORY_LIMIT_KB.min / 1024} to ${CODE_MEMORY_LIMIT_KB.max / 1024} MB.`;
  if (c.testCases.length === 0) return "Add at least one test case.";
  if (c.testCases.length > MAX_TEST_CASES)
    return `A question can have at most ${MAX_TEST_CASES} test cases.`;
  const missing = c.testCases.findIndex((t) => t.expectedOutput.trim() === "");
  if (missing >= 0) return `Test case ${missing + 1} needs an expected output.`;
  if (
    c.testCases.some(
      (t) => bytes(t.input) > MAX_CODE_TEXT_BYTES || bytes(t.expectedOutput) > MAX_CODE_TEXT_BYTES,
    )
  )
    return "A test case input or output can be at most 100 KB.";
  if (c.testCases.every((t) => t.hidden))
    return "Keep at least one test case public — students see the first one as the sample.";
  if (!c.testCases.some((t) => t.hidden))
    return "Add at least one hidden test case — submissions are judged on it too.";
  return undefined;
}

/** Optional positive integer word limits for ESSAY / DIAGRAM_ESSAY. */
export function wordLimitError(minWords: string, maxWords: string): string | undefined {
  const minTrim = minWords.trim();
  const maxTrim = maxWords.trim();
  let minVal: number | null = null;
  let maxVal: number | null = null;
  if (minTrim !== "") {
    minVal = Number(minTrim);
    if (!Number.isInteger(minVal) || minVal < 1)
      return "Minimum words must be a positive whole number.";
  }
  if (maxTrim !== "") {
    maxVal = Number(maxTrim);
    if (!Number.isInteger(maxVal) || maxVal < 1)
      return "Maximum words must be a positive whole number.";
  }
  if (minVal != null && maxVal != null && minVal > maxVal)
    return "Minimum words must be less than or equal to maximum words.";
  return undefined;
}

/** An essay can't be created without at least one rubric criterion. */
export const ESSAY_RUBRIC_REQUIRED = "Grading rubric: an essay needs at least one criterion.";

/**
 * Checks the ESSAY rubric the way QuestionValidator does. Criterion weights
 * are independent values and do not need to total 100.
 * No criteria means no rubric, which is allowed.
 */
export function rubricTotal(rubric: RubricCriterionDraft[]): {
  total: number | null;
  error?: string;
} {
  if (rubric.length === 0) return { total: null };
  const bad = (error: string) => ({ total: null, error: `Grading rubric: ${error}` });
  let total = 0;
  for (const [i, c] of rubric.entries()) {
    if (!c.name.trim()) return bad(`criterion ${i + 1} needs a name.`);
    const weight = Number(c.weight);
    if (c.weight.trim() === "" || !Number.isFinite(weight) || weight <= 0)
      return bad(`"${c.name.trim()}" needs a weight above 0.`);
    total += weight;
  }
  return { total };
}

export const isDraftValid = (q: QuestionDraft) => Object.keys(validateDraft(q)).length === 0;

// ---- Mapping to / from the backend ---------------------------------------

function toOptions(q: QuestionDraft): AnswerOption[] {
  // Items in their correct order; no isCorrect — the validator rejects one on ORDERING options.
  if (q.type === "ORDERING") {
    return q.ordering.map((o, i) => ({
      optionId: o.optionId ?? null,
      key: o.key,
      optionText: o.text.trim(),
      orderIndex: i,
    }));
  }
  if (q.type !== "SINGLE_CHOICE" && q.type !== "MULTIPLE_CHOICE" && q.type !== "TRUE_FALSE")
    return [];
  return q.options.map((o, i) => ({
    optionId: o.optionId ?? null,
    optionText: o.text.trim(),
    isCorrect: o.isCorrect,
    orderIndex: i,
  }));
}

function toAnswerKey(
  q: QuestionDraft,
): MatchingAnswerKey | FillBlankAnswerKey | OrderingAnswerKey | null {
  // In answerKey rather than top-level correctOrder: Q-05 only validates it there.
  if (q.type === "ORDERING") return { correctOrder: q.ordering.map((o) => o.key) };
  if (q.type === "MATCHING") {
    return {
      pairs: q.pairs
        .filter((p) => p.left.trim() && p.right.trim())
        .map((p) => ({ left: p.left.trim(), right: p.right.trim() })),
    };
  }
  if (q.type === "FILL_BLANK") {
    return {
      blanks: blankIndexes(q.content).map((index) => ({
        index,
        accepted: splitAccepted(q.blanks[index]?.accepted ?? ""),
        caseSensitive: q.blanks[index]?.caseSensitive ?? false,
      })),
    };
  }
  return null;
}

export function toCreateRequest(
  q: QuestionDraft,
  courseId: number,
  moduleId: number | null,
): QuestionCreateRequest {
  const metadata = toMetadata(q);
  return {
    courseId,
    moduleId,
    questionType: q.type,
    difficulty: q.difficulty || undefined,
    content: q.content.trim(),
    options: toOptions(q),
    answerKey: toAnswerKey(q),
    ...(q.explanation.trim() ? { explanation: q.explanation.trim() } : {}),
    ...(Object.keys(metadata).length ? { questionMetadata: metadata } : {}),
    ...toRubric(q),
    ...toCodeConfig(q),
  };
}

/**
 * CODE settings and test cases; nothing for other types. The test cases go beside codeConfig
 * (QuestionCreateRequest.testCases), in their list order; saving replaces the stored ones.
 */
function toCodeConfig(q: QuestionDraft): Pick<QuestionCreateRequest, "codeConfig" | "testCases"> {
  if (q.type !== "CODE") return {};
  const c = q.code;
  return {
    codeConfig: {
      allowedLanguages: c.languages,
      codeTemplate: c.template.trim() ? c.template : null,
      timeLimitMs: Number(c.timeLimitMs),
      memoryLimitKb: Number(c.memoryLimitKb),
    },
    testCases: c.testCases.map((t, i) => ({
      inputData: t.input,
      expectedOutput: t.expectedOutput,
      hidden: t.hidden,
      orderIndex: i,
    })),
  };
}

/** A stored codeConfig and test cases → editor fields (defaults for anything missing). */
function fromCodeConfig(
  raw: QuestionDetail["codeConfig"],
  rawTestCases: QuestionDetail["testCases"],
): CodeDraft {
  const base = emptyCode();
  if (!raw) return base;
  const known = CODE_LANGUAGE_OPTIONS.map((l) => l.value);
  const languages = Array.isArray(raw.allowedLanguages)
    ? raw.allowedLanguages.filter((l) => known.includes(l))
    : [];
  const testCases = [...(rawTestCases ?? [])]
    .sort((a, b) => (a.orderIndex ?? 0) - (b.orderIndex ?? 0))
    .map((t) => ({
      key: newKey("tc"),
      testCaseId: t.testCaseId ?? null,
      input: t.inputData ?? "",
      expectedOutput: t.expectedOutput ?? "",
      hidden: Boolean(t.hidden),
    }));
  return {
    // A question has one language; one stored with several keeps its first.
    languages: languages.length ? languages.slice(0, 1) : base.languages,
    template: raw.codeTemplate ?? "",
    timeLimitMs: raw.timeLimitMs != null ? String(raw.timeLimitMs) : base.timeLimitMs,
    memoryLimitKb: raw.memoryLimitKb != null ? String(raw.memoryLimitKb) : base.memoryLimitKb,
    testCases: testCases.length ? testCases : base.testCases,
  };
}

/**
 * ESSAY / DIAGRAM rubric plus the matching defaultPoints; nothing for other
 * types or without criteria. Same shape as the exam (E-08) rubric: criteria, totalPoints, notes.
 */
function toRubric(q: QuestionDraft): Pick<QuestionCreateRequest, "essayGradingRubric"> {
  if (!RUBRIC_TYPES.includes(q.type)) return {};
  const { total } = rubricTotal(q.rubric);
  if (total == null) return {};
  const criteria = q.rubric.map((c) => ({
    name: c.name.trim(),
    weight: Number(c.weight),
    ...(c.descriptors.trim() ? { descriptors: c.descriptors.trim() } : {}),
  }));
  const notes = q.rubricNotes.trim();
  return { essayGradingRubric: { criteria, ...(notes ? { notes } : {}) } };
}

/** A stored or AI-drafted rubric (object or JSON string) → editor rows. Plain text becomes the notes. */
function fromRubric(raw: unknown): Pick<QuestionDraft, "rubric" | "rubricNotes"> {
  const parsed = typeof raw === "string" ? (safeParse(raw) ?? raw) : raw;
  if (typeof parsed === "string") return { rubric: [], rubricNotes: parsed.trim() };
  const record = asRecord(parsed);
  const criteria = Array.isArray(record?.criteria) ? record.criteria : [];
  const rubric = criteria.flatMap((item) => {
    const c = asRecord(item);
    if (!c) return [];
    return [
      {
        key: newKey("crit"),
        name: text(c.name),
        weight:
          c.weight != null && c.weight !== ""
            ? String(c.weight)
            : c.maxScore != null && c.maxScore !== ""
              ? String(c.maxScore)
              : "",
        descriptors: text(c.descriptors) || text(c.description),
      },
    ];
  });
  return { rubric, rubricNotes: text(record?.notes) };
}

/**
 * Only the keys QuestionValidator allows — anything else (an old `title`, AI
 * extras like plantUmlSource) would fail the whole request. A DIAGRAM also
 * sends its draw.io XML; the validator rejects the SVG snapshot, so it stays local.
 */
function toMetadata(q: QuestionDraft): Record<string, unknown> {
  const allowed: readonly string[] = QUESTION_METADATA_KEYS;
  const kept = Object.fromEntries(
    Object.entries(q.metadata).filter(
      ([k, v]) => k !== "skillTag" && v != null && allowed.includes(k),
    ),
  );
  const wordLimits: Record<string, number> = {};
  if (hasWordLimits(q.type)) {
    const minTrim = q.minWords.trim();
    const maxTrim = q.maxWords.trim();
    if (minTrim !== "" && Number.isInteger(Number(minTrim)) && Number(minTrim) >= 1)
      wordLimits.minWords = Number(minTrim);
    if (maxTrim !== "" && Number.isInteger(Number(maxTrim)) && Number(maxTrim) >= 1)
      wordLimits.maxWords = Number(maxTrim);
  }
  return {
    ...kept,
    ...wordLimits,
    ...(q.skillTag.trim() ? { skillTag: q.skillTag.trim() } : {}),
    ...(hasModelDiagram(q.type) ? { drawioXml: q.diagramXml } : {}),
  };
}

export function toUpdateRequest(
  q: QuestionDraft,
  moduleId: number | null,
  extra: Pick<QuestionUpdateRequest, "status"> = {},
): QuestionUpdateRequest {
  return {
    ...extra,
    moduleId,
    groupId: q.groupId,
    explanation: q.explanation.trim(),
    questionMetadata: toMetadata(q),
    questionType: q.type,
    difficulty: q.difficulty || undefined,
    content: q.content.trim(),
    // Sending [] for non-choice types tells the backend to drop old options.
    options: toOptions(q),
    answerKey: toAnswerKey(q),
    ...toRubric(q),
    ...toCodeConfig(q),
    lockVersion: q.lockVersion ?? null,
  };
}

const safeParse = (s: string): unknown => {
  try {
    return JSON.parse(s);
  } catch {
    return null;
  }
};

const asRecord = (v: unknown): Record<string, unknown> | null =>
  v && typeof v === "object" && !Array.isArray(v) ? (v as Record<string, unknown>) : null;

const text = (v: unknown) => (typeof v === "string" ? v : "");

export function fromDetail(d: QuestionDetail): QuestionDraft {
  const base = emptyDraft();
  const type = (
    QUESTION_TYPE_OPTIONS.some((t) => t.value === d.questionType) ? d.questionType : "SINGLE_CHOICE"
  ) as EditableQuestionType;
  const options = [...(d.options ?? [])]
    .sort((a, b) => (a.orderIndex ?? 0) - (b.orderIndex ?? 0))
    .map((o) => ({
      key: newKey("opt"),
      optionId: o.optionId,
      text: o.optionText ?? "",
      isCorrect: Boolean(o.isCorrect),
    }));

  const key = asRecord(d.answerKey);
  const metadata =
    asRecord(
      typeof d.questionMetadata === "string" ? safeParse(d.questionMetadata) : d.questionMetadata,
    ) ?? {};
  const rawPairs = Array.isArray(key?.pairs)
    ? (key.pairs as { left?: unknown; right?: unknown }[])
    : [];
  const rawBlanks = Array.isArray(key?.blanks)
    ? (key.blanks as { index?: unknown; accepted?: unknown; caseSensitive?: unknown }[])
    : [];

  // ORDERING: correctOrder lists optionIds once saved (option keys in an AI draft); else trust orderIndex.
  const rawOrder = Array.isArray(key?.correctOrder) ? key.correctOrder.map(String) : [];
  const rank = (o: AnswerOption, i: number) => {
    const at = rawOrder.indexOf(String(o.optionId ?? o.key ?? ""));
    return at >= 0 ? at : rawOrder.length + (o.orderIndex ?? i);
  };
  const ordering =
    type === "ORDERING"
      ? (d.options ?? [])
          .map((o, i) => ({ o, r: rank(o, i) }))
          .sort((a, b) => a.r - b.r)
          .map(({ o }) => ({
            key: newKey("ord"),
            optionId: o.optionId ?? null,
            text: o.optionText ?? "",
          }))
      : [];

  const blanks: Record<number, BlankDraft> = {};
  rawBlanks.forEach((b) => {
    const index = Number(b.index);
    if (!Number.isFinite(index)) return;
    blanks[index] = {
      accepted: Array.isArray(b.accepted) ? b.accepted.map(String).join("; ") : "",
      caseSensitive: Boolean(b.caseSensitive),
    };
  });

  return {
    ...base,
    questionId: d.questionId,
    lockVersion: d.lockVersion,
    skillTag: typeof metadata.skillTag === "string" ? metadata.skillTag : "",
    explanation: d.aiExplanation ?? "",
    groupId: d.groupId ?? null,
    metadata,
    type,
    difficulty: (d.difficulty as QuestionDifficulty) ?? "MEDIUM",
    content: d.content ?? "",
    options: options.length ? options : type === "TRUE_FALSE" ? trueFalseOptions() : base.options,
    pairs: rawPairs.length
      ? rawPairs.map((p) => ({
          key: newKey("pair"),
          left: String(p.left ?? ""),
          right: String(p.right ?? ""),
        }))
      : base.pairs,
    blanks,
    ordering: ordering.length ? ordering : base.ordering,
    diagramXml: typeof metadata.drawioXml === "string" ? metadata.drawioXml : "",
    diagramSvg: typeof metadata.drawioSvg === "string" ? metadata.drawioSvg : "",
    minWords: metadata.minWords != null && metadata.minWords !== "" ? String(metadata.minWords) : "",
    maxWords: metadata.maxWords != null && metadata.maxWords !== "" ? String(metadata.maxWords) : "",
    ...fromRubric(d.essayGradingRubric),
    code: fromCodeConfig(d.codeConfig, d.testCases),
  };
}

/** A previewed question (AI-03 draft or Q-09 import block) → editor draft. */
function fromPreviewed(a: QuestionAiDraft): QuestionDraft {
  const draft = fromDetail({
    questionId: 0,
    courseId: null,
    moduleId: null,
    groupId: null,
    questionType: a.questionType,
    difficulty: a.difficulty,
    content: a.content ?? "",
    questionMetadata: a.questionMetadata ?? {},
    answerKey: a.answerKey ?? null,
    defaultPoints: null,
    source: "AI",
    creatorRole: "",
    createdBy: null,
    scoringVersion: null,
    lockVersion: null,
    aiExplanation: a.explanation ?? null,
    status: "ACTIVE",
    approvalStatus: "",
    essayGradingRubric: a.essayGradingRubric ?? null,
    options: (a.options ?? []).map((o) => ({ ...o, optionId: null })),
    createdAt: null,
    updatedAt: null,
    codeConfig: a.codeConfig ?? null,
    testCases: a.testCases ?? null,
  });
  return { ...draft, questionId: undefined, lockVersion: undefined };
}

/** An AI-03 preview question, accepted into the editor. */
export function fromAiDraft(a: QuestionAiDraft): QuestionDraft {
  const draft = fromPreviewed(a);
  const plantUml =
    typeof draft.metadata.plantUmlSource === "string" ? draft.metadata.plantUmlSource : "";
  const isDiagram = draft.type === "DIAGRAM" || draft.type === "DIAGRAM_ESSAY";
  const diagramXml =
    isDiagram && !draft.diagramXml && plantUml.trim()
      ? plantUmlToDrawioXml(plantUml)
      : draft.diagramXml;
  // The AI leaves the starter code empty: start from the language's sample, as a hand-made question does.
  const code =
    draft.type === "CODE" && !draft.code.template.trim()
      ? { ...draft.code, template: defaultCodeTemplate(draft.code.languages[0]) }
      : draft.code;
  return { ...draft, diagramXml, code, fromAi: true };
}

/**
 * A valid Q-09 import block, added to the form. ORDERING sends the option keys
 * in a top-level `correctOrder`; fromDetail reads them from answerKey.
 */
export function fromImported(q: ImportedQuestionData): QuestionDraft {
  const key = asRecord(q.answerKey);
  const answerKey =
    q.questionType === "ORDERING" && Array.isArray(q.correctOrder) && !key?.correctOrder
      ? { ...key, correctOrder: q.correctOrder }
      : q.answerKey;
  return fromPreviewed({ ...q, answerKey });
}

/**
 * Any Q-09 import block → editor draft. The backend populates parsed fields even
 * when validation errors exist so the manager can fix and save without retyping.
 */
export function fromImportBlock(b: ImportBlock): QuestionDraft {
  const type = QUESTION_TYPE_OPTIONS.find((o) => o.value === b.questionType)?.value;
  let baseDraft: QuestionDraft;
  if (b.questionData) {
    const imported = fromImported(b.questionData);
    const rawDiff = b.questionData.difficulty;
    const validDiff: QuestionDifficulty | "" =
      rawDiff === "EASY" || rawDiff === "MEDIUM" || rawDiff === "HARD" ? rawDiff : "";
    baseDraft = { ...imported, difficulty: validDiff };
  } else {
    const blank = { ...emptyDraft(), difficulty: "" as const };
    baseDraft = type ? changeType(blank, type) : blank;
  }
  if (!b.errors?.length) return baseDraft;
  return {
    ...baseDraft,
    importIssue: {
      block: b.index,
      line: b.startLine,
      errors: b.errors.map((e) => ({ line: e.line, message: e.message })),
    },
  };
}
