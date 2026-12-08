ALTER TABLE ai_usage_logs DROP CONSTRAINT IF EXISTS chk_ai_purpose;
ALTER TABLE ai_usage_logs ADD CONSTRAINT chk_ai_purpose CHECK (purpose IN (
    'EXPLANATION', 'ESSAY_GRADING', 'QUIZ_GENERATION', 'SMART_PRACTICE',
    'RECOMMENDATION', 'WEAKNESS_REPORT', 'FLASHCARD_GENERATE', 'EXAM_GEN'
));

UPDATE ai_usage_logs l
SET billing_source = 'MANAGER'
FROM users u
WHERE l.user_id = u.user_id AND u.role_name = 'COURSE_MANAGER'
  AND l.purpose = 'EXAM_GEN' AND l.billing_source IS NULL;
