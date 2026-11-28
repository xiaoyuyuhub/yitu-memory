-- S4 场景、物件及两步布局导入。
CREATE TABLE palace_scene (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL UNIQUE REFERENCES app_user(id),
  title varchar(150) NOT NULL, base_layout_version varchar(40) NOT NULL,
  revision bigint NOT NULL DEFAULT 1, grid_snap boolean NOT NULL DEFAULT true,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(owner_id,id)
);
CREATE TABLE palace_object (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, scene_id uuid NOT NULL,
  ordinal int NOT NULL DEFAULT 0 CHECK (ordinal >= 0),
  kind varchar(24) NOT NULL, name varchar(150) NOT NULL, text_content text NOT NULL DEFAULT '',
  x double precision NOT NULL, y double precision NOT NULL, z double precision NOT NULL,
  rotation_y_degrees double precision NOT NULL, scale double precision NOT NULL CHECK(scale BETWEEN .05 AND 10),
  width double precision CHECK(width BETWEEN .1 AND 5), height double precision CHECK(height BETWEEN .1 AND 5),
  color char(7), anchor varchar(12) NOT NULL CHECK(anchor IN ('FLOOR','CENTER')),
  hidden boolean NOT NULL DEFAULT false, locked boolean NOT NULL DEFAULT false,
  asset_id uuid, knowledge_card_id uuid,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY(owner_id,scene_id) REFERENCES palace_scene(owner_id,id),
  FOREIGN KEY(owner_id,asset_id) REFERENCES asset(owner_id,id),
  FOREIGN KEY(owner_id,knowledge_card_id) REFERENCES knowledge_card(owner_id,id),
  CHECK(x BETWEEN -1000 AND 1000 AND y BETWEEN -1000 AND 1000 AND z BETWEEN -1000 AND 1000),
  CHECK(rotation_y_degrees BETWEEN -360 AND 360)
);
CREATE INDEX ix_palace_objects ON palace_object(scene_id);
CREATE TABLE import_job (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  kind varchar(20) NOT NULL CHECK(kind IN ('FULL_BACKUP','PALACE_LAYOUT')),
  status varchar(16) NOT NULL CHECK(status IN ('VALIDATED','APPLYING','SUCCEEDED','FAILED','EXPIRED')),
  content_hash char(64) NOT NULL, staging_key varchar(255) NOT NULL,
  report jsonb NOT NULL, target_revision bigint, expires_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
