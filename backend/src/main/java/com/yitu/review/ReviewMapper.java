package com.yitu.review;

import static com.yitu.review.ReviewData.*;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 训练的 SQL 边界。
 * 查询只接收后端解析的用户主键，
 * 版本、状态与份额由 Service 在同一用户锁内处理。
 * 返回的记录与 XML 列顺序一致，
 * 不让动态 Map 流入业务。
 *
 * 任一 SQL 绑定参数均使用数据库所有者。
 * 用户身份之前已在 Controller 验证。
 * 同一用户的写入由设置行锁协调。
 * Mapper 自己不创建独立事务。
 * 表中状态用于恢复曾经完成的业务动作。
 * 复习回包通过日志的不可变列保存。
 * 数据库不直接生成浏览器可见的答案对象。
 * 候选行包括创建队列所需的版本快照。
 * 当前题从未结束成员中按序号确定。
 * 它可能刚刚被延后，也可能已揭晓。
 * 实践写入更新本题版本，以便二次并发防护。
 * 会话完成不会删除曾经的题目记录。
 */
@Mapper
interface ReviewMapper {
    /**
     * 当日份额按真正评分的绝对时点统计，
     * 跨夜会话不预扣额度。
     */
    Usage usage(@Param("owner") UUID owner, @Param("from") OffsetDateTime from, @Param("until") OffsetDateTime until);

    /** 界面展示三类可选材料，计数都限定未归档的卡。 */
    Plan plan(@Param("owner") UUID owner, @Param("now") OffsetDateTime now,
            @Param("daily") int daily, @Param("newCap") int newCap, @Param("usage") Usage usage);

    /**
     * 按明确模式获取限量候选。
     * 智能模式在服务里分两次查询，
     * 将已到期内容放在新卡之前，
     * 同时受剩余新卡额度约束。
     */
    List<Candidate> candidates(@Param("owner") UUID owner, @Param("mode") Mode mode,
            @Param("fresh") boolean fresh, @Param("card") UUID card, @Param("now") OffsetDateTime now,
            @Param("limit") int limit);

    /**
     * 查持久会话状态和固定训练日，
     * 历史会话仍可打开。
     */
    Session session(@Param("owner") UUID owner, @Param("id") UUID id);

    /**
     * 每人最多一个活动会话，
     * 由数据库部分唯一索引担保。
     */
    Session active(UUID owner);

    /** 先识别已创建过的命令，重复请求复用原会话。 */
    Session byKey(@Param("owner") UUID owner, @Param("key") UUID key);

    /** 将用户选择的模式、日期与时区复制到队列头。 */
    void create(@Param("owner") UUID owner, @Param("id") UUID id, @Param("key") UUID key,
            @Param("hash") String hash, @Param("input") Start input, @Param("day") LocalDate day,
            @Param("zone") String zone, @Param("now") OffsetDateTime now);

    /**
     * 一次插入冻结成员及各自版本，
     * 序号来自明确顺序。
     */
    /**
     * 按候选顺序一次写入数据库。
     * 落盘使用已经校验的用户和卡片关系。
     * 一个会话不允许同一卡片重复占位。
     * 短间隔重学通过后续新会话重新选卡。
     * 同一队列的次序由唯一序号约束保障。
     */
    void queue(@Param("owner") UUID owner, @Param("session") UUID session, @Param("rows") List<Candidate> rows);

    /**
     * 取第一个未完成的题。数据库行中还含用于校验的数据，
     * 不能直接序列化。
     */
    /**
     * 视图 SQL 同时读取关联的版本及实践。
     * 采用按队列序号选第一个未结束成员。
     * 卡片和排期各自需要唯一列别名，
     * 否则 JDBC 通过重名返回错误版本。
     * 内部数据还不能直接成为 HTTP 对象。
     * 答案是否显示由服务层根据状态投影。
     */
    Item current(@Param("owner") UUID owner, @Param("session") UUID session);

    /**
     * 终态由服务处理，
     * SQL 只统计各类真实结束题。
     */
    Progress progress(@Param("owner") UUID owner, @Param("session") UUID session, @Param("status") Status status);

    /**
     * 写入回忆并推进版本，
     * 后续刷新能读取最后保存的文字。
     */
    void recall(@Param("owner") UUID owner, @Param("item") UUID item, @Param("text") String text);

    /**
     * 已取提示只推进一次版本；
     * 再次查看可以复用已保存状态。
     */
    void hint(@Param("owner") UUID owner, @Param("item") UUID item);

    /**
     * 揭晓允许重新读取，
     * 实际揭晓时间由服务统一提供。
     */
    void reveal(@Param("owner") UUID owner, @Param("item") UUID item, @Param("now") OffsetDateTime now);

    /** 每题最多一条实践，修改沿用已建记录的 ID。 */
    void practice(@Param("owner") UUID owner, @Param("item") Item item,
            @Param("kind") String kind, @Param("text") String text);

    /** 第一次移至当前最大序号之后，第二次结束该题。 */
    void skip(@Param("owner") UUID owner, @Param("session") UUID session, @Param("item") Item item);

    /** 明确结束或过期时只跳过尚未完成的成员。 */
    /**
     * 结束时所有尚未处理成员统一改变状态。
     * 已经完成的记录不参与语句执行。
     * 练习记录未被删除或改写。
     * 训练终态跟随会话头提交。
     * 这条语句不生成任何新的评分历史。
     */
    void skipRemaining(@Param("owner") UUID owner, @Param("session") UUID session);

    /** 终态及结束时间在同一条语句提交。 */
    void finish(@Param("owner") UUID owner, @Param("id") UUID id, @Param("status") Status status,
            @Param("now") OffsetDateTime now);

    /** 题目进入已评分只发生于评分事务。 */
    void graded(@Param("owner") UUID owner, @Param("item") UUID item);

    /** 读取锁内的排期快照供算法反序列化。 */
    Schedule schedule(@Param("owner") UUID owner, @Param("card") UUID card);

    /** 保存算法结果和查询常用的复习统计列。 */
    /**
     * 分页与分析依赖查询列而非反序列化。
     * 完整对象用于下一次运行 FSRS。
     * 已评分次数每次成功写入加一。
     * 遗忘只在进入重学的实际转移增加。
     * 最后一次评分时间使用业务提供值。
     */
    void reschedule(@Param("owner") UUID owner, @Param("card") UUID card,
            @Param("next") Decision next, @Param("now") OffsetDateTime now);

    /**
     * 重播完整评分回包，
     * 即使原会话之后结束仍然有效。
     */
    /**
     * 历史回包用独立字段读取。
     * 安排的当前版本后来可能再次增长。
     * 请求键只定位最初的一次有效评分。
     * 当前状态没有权限覆盖那份回包。
     * 寻找历史时仍限制当前所有者。
     */
    Receipt receipt(@Param("owner") UUID owner, @Param("key") UUID key);

    /**
     * 写入首次评分的输入、输出、策略及回包。
     * 与排期和会话状态同事务提交，
     * 任何失败均回滚整次更新。
     */
    void log(@Param("owner") UUID owner, @Param("item") Item item, @Param("key") UUID key,
            @Param("hash") String hash, @Param("rating") int rating, @Param("before") Schedule before,
            @Param("next") Decision next, @Param("policy") String policy,
            @Param("result") GradeResult result, @Param("response") String response);
}
