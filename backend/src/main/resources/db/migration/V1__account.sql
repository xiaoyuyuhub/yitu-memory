-- 账号口令始终以应用生成的 Argon2id 哈希存储。UUID 后续作为用户数据归属的外键。
CREATE TABLE app_user (
    id uuid PRIMARY KEY,
    username varchar(64) NOT NULL UNIQUE,
    password_hash text NOT NULL,
    auth_version integer NOT NULL DEFAULT 1,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);

-- 单用户版允许已初始化的账号在重启后继续使用，同时防止两个启动进程分别创建账号。
CREATE UNIQUE INDEX ux_app_user_singleton ON app_user ((true));
