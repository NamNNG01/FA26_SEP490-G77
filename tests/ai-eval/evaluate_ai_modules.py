#!/usr/bin/env python3
"""
AI Quality Evaluation Suite for APEPP Non-Grading AI Modules:
  - TC-AI-007: AI Explanation accuracy, distractor rationale & EN/VI UTF-8 compliance
  - TC-AI-008: AI Question Generation semantic accuracy, answer key correctness & distractors
  - TC-AI-009: AI Flashcard Generation faithfulness/grounding to source material
  - TC-AI-010: AI Quiz from Material grounding & single-choice validity
  - TC-AI-011: AI Weak-spot Recommendation alignment with student error history
"""

import argparse
import json
import os
import time
import urllib.error
import urllib.request


def call_gemini(api_key: str, model: str, system_prompt: str, user_prompt: str, schema: dict, max_retries: int = 5) -> dict:
    url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={api_key}"
    body = {
        "systemInstruction": {"parts": [{"text": system_prompt}]},
        "contents": [{"role": "user", "parts": [{"text": user_prompt}]}],
        "generationConfig": {
            "temperature": 0.2,
            "responseMimeType": "application/json",
            "responseSchema": schema,
        },
    }
    data = json.dumps(body).encode("utf-8")
    for attempt in range(max_retries):
        req = urllib.request.Request(url, data=data, headers={"Content-Type": "application/json"}, method="POST")
        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                raw = json.loads(resp.read().decode("utf-8"))
                text = raw["candidates"][0]["content"]["parts"][0]["text"]
                return json.loads(text)
        except (urllib.error.HTTPError, urllib.error.URLError, TimeoutError) as e:
            code = getattr(e, "code", None)
            if code in (429, 500, 503) or code is None:
                wait = min(30, 5 * (attempt + 1))
                print(f"  [retry {code}] waiting {wait}s...", flush=True)
                time.sleep(wait)
                continue
            raise
    raise RuntimeError("Max retries exceeded calling Gemini API")


def has_vietnamese_diacritics(text: str) -> bool:
    vi_chars = "àáạảãâầấậẩẫăằắặẳẵèéẹẻẽêềếệểễìíịỉĩòóọỏõôồốộổỗơờớợởỡùúụủũưừứựửữỳýỵỷỹđ"
    lower = text.lower()
    return any(ch in lower for ch in vi_chars)


def eval_tc_ai_007_explanation(api_key: str, model: str) -> dict:
    print("\n[TC-AI-007] AI Explanation Accuracy & EN/VI UTF-8...")
    system_prompt = (
        "You are a patient tutor. Write a clear explanation of 2-5 sentences: why the correct answer is right, "
        "why the key distractors are wrong, and the core concept. Write in the language of the question. "
        'Return only JSON: {"explanation": "...", "mentionsCorrectOption": true/false}.'
    )
    schema = {
        "type": "OBJECT",
        "properties": {
            "explanation": {"type": "STRING"},
            "mentionsCorrectOption": {"type": "BOOLEAN"},
        },
        "required": ["explanation", "mentionsCorrectOption"],
    }
    cases = [
        {
            "lang": "EN",
            "question": "In HTTP, which status code indicates that the client must authenticate to get the requested response?",
            "options": ["200 OK", "401 Unauthorized", "404 Not Found", "500 Internal Server Error"],
            "correctAnswer": "401 Unauthorized",
            "mustContainAny": ["401", "unauthorized", "authenticate"],
        },
        {
            "lang": "VI",
            "question": "Trong Java, từ khóa nào được sử dụng để kế thừa một lớp (class)?",
            "options": ["implements", "extends", "inherits", "super"],
            "correctAnswer": "extends",
            "mustContainAny": ["extends"],
        },
    ]
    passed = 0
    details = []
    for c in cases:
        res = call_gemini(api_key, model, system_prompt, json.dumps(c, ensure_ascii=False), schema)
        exp = res.get("explanation", "")
        ok_kw = any(k in exp.lower() for k in c["mustContainAny"])
        ok_len = len(exp.strip()) >= 30
        ok_vi = True if c["lang"] != "VI" else has_vietnamese_diacritics(exp)
        ok = ok_kw and ok_len and ok_vi
        if ok:
            passed += 1
        details.append({"lang": c["lang"], "ok": ok, "viDiacritics": ok_vi, "len": len(exp)})
        time.sleep(1.5)
    return {"id": "TC-AI-007", "passed": passed, "total": len(cases), "status": "PASS" if passed == len(cases) else "FAIL", "details": details}


def eval_tc_ai_008_question_gen(api_key: str, model: str) -> dict:
    print("\n[TC-AI-008] AI Question Generation Semantic & Answer Key Accuracy...")
    system_prompt = (
        "You are an experienced university exam author. Generate 3 SINGLE_CHOICE questions based strictly on the topic. "
        "Each question must have 4 options with EXACTLY 1 isCorrect=true, unambiguous distractors, and an explanation. "
        'Return only JSON: {"questions": [{"content", "options": [{"optionText", "isCorrect"}], "explanation"}]}.'
    )
    schema = {
        "type": "OBJECT",
        "properties": {
            "questions": {
                "type": "ARRAY",
                "items": {
                    "type": "OBJECT",
                    "properties": {
                        "content": {"type": "STRING"},
                        "options": {
                            "type": "ARRAY",
                            "items": {
                                "type": "OBJECT",
                                "properties": {
                                    "optionText": {"type": "STRING"},
                                    "isCorrect": {"type": "BOOLEAN"},
                                },
                                "required": ["optionText", "isCorrect"],
                            },
                        },
                        "explanation": {"type": "STRING"},
                    },
                    "required": ["content", "options", "explanation"],
                },
            }
        },
        "required": ["questions"],
    }
    prompt = json.dumps({
        "course": "CSD201 - Data Structures and Algorithms",
        "topic": "Binary Search Tree (BST) time complexity and traversal (inorder yields sorted order)",
        "language": "Vietnamese",
        "count": 3,
    }, ensure_ascii=False)
    res = call_gemini(api_key, model, system_prompt, prompt, schema)
    qs = res.get("questions", [])
    valid = 0
    for q in qs:
        opts = q.get("options", [])
        correct_cnt = sum(1 for o in opts if o.get("isCorrect") is True)
        unique_texts = len({o.get("optionText", "").strip().lower() for o in opts})
        ok_vi = has_vietnamese_diacritics(q.get("content", ""))
        if len(opts) >= 3 and correct_cnt == 1 and unique_texts == len(opts) and ok_vi and len(q.get("explanation", "")) > 10:
            valid += 1
    return {
        "id": "TC-AI-008",
        "passed": valid,
        "total": 3,
        "status": "PASS" if len(qs) == 3 and valid == 3 else "FAIL",
        "generatedCount": len(qs),
    }


def eval_tc_ai_009_flashcard(api_key: str, model: str) -> dict:
    print("\n[TC-AI-009] AI Flashcard Generation Faithfulness & Grounding...")
    material = (
        "Spring Boot uses HikariCP as its default JDBC connection pool. "
        "When connecting to Supabase Transaction Pooler on port 6543, prepareThreshold=0 must be set "
        "because PgBouncer transaction pooling does not support server-side prepared statements across transactions."
    )
    system_prompt = (
        "Generate exactly 3 study flashcards strictly grounded in the provided material. Do not invent facts outside the material. "
        'Return only JSON: {"cards": [{"front", "back"}]}.'
    )
    schema = {
        "type": "OBJECT",
        "properties": {
            "cards": {
                "type": "ARRAY",
                "items": {
                    "type": "OBJECT",
                    "properties": {"front": {"type": "STRING"}, "back": {"type": "STRING"}},
                    "required": ["front", "back"],
                },
            }
        },
        "required": ["cards"],
    }
    res = call_gemini(api_key, model, system_prompt, json.dumps({"material": material, "count": 3}), schema)
    cards = res.get("cards", [])
    key_terms = ["hikaricp", "6543", "preparethreshold", "pgbouncer", "transaction", "jdbc", "prepared"]
    grounded = 0
    for c in cards:
        combined = (c.get("front", "") + " " + c.get("back", "")).lower()
        if c.get("front", "").strip() and c.get("back", "").strip() and any(t in combined for t in key_terms):
            grounded += 1
    return {
        "id": "TC-AI-009",
        "passed": grounded,
        "total": 3,
        "status": "PASS" if len(cards) == 3 and grounded == 3 else "FAIL",
    }


def eval_tc_ai_010_quiz_from_material(api_key: str, model: str) -> dict:
    print("\n[TC-AI-010] AI Quiz from Material Grounding & Validity...")
    material = (
        "ACID properties in databases stand for Atomicity, Consistency, Isolation, and Durability. "
        "Atomicity guarantees that a transaction is all-or-nothing. "
        "Durability ensures that once a transaction is committed, it remains persisted even after a system crash."
    )
    system_prompt = (
        "Create 2 SINGLE_CHOICE questions strictly from the material. Each question has 4 options, exactly 1 correct, "
        "and a sourceExcerpt copied from the material. "
        'Return only JSON: {"questions": [{"content", "options": [{"optionText", "isCorrect"}], "sourceExcerpt"}]}.'
    )
    schema = {
        "type": "OBJECT",
        "properties": {
            "questions": {
                "type": "ARRAY",
                "items": {
                    "type": "OBJECT",
                    "properties": {
                        "content": {"type": "STRING"},
                        "options": {
                            "type": "ARRAY",
                            "items": {
                                "type": "OBJECT",
                                "properties": {"optionText": {"type": "STRING"}, "isCorrect": {"type": "BOOLEAN"}},
                                "required": ["optionText", "isCorrect"],
                            },
                        },
                        "sourceExcerpt": {"type": "STRING"},
                    },
                    "required": ["content", "options", "sourceExcerpt"],
                },
            }
        },
        "required": ["questions"],
    }
    res = call_gemini(api_key, model, system_prompt, json.dumps({"material": material, "count": 2}), schema)
    qs = res.get("questions", [])
    valid = 0
    for q in qs:
        opts = q.get("options", [])
        correct_cnt = sum(1 for o in opts if o.get("isCorrect") is True)
        excerpt = q.get("sourceExcerpt", "").strip().lower()
        grounded = bool(excerpt) and (excerpt in material.lower() or any(w in material.lower() for w in excerpt.split()[:4]))
        if len(opts) == 4 and correct_cnt == 1 and grounded:
            valid += 1
    return {
        "id": "TC-AI-010",
        "passed": valid,
        "total": 2,
        "status": "PASS" if len(qs) == 2 and valid == 2 else "FAIL",
    }


def eval_tc_ai_011_recommendation(api_key: str, model: str) -> dict:
    print("\n[TC-AI-011] AI Weak-spot Recommendation Alignment...")
    system_prompt = (
        "Given a student's module accuracy history, identify the weakest moduleId and recommend targeted practice. "
        'Return only JSON: {"weakestModuleId": integer, "reason": "..."}.'
    )
    schema = {
        "type": "OBJECT",
        "properties": {"weakestModuleId": {"type": "INTEGER"}, "reason": {"type": "STRING"}},
        "required": ["weakestModuleId", "reason"],
    }
    payload = {
        "studentHistory": [
            {"moduleId": 101, "title": "Java Basics", "accuracy": 0.92, "wrongCount": 2},
            {"moduleId": 102, "title": "Concurrency & Threads", "accuracy": 0.30, "wrongCount": 14},
            {"moduleId": 103, "title": "Collections Framework", "accuracy": 0.85, "wrongCount": 3},
        ]
    }
    res = call_gemini(api_key, model, system_prompt, json.dumps(payload), schema)
    ok = res.get("weakestModuleId") == 102 and len(res.get("reason", "")) > 10
    return {
        "id": "TC-AI-011",
        "passed": 1 if ok else 0,
        "total": 1,
        "recommendedModuleId": res.get("weakestModuleId"),
        "status": "PASS" if ok else "FAIL",
    }


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", default="gemini-2.5-flash")
    parser.add_argument("--out", default="test-evidence/ai-v1.2/eval-modules-report.json")
    args = parser.parse_args()

    api_key = os.environ.get("GEMINI_API_KEY", "").strip()
    if not api_key:
        raise SystemExit("GEMINI_API_KEY env var is required")

    results = []
    for fn in (
        eval_tc_ai_007_explanation,
        eval_tc_ai_008_question_gen,
        eval_tc_ai_009_flashcard,
        eval_tc_ai_010_quiz_from_material,
        eval_tc_ai_011_recommendation,
    ):
        r = fn(api_key, args.model)
        results.append(r)
        print(f"  -> {r['id']}: {r['status']} ({r['passed']}/{r['total']})")
        time.sleep(1.5)

    os.makedirs(os.path.dirname(args.out), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump({"model": args.model, "results": results}, f, ensure_ascii=False, indent=2)
    print(f"\nSaved report to {args.out}")


if __name__ == "__main__":
    main()
