-- S1 的业务表按实施方案建立，原有账号迁移保持独立。
CREATE TABLE user_settings (
  owner_id uuid PRIMARY KEY REFERENCES app_user(id),
  daily_limit int NOT NULL DEFAULT 8 CHECK(daily_limit BETWEEN 1 AND 100),
  new_limit int NOT NULL DEFAULT 3 CHECK(new_limit BETWEEN 0 AND 30 AND new_limit<=daily_limit),
  desired_retention numeric(3,2) NOT NULL DEFAULT .90 CHECK(desired_retention IN (.85,.90,.95)),
  zone_id varchar(80) NOT NULL DEFAULT 'Asia/Shanghai',
  ai_enabled boolean NOT NULL DEFAULT true,
  version bigint NOT NULL DEFAULT 1, updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE asset (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  kind varchar(24) NOT NULL CHECK(kind IN ('IMAGE','SVG','GLB','PREVIEW')),
  mime varchar(100) NOT NULL, original_name varchar(255) NOT NULL,
  storage_key varchar(255) NOT NULL UNIQUE, sha256 char(64) NOT NULL,
  byte_size bigint NOT NULL CHECK(byte_size>0),
  width int, height int, preview_asset_id uuid,
  status varchar(16) NOT NULL CHECK(status IN ('STAGING','READY','DELETING')),
  created_at timestamptz NOT NULL DEFAULT now(), UNIQUE(owner_id,id),
  FOREIGN KEY(owner_id,preview_asset_id) REFERENCES asset(owner_id,id)
);
CREATE INDEX ix_asset_hash ON asset(owner_id,sha256,kind);
CREATE TABLE note (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  title varchar(200) NOT NULL CHECK(length(trim(title))>0),
  original text NOT NULL CHECK(length(trim(original))>0), category varchar(200) NOT NULL DEFAULT '',
  requested_type varchar(16) NOT NULL CHECK(requested_type IN ('AUTO','CONCEPT','SEQUENCE','SCENARIO','HABIT','PRINCIPLE')),
  allow_ai boolean NOT NULL DEFAULT true,
  status varchar(16) NOT NULL CHECK(status IN ('INBOX','PROCESSING','REVIEW_READY','CONVERTED','DELETED')),
  create_key uuid NOT NULL, create_hash char(64) NOT NULL, version bigint NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(owner_id,id), UNIQUE(owner_id,create_key)
);
CREATE INDEX ix_note_list ON note(owner_id,status,updated_at DESC);
CREATE TABLE note_draft (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, note_id uuid NOT NULL UNIQUE,
  source_note_version bigint NOT NULL, title varchar(200) NOT NULL,
  category varchar(200) NOT NULL DEFAULT '',
  memory_type varchar(16) NOT NULL CHECK(memory_type IN ('CONCEPT','SEQUENCE','SCENARIO','HABIT','PRINCIPLE')),
  question text NOT NULL DEFAULT '', answer text NOT NULL DEFAULT '',
  mnemonic text NOT NULL DEFAULT '', practice_scene text NOT NULL DEFAULT '',
  visual_scene text NOT NULL DEFAULT '', visual_prompt text NOT NULL DEFAULT '',
  visual_asset_id uuid, visual_source varchar(16) NOT NULL DEFAULT 'NONE' CHECK(visual_source IN ('NONE','DEEPSEEK_SVG','UPLOAD','LEGACY_SVG')),
  warnings jsonb NOT NULL DEFAULT '[]', origin varchar(16) NOT NULL CHECK(origin IN ('MANUAL','AI')),
  version bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(), UNIQUE(owner_id,id),
  FOREIGN KEY(owner_id,note_id) REFERENCES note(owner_id,id),
  FOREIGN KEY(owner_id,visual_asset_id) REFERENCES asset(owner_id,id),
  CHECK((visual_source='NONE')=(visual_asset_id IS NULL))
);
CREATE TABLE knowledge_card (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  source_note_id uuid UNIQUE, title varchar(200) NOT NULL CHECK(length(trim(title))>0),
  original text NOT NULL CHECK(length(trim(original))>0), category varchar(200) NOT NULL DEFAULT '',
  memory_type varchar(16) NOT NULL CHECK(memory_type IN ('CONCEPT','SEQUENCE','SCENARIO','HABIT','PRINCIPLE')),
  question text NOT NULL CHECK(length(trim(question))>0), answer text NOT NULL CHECK(length(trim(answer))>0),
  mnemonic text NOT NULL DEFAULT '', practice_scene text NOT NULL DEFAULT '',
  visual_scene text NOT NULL DEFAULT '', visual_prompt text NOT NULL DEFAULT '',
  visual_asset_id uuid, visual_source varchar(16) NOT NULL DEFAULT 'NONE' CHECK(visual_source IN ('NONE','DEEPSEEK_SVG','UPLOAD','LEGACY_SVG')),
  allow_ai boolean NOT NULL DEFAULT true, archived boolean NOT NULL DEFAULT false,
  version bigint NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(owner_id,id), FOREIGN KEY(owner_id,source_note_id) REFERENCES note(owner_id,id),
  FOREIGN KEY(owner_id,visual_asset_id) REFERENCES asset(owner_id,id),
  CHECK((visual_source='NONE')=(visual_asset_id IS NULL))
);
CREATE INDEX ix_card_list ON knowledge_card(owner_id,archived,memory_type,updated_at DESC);
CREATE TABLE card_schedule (
  card_id uuid PRIMARY KEY, owner_id uuid NOT NULL, generation int NOT NULL DEFAULT 1 CHECK(generation>0),
  algorithm varchar(32) NOT NULL, library_version varchar(40) NOT NULL,
  policy_version varchar(80) NOT NULL, scheduler_state jsonb NOT NULL,
  state varchar(16) NOT NULL CHECK(state IN ('NEW','LEARNING','REVIEW','RELEARNING')),
  due_at timestamptz NOT NULL, last_review_at timestamptz,
  stability double precision, difficulty double precision, step int,
  review_count int NOT NULL DEFAULT 0 CHECK(review_count>=0),
  lapse_count int NOT NULL DEFAULT 0 CHECK(lapse_count>=0),
  version bigint NOT NULL DEFAULT 1, updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id)
);
CREATE INDEX ix_schedule_due ON card_schedule(owner_id,due_at,card_id);

INSERT INTO user_settings (owner_id) SELECT id FROM app_user ON CONFLICT DO NOTHING;

-- 一个草稿只能成功确认一次，保留原命令用于响应丢失后的重放。
ALTER TABLE note_draft ADD COLUMN confirmation_key uuid;
ALTER TABLE note_draft ADD COLUMN confirmed_draft_version bigint;
CREATE UNIQUE INDEX ux_draft_confirm_key ON note_draft(owner_id, confirmation_key)
    WHERE confirmation_key IS NOT NULL;
