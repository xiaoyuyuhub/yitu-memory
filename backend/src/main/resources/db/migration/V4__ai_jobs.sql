-- 持久队列、租约与结果引用。
CREATE TABLE ai_job (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  note_id uuid, draft_id uuid, card_id uuid, parent_job_id uuid,
  kind varchar(12) NOT NULL CHECK(kind IN ('ANALYZE','SVG')),
  status varchar(16) NOT NULL CHECK(status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED','CANCELLED')),
  phase varchar(32) NOT NULL, request_key uuid NOT NULL, target_version bigint NOT NULL,
  input_snapshot jsonb NOT NULL, input_hash char(64) NOT NULL,
  prompt_version varchar(40) NOT NULL, requested_model varchar(100) NOT NULL, actual_model varchar(100),
  attempt int NOT NULL DEFAULT 0, next_attempt_at timestamptz NOT NULL DEFAULT now(),
  lease_token uuid, lease_until timestamptz, result_asset_id uuid, result_draft_id uuid, attempt_in_cycle int NOT NULL DEFAULT 0,
  error_code varchar(60), safe_error varchar(400), input_tokens bigint, output_tokens bigint,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(), finished_at timestamptz,
  UNIQUE(owner_id,id), UNIQUE(owner_id,request_key), UNIQUE(parent_job_id,kind),
  FOREIGN KEY(owner_id,note_id) REFERENCES note(owner_id,id),
  FOREIGN KEY(owner_id,draft_id) REFERENCES note_draft(owner_id,id),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id),
  FOREIGN KEY(owner_id,parent_job_id) REFERENCES ai_job(owner_id,id),
  FOREIGN KEY(owner_id,result_draft_id) REFERENCES note_draft(owner_id,id),
  FOREIGN KEY(owner_id,result_asset_id) REFERENCES asset(owner_id,id),
  CHECK((kind='ANALYZE' AND note_id IS NOT NULL AND card_id IS NULL)
     OR (kind='SVG' AND ((draft_id IS NOT NULL AND card_id IS NULL) OR (card_id IS NOT NULL AND draft_id IS NULL))))
);
CREATE INDEX ix_job_claim ON ai_job(status,next_attempt_at,created_at);
CREATE INDEX ix_job_note ON ai_job(owner_id,note_id,created_at DESC);
CREATE INDEX ix_job_card ON ai_job(owner_id,card_id,created_at DESC);
