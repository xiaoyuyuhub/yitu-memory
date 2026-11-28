package com.yitu.review;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.openspacedrepetition.Card;
import io.github.openspacedrepetition.Rating;
import io.github.openspacedrepetition.Scheduler;
import io.github.openspacedrepetition.State;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/**
 * 用固定时间和确定的首轮间隔验证锁定的库。
 * 各组数据的预期取自 FSRS-6 默认步长和固定参数，不依赖测试机器日期。
 */
class FsrsCompatibilityTest {
    private static final Instant NOW = Instant.parse("2026-11-22T08:00:00Z");
    private final Scheduler scheduler = Scheduler.builder().enableFuzzing(false).build();

    @Test
    void fourRatingsHaveExpectedInitialStepAndStability() {
        assertFirstReview(Rating.AGAIN, Duration.ofMinutes(1), State.LEARNING, 0.2172);
        assertFirstReview(Rating.HARD, Duration.ofSeconds(330), State.LEARNING, 1.1771);
        assertFirstReview(Rating.GOOD, Duration.ofMinutes(10), State.LEARNING, 3.2602);
        assertFirstReview(Rating.EASY, Duration.ofDays(16), State.REVIEW, 16.1507);
    }

    @Test
    void persistedCardCanReplaySameDayLearningAndRelearning() {
        var first = scheduler.reviewCard(newCard(), Rating.GOOD, NOW);
        Card restored = Card.fromJson(first.card().toJson());
        assertThat(restored.getDue()).isEqualTo(NOW.plusSeconds(600));
        assertThat(restored.getLastReview()).isEqualTo(NOW);

        var second = scheduler.reviewCard(restored, Rating.GOOD, restored.getDue());
        assertThat(second.card().getState()).isEqualTo(State.REVIEW);
        assertThat(second.card().getLastReview()).isEqualTo(restored.getDue());
        assertThat(scheduler.getCardRetrievability(second.card(), second.card().getLastReview())).isEqualTo(1);

        var lapse = scheduler.reviewCard(second.card(), Rating.AGAIN, second.card().getDue());
        assertThat(lapse.card().getState()).isEqualTo(State.RELEARNING);
        assertThat(lapse.card().getDue()).isEqualTo(second.card().getDue().plusSeconds(600));
        assertThat(Card.fromJson(lapse.card().toJson()).getLastReview()).isEqualTo(second.card().getDue());
    }

    private void assertFirstReview(Rating rating, Duration interval, State state, double stability) {
        var result = scheduler.reviewCard(newCard(), rating, NOW);
        assertThat(result.card().getDue()).isEqualTo(NOW.plus(interval));
        assertThat(result.card().getLastReview()).isEqualTo(NOW);
        assertThat(result.card().getState()).isEqualTo(state);
        assertThat(result.card().getStability()).isEqualTo(stability);
    }

    private Card newCard() {
        // 显式提供 ID 与到期时间，绕过库 Builder 的两个系统时钟默认值。
        return Card.builder().cardId(1).due(NOW).build();
    }
}
