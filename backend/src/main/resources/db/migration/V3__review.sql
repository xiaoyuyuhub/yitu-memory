-- S2 训练会话、队列、评分与实践。
CREATE TABLE training_session (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  create_key uuid NOT NULL, create_hash char(64) NOT NULL, mode varchar(16) NOT NULL CHECK(mode IN ('SMART','DUE','MIX','SINGLE')),
  training_day date NOT NULL, zone_id varchar(80) NOT NULL,
  requested_limit int NOT NULL CHECK(requested_limit BETWEEN 1 AND 100),
  status varchar(16) NOT NULL CHECK(status IN ('ACTIVE','COMPLETED','ENDED','EXPIRED')),
  version bigint NOT NULL DEFAULT 1, started_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(), ended_at timestamptz,
  UNIQUE(owner_id,id), UNIQUE(owner_id,create_key)
);
CREATE UNIQUE INDEX ux_session_active ON training_session(owner_id) WHERE status='ACTIVE';
CREATE TABLE training_item (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, session_id uuid NOT NULL, card_id uuid NOT NULL,
  ordinal int NOT NULL CHECK(ordinal>=0),
  state varchar(16) NOT NULL CHECK(state IN ('RECALL','REVEALED','DEFERRED','GRADED','SKIPPED')),
  card_version bigint NOT NULL, schedule_version bigint NOT NULL, generation int NOT NULL,
  hint_used boolean NOT NULL DEFAULT false, revealed_at timestamptz,
  recall_text text NOT NULL DEFAULT '', skip_count int NOT NULL DEFAULT 0 CHECK(skip_count BETWEEN 0 AND 2),
  version bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(owner_id,id), UNIQUE(session_id,card_id), UNIQUE(session_id,ordinal),
  FOREIGN KEY(owner_id,session_id) REFERENCES training_session(owner_id,id),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id)
);
CREATE INDEX ix_item_queue ON training_item(session_id,ordinal);
CREATE TABLE review_log (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, item_id uuid UNIQUE,
  card_id uuid NOT NULL, generation int NOT NULL, rating smallint NOT NULL CHECK(rating BETWEEN 1 AND 4),
  request_key uuid NOT NULL, request_hash char(64) NOT NULL, reviewed_at timestamptz NOT NULL,
  first_review boolean NOT NULL DEFAULT false, hint_used boolean NOT NULL,
  recall_text text NOT NULL DEFAULT '', question_snapshot text NOT NULL, answer_snapshot text NOT NULL,
  prior_retrievability double precision CHECK(prior_retrievability BETWEEN 0 AND 1),
  algorithm varchar(32) NOT NULL, library_version varchar(40) NOT NULL,
  policy_snapshot jsonb NOT NULL, state_before jsonb NOT NULL, state_after jsonb NOT NULL,
  library_review_log jsonb NOT NULL, next_due_at timestamptz NOT NULL,
  -- 原始成功回包单独保存，重试不会读到后续改变的会话进度。
  grade_response jsonb,
  source varchar(16) NOT NULL DEFAULT 'NATIVE' CHECK(source IN ('NATIVE','LEGACY')),
  UNIQUE(owner_id,id), UNIQUE(owner_id,request_key),
  FOREIGN KEY(owner_id,item_id) REFERENCES training_item(owner_id,id),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id),
  CHECK((source='NATIVE' AND item_id IS NOT NULL) OR (source='LEGACY' AND item_id IS NULL))
);
CREATE INDEX ix_review_time ON review_log(owner_id,reviewed_at);
CREATE INDEX ix_review_card ON review_log(card_id,generation,reviewed_at);
CREATE UNIQUE INDEX ux_first_review ON review_log(card_id,generation) WHERE first_review;
CREATE TABLE practice_log (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, item_id uuid UNIQUE, card_id uuid NOT NULL,
  kind varchar(16) NOT NULL CHECK(kind IN ('ACTION','SCENARIO','TRANSFER')),
  content text NOT NULL CHECK(length(trim(content))>0),
  version bigint NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY(owner_id,item_id) REFERENCES training_item(owner_id,id),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id)
);
