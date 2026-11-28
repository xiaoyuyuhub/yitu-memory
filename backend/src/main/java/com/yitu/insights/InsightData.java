package com.yitu.insights;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 分析层只表达观测指标，
 * 不向浏览器暴露 FSRS 内部状态。
 * 训练统计按 review_log 计分，
 * 未来预测按已持久的 due_at 计数。
 * 独立准确率无样本时返回 null，
 * 而不是把空库当作零分。
 */
final class InsightData {
    /** 活跃卡片与累计历史依据不同，归档不删历史。 */
    record Summary(int activeCards, int due, int todayGraded, int totalReviews,
            int practices, BigDecimal independentAccuracy) {}
    /**
     * 趋势补零由 SQL 生成，
     * 单次查询保证完整且有序日期轴。
     */
    record DayCount(LocalDate day, int count) {}
    /** 待巩固卡按实际到期、遗忘和难度展示。 */
    record WeakCard(UUID id, String title, int lapseCount, Double difficulty, OffsetDateTime dueAt) {}
    /**
     * 卡片的评分历史跨 generation 可查，
     * 有绝对时点与真实等级。
     * 原型迁移保留来源，前端可标出算法历史边界。
     */
    record CardReview(UUID id, int generation, int rating, boolean hintUsed, String recall,
            String question, String answer, OffsetDateTime reviewedAt, OffsetDateTime nextDueAt, String source) {}
    /**
     * 实践是用户实际保存的文本，
     * 后续修订仍属于同一记录。
     */
    record CardPractice(UUID id, String kind, String content, OffsetDateTime updatedAt) {}
}
