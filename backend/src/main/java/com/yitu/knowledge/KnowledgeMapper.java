package com.yitu.knowledge;

import static com.yitu.knowledge.KnowledgeData.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 收集、加工、卡片共用这组事务内查询。
 * 每个语句都限定所有者，
 * Service 统一执行笔记先于草稿的锁顺序。
 * 单条写入返回影响行数，
 * 便于区分版本冲突和已成功写入。
 *
 * Mapper 的职责是和数据库交换确定的行。
 * 多条语句组成的事务由服务层负责。
 * 每条输入从方法签名能看到用途。
 * 列表和详情用具名记录避免动态 Map。
 * 枚举值通过类型处理器映射为 SQL 文本。
 * PostgreSQL UUID 的处理放在共用类型处理器。
 * 找不到结果时 Mapper 返回 null 或零行。
 * 由服务决定是缺失、冲突还是首次写入。
 * 列表结果按稳定排序，多查一条判断末页。
 * 记录组合事务读取时不用跨服务自建 SQL。
 * 出现约束错误时保留数据库的最终一致性。
 */
@Mapper
interface KnowledgeMapper {
    /**
     * 列表按更新时间与 ID 稳定分页，
     * 删除记录不参与展示。
     */
    List<Note> listNotes(@Param("owner") UUID owner, @Param("q") String query,
            @Param("status") NoteStatus status, @Param("limit") int limit, @Param("offset") long offset);

    /** 读取单个笔记，供详情和提交后的响应使用。 */
    Note note(@Param("owner") UUID owner, @Param("id") UUID id);

    /**
     * 编辑与确认先锁原文行；
     * 并发删除不会让事务复制已删除的原文。
     */
    Note lockNote(@Param("owner") UUID owner, @Param("id") UUID id);

    /**
     * 幂等 key 命中旧记录时读取原摘要，
     * 防止不同请求复用同一键。
     */
    CreateReceipt receipt(@Param("owner") UUID owner, @Param("key") UUID key);

    /**
     * 插入原文和去重信息，
     * 唯一约束处理同时提交。
     */
    int createNote(@Param("owner") UUID owner, @Param("note") UUID note, @Param("key") UUID key,
            @Param("hash") String hash, @Param("input") NoteWrite input);

    /**
     * 只在已加锁并校验版本后更新，
     * 原文变动会推进原文版本。
     */
    void updateNote(@Param("owner") UUID owner, @Param("note") UUID note, @Param("input") NoteWrite input);

    /**
     * 事务中推进可见状态，
     * 软删除仍保留创建凭据和关联。
     */
    void setNoteStatus(@Param("owner") UUID owner, @Param("id") UUID id, @Param("status") NoteStatus status);

    /** 通过稿件 ID 获取当前版本和对应原文 ID。 */
    Draft draft(@Param("owner") UUID owner, @Param("id") UUID id);

    /**
     * 每条笔记只关联一个草稿，
     * 重复打开人工加工返回已经保存的数据。
     */
    Draft draftForNote(@Param("owner") UUID owner, @Param("note") UUID note);

    /**
     * 记录当时审核的原文版本，
     * 用于确认时检查输入一致性。
     */
    void createDraft(@Param("owner") UUID owner, @Param("note") Note note, @Param("type") Type type);

    /**
     * 更新草稿内容及已核对的原文版本，
     * 不触发入库或模型操作。
     */
    void updateDraft(@Param("owner") UUID owner, @Param("id") UUID id,
            @Param("sourceVersion") String sourceVersion, @Param("content") Content content);

    /** 判断原文是否在上次保存草稿后发生变化。 */
    String draftSourceVersion(@Param("owner") UUID owner, @Param("id") UUID id);

    /** 返回当前草稿上保存的最后一次确认凭据。 */
    Confirmation confirmation(@Param("owner") UUID owner, @Param("id") UUID id);

    /**
     * 查同一用户的既有键目标，
     * 跨草稿重用确认键时给出明确冲突。
     */
    UUID confirmedDraftForKey(@Param("owner") UUID owner, @Param("key") UUID key);

    /**
     * 和卡片、排期、笔记状态同事务提交，
     * 便于超时后再次查询原结果。
     *
     * 这个标记对后续确认请求是唯一成功凭据。
     * 它不会单独提交，否则会产生成功但无成品的状态。
     * 如果卡片建立失败，事务也撤销这个标记。
     * 客户端在超时后仍可以重试原命令。
     * 不允许使用同一确认键提交另一份稿件。
     */
    void markConfirmed(@Param("owner") UUID owner, @Param("id") UUID id,
            @Param("key") UUID key, @Param("version") String version);

    /**
     * 按归档与类型过滤，
     * 范围包括标题、分类和原文。
     */
    List<Card> listCards(@Param("owner") UUID owner, @Param("q") String query,
            @Param("type") Type type, @Param("archived") Boolean archived, @Param("limit") int limit,
            @Param("offset") long offset);

    /**
     * 详情与真实排期一起读取，
     * 不在浏览器推算到期日。
     */
    Card card(@Param("owner") UUID owner, @Param("id") UUID id);

    /**
     * 经原文唯一关系读取成品，
     * 避免确认重试生成第二张卡。
     */
    UUID cardForNote(@Param("owner") UUID owner, @Param("note") UUID note);

    /**
     * 复制原文和草稿快照，
     * 让后续卡片编辑不改写原初输入。
     */
    void createCard(@Param("owner") UUID owner, @Param("id") UUID id,
            @Param("note") Note note, @Param("draft") Draft draft);

    /** 写入卡片并比较客户端的旧版本。 */
    int updateCard(@Param("owner") UUID owner, @Param("id") UUID id, @Param("input") CardWrite input);

    /** 归档与编辑使用相同版本策略，写入互斥。 */
    int archiveCard(@Param("owner") UUID owner, @Param("id") UUID id, @Param("input") Archive input);

    /**
     * 在用户锁保护下写入删除时间并停用卡片。
     * 保留训练和原文凭据仍使用的卡片主键。
     */
    void deleteCard(@Param("owner") UUID owner, @Param("id") UUID id);

    /**
     * 清除宫殿中的该卡引用，并随实际关联变更推进场景版本。
     * 旧场景草稿因此无法悄悄恢复被移除的引用。
     */
    void detachPalaceCard(@Param("owner") UUID owner, @Param("id") UUID id);

    /**
     * 初始化 NEW 排期；
     * 只有用户明确请求重置时才开启新 generation。
     * 已有训练日志以后仍属于此前的 generation。
     */
    void initializeSchedule(@Param("owner") UUID owner, @Param("card") UUID card,
            @Param("due") OffsetDateTime due, @Param("state") String schedulerState);
}
