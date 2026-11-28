-- 保留成品主键及历史引用，删除后的记录必须同时退出所有活跃选卡查询。
ALTER TABLE knowledge_card ADD COLUMN deleted_at timestamptz;
ALTER TABLE knowledge_card ADD CONSTRAINT knowledge_card_deleted_requires_archive
    CHECK (deleted_at IS NULL OR archived);
