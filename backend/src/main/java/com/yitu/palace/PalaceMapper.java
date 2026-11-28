package com.yitu.palace;

import static com.yitu.palace.PalaceData.*;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 场景、物件和导入凭证的 SQL 边界。
 * 所有查询按当前用户过滤。
 * Service 负责协调场景版本锁。
 */
@Mapper
interface PalaceMapper {
    /**
     * 每人只有一个初始住宅，唯一约束协调并行首次访问。
     * 唯一键维护一账号一宅的约束，
     * 查询和初始化的竞争在数据库中解决。
     * 只有实际插入场景头的事务播种默认摆件，
     * 避免后到的请求覆盖已经保存的内容。
     */
    int initialize(@Param("owner") UUID owner, @Param("base") String base);
    /**
     * 读取当前场景头；编辑时直接锁住该行。
     * 读写过程首先以所有者定位场景，
     * 写入的事务通过行锁获得稳定起点。
     * 已知同一事务持有锁时，
     * 回读可复用这条查询而省略锁定子句。
     */
    Head head(@Param("owner") UUID owner, @Param("lock") boolean lock);
    /**
     * 返回持久顺序中的全部对象，包括隐藏和锁定对象。
     * 统一的行投影免去各入口各自拼接数据，
     * 正常保存、选择布局和导出都得到相同形态。
     * 按数据库保存的次序恢复，
     * 列表即使在刷新后也保持用户可辨认的顺序。
     */
    List<FlatItem> items(UUID owner);

    /**
     * CAS 推进版本与吸附开关。
     * 更新条件同时包含用户和请求版本，
     * 防止另一个窗口在等待后用旧快照覆盖。
     * 返回行数提供应用层明确的冲突依据，
     * 不把零行更新误判成成功。
     */
    int advance(@Param("owner") UUID owner, @Param("revision") String revision, @Param("grid") boolean grid);
    /**
     * 从完整快照里删掉已经移除的记录。
     * 候选是最终对象全集，
     * 因此差集记录的删除属于同一事务。
     * 空集合走显式清空，
     * 避免产生数据库不接受的空条件列表。
     */
    void removeAbsent(@Param("owner") UUID owner, @Param("items") List<Item> items);
    /**
     * 批量写实际字段和顺序，不覆盖其它用户已有标识。
     * 批量提交减少不同类型对象的 SQL 往返，
     * 排序号由列表位置决定。
     * 发生标识冲突时以所有者作为更新条件，
     * 让服务通过影响行数回滚整个操作。
     */
    int upsert(@Param("owner") UUID owner, @Param("scene") UUID scene, @Param("items") List<Item> items);
    /**
     * 只允许关联当前所有者的真实知识卡。
     * 摆件保存的只是知识卡标识，
     * 查询投影无需读取正文。
     * 所有权过滤也适用于布局导入，
     * 避免文件引用当前用户无权使用的卡片。
     */
    boolean hasCard(@Param("owner") UUID owner, @Param("card") UUID card);
    /**
     * 预检将服务端验证过的唯一候选和到期时间持久化。
     * 确认请求只使用服务端凭证定位候选，
     * 原始快照和目标版本在预检时绑定。
     * 摘要供持久记录保留文件来源的校验信息，
     * 到期时间由服务器的时钟统一计算。
     */
    void stage(@Param("owner") UUID owner, @Param("id") UUID id, @Param("revision") String revision,
            @Param("payload") String payload, @Param("sha") String sha, @Param("expires") OffsetDateTime expires);
    /**
     * 应用时再次读取候选并上锁。
     * 按账号和凭证联合过滤，
     * 其它账号无法确认或探测这份待导入数据。
     * 应用锁定次序固定为先场景而后凭证，
     * 避免两个修改入口以相反次序等待。
     */
    Import pending(@Param("owner") UUID owner, @Param("id") UUID id);
    /**
     * 保存成功才核销凭证，失败允许安全重新读取。
     * 场景修改与凭证核销在同一事务提交，
     * 若中途失败，两者回滚到原始状态。
     * 重复确认读取到已应用状态，
     * 不会让场景版本再增长一次。
     */
    void applied(@Param("owner") UUID owner, @Param("id") UUID id);
    /**
     * 过期候选不参与应用，也无需无限积累。
     * 清理按账号在后续预检发生，
     * 无需安排额外的后台任务。
     * 查询仍会实时判断到期，
     * 即使没有触发清理也无法应用已过期凭证。
     */
    void clearExpired(@Param("owner") UUID owner, @Param("now") OffsetDateTime now);

    /**
     * JDBC 行保留平面字段。
     * Mapper 结果转为嵌套坐标后才进入业务与浏览器。
     */
    record FlatItem(UUID id, Kind kind, String name, String text, double x, double y, double z,
            double rotation, double scale, Double width, Double height, String color, Anchor anchor,
            boolean hidden, boolean locked, UUID assetId, UUID cardId) {
        /** 保持数据库和接口的坐标顺序一致。 */
        Item item() {
            return new Item(id, kind, name, text, new Position(x, y, z), rotation, scale,
                    width, height, color, anchor, hidden, locked, assetId, cardId);
        }
    }
}
