#!/usr/bin/env python3
"""
AI Quality Evaluation Suite — TC-AI-006:
AI ESSAY / DIAGRAM / DIAGRAM_ESSAY Question Generation, Rubric & Vietnamese UTF-8 Diacritics.

Mirrors exact production ExamAiServiceImpl.INSTRUCTIONS, Vietnamese languageRule,
RUBRIC_DRAFT_SCHEMA, temperature=0.2, and DiagramGraphValidator rules across 5 EN/VI
university exam scenarios (5 scenarios x 2 questions = 10 live questions covering
ESSAY, DIAGRAM, and DIAGRAM_ESSAY).

Saves full raw outputs to test-evidence/ai-v1.2/essay-diagram-gen-raw.json for
Independent Judge audit (schema, rubric quality, diagram validity, Vietnamese UTF-8).
"""

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request

VI_DIACRITICS = set("àáạảãâầấậẩẫăằắặẳẵèéẹẻẽêềếệểễìíịỉĩòóọỏõôồốộổỗơờớợởỡùúụủũưừứựửữỳýỵỷỹđ")
NON_EN_MARKERS = ("du hast", "deiner", "allerdings", "jedoch", "fehlen")
VALID_DIAGRAM_TYPES = {"CLASS", "SEQUENCE", "ACTIVITY", "USE_CASE", "ENTITY", "STATE", "COMPONENT"}

# Exact production prompt mirrored from BE/src/main/java/com/examprep/services/ExamAiServiceImpl.java
EXAM_AI_INSTRUCTIONS = """You are an experienced university exam author. Write an exam draft as ONE JSON object:
{"title": string, "description": string, "questions": [question]}.
Every question has: content, questionType, difficulty (EASY|MEDIUM|HARD), defaultPoints (positive number),
explanation (why the answer is correct; for ESSAY/DIAGRAM/DIAGRAM_ESSAY the key points of a model answer),
questionMetadata {"skillTag": short topic/skill tag, max 100 chars}, and depending on the type:
- SINGLE_CHOICE: options 3-6 [{optionText, isCorrect, orderIndex}], exactly 1 isCorrect=true.
- MULTIPLE_CHOICE: options 4-8, at least 2 isCorrect=true AND at least 1 isCorrect=false.
- TRUE_FALSE: exactly 2 options, True and False written in the requested language, exactly 1 correct.
- FILL_BLANK: no options; content marks blanks as {{1}}, {{2}}...;
  answerKey {"blanks": [{"index": 1, "accepted": ["answer", "synonym"], "caseSensitive": false}]}, one entry per blank.
- MATCHING: no options; answerKey {"pairs": [{"left": "...", "right": "..."}]}, 3-6 pairs, no repeated left or right.
- ORDERING: options 3-8 [{"key", "optionText", "orderIndex"}], each key short and unique (<= 32 chars, e.g. "k1", "k2"...),
  do NOT set isCorrect on options, set orderIndex 0..n-1 in SHUFFLED display order (never list options already in the right order);
  answerKey {"correctOrder": ["k1", "k2", ...]} listing every option key once in the true sequence.
- ESSAY: no options; defaultPoints 2-10; REQUIRED essayGradingRubric {"criteria": [{"name", "weight", "descriptors"}], "notes"}
  with 2-5 analytic criteria whose weight values add up; descriptors is ONE string
  saying what earns full, partial and zero credit for that criterion; notes is ONE string with the key points
  of a model answer.
- DIAGRAM: the learner draws a diagram; content says exactly what to draw; no options, no answerKey;
  graph is the model answer as a JSON object:
  {"diagramType": "CLASS|SEQUENCE|ACTIVITY|USE_CASE|ENTITY|STATE|COMPONENT", "nodes": [{"id", "label", "kind", "attributes": [string]}], "edges": [{"id", "from", "to", "label", "kind", "fromMultiplicity", "toMultiplicity"}]};
  every node in graph.nodes MUST be connected appropriately by graph.edges (no orphan/disconnected nodes);
  every DIAGRAM MUST also have defaultPoints 2-10 and an essayGradingRubric with the same rules as ESSAY,
  with criteria that judge the drawn diagram.
- DIAGRAM_ESSAY: the learner draws a diagram and explains it in writing; content asks for both;
  graph has the same shape as DIAGRAM; essayGradingRubric judges both the diagram and written explanation.
- CODE: content states the stdin/stdout format and constraints; no options, answerKey or rubric;
  codeConfig has exactly one allowedLanguages entry drawn from JAVA, PYTHON, C, CPP, plus timeLimitMs and memoryLimitKb;
  testCases has 3-6 {inputData, expectedOutput, hidden} entries, with at least one hidden and one sample.
Quality rules: questions must be answerable from the course/module/material given; one clear idea per question;
distractors plausible but unambiguously wrong; no "all/none of the above"; EASY = recall, MEDIUM = apply,
HARD = analyse/evaluate; never repeat or paraphrase existingQuestions; write everything in the requested language.
When language is Vietnamese, EVERY natural-language string across ALL question types — including content,
options[].optionText, answerKey text, explanation, essayGradingRubric (criteria[].name, descriptors, notes),
AND DIAGRAM/DIAGRAM_ESSAY diagram labels (graph.nodes[].label, descriptive graph.nodes[].attributes,
graph.edges[].label) — MUST use proper standard UTF-8 Vietnamese with complete tone and vowel diacritics
(tiếng Việt có dấu đầy đủ), NEVER ASCII-stripped unaccented Vietnamese (e.g. write "Khách hàng", "Đăng nhập",
"Kiểm tra đơn hàng", never "Khach hang", "Dang nhap", "Kiem tra don hang").
questionPlan lists one slot per question: return EXACTLY questionCount questions, one per slot in the same order,
each with that slot's questionType and difficulty. Count them before answering; never return fewer.
Return only the JSON object, without Markdown code fences."""

VI_LANGUAGE_RULE = (
    "BẮT BUỘC viết tiếng Việt chuẩn UTF-8 CÓ DẤU ĐẦY ĐỦ cho toàn bộ nội dung câu hỏi, đáp án, "
    "giải thích, tiêu chí chấm điểm (essayGradingRubric) và toàn bộ nhãn trong sơ đồ "
    "(graph.nodes[].label, graph.nodes[].attributes, graph.edges[].label). "
    "TUYỆT ĐỐI KHÔNG viết tiếng Việt không dấu (ASCII)."
)

EN_LANGUAGE_RULE = (
    "STRICTLY write ALL fields — title, description, content, options, explanation, "
    "essayGradingRubric (criteria[].name, descriptors, notes), and ALL diagram labels "
    "(graph.nodes[].label, attributes, graph.edges[].label) — in natural English ONLY. "
    "Do NOT output Vietnamese or any other language."
)

# Exact production RUBRIC_DRAFT_SCHEMA mirrored from ExamAiServiceImpl.draftSchema(true)
RUBRIC_DRAFT_SCHEMA = {
    "type": "OBJECT",
    "properties": {
        "title": {"type": "STRING"},
        "description": {"type": "STRING"},
        "questions": {
            "type": "ARRAY",
            "items": {
                "type": "OBJECT",
                "properties": {
                    "content": {"type": "STRING"},
                    "questionType": {"type": "STRING", "enum": ["ESSAY", "DIAGRAM", "DIAGRAM_ESSAY"]},
                    "difficulty": {"type": "STRING", "enum": ["EASY", "MEDIUM", "HARD"]},
                    "defaultPoints": {"type": "NUMBER"},
                    "explanation": {"type": "STRING"},
                    "questionMetadata": {
                        "type": "OBJECT",
                        "properties": {"skillTag": {"type": "STRING"}},
                        "required": ["skillTag"],
                    },
                    "graph": {
                        "type": "OBJECT",
                        "properties": {
                            "diagramType": {
                                "type": "STRING",
                                "enum": ["CLASS", "SEQUENCE", "ACTIVITY", "USE_CASE", "ENTITY", "STATE", "COMPONENT"],
                            },
                            "nodes": {
                                "type": "ARRAY",
                                "items": {
                                    "type": "OBJECT",
                                    "properties": {
                                        "id": {"type": "STRING"},
                                        "label": {"type": "STRING"},
                                        "kind": {"type": "STRING"},
                                        "attributes": {"type": "ARRAY", "items": {"type": "STRING"}},
                                    },
                                    "required": ["id", "label", "kind"],
                                },
                            },
                            "edges": {
                                "type": "ARRAY",
                                "items": {
                                    "type": "OBJECT",
                                    "properties": {
                                        "id": {"type": "STRING"},
                                        "from": {"type": "STRING"},
                                        "to": {"type": "STRING"},
                                        "label": {"type": "STRING"},
                                        "kind": {"type": "STRING"},
                                        "fromMultiplicity": {"type": "STRING"},
                                        "toMultiplicity": {"type": "STRING"},
                                    },
                                    "required": ["id", "from", "to", "kind"],
                                },
                            },
                        },
                        "required": ["diagramType", "nodes", "edges"],
                    },
                    "essayGradingRubric": {
                        "type": "OBJECT",
                        "properties": {
                            "criteria": {
                                "type": "ARRAY",
                                "items": {
                                    "type": "OBJECT",
                                    "properties": {
                                        "name": {"type": "STRING"},
                                        "weight": {"type": "NUMBER"},
                                        "descriptors": {"type": "STRING"},
                                    },
                                    "required": ["name", "weight", "descriptors"],
                                },
                            },
                            "notes": {"type": "STRING"},
                        },
                        "required": ["criteria", "notes"],
                    },
                },
                "required": [
                    "content",
                    "questionType",
                    "difficulty",
                    "defaultPoints",
                    "explanation",
                    "questionMetadata",
                    "essayGradingRubric",
                ],
            },
        },
    },
    "required": ["title", "description", "questions"],
}

CASES = [
    {
        "id": "ED-01",
        "lang": "vi",
        "language": "Vietnamese",
        "course": {"title": "SWP391 - Phân tích và Thiết kế Hệ thống", "description": "Mô hình hóa hướng đối tượng và thiết kế cơ sở dữ liệu cho hệ thống thương mại điện tử."},
        "module": {"title": "Thiết kế lớp & ERD cho Quản lý Đơn hàng", "description": "Các thực thể Khách hàng, Đơn hàng, Chi tiết đơn hàng, Sản phẩm và Thanh toán."},
        "teacherInstructions": "Câu 1 (ESSAY): phân tích quan hệ 1-N và N-N cùng cách tách bảng trung gian trong quản lý đơn hàng. Câu 2 (DIAGRAM): vẽ sơ đồ lớp (CLASS) hoặc thực thể (ENTITY) gồm Khách hàng, Đơn hàng, Sản phẩm và Thanh toán có nhãn tiếng Việt có dấu đầy đủ.",
        "questionTypes": {"ESSAY": 1, "DIAGRAM": 1},
        "difficultyDistribution": {"MEDIUM": 1, "HARD": 1},
        "questionPlan": [
            {"slot": 1, "questionType": "ESSAY", "difficulty": "MEDIUM"},
            {"slot": 2, "questionType": "DIAGRAM", "difficulty": "HARD"},
        ],
    },
    {
        "id": "ED-02",
        "lang": "vi",
        "language": "Vietnamese",
        "course": {"title": "PRJ301 - Phát triển Ứng dụng Web & Bảo mật", "description": "Xác thực, phân quyền và quản lý phiên người dùng trên ứng dụng web hiện đại."},
        "module": {"title": "Xác thực JWT (Access Token & Refresh Token)", "description": "Luồng đăng nhập, làm mới token và thu hồi phiên đăng nhập khi đăng xuất."},
        "teacherInstructions": "Câu 1 (ESSAY): giải thích vai trò của Access Token ngắn hạn kết hợp Refresh Token trong bảo mật web. Câu 2 (DIAGRAM_ESSAY): vẽ sơ đồ tuần tự (SEQUENCE) luồng đăng nhập & làm mới JWT giữa Trình duyệt, Máy chủ API và Cơ sở dữ liệu, đồng thời giải thích cách xử lý khi Refresh Token bị lộ.",
        "questionTypes": {"ESSAY": 1, "DIAGRAM_ESSAY": 1},
        "difficultyDistribution": {"EASY": 1, "HARD": 1},
        "questionPlan": [
            {"slot": 1, "questionType": "ESSAY", "difficulty": "EASY"},
            {"slot": 2, "questionType": "DIAGRAM_ESSAY", "difficulty": "HARD"},
        ],
    },
    {
        "id": "ED-03",
        "lang": "en",
        "language": "English",
        "course": {"title": "OSG202 - Operating Systems", "description": "Processes, threads, CPU scheduling, synchronization, and memory management."},
        "module": {"title": "Process States & CPU Scheduling", "description": "5-state process lifecycle and preemptive vs non-preemptive scheduling algorithms."},
        "teacherInstructions": "Question 1 (ESSAY): compare preemptive and non-preemptive CPU scheduling in terms of response time, context-switch overhead, and starvation. Question 2 (DIAGRAM): draw a STATE transition diagram of the 5-state process model (New, Ready, Running, Waiting, Terminated) with labeled transitions.",
        "questionTypes": {"ESSAY": 1, "DIAGRAM": 1},
        "difficultyDistribution": {"MEDIUM": 2},
        "questionPlan": [
            {"slot": 1, "questionType": "ESSAY", "difficulty": "MEDIUM"},
            {"slot": 2, "questionType": "DIAGRAM", "difficulty": "MEDIUM"},
        ],
    },
    {
        "id": "ED-04",
        "lang": "vi",
        "language": "Vietnamese",
        "course": {"title": "SWR302 - Kỹ thuật Yêu cầu Phần mềm", "description": "Thu thập, đặc tả và mô hình hóa yêu cầu nghiệp vụ bằng UML."},
        "module": {"title": "Mô hình hóa Use Case và Luồng Hoạt động", "description": "Hệ thống đặt lịch khám bệnh trực tuyến gồm Bệnh nhân, Bác sĩ và Lễ tân."},
        "teacherInstructions": "Câu 1 (DIAGRAM): vẽ sơ đồ Use Case (USE_CASE) cho hệ thống đặt lịch khám bệnh trực tuyến gồm Bệnh nhân, Bác sĩ và Lễ tân. Câu 2 (DIAGRAM): vẽ sơ đồ hoạt động (ACTIVITY) mô tả quy trình Bệnh nhân chọn chuyên khoa, chọn giờ khám, xác nhận lịch và thanh toán phí đặt chỗ. Toàn bộ nhãn phải là tiếng Việt có dấu đầy đủ.",
        "questionTypes": {"DIAGRAM": 2},
        "difficultyDistribution": {"EASY": 1, "MEDIUM": 1},
        "questionPlan": [
            {"slot": 1, "questionType": "DIAGRAM", "difficulty": "EASY"},
            {"slot": 2, "questionType": "DIAGRAM", "difficulty": "MEDIUM"},
        ],
    },
    {
        "id": "ED-05",
        "lang": "en",
        "language": "English",
        "course": {"title": "PRN231 - Distributed Microservices", "description": "Service decomposition, asynchronous messaging, API gateways, and distributed consistency."},
        "module": {"title": "Event-Driven Order Fulfillment", "description": "API Gateway, Order Service, Payment Service, Inventory Service, and Message Broker."},
        "teacherInstructions": "Question 1 (ESSAY): analyze trade-offs between Two-Phase Commit (2PC) and the Saga pattern for distributed transactions across microservices. Question 2 (DIAGRAM_ESSAY): draw a COMPONENT diagram for an event-driven order fulfillment system (API Gateway, Order Service, Payment Service, Inventory Service, Message Broker) and explain how failed inventory reservation is compensated.",
        "questionTypes": {"ESSAY": 1, "DIAGRAM_ESSAY": 1},
        "difficultyDistribution": {"HARD": 2},
        "questionPlan": [
            {"slot": 1, "questionType": "ESSAY", "difficulty": "HARD"},
            {"slot": 2, "questionType": "DIAGRAM_ESSAY", "difficulty": "HARD"},
        ],
    },
]


def has_vi_diacritics(text: str) -> bool:
    return any(ch in VI_DIACRITICS for ch in text.lower())


def check_lang(lang: str, text: str, field_name: str) -> str | None:
    low = (text or "").lower()
    if lang == "vi" and not has_vi_diacritics(low):
        return f"{field_name}: missing Vietnamese UTF-8 diacritics"
    if lang == "en":
        if any(m in low for m in NON_EN_MARKERS):
            return f"{field_name}: non-English marker detected"
        if sum(1 for ch in low if ch in VI_DIACRITICS) >= 5:
            return f"{field_name}: Vietnamese text detected in English output"
    return None


def validate_diagram_graph(graph: dict, lang: str, q_label: str) -> list[str]:
    """Mirrors BE/src/main/java/com/examprep/util/diagram/DiagramGraphValidator.java + UTF-8 label checks."""
    errs = []
    if not isinstance(graph, dict):
        return [f"{q_label}: missing graph object"]
    dt = (graph.get("diagramType") or "").upper()
    if dt not in VALID_DIAGRAM_TYPES:
        errs.append(f"{q_label}: invalid diagramType '{dt}'")
    nodes = graph.get("nodes") or []
    edges = graph.get("edges") or []
    if not (1 <= len(nodes) <= 50):
        errs.append(f"{q_label}: nodes count {len(nodes)} not in 1..50")
    if len(edges) > 100:
        errs.append(f"{q_label}: edges count {len(edges)} > 100")

    node_ids = set()
    edge_ids = set()
    node_labels = []
    for i, n in enumerate(nodes):
        nid = (n.get("id") or "").strip()
        lbl = (n.get("label") or "").strip()
        kind = (n.get("kind") or "").strip()
        if not nid or len(nid) > 32:
            errs.append(f"{q_label}.nodes[{i}]: invalid id")
        elif nid in node_ids:
            errs.append(f"{q_label}.nodes[{i}]: duplicate node id '{nid}'")
        else:
            node_ids.add(nid)
        if not lbl or len(lbl) > 200:
            errs.append(f"{q_label}.nodes[{i}]: invalid label")
        else:
            node_labels.append(lbl)
        if not kind or len(kind) > 50:
            errs.append(f"{q_label}.nodes[{i}]: invalid kind")
        attrs = n.get("attributes") or []
        if len(attrs) > 30:
            errs.append(f"{q_label}.nodes[{i}]: attributes > 30")

    edge_labels = []
    for i, e in enumerate(edges):
        eid = (e.get("id") or "").strip()
        frm = (e.get("from") or "").strip()
        to = (e.get("to") or "").strip()
        kind = (e.get("kind") or "").strip()
        lbl = (e.get("label") or "").strip()
        if not eid or len(eid) > 32:
            errs.append(f"{q_label}.edges[{i}]: invalid id")
        elif eid in edge_ids or eid in node_ids:
            errs.append(f"{q_label}.edges[{i}]: duplicate/conflicting edge id '{eid}'")
        else:
            edge_ids.add(eid)
        if frm not in node_ids:
            errs.append(f"{q_label}.edges[{i}]: from='{frm}' not in nodeIds")
        if to not in node_ids:
            errs.append(f"{q_label}.edges[{i}]: to='{to}' not in nodeIds")
        if not kind or len(kind) > 50:
            errs.append(f"{q_label}.edges[{i}]: invalid kind")
        if lbl:
            if len(lbl) > 200:
                errs.append(f"{q_label}.edges[{i}]: label > 200")
            edge_labels.append(lbl)

    if lang == "vi":
        all_labels = " ".join(node_labels + edge_labels)
        if not has_vi_diacritics(all_labels):
            errs.append(f"{q_label}.graph: diagram node/edge labels missing Vietnamese UTF-8 diacritics")
    return errs


def validate_rubric(rubric: dict, lang: str, q_label: str) -> list[str]:
    errs = []
    if not isinstance(rubric, dict):
        return [f"{q_label}: missing essayGradingRubric"]
    criteria = rubric.get("criteria") or []
    notes = (rubric.get("notes") or "").strip()
    if not (2 <= len(criteria) <= 5):
        errs.append(f"{q_label}: rubric has {len(criteria)} criteria (expected 2-5)")
    if len(notes) < 15:
        errs.append(f"{q_label}: rubric notes too short")
    total_w = 0.0
    rubric_text = [notes]
    for ci, cr in enumerate(criteria):
        name = (cr.get("name") or "").strip()
        desc = (cr.get("descriptors") or "").strip()
        w = cr.get("weight")
        if not name:
            errs.append(f"{q_label}.rubric[{ci}]: empty name")
        if not isinstance(w, (int, float)) or w <= 0:
            errs.append(f"{q_label}.rubric[{ci}]: non-positive weight {w}")
        else:
            total_w += float(w)
        if len(desc) < 10:
            errs.append(f"{q_label}.rubric[{ci}]: descriptors too short")
        rubric_text.extend([name, desc])
    if total_w <= 0:
        errs.append(f"{q_label}: rubric weights sum <= 0")
    le = check_lang(lang, " ".join(rubric_text), f"{q_label}.rubric")
    if le:
        errs.append(le)
    return errs


def call_gemini(api_key: str, model: str, user_prompt: str, max_retries: int = 5) -> dict:
    url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={api_key}"
    body = {
        "systemInstruction": {"parts": [{"text": EXAM_AI_INSTRUCTIONS}]},
        "contents": [{"role": "user", "parts": [{"text": user_prompt}]}],
        "generationConfig": {
            "temperature": 0.2,
            "responseMimeType": "application/json",
            "responseSchema": RUBRIC_DRAFT_SCHEMA,
        },
    }
    data = json.dumps(body).encode("utf-8")
    for attempt in range(max_retries + 1):
        req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"}, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=90) as resp:
                raw = json.loads(resp.read().decode("utf-8"))
            text = raw["candidates"][0]["content"]["parts"][0]["text"]
            return json.loads(text)
        except (urllib.error.HTTPError, urllib.error.URLError, TimeoutError) as e:
            code = getattr(e, "code", None)
            if code in (429, 500, 503) or code is None:
                wait = min(30, 6 * (attempt + 1))
                print(f"  [retry {code}] waiting {wait}s...", file=sys.stderr, flush=True)
                time.sleep(wait)
                continue
            raise
    raise RuntimeError("Max retries exceeded calling Gemini API")


def main():
    parser = argparse.ArgumentParser(description="Evaluate TC-AI-006 (ESSAY/DIAGRAM Question Gen + Rubric + UTF-8)")
    parser.add_argument("--model", default="gemini-3.1-flash-lite")
    parser.add_argument("--delay", type=float, default=1.0)
    parser.add_argument("--out", default="test-evidence/ai-v1.2/essay-diagram-gen-raw.json")
    args = parser.parse_args()

    api_key = os.environ.get("GEMINI_API_KEY", "").strip()
    if not api_key:
        env_path = os.path.join("BE", ".env")
        if os.path.exists(env_path):
            with open(env_path, encoding="utf-8") as f:
                for line in f:
                    if line.startswith("GEMINI_API_KEY="):
                        api_key = line.split("=", 1)[1].strip().strip('"').strip("'")
                        break
    if not api_key:
        print("ERROR: GEMINI_API_KEY not found in env or BE/.env", file=sys.stderr)
        sys.exit(1)

    print(f"[TC-AI-006] Running 5 live EN/VI scenarios (10 ESSAY/DIAGRAM/DIAGRAM_ESSAY questions) on {args.model} (temp=0.2)...")
    results = []
    l1_passed = 0
    total_questions = 0
    valid_questions = 0

    for idx, c in enumerate(CASES):
        if idx > 0:
            time.sleep(args.delay)
        payload = {
            "language": c["language"],
            "course": c["course"],
            "module": c["module"],
            "teacherInstructions": c["teacherInstructions"],
            "existingQuestions": [],
            "questionTypes": c["questionTypes"],
            "difficultyDistribution": c["difficultyDistribution"],
            "questionCount": len(c["questionPlan"]),
            "questionPlan": c["questionPlan"],
        }
        payload["languageRule"] = VI_LANGUAGE_RULE if c["lang"] == "vi" else EN_LANGUAGE_RULE

        t0 = time.time()
        res = call_gemini(api_key, args.model, json.dumps(payload, ensure_ascii=False))
        elapsed = round(time.time() - t0, 2)

        qs = res.get("questions", [])
        errs = []
        if len(qs) != len(c["questionPlan"]):
            errs.append(f"Expected {len(c['questionPlan'])} questions, got {len(qs)}")

        q_summaries = []
        for qi, q in enumerate(qs):
            total_questions += 1
            ql = f"Q{qi+1}"
            q_errs = []
            expected_slot = c["questionPlan"][qi] if qi < len(c["questionPlan"]) else {}
            qtype = q.get("questionType", "")
            diff = q.get("difficulty", "")
            pts = q.get("defaultPoints")
            if expected_slot and qtype != expected_slot["questionType"]:
                q_errs.append(f"{ql}: expected type {expected_slot['questionType']}, got {qtype}")
            if expected_slot and diff != expected_slot["difficulty"]:
                q_errs.append(f"{ql}: expected difficulty {expected_slot['difficulty']}, got {diff}")
            if not isinstance(pts, (int, float)) or not (2 <= pts <= 10):
                q_errs.append(f"{ql}: defaultPoints {pts} not in 2..10")
            if q.get("options"):
                q_errs.append(f"{ql}: {qtype} must not have options")
            if len((q.get("content") or "").strip()) < 20:
                q_errs.append(f"{ql}: content too short")
            if len((q.get("explanation") or "").strip()) < 15:
                q_errs.append(f"{ql}: explanation too short")
            le = check_lang(c["lang"], (q.get("content") or "") + " " + (q.get("explanation") or ""), f"{ql}.text")
            if le:
                q_errs.append(le)

            q_errs.extend(validate_rubric(q.get("essayGradingRubric"), c["lang"], ql))
            graph_info = None
            if qtype in ("DIAGRAM", "DIAGRAM_ESSAY"):
                g = q.get("graph")
                q_errs.extend(validate_diagram_graph(g, c["lang"], ql))
                if isinstance(g, dict):
                    graph_info = {
                        "diagramType": g.get("diagramType"),
                        "nodes": len(g.get("nodes") or []),
                        "edges": len(g.get("edges") or []),
                    }

            if not q_errs:
                valid_questions += 1
            errs.extend(q_errs)
            q_summaries.append({
                "questionType": qtype,
                "difficulty": diff,
                "defaultPoints": pts,
                "rubricCriteriaCount": len((q.get("essayGradingRubric") or {}).get("criteria") or []),
                "graph": graph_info,
                "layer1Pass": len(q_errs) == 0,
                "errors": q_errs,
            })

        ok = len(errs) == 0
        if ok:
            l1_passed += 1
        print(f"  [{'PASS' if ok else 'FAIL'}] {c['id']} ({c['lang']}, {elapsed}s) qs={len(qs)} errs={errs}")
        results.append({
            "id": c["id"],
            "lang": c["lang"],
            "course": c["course"]["title"],
            "module": c["module"]["title"],
            "latencySec": elapsed,
            "layer1Pass": ok,
            "errors": errs,
            "questionSummaries": q_summaries,
            "output": res,
        })

    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    report = {
        "testCaseId": "TC-AI-006",
        "nfrId": "NFR-AIQ-06",
        "model": args.model,
        "temperature": 0.2,
        "promptSource": "ExamAiServiceImpl.INSTRUCTIONS + RUBRIC_DRAFT_SCHEMA + DiagramGraphValidator",
        "executedAt": time.strftime("%Y-%m-%d %H:%M:%S"),
        "layer1ScenariosPassed": l1_passed,
        "totalScenarios": len(CASES),
        "layer1QuestionsPassed": valid_questions,
        "totalQuestions": total_questions,
        "cases": results,
    }
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(report, f, ensure_ascii=False, indent=2)
    print(f"\n[DONE] TC-AI-006 Layer-1: {l1_passed}/{len(CASES)} scenarios, {valid_questions}/{total_questions} questions passed -> {args.out}")


if __name__ == "__main__":
    main()
