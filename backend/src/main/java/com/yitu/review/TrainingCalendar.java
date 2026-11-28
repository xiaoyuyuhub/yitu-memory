package com.yitu.review;

import com.yitu.settings.SettingsService.Settings;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 用户日历与绝对时点之间的转换。
 * 训练及统计都以半开区间表达自然日，
 * 次日零点不计入今日。
 * 直接用 ZoneId 求本地零点，
 * 支持夏令时导致的非二十四小时日。
 * 该对象固定一次读取的时间，
 * 保证单个请求内跨越午夜也采用同一口径。
 *
 * 时点使用 UTC 储存和传递。
 * 计算日期必须同时携带实际用户时区。
 * 设置中的区域时区可表达夏令时。
 * 不能将二十四小时当作按天推进。
 * 午夜先计算本地日期再转回时点。
 * 当前日从今日零点开始。
 * 区间结束是次日第一瞬间。
 * 这个边界不会重复包含午夜评分。
 * 每次训练指令固定一个时点。
 * 复习算法也收到该时点的精确值。
 * 统计读取可以晚于评分指令。
 * 它因此看到已经提交的进度。
 * 跨天时读取会话会按同一日历核对。
 * 时区被修改后重新创建队列。
 */
public record TrainingCalendar(OffsetDateTime now, LocalDate day, ZoneId zone) {
    /**
     * 时区来自设置，
     * 时钟由框架注入以便验证定时边界。
     */
    public static TrainingCalendar at(Settings settings, Clock clock) {
        ZoneId zone = ZoneId.of(settings.zoneId());
        OffsetDateTime now = OffsetDateTime.now(clock);
        return new TrainingCalendar(now, now.atZoneSameInstant(zone).toLocalDate(), zone);
    }

    /**
     * 由用户日历日期反向求绝对时点，
     * 数据库无需猜测时区别名。
     */
    public OffsetDateTime startOf(LocalDate date) {
        return date.atStartOfDay(zone).toOffsetDateTime();
    }
}
