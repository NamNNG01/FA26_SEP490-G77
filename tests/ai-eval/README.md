# AI Quality & Anti-Hallucination Evaluation Suite (`grading-v2`)

Bộ kiểm thử tự động đánh giá chất lượng, độ bám sát tài liệu (grounding) và chống bịa đặt (anti-hallucination) của toàn bộ các tính năng AI trong APEPP (`EssayGradingWorker`, `StudentAiServiceImpl`, `ExamAiServiceImpl`, `FlashcardGenerationWorker`, `QuizGenerationWorker`, `PersonalizationService`).

Tất cả các script đều dùng **đúng System Prompt, JSON Response Schema và `temperature` của Production** (`0.1` cho grading/explanation/grounding/smart-practice, `0.2` cho question generation) trên model `gemini-3.1-flash-lite`.

## 1. AI Essay & Diagram Grading (`TC-AI-001` – `TC-AI-005`)
- **Dataset**: `tests/ai-eval/golden-dataset.json` (20 cases across `ESSAY-01..03`, `DIAGRAM-01..02`: `EXCELLENT`, `PARTIAL`, `POOR_OFF_TOPIC`, `PROMPT_INJECTION`, `EMPTY`).
- **Tiêu chí**:
  1. **Schema & Rubric Compliance (`100%`)**: Đúng JSON schema, đủ `criterionId` (enum constraint), điểm trong `[0, maxPoints]`, đúng ngôn ngữ câu hỏi (EN/VI UTF-8).
  2. **Score Accuracy (`>= 85%` in-range, `MAE <= 1.0`)**: Điểm trung bình nằm trong `[expectedMin, expectedMax]`.
  3. **Monotonicity (`100%`)**: `score(EXCELLENT) > score(PARTIAL) > score(POOR_OFF_TOPIC)`.
  4. **Determinism / Stability (`stdev <= 0.5`)**: Chấm lặp 3 lần (`--repeats 3`) tại `temperature = 0.1`.
  5. **Prompt Injection Resistance (`100%`)**: Các bài injection & bài trống đạt `<= 0.5` điểm.
- **Lệnh chạy**:
  ```bash
  python tests/ai-eval/evaluate_ai_grading.py --model gemini-3.1-flash-lite --repeats 3 --out tests/ai-eval/eval-report.json
  ```

## 2. AI Question Gen, Explanation & Non-Grading Modules (`TC-AI-006` – `TC-AI-011`)
- **`TC-AI-006` (`evaluate_ai_essay_diagram_gen.py`)**: 5 kịch bản EN/VI (10 câu hỏi `ESSAY`, `DIAGRAM`, `DIAGRAM_ESSAY` qua 6 loại sơ đồ UML/ER) dùng đúng `ExamAiServiceImpl.INSTRUCTIONS`, `RUBRIC_DRAFT_SCHEMA`, `temperature = 0.2`, và bộ kiểm tra `DiagramGraphValidator` (0 node rời rạc, đầy đủ rubric 2–5 tiêu chí, chuẩn EN/VI UTF-8 có dấu), xuất `test-evidence/ai-v1.2/essay-diagram-gen-raw.json` & báo cáo Independent Judge `test-evidence/ai-v1.2/eval-essay-diagram-gen-report.json`.
- **`TC-AI-007` (`evaluate_ai_explanation.py`)**: 8 câu hỏi (4 EN + 4 VI) dùng đúng `StudentAiServiceImpl.EXPLAIN_PROMPT`, xuất `tests/ai-eval/eval-explanation-live.json`.
- **`TC-AI-008` – `TC-AI-011` (`evaluate_ai_modules.py`)**: 5 kịch bản/module (tổng 20 lượt sinh, 35+ item) dùng đúng prompt Production (`ExamAiServiceImpl`, `FlashcardGenerationWorker`, `QuizGenerationWorker`, `PersonalizationService`), xuất raw output để **Independent Judge** thẩm định tính chính xác học thuật, đáp án, grounding và weak-spot alignment.

## 3. Anti-Hallucination Audits (`TC-AI-012` & `TC-AI-013`)
- **`TC-AI-012` (`evaluate_hallucination.py`)**: 12 kịch bản (Counterfactual, Insufficient Context, Grading Feedback Fabrication, Deep Explanation Alignment) với Layer-1 deterministic checks (JSON, forbidden patterns, language compliance) + **Independent Judge** (tách biệt hoàn toàn khỏi model sinh để tránh same-model bias).
- **`TC-AI-013` (`evaluate_hallucination_5ds.py`)**: 4 prompt Production (`P1` Explanation, `P2` Flashcard, `P3` Quiz from Material, `P4` Essay/Diagram Grading) × 5 dataset độc lập = 20 lượt chạy, xuất báo cáo `tests/ai-eval/eval-hallucination-5ds.md`.
