package com.yitu.backup;

import static com.yitu.backup.BackupData.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * PostgreSQL 快照保留业务表自身的字段名。
 * 指定表来自服务端固定清单，账号由参数绑定。
 * 导入的 JSON 只作为值传入，从不构造可执行 SQL。
 * 约束与正式业务共用，预检无需复制一套外键规则。
 */
@Mapper
interface BackupMapper {
    /**
     * 读取同一事务快照中的归档行。
     * 重复读事务覆盖该查询序列，
     * 不同表的记录来自同一提交时点。
     * 读取数据库标准 JSON 表达能够保留空值、时间和小数，
     * 不会经过浏览器整数转换。
     */
    String rows(@Param("owner") UUID owner, @Param("table") Table table);
    /**
     * 按外键逆序清理作用域内的记录。
     * 删除只在独占维护请求内调用，
     * 每张表循外键逆序执行。
     * 条件始终绑定当前所有者，
     * 不会借由上传的行选择另一个账号。
     * 同一事务失败时恢复这些原有行。
     */
    void remove(@Param("owner") UUID owner, @Param("table") Table table);
    /**
     * 恢复真实行约束。行数由 Service 与清单核对。
     * 插入依赖数据库列类型与业务表约束，
     * JSON 记录按目标表结构进行转换。
     * 调用者补入独立的账号和文件键，
     * 替换的数据主键仍能识别其原来关联。
     * 返回真实行数用于确认完整写入。
     */
    int insert(@Param("table") Table table, @Param("rows") String rows);
    /**
     * 活动任务不从归档重放；原文恢复成可手工处理状态。
     * 模型任务属于运行期队列，
     * 恢复后用户可以针对保留的原文主动重新发起。
     * 旧任务保留的结果引用先从队列删除，
     * 随后才能安全替换原文本身。
     */
    void removeJobs(UUID owner);
    /**
     * 从当前事务独占凭证，直到恢复提交或回滚。
     * 凭证与宫殿局部导入使用同一持久表，
     * 这里明确按备份类型和账号筛选。
     * 取得独占行锁后接收已保存的报告和内容哈希，
     * 不依赖请求参数重建候选。
     * 回滚保留凭证是否已确认的原有结果。
     */
    Staged staged(@Param("owner") UUID owner, @Param("id") UUID id);
    /**
     * 凭证仅授权此次通过预检的归档哈希。
     * 必须在 ZIP 完整落盘和预检通过以后才创建，
     * 服务重启之后仍可识别有效候选。
     * 到期时间由服务统一给定，
     * 客户端显示时间不能替代这一约束。
     */
    void stage(@Param("owner") UUID owner, @Param("id") UUID id, @Param("hash") String hash,
               @Param("report") String report, @Param("expires") OffsetDateTime expires);
    /**
     * 在恢复事务中标记已应用，防止重复提交。
     * 成功状态保存当前恢复生成的预备份标识，
     * 调用前必须所有数据库记录都已写入。
     * 两者的事务一致性确保设置页只列出真正成功的恢复。
     */
    void complete(@Param("owner") UUID owner, @Param("id") UUID id, @Param("backup") UUID backup);
    /**
     * 已成功生成的预备份需要经账号查询确认归属。
     * 恢复前备份的下载使用确定的 UUID 文件名，
     * 但必须通过当前所有者关联确认。
     * 不把本机磁盘目录名视为权限证明，
     * 没有归属的文件只供受授权的本机运维处理。
     */
    boolean hasRecovery(@Param("owner") UUID owner, @Param("backup") UUID backup);
    /**
     * 列表返回可再次下载的预备份标识，按恢复时间倒序。
     * 列表使用成功状态过滤仍在等待确认的条目，
     * 最新的预备份便于首次恢复后再次核查。
     * 仅返回标识，不包含原文、文件路径或用户凭据。
     */
    List<UUID> recoveries(UUID owner);
    /**
     * 额外核对跨行用途约束，SQL 外键仅能判断记录存在。
     * 某些关系存在还不足以表明符合当前的使用方式，
     * 例如 SVG 可以作为线索图但 GLB 不行。
     * 本查询在真实约束的基础上检查这些关联语义，
     * 任何检查不通过都会使动作回滚。
     */
    boolean referencesValid(@Param("owner") UUID owner, @Param("palaceLimit") int palaceLimit);
    /**
     * 清理过期未使用的暂存项，文件随返回的服务端标识清除。
     * 先在数据库移除已经过期且还未确认的凭证，
     * 服务随后删除其对应的暂存 ZIP。
     * 已成功的条目用于预备份下载，
     * 所以不能由候选过期任务处理。
     */
    List<UUID> expire(@Param("owner") UUID owner, @Param("now") OffsetDateTime now);
    /**
     * 已恢复场景和旧宫殿预检凭证不得继续交互。
     * 备份恢复可能替换了宫殿及它的 revision，
     * 此前 S4 的布局预检不再适用。
     * 在替换事务中移除这类候选，
     * 失败时也不会让原本仍有效的布局凭证失效。
     */
    void dropPalaceTickets(UUID owner);
}
