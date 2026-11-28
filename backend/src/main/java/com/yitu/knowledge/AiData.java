package com.yitu.knowledge;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 持久任务的内部记录和对外投影。
 * 输入快照和租约从不出现在 API 中。
 *
 * HTTP 输出与持久记录有明确切面。
 * 状态界面不需要模型提示词。
 * 任务网络执行依据冻结的输入快照。
 * 目标可能是原文、手工稿或成品。
 * 用户是否允许发送由当前记录复核。
 * 输出只提取已约定字段。
 * 模型输出不能选取其他任务目标。
 * 模型输出也不会改变卡片权限。
 * 图像任务输出还须经过独立清理。
 * 最终 API 只给可打开的资源标识。
 */
final class AiData {
    /** 知识整理与绘图调用独立提交，可分别重试。 */
    enum Kind { ANALYZE, SVG }
    /** 目标类型决定版本与内容从哪张表读取。 */
    enum Target { NOTE, DRAFT, CARD }
    /** 只有排队和处理中属于未结束活动。 */
    enum Status { QUEUED, RUNNING, SUCCEEDED, FAILED, CANCELLED }

    /** 用户仅在发起分析时选择确认后是否继续绘图。 */
    record Options(boolean autoVisual) {}
    /**
     * 保存后的源文快照，
     * 用户改变源文时旧请求不能覆盖。
     */
    record Input(String title, String original, String category, String type, String question,
            String answer, String mnemonic, String visualScene, String visualPrompt, String referenceVersion, boolean autoVisual) {}
    /**
     * 只取模型允许控制的文本字段，
     * 不使用它给出的标识或权限。
     */
    record Suggestion(String title, String category, KnowledgeData.Type memoryType, String question,
            String answer, String mnemonic, String practiceScene, String visualScene, String visualPrompt) {}
    /** 矢量结果必须再经服务端清理。 */
    record Drawing(String svg) {}

    /** 持久任务含输入、目标版本及当前领取凭据。 */
    record Job(UUID id, UUID owner, UUID noteId, UUID draftId, UUID cardId, UUID parentId, Kind kind,
            Status status, long version, String snapshot, String hash, String model,
            int attempt, int cycle, UUID lease, UUID resultDraft, UUID resultAsset,
            String error, String message, OffsetDateTime updatedAt) {}
    /**
     * 配置和用户偏好分别解释给页面。
     * 配置就绪只表示可以尝试，实时调用结果由任务报告。
     */
    enum AvailabilityReason { READY, SETTINGS_DISABLED, SERVER_NOT_CONFIGURED }

    /**
     * 保留布尔字段兼容现有调用方。
     * 原因只暴露状态，不返回密钥、服务地址或提供商原始异常。
     */
    record Availability(boolean available, AvailabilityReason reason) {}

    /** API 只公开进度及用户能打开的资源标识。 */
    record View(UUID id, Kind kind, Status status, int attempt, UUID resultDraftId, UUID resultAssetId,
            String errorCode, String message, OffsetDateTime updatedAt) {}
    /** 发送前与写回前都要核对同一目标的许可及版本。 */
    /**
     * 这是可比较的业务快照。
     * 调用方必须先核实对象仍有效。
     * 稿件的来源笔记权限也要满足。
     * 数据只包含渲染与加工需要的字段。
     * 形成后由服务再次和持久版本比较。
     */
    record Source(UUID noteId, UUID draftId, UUID cardId, long version, boolean allowed, Input input) {}
    /**
     * 图库只呈现仍关联的稿件与正式卡，
     * 图片字节走资源接口。
     */
    record Visual(UUID assetId, UUID cardId, UUID noteId, String title, String source, String mime) {}
    /**
     * 视觉摘要来自已保存结果，
     * 不归模型请求时临时生成。
     */
    record VisualHint(String scene, String prompt) {}
    /**
     * 模型响应只交给内部执行链，
     * 不记录完整响应正文。
     */
    record Result<T>(T value, String model, Integer inputTokens, Integer outputTokens) {}
}
