package com.yitu.knowledge;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 收集、加工和卡片的接口类型。
 * 原文与加工内容分别保存，
 * 使手工编辑过程可以恢复，
 * 也使确认后的卡片能够独立维护。
 * 选项沿用正式记忆类型，自动分类只出现在收集箱。
 *
 * 这里把同一流程的协议集中在一个文件。
 * 每种结构字段都有明确的 Java 类型。
 * 状态枚举与迁移中的 CHECK 一起演进。
 * DTO 不暴露可写的 owner 字段。
 * 所有者在 HTTP 安全上下文中解析。
 * 还有几类刻意独立的生命周期值。
 * 源文版本识别审核所用原始内容。
 * 稿件版本识别用户已经保存的具体问答。
 * 卡片版本处理入库以后自己的编辑。
 * 同一查询可以关联这些版本但不能混用。
 * 版本序列化成字符串，浏览器按值回传。
 * 上传字段采用资源 UUID，路径由服务器决定。
 * 备份或迁移会使用持久关系而非页面快照。
 */
final class KnowledgeData {
    /**
     * 收集箱允许 AUTO，
     * 草稿与成品必须选用五种业务类型之一。
     */
    enum Type { AUTO, CONCEPT, SEQUENCE, SCENARIO, HABIT, PRINCIPLE }
    /**
     * 正式表同时为后续 AI 状态留位；
     * S1 只推进人工流程。
     */
    enum NoteStatus { INBOX, PROCESSING, REVIEW_READY, CONVERTED, DELETED }

    /**
     * 原始记录包含可写版本，
     * 后续草稿保存使用自己的独立版本。
     */
    record Note(UUID id, String title, String original, String category, Type requestedType,
            boolean allowAi, NoteStatus status, String version, OffsetDateTime updatedAt) {}

    /**
     * 加工稿可暂留空问答，
     * 确认入库时再验证内容完整度。
     */
    record Draft(UUID id, UUID noteId, String title, String category, Type memoryType, String question,
            String answer, String mnemonic, String practiceScene, UUID visualAssetId, String version) {}

    /**
     * 卡片详情读取当前排期，
     * 仅展示 S1 已写入的真实 NEW 状态。
     */
    record Card(UUID id, UUID sourceNoteId, String title, String original, String category, Type memoryType,
            String question, String answer, String mnemonic, String practiceScene, UUID visualAssetId,
            boolean allowAi, boolean archived, String version, OffsetDateTime updatedAt, OffsetDateTime dueAt) {}

    /**
     * 单条收集详情装配最近持久的加工稿和已经确认的卡片，
     * 均可为空。
     */
    record NoteDetail(Note note, Draft draft, UUID cardId) {}
    /**
     * 列表让调用方按需加载下一页，
     * 避免每次筛选再执行独立总量统计。
     */
    record Page<T>(List<T> items, int page, boolean hasMore) {}

    /**
     * 仅保存这个 HTTP 请求不会启动模型任务。
     * allowAi 表示
     * 本条知识是否允许在未来显式送往后端模型。
     */
    record NoteWrite(@NotBlank @Size(max = 200) String title, @NotBlank @Size(max = 20000) String original,
            @Size(max = 200) String category, @NotNull Type requestedType, @NotNull Boolean allowAi,
            @Pattern(regexp = "[1-9][0-9]{0,17}") String version) {}

    /**
     * 加工内容的公共写入结构。
     * visualAssetId 为 null 表示清除绑定，
     * 服务层确认引用可读且已经进入 READY 状态。
     *
     * 候选培训字段保持长度约束。
     * 分类可空，持久化时规范化为空字符串。
     * 问题与答案在保存手工稿时可以留空。
     * 确认为成品时二者是必要内容。
     * 联想和应用情景在复习阶段会被独立展示。
     * 这是编辑数据，不能承担计算复习统计的职责。
     */
    record Content(@NotBlank @Size(max = 200) String title, @Size(max = 200) String category,
            @NotNull Type memoryType, @Size(max = 2000) String question, @Size(max = 10000) String answer,
            @Size(max = 4000) String mnemonic, @Size(max = 4000) String practiceScene, UUID visualAssetId) {}

    /**
     * 保存加工稿只提交稿件字段，
     * 不复制原文或单条 AI 权限。
     */
    record DraftWrite(@Valid @NotNull Content content,
            @NotBlank @Pattern(regexp = "[1-9][0-9]{0,17}") String version) {}
    /**
     * 成品可独立修改原文及 AI 权限，
     * 可明确要求启动新的排期周期。
     */
    record CardWrite(@Valid @NotNull Content content, @NotBlank @Size(max = 20000) String original,
            @NotNull Boolean allowAi, boolean resetSchedule,
            @NotBlank @Pattern(regexp = "[1-9][0-9]{0,17}") String version) {}
    /**
     * 确认时带着当前已保存稿件的版本，
     * 防止复制出未审核的新文本。
     */
    record Confirm(@NotBlank @Pattern(regexp = "[1-9][0-9]{0,17}") String version) {}
    /**
     * 归档只改变候选资格，
     * 不删除卡片或其关联数据。
     */
    record Archive(@NotNull Boolean archived,
            @NotBlank @Pattern(regexp = "[1-9][0-9]{0,17}") String version) {}
    /**
     * 重放键和摘要保留在服务内部，
     * 浏览器只得到业务记录。
     */
    record CreateReceipt(UUID id, String createHash) {}
    /**
     * 按草稿维度记录确认的键，
     * 用于超时后的精确重放。
     */
    record Confirmation(UUID key, String version) {}
}
