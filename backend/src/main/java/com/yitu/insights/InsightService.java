package com.yitu.insights;

import static com.yitu.insights.InsightData.*;

import com.yitu.common.web.Api;
import com.yitu.review.TrainingCalendar;
import com.yitu.settings.SettingsService;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * 工作台和效果分析共享同一套指标。
 * SQL 负责数据归属和限量，
 * 服务确定每次请求的用户日历。
 * 统计读取无需预约任何训练份额。
 *
 * 统计与训练消费同一批已提交评分。
 * 单纯揭晓、查看提示或保存实践不算评分。
 * 累计统计含用户仍保有的归档历史。
 * 当前到期条件只看正在使用的已学卡。
 * 卡片学习代变化不影响已有日志所属日期。
 * 服务把区间计算好后再交给数据库筛选。
 * 趋势查询使用真实的时间标签归类。
 * 数据可以用历史评分接口交叉核对。
 * 到期预测只按当前存储的日程分箱。
 * 它不会预估未来评分后如何再次安排。
 */
@Service
class InsightService {
    private final InsightMapper mapper;
    private final SettingsService settings;
    private final Clock clock;

    /** 时间和训练保持相同注入点，支持固定时钟验证。 */
    InsightService(InsightMapper mapper, SettingsService settings, Clock clock) {
        this.mapper = mapper;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * 今日只统计本地当日真实评分，
     * 全历史准确率以未用提示者作分母。
     * 无独立评分时 SQL 返回空值，
     * 避免显示一条虚构百分比。
     *
     * 时间边界和每日训练计划一致。
     * 已用提示的成功评分仍算真实次数。
     * 仅在准确率计算时排除提示。
     * 独立样本中的困难不算正确。
     * 困难仍然进入分母作为有效尝试。
     */
    Summary summary(UUID owner) {
        TrainingCalendar time = calendar(owner);
        return mapper.summary(owner, time.now(), time.startOf(time.day()), time.startOf(time.day().plusDays(1)));
    }

    /**
     * 最近七日包含今日和此前六天；
     * 没有评分的日期补零。
     */
    /**
     * 区间从六日前零点开始。
     * 最后一天包括截至当前已经存在的评分。
     * 数据库按日分组并补缺。
     * 同一响应的日期总是连续七日。
     * 前端不通过数组索引猜测真实日期。
     */
    List<DayCount> trend(UUID owner) {
        TrainingCalendar time = calendar(owner);
        LocalDate start = time.day().minusDays(6);
        return mapper.trend(owner, time.startOf(start), time.startOf(time.day().plusDays(1)), start, time.zone().getId());
    }

    /**
     * 未来七日指从明日起的七个日期，
     * 当前到期由概览展示。
     */
    /**
     * 预测使用明日起第一个自然日。
     * 不在此重复今日已经到期的数值。
     * 归档或者重置为未学习的卡排除。
     * 逐日边界通过真实时区生成。
     * 预测不假设用户一定会按时评分。
     */
    List<DayCount> forecast(UUID owner) {
        TrainingCalendar time = calendar(owner);
        LocalDate start = time.day().plusDays(1);
        return mapper.forecast(owner, time.startOf(start), time.startOf(start.plusDays(7)), start, time.zone().getId());
    }

    /** 真实排期上的今日到期和已遗忘卡可直接定位到卡库。 */
    List<WeakCard> weak(UUID owner) {
        return mapper.weak(owner, calendar(owner).now());
    }

    /** 归档和重置学习代均保留此前评价、快照及到期日。 */
    List<CardReview> reviews(UUID owner, UUID card, int page, int size) {
        requireCard(owner, card);
        return mapper.reviews(owner, card, size, (page - 1L) * size);
    }

    /** 改写已有实践不会增加累计记录量。 */
    List<CardPractice> practices(UUID owner, UUID card, int page, int size) {
        requireCard(owner, card);
        return mapper.practices(owner, card, size, (page - 1L) * size);
    }

    /** 未知卡与不属于当前用户的卡使用同一 404。 */
    private void requireCard(UUID owner, UUID card) {
        if (!mapper.cardExists(owner, card)) throw Api.missing();
    }

    /**
     * 用户时区在查询前解析，
     * 数据库只接收约定的日期及时间范围。
     */
    private TrainingCalendar calendar(UUID owner) {
        return TrainingCalendar.at(settings.read(owner), clock);
    }
}
