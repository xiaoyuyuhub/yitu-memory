-- 原型评分缺少算法状态，单独约束正式评分所需的快照。
ALTER TABLE review_log
  ALTER COLUMN question_snapshot DROP NOT NULL,
  ALTER COLUMN answer_snapshot DROP NOT NULL,
  ALTER COLUMN policy_snapshot DROP NOT NULL,
  ALTER COLUMN state_before DROP NOT NULL,
  ALTER COLUMN state_after DROP NOT NULL,
  ALTER COLUMN library_review_log DROP NOT NULL,
  ALTER COLUMN next_due_at DROP NOT NULL,
  ADD CONSTRAINT ck_native_review_snapshot CHECK (
    source <> 'NATIVE' OR (question_snapshot IS NOT NULL AND answer_snapshot IS NOT NULL
      AND policy_snapshot IS NOT NULL AND state_before IS NOT NULL AND state_after IS NOT NULL
      AND library_review_log IS NOT NULL AND next_due_at IS NOT NULL)
  );
