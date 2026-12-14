# Performance Load Test Suite (k6)

Bộ script kiểm thử hiệu năng bằng **k6** cho 7 Test Case Performance trong `Report-5.4_System Test_NFRs.xlsx`.

## Bảng ánh xạ Test Case ↔ Script

| Report-5.4 ID | Requirement | Script | Tải & đặc điểm | Target |
| :--- | :--- | :--- | :--- | :--- |
| **TC-PERF-001** | `NFR-PER-01` | `tc-perf-002-dashboard.js` | 100 VUs (`10s` warm-up + `45s` steady-state), pool 50 student thật | `p95 <= 3 s`, err `< 1%` |
| **TC-PERF-002** | `NFR-PER-02` | `tc-perf-003-question-search.js` | 20 VUs (`10s` warm-up + `45s` steady-state), dùng đúng `?search=` (`idx_q_content_trgm`) | `p95 <= 2 s`, err `< 1%` |
| **TC-PERF-003** | `NFR-PER-03` | `tc-perf-004-course-exam-paging.js` | 100 VUs (`10s` warm-up + `45s` steady-state), pool 50 student thật | `p95 <= 2 s`, err `< 1%` |
| **TC-PERF-004** | `NFR-PER-04` | `tc-perf-010-submit-exam.js` | 100 concurrent submissions (100 student & attempt riêng, Exam 227) | `p95 <= 3 s`, err `< 1%` |
| **TC-PERF-005** | `NFR-PER-05` | `tc-perf-013-exam-autosave.js` | 100 concurrent students (`30s`, 100 attempt riêng, Exam 227) | `p95 <= 1 s`, err `< 1%` |
| **TC-PERF-006** | `NFR-PER-06` | `tc-perf-006-spike.js` | Spike `10 -> 200 VUs` (`5s` + `20s` hold + `10s` recovery), pool 50 student thật | `p95 <= 3 s`, err `< 5%` |
| **TC-PERF-007** | `NFR-PER-07` | `tc-perf-007-stress.js` | Stress 4 bậc tách biệt `100 / 250 / 400 / 500 VUs` (`15s`/bậc), đo `p95` riêng từng bậc | Xác định điểm gãy (`<= 3 s`) |

## Cài đặt k6 (Windows)
```powershell
winget install k6 --source winget
```

## Chạy kịch bản & dọn dữ liệu test
Tất cả tài khoản synthetic do k6 tạo đều dùng định dạng `k6_*@example.test`, và dữ liệu câu hỏi seed tạm cho `TC-PERF-002` đều có tiền tố `[K6-PERF-SEED]` để dọn sạch 100% sau khi chạy xong.

```powershell
$env:BASE_URL = "http://localhost:8080"
$env:COURSE_ID = "1"
$env:EXAM_ID = "227"

k6 run --summary-export=test-evidence/perf-v1.3/tc-perf-001-summary.json tests/perf-k6/tc-perf-002-dashboard.js
k6 run --summary-export=test-evidence/perf-v1.3/tc-perf-002-summary.json tests/perf-k6/tc-perf-003-question-search.js
k6 run --summary-export=test-evidence/perf-v1.3/tc-perf-003-summary.json tests/perf-k6/tc-perf-004-course-exam-paging.js
k6 run --summary-export=test-evidence/perf-v1.3/tc-perf-004-summary.json tests/perf-k6/tc-perf-010-submit-exam.js
k6 run --summary-export=test-evidence/perf-v1.3/tc-perf-005-summary.json tests/perf-k6/tc-perf-013-exam-autosave.js
k6 run --summary-export=test-evidence/perf-v1.3/tc-perf-006-summary.json tests/perf-k6/tc-perf-006-spike.js
k6 run --summary-export=test-evidence/perf-v1.3/tc-perf-007-summary.json tests/perf-k6/tc-perf-007-stress.js
```
