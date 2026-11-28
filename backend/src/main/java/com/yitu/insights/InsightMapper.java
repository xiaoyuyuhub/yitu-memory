package com.yitu.insights;

import static com.yitu.insights.InsightData.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 训练分析以 PostgreSQL 的实际评分和排期为真源。
 * 所有日期范围均由服务按用户设置转换。
 * 查询包含归档卡的真实历史，
 * 活跃计数和预测则仅使用未归档卡。
 *
 * 概览的当前卡片数与历史次数各自聚合。
 * 即使没有卡片时也应返回指标对象。
 * 准确率的除数是未看提示的评分数。
 * 没有样本时以空值区分真实的零分。
 * 趋势与预测的日期轴都由七条日期构成。
 * 日期与数量分开表达，避免展示层推断顺序。
 * 按所有者读取以及按日期范围查询可以走已有索引。
 * 卡库中的历史入口仍进行卡片存在性检查。
 */
@Mapper
interface InsightMapper {
    /**
     * 概览一次读取多项事实，
     * 避免页面自己拼接不同口径。
     */
    /**
     * 概览从一次 SQL 查询读取聚合快照。
     * 避免先查卡数量再重新读取日志边界。
     * 历史不依赖活跃卡片筛选。
     * 归档只降低活跃量和预测候选数。
     * 没有实践行时数量为零。
     */
    Summary summary(@Param("owner") UUID owner, @Param("now") OffsetDateTime now,
            @Param("from") OffsetDateTime from, @Param("until") OffsetDateTime until);

    /** 七个用户自然日，每个日期都返回。 */
    List<DayCount> trend(@Param("owner") UUID owner, @Param("from") OffsetDateTime from,
            @Param("until") OffsetDateTime until, @Param("start") LocalDate start, @Param("zone") String zone);

    /** 仅计当前排期，按明日起七个自然日聚合。 */
    List<DayCount> forecast(@Param("owner") UUID owner, @Param("from") OffsetDateTime from,
            @Param("until") OffsetDateTime until, @Param("start") LocalDate start, @Param("zone") String zone);

    /**
     * 可核对的待巩固卡片；
     * 列表最大十条，
     * 完整记录仍在卡库。
     */
    List<WeakCard> weak(@Param("owner") UUID owner, @Param("now") OffsetDateTime now);

    /**
     * 卡片存在性查到后允许历史为空，
     * 和未知卡片区分。
     */
    boolean cardExists(@Param("owner") UUID owner, @Param("card") UUID card);

    /**
     * 历史按评分时点逆序，
     * 分页稳定保留并列时间的顺序。
     */
    List<CardReview> reviews(@Param("owner") UUID owner, @Param("card") UUID card,
            @Param("limit") int limit, @Param("offset") long offset);

    /**
     * 查询同一张卡片的持久练习记录，
     * 重写同项实践只返回一条。
     */
    List<CardPractice> practices(@Param("owner") UUID owner, @Param("card") UUID card,
            @Param("limit") int limit, @Param("offset") long offset);
}
