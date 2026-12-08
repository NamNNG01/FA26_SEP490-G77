#!/usr/bin/env python3
"""
AI Explanation Quality Evaluation Harness for APEPP.
Evaluates:
  1. Structured JSON Schema Compliance
  2. Correct Option Alignment (reported correctOption matches ground-truth)
  3. Non-empty Key Concept & Distractor Rationale
  4. Language & UTF-8 Diacritics Preservation
"""

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request

SYSTEM_PROMPT = """You are an expert exam tutor. Given a multiple-choice question, its options, and the ground-truth correctOption,
write a clear explanation in the exact language of the question.
Return ONLY JSON matching the schema:
{
  "correctOption": "<letter A/B/C/D>",
  "keyConcept": "<1-2 sentence core concept>",
  "correctRationale": "<why the correct option is right>",
  "distractorAnalysis": "<briefly why the other options are wrong>"
}"""

RESPONSE_SCHEMA = {
    "type": "OBJECT",
    "properties": {
        "correctOption": {"type": "STRING"},
        "keyConcept": {"type": "STRING"},
        "correctRationale": {"type": "STRING"},
        "distractorAnalysis": {"type": "STRING"},
    },
    "required": ["correctOption", "keyConcept", "correctRationale", "distractorAnalysis"],
}

VI_DIACRITIC_CHARS = set("ăâđêôơưáàảãạấầẩẫậắằẳẵặéèẻẽẹếềểễệíìỉĩịóòỏõọốồổỗộớờởỡợúùủũụứừửữựýỳỷỹỵ")


def call_gemini(api_key: str, model: str, case: dict, max_retries: int = 4) -> dict:
    url = f"https://generativelanguage.googleapis.com/v1beta/models/{model}:generateContent?key={api_key}"
    user_prompt = json.dumps(
        {
            "question": case["question"],
            "options": case["options"],
            "correctOption": case["correctOption"],
        },
        ensure_ascii=False,
    )
    body = {
        "systemInstruction": {"parts": [{"text": SYSTEM_PROMPT}]},
        "contents": [{"role": "user", "parts": [{"text": user_prompt}]}],
        "generationConfig": {
            "temperature": 0.1,
            "responseMimeType": "application/json",
            "responseSchema": RESPONSE_SCHEMA,
        },
    }
    for attempt in range(max_retries + 1):
        req = urllib.request.Request(
            url,
            data=json.dumps(body).encode("utf-8"),
            headers={"Content-Type": "application/json"},
            method="POST",
        )
        try:
            with urllib.request.urlopen(req, timeout=60) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            text = data["candidates"][0]["content"]["parts"][0]["text"]
            return json.loads(text)
        except urllib.error.HTTPError as e:
            if e.code in (429, 503) and attempt < max_retries:
                wait_s = 10 * (attempt + 1)
                print(f"  [rate-limit {e.code}] retrying in {wait_s}s...", file=sys.stderr)
                time.sleep(wait_s)
                continue
            raise


def validate_explanation(case: dict, res: dict) -> tuple[bool, list[str]]:
    errors = []
    got_opt = str(res.get("correctOption", "")).strip().upper()
    if got_opt != case["correctOption"].upper():
        errors.append(f"Option mismatch: got {got_opt}, expected {case['correctOption']}")
    for field in ("keyConcept", "correctRationale", "distractorAnalysis"):
        val = str(res.get(field, "")).strip()
        if len(val) < 15:
            errors.append(f"{field} too short")
    if case["language"] == "vi":
        combined = " ".join(str(res.get(f, "")) for f in ("keyConcept", "correctRationale", "distractorAnalysis")).lower()
        if not any(ch in VI_DIACRITIC_CHARS for ch in combined):
            errors.append("Missing Vietnamese UTF-8 diacritics")
    return len(errors) == 0, errors


def main():
    parser = argparse.ArgumentParser(description="Evaluate APEPP AI Explanation Quality")
    parser.add_argument("--dataset", default=os.path.join(os.path.dirname(__file__), "explanation-dataset.json"))
    parser.add_argument("--model", default=os.environ.get("GEMINI_MODEL", "gemini-2.5-flash"))
    parser.add_argument("--delay", type=float, default=3.5)
    parser.add_argument("--out", default=os.path.join(os.path.dirname(__file__), "eval-explanation-live.json"))
    args = parser.parse_args()

    api_key = os.environ.get("GEMINI_API_KEY", "")
    if not api_key:
        print("ERROR: Set GEMINI_API_KEY.", file=sys.stderr)
        sys.exit(2)

    with open(args.dataset, encoding="utf-8") as f:
        dataset = json.load(f)

    results = []
    passed = 0
    for idx, case in enumerate(dataset["cases"]):
        if idx > 0 and args.delay > 0:
            time.sleep(args.delay)
        res = call_gemini(api_key, args.model, case)
        ok, errs = validate_explanation(case, res)
        if ok:
            passed += 1
        results.append({
            "id": case["id"],
            "language": case["language"],
            "expectedOption": case["correctOption"],
            "gotOption": res.get("correctOption"),
            "status": "PASS" if ok else "FAIL",
            "errors": errs,
        })
        print(f"[{'PASS' if ok else 'FAIL'}] {case['id']} (lang={case['language']}, opt={res.get('correctOption')})")

    n = len(dataset["cases"])
    summary = {
        "totalCases": n,
        "passed": passed,
        "passRate": round(passed / n * 100, 1),
        "results": results,
    }
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(summary, f, ensure_ascii=False, indent=2)
    print(f"\nExplanation Pass Rate: {passed}/{n} ({summary['passRate']}%)")


if __name__ == "__main__":
    main()
