package com.yitu.review;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 评分与统计共享 UTC 时钟。
 * 用户所在时区由日历层应用，
 * 系统默认时区不参与训练额度计算。
 */
@Configuration
class ReviewConfiguration {
    /**
     * 测试可以提供可推进的 Clock，
     * 避免为午夜或复习步骤等待现实时间。
     */
    @Bean
    Clock trainingClock() {
        return Clock.systemUTC();
    }
}
