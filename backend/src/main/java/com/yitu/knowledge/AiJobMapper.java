package com.yitu.knowledge;

import static com.yitu.knowledge.AiData.*;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 持久队列 SQL 边界。
 * 领取语句只在短事务中持锁，
 * 模型调用发生在事务之外。
 * 写回必须携带相同租约，
 * 取消或重领使此前执行者失去写入资格。
 *
 * 外部调用与 SQL 没有同一事务边界。
 * 队列的选择和标记用一条领取语句。
 * 多个执行者可跳过正在锁定的行。
 * 执行结果始终带由领取返回的标记。
 * 最终写入只能命中仍等待该标记的任务。
 * 源稿和边界管理都由调用者服务完成。
 * 所有工作面板只读取同一条任务历史。
 * 读取旧输入不会调用提供商。
 * 原文图像和 SVG 只通过已绑定关系进入图库。
 * 若已归档成品则默认不出现于图库。
 */
@Mapper
interface AiJobMapper {
    /**
     * 图库查询活动的关联和真实文件类型，
     * 支持有界分页。
     */
    List<Visual> visuals(@Param("owner") UUID owner, @Param("limit") int limit, @Param("offset") long offset);
    /** 只读取当前图像目标对应的视觉场景与绘图提示。 */
    VisualHint visualHint(@Param("owner") UUID owner, @Param("target") Target target, @Param("id") UUID id);
    /**
     * 单条任务按所有者读取，
     * 隔离用户之间的输入与结果。
     */
    Job get(@Param("owner") UUID owner, @Param("id") UUID id);
    /** 活动结果按 ID 加锁，直到完成事务后归还。 */
    Job lock(@Param("owner") UUID owner, @Param("id") UUID id);
    /**
     * 锁内核对租约令牌和数据库时钟。
     * 任务可能已过期、但轮询暂时没有腾出槽位回收，
     * 此时旧 worker 也不能继续发送或提交结果。
     * 选中的任务行锁保持到业务写回事务结束。
     */
    boolean holdsLease(@Param("job") Job job);
    /**
     * 浏览器刷新时按资源查回近期任务，
     * 包括自动绘图子任务。
     */
    List<Job> recent(@Param("owner") UUID owner, @Param("target") Target target, @Param("id") UUID id);
    /** 幂等键仅用于同一次请求重试。 */
    Job byKey(@Param("owner") UUID owner, @Param("key") UUID key);
    /** 排队上限只统计当前仍待工作的任务。 */
    int openCount(UUID owner);
    /**
     * 同目标只允许同类的一个未结束请求，
     * 避免重复计费。
     */
    boolean duplicate(@Param("owner") UUID owner, @Param("source") Source source, @Param("kind") Kind kind);
    /**
     * 输入快照在入队时完整保存，
     * 重试不重新收集文本。
     */
    void enqueue(@Param("owner") UUID owner, @Param("id") UUID id, @Param("key") UUID key,
            @Param("source") Source source, @Param("parent") UUID parent, @Param("kind") Kind kind,
            @Param("snapshot") String snapshot, @Param("hash") String hash, @Param("model") String model);
    /** 恢复过期执行权，耗尽尝试次数的任务进入失败。 */
    void recover(@Param("max") int max);
    /** 原子领取一条任务，锁定行不会阻挡其他领取者。 */
    /**
     * 数据库以到期时间和插入顺序选任务。
     * 行锁与更换租约在同一语句内完成。
     * 读取成功后仍须检查持久许可。
     * 执行时间不受数据库连接占用限制。
     * 已经被其他 worker 锁定的行暂时跳过。
     */
    Job claim(@Param("lease") UUID lease, @Param("seconds") long seconds);
    /**
     * 取消同时清除执行权，
     * 迟到的网络响应不能完成写入。
     */
    void cancel(@Param("owner") UUID owner, @Param("id") UUID id);
    /** 手动重试开始新的尝试周期，累计计数用于审计。 */
    void retry(@Param("owner") UUID owner, @Param("id") UUID id);
    /** 成功写入保存可定位的稿件或资源引用。 */
    void success(@Param("job") Job job, @Param("draft") UUID draft, @Param("asset") UUID asset,
            @Param("result") Result<?> result, @Param("message") String message);
    /** 可恢复失败更新下次执行时间；其余失败终止。 */
    /**
     * 可以在不再持有执行权的情况下安全返回。
     * 相关 SQL 条件阻止旧线程覆盖新租约。
     * 结束时间只在进入终态时设置。
     * 等待再次执行的记录保存退避时点。
     * 错误字段只存面向用户的脱敏内容。
     */
    void failure(@Param("job") Job job, @Param("delay") Integer delay, @Param("code") String code,
            @Param("message") String message);
    /** 生成结果只写入允许的稿件字段。 */
    void saveSuggestion(@Param("owner") UUID owner, @Param("draft") UUID draft,
            @Param("version") long version, @Param("value") Suggestion value);
    /**
     * 稿件绑定新 SVG，
     * 版本前进以保护已打开的编辑器。
     */
    void draftSvg(@Param("owner") UUID owner, @Param("id") UUID id, @Param("asset") UUID asset);
    /**
     * 成品绑定 SVG 只修改联想图片，
     * 不初始化排期。
     */
    void cardSvg(@Param("owner") UUID owner, @Param("id") UUID id, @Param("asset") UUID asset);
}
