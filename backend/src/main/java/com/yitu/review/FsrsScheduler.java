package com.yitu.review;

import io.github.openspacedrepetition.Card;
import io.github.openspacedrepetition.Rating;
import io.github.openspacedrepetition.Scheduler;
import io.github.openspacedrepetition.State;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * 将 FSRS Java 库与持久状态隔开。
 * 调度只接收业务明确提供的同一个 UTC 时点，
 * 从而不受库默认系统时钟或主机时区影响。
 * 模型参数沿用锁定库的 FSRS-6 默认值。
 *
 * 首次添加卡片只建立初始对象。
 * 实际评分采用已经持久的上次状态。
 * 数据库另存安排版本及学习代。
 * 这些字段属于业务层，不塞进算法对象。
 * 四级评分由锁定发布版的枚举定义。
 * 配置有效性由设置服务提前校验。
 * 日志在每次评分记录实际采用的保持率。
 * 扰动开启时仍可根据种子复现计算。
 * 同一状态在不同使用者之间不共享实例。
 * 算法时间单位为绝对时间而非自然日。
 * 自然日额度的计算在训练日历层。
 */
public final class FsrsScheduler {
    private FsrsScheduler() {}

    /**
     * 新卡的库对象仍使用 LEARNING 作为起始阶段。
     * 数据库用 NEW 区分尚未进行首评的卡。
     * 库内部 ID 仅用于调度对象，
     * 不作为数据库身份。
     * 显式传到期时间和 ID，
     * 避免默认生成逻辑读取本机时钟。
     */
    public static String initialize(UUID card, OffsetDateTime now) {
        return Card.builder().cardId(card.hashCode()).due(now.toInstant()).build().toJson();
    }

    /**
     * 每次评分构造独立调度器，
     * 避免并发请求共享随机状态。
     * 扰动使用题目 ID 导出的确定种子，
     * 持久保存实际结果，
     * 作业重试无需再次调用调度器。
     * 只有已经学过的题才包含评分前可提取率。
     * AGAIN 从 REVIEW 转入重学时增加遗忘计数。
     *
     * 输入记录由同一个评分事务持有。
     * 旧状态不能来自任意浏览器文本。
     * 保持率只接收设置允许的选项。
     * 如果尚未首评则没有可对比历史。
     * 间隔包含分钟学习步长和长期天数。
     * 库返回的状态是持久对象的依据。
     * 结果提取保持足够字段用于筛选。
     * 评分快照保存旧的序列化值。
     * 以后仍可以核对如何得到下次到期。
     */
    static ReviewData.Decision review(ReviewData.Schedule stored, Rating rating, OffsetDateTime now,
            BigDecimal retention, int seed) {
        var scheduler = Scheduler.builder().desiredRetention(retention.doubleValue())
                .enableFuzzing(true).randomSeedNumber(seed).build();
        Card before = Card.fromJson(stored.payload());
        var result = scheduler.reviewCard(before, rating, now.toInstant());
        Card after = result.card();
        Double prior = before.getLastReview() == null ? null
                : scheduler.getCardRetrievability(before, now.toInstant());
        boolean lapse = rating == Rating.AGAIN && before.getState() == State.REVIEW;
        return new ReviewData.Decision(after.toJson(), result.reviewLog().toJson(), after.getState().name(),
                after.getDue().atOffset(ZoneOffset.UTC), after.getStability(), after.getDifficulty(),
                after.getStep(), prior, lapse);
    }

    /**
     * 策略快照与每次评分同一事务持久。
     * 这个版本固定了学习步长、重学步长和最大间隔。
     * 保持率来自本次锁定的设置行，
     * 扰动种子由当前题稳定生成。
     */
    static String policy(BigDecimal retention, int seed) {
        return """
                {"version":"v1","desiredRetention":%s,"learningMinutes":[1,10],
                "relearningMinutes":[10],"maximumDays":36500,"fuzzing":true,"seed":%d}
                """.formatted(retention.toPlainString(), seed);
    }
}
