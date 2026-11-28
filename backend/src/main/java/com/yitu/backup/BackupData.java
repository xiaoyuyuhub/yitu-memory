package com.yitu.backup;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.node.ObjectNode;

/**
 * 备份契约和数据库白名单。
 * 表按外键方向排列，写入从父表开始，删除顺序相反。
 * 账号、会话、任务执行凭据和导入暂存状态不进入正文。
 * 所有者在恢复时取自当前账号，文件路径由服务端重新分配。
 */
final class BackupData {
    /**
     * ZIP 格式版本决定清单应该如何解释，
     * 数据库架构版本决定所需表和列。
     * 应用版本只为用户和运维提供诊断线索，
     * 目标账号的身份和部署配置不在格式中。
     * 后续兼容新版本时需保留明确转换路径，
     * 不能跳过版本检查后用当前表尝试解释旧数据。
     */
    static final int FORMAT = 1;
    // V6 快照没有删除时间；数据库按缺省的空值恢复这些旧卡片。
    static final int OLDEST_SCHEMA = 6;
    // 写出 V7，避免旧应用读取后将已删除成品误当作普通归档。
    static final int SCHEMA = 7;
    static final String APP = "0.1.0";

    /**
     * 只有这些枚举值可作为 SQL 表名。
     * 键用于可重复输出和验证必要标识。
     * 新业务表进入白名单前需核对其引用和敏感列。
     * PostgreSQL 行 JSON 保留数值、日期和算法内部结构。
     */
    enum Table {
        SETTINGS("user_settings", "owner_id"), ASSET("asset", "id"), NOTE("note", "id"),
        DRAFT("note_draft", "id"), CARD("knowledge_card", "id"), SCHEDULE("card_schedule", "card_id"),
        SESSION("training_session", "id"), ITEM("training_item", "id"), REVIEW("review_log", "id"),
        PRACTICE("practice_log", "id"), SCENE("palace_scene", "id"), OBJECT("palace_object", "id");

        /**
         * 表名只在后端固定枚举中定义，
         * 即使上传数据声明同名冲突也不会改变 SQL。
         * 每张表的排序键取它稳定的标识，
         * 设置表用 owner_id 只是决定导出顺序，
         * 所有者列最后从归档移除。
         * 调度表以卡片标识排序，
         * 因为一个学习卡只对应一份当前状态。
         */
        final String relation;
        final String key;

        Table(String relation, String key) {
            this.relation = relation;
            this.key = key;
        }

        /**
         * XML 的动态标识始终来自代码表，而非上传文件内容。
         * XML 生成语句时读取这些属性，
         * 但都是由枚举常量选择。
         * 归档正文以绑定参数传给数据库，
         * 结构和值不会在 SQL 字符串中被展开。
         */
        public String getRelation() { return relation; }
        public String getKey() { return key; }
    }

    /**
     * 布局迁移只更换宫殿及其新媒体。完整快照才覆盖知识和训练。
     * 覆盖范围不是任意 JSON 中的用户参数，
     * 它来自正常 ZIP 或已识别的 V6 格式。
     * 局部布局只影响宫殿两张表，
     * 转换生成的新资源仍可在场景中访问。
     * 完整 ZIP 只覆盖同一所有者的数据，
     * 不会修改账号密码或认证配置。
     */
    enum Scope { FULL, PALACE }
    /**
     * 摘要绑定逻辑条目名与实际字节，磁盘存储键不对外传递。
     * 清单中的长度是未压缩的原始字节数，
     * 因此目标实例可独立重新计算。
     * 摘要编码固定为小写十六进制，
     * 不同系统不依赖本地路径或文件扩展。
     * 实际读出的字节长度另行限制，
     * 先通过清单的值也无法提升配额。
     */
    record Entry(long bytes, String sha256) {}
    /**
     * 归档须同时验证文件总量、计数和格式版本。
     * 记录计数与每张表数组里的元素数一致，
     * 不从表之外的当前数据库状态补齐。
     * 资源数覆盖所有已导出的 READY 行，
     * 包括用户可能在未来重新使用的独立素材。
     * 导出时间使用有偏移的时刻，
     * 不需要各实例处在同一个时区。
     */
    record Manifest(int formatVersion, String appVersion, int schemaVersion, OffsetDateTime exportedAt,
                    Map<String, Integer> records, int resourceCount, Map<String, Entry> files) {}
    /**
     * 完成文件检查后供数据库预检或恢复使用；媒体仅指向受控暂存区。
     * 此内部 DTO 是已经验证格式和磁盘内容的候选，
     * 恢复时仍需数据库验证并分配目标存储键。
     * 媒体映射只包含安全暂存路径，
     * 不把归档自己声称的文件路径返回前端。
     */
    record VerifiedArchive(ObjectNode rows, Map<UUID, Path> media, Manifest manifest) {}
    /**
     * 预检数量与兼容说明来自候选本身，确认时仅使用服务端 UUID。
     * 前端展示数量、过期和迁移兼容说明，
     * 具体覆盖范围由服务保存到凭证。
     * 预检结果无需包含完整知识正文，
     * 用户确认也不必重传 ZIP。
     * 恢复接口只能接受账号自己预检过的编号，
     * 其它上下文不可复用。
     */
    record Preview(UUID id, Scope scope, Map<String, Integer> records, int resourceCount,
                   OffsetDateTime expiresAt, List<String> warnings) {}
    /**
     * 仅返回预备份标识，创建目录或读取文件由账号范围约束。
     * 预备份编号供登录后在设置页面确认保留结果，
     * 请求只会返回到当前的认证用户。
     * 密码与会话数据都不会形成归档行，
     * 恢复成功仍沿用目标自己已有的账号。
     */
    record Restored(UUID recoveryBackupId) {}
    /**
     * 只读投影持久导入凭证，状态记录和备份数据相互独立。
     * 该投影读取短期凭证的持久状态，
     * 状态用于区分待确认和已经提交。
     * 归档整个文件哈希在预检时绑定，
     * 确认时更新部分文件也不能使用旧凭证。
     * 预检报告为内部 JSON，
     * 回读后用明确结构识别作用域。
     */
    record Staged(UUID id, String status, String hash, String report, OffsetDateTime expiresAt) {}
}
