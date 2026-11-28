package com.yitu.review;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 训练 HTTP 契约与持久查询投影集中声明。
 * 浏览器只使用公开投影，
 * 不接触算法状态或未揭晓的答案。
 * 会话是一份有固定成员的题列，
 * 当前题由数据库排序选出。
 * 时间点以带偏移字符串传输，
 * 训练日期和时间点分别建模。
 * 版本字符串跨越 JavaScript 边界而不损失整数精度。
 *
 * 接收模型和响应模型有意分开。
 * 开始参数无法设置自己的已评分数量。
 * 客户端不能选择优先级或替代算法时间。
 * 保存回忆时可只交文本和已有题版本。
 * 响应中的 ID 仅用于后续定位接口。
 * 先前未知卡片状态不从客户端还原。
 * 持久状态的快照行包含当前安排版本。
 * 它可以证明评分仍针对最初选中的问答。
 * 结果回包可以直接从早先的日志还原。
 * 它与后来更新的进度相互独立。
 */
final class ReviewData {
    /** 四种选卡模式共用同一个额度入口。 */
    enum Mode { SMART, DUE, MIX, SINGLE }
    /** ACTIVE 是唯一允许处理新动作的状态。 */
    enum Status { ACTIVE, COMPLETED, ENDED, EXPIRED }
    /**
     * 首次跳过先延后，
     * 随后被选作当前题时允许继续回忆。
     */
    enum State { RECALL, REVEALED, DEFERRED, GRADED, SKIPPED }

    /** 开始训练的界面请求。单卡模式的 ID 由独立字段提供。 */
    record Start(@NotNull Mode mode, @NotNull @Min(1) @Max(100) Integer limit, UUID cardId) {}
    /** 只涉及题目状态的动作仍携带版本。 */
    record Version(@NotBlank @Pattern(regexp = "[1-9][0-9]{0,17}") String version) {}
    /** 回忆允许空白，代表用户可以先进行脑内回忆。 */
    record Recall(@Pattern(regexp = "[1-9][0-9]{0,17}") @NotBlank String version,
            @NotNull @Size(max = 8000) String text) {}
    /**
     * 非空实践才进入统计，
     * 编辑已经存在的记录不会增加计数。
     */
    record Practice(@Pattern(regexp = "[1-9][0-9]{0,17}") @NotBlank String version,
            @NotBlank @Size(max = 8000) String text) {}
    /** 等级枚举复用已锁定的 FSRS 顺序和数值映射。 */
    record Grade(@Pattern(regexp = "[1-9][0-9]{0,17}") @NotBlank String version,
            @NotNull io.github.openspacedrepetition.Rating rating) {}

    /** 已评分量与新学习量来自真实评分日志。 */
    /**
     * 两个数字来自同一半开区间。
     * graded 是每次持久的评分。
     * fresh 只计学习周期首次评分。
     * 题目跳过和会话结束不在这里计量。
     */
    record Usage(int graded, int fresh) {}
    /** 时区日内额度与各类可选题数用于前端预览。 */
    // 随机巩固的可选数排除尚未走到下一步的学习和重学卡。
    // learned 继续表示所有曾评分卡片，供空状态区分已有知识与空库。
    record Plan(int dailyLimit, int newLimit, int graded, int fresh, int remaining, int remainingNew,
            int due, int learned, int mixEligible, int newCards) {}
    /** 卡片与排期的快照版本在创建队列时冻结。 */
    /**
     * 选卡时读取所属卡和实时排期。
     * 这是加入会话前最后一次获取版本。
     * 两类版本都能独立发生变化。
     * 列别名应明确区分卡片与调度行。
     * 新卡标记只由持久状态推断。
     */
    record Candidate(UUID id, long cardVersion, long scheduleVersion, int generation, boolean fresh) {}
    /** 数据库的会话投影含初始本地日期与时区。 */
    record Session(UUID id, Mode mode, int requestedLimit, Status status, LocalDate trainingDay,
            String zoneId, String hash, OffsetDateTime startedAt) {}
    /**
     * 流程只统计已评分或明确跳过的题，
     * 延后的题仍在当前队列。
     */
    record Progress(int total, int graded, int skipped, Status status) {}

    /**
     * 服务端内部的当前题投影。
     * 训练阶段会检查快照与实时版本，
     * 并据此组装公开字段。
     * 完整答复只在揭晓以后允许序列化。
     */
    record Item(UUID id, UUID cardId, int ordinal, State state, long cardVersion, long scheduleVersion,
            int generation, boolean hintUsed, String recall, int skipCount, String version,
            String title, String question, String category, String type, String answer, String mnemonic,
            String practiceScene, UUID imageId, boolean archived, long latestCardVersion, long latestScheduleVersion,
            String practice) {
        /** 归档和实时版本变化都视为旧问题快照。 */
        boolean stale() {
            return archived || latestCardVersion != cardVersion || latestScheduleVersion != scheduleVersion;
        }
    }
    /** 回忆阶段只返回问题和允许展示的上下文。 */
    /**
     * 回忆投影可有用户已经输入的文本。
     * 它不包含知识库原文和参考答案。
     * 提示也只有明确请求才可见。
     * 第一次跳过后仍可恢复回忆。
     * 图片资源地址等到揭晓才会提供。
     * 失效提示可以取代公开题目。
     */
    record Question(UUID id, UUID cardId, String question, String category, String memoryType, String recall,
            boolean hintUsed, String hint, int skipCount, String version, boolean stale, Reveal reveal) {}
    /** 揭晓后给出答案、辅助联想和已持久化的实践。 */
    record Reveal(String answer, String mnemonic, String practiceScene, UUID imageId, String practice) {}
    /**
     * 刷新后无需客户端提供题目位置，
     * 会话和当前题一同恢复。
     */
    record View(UUID id, Mode mode, int requestedLimit, Progress progress, Question current) {}
    /**
     * 评分的可重放收据，
     * 复用该次处理时的会话进度与调度版本。
     */
    /**
     * 评分可以先成功提交后因为断线未送达。
     * 重试仍返回第一次评分使用的安排版本。
     * 其中的进度限定为评分当时的整体进度。
     * 客户端若需要当前队首，应另读会话。
     * 历史收据没有私人的补充问答。
     */
    record GradeResult(UUID reviewId, io.github.openspacedrepetition.Rating rating, OffsetDateTime reviewedAt,
            OffsetDateTime nextDueAt, String scheduleVersion, Progress progress) {}
    /** 根据所有者和请求键检索首次提交的精确回包。 */
    record Receipt(String hash, String response) {}
    /** 评分算法读取这份序列化状态，并检查代与版本。 */
    record Schedule(String state, String payload, int generation, long version) {}
    /**
     * 禁止把库对象直接暴露到 API，
     * 同时为日志记录参数留出稳定字段。
     */
    record Decision(String after, String libraryLog, String state, OffsetDateTime due, double stability,
            double difficulty, Integer step, Double retrievability, boolean lapse) {}
}
