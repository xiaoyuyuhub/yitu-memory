package com.yitu.asset;

import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 按用户范围读取资源元数据。
 * 相对存储键只出现在数据库与磁盘边界，
 * 客户端仅使用公开的资源 UUID。
 *
 * 资源元数据在事务提交后可被另一个写入读取。
 * 查询条件带上所有者和 READY 状态。
 * 磁盘回滚由服务跟踪，
 * Mapper 无需访问文件。
 * 待校验或异常留下的临时文件没有数据库 ID。
 * 此接口只记录已验证的尺寸与内容哈希。
 * 当资源参与备份时也可以复用这一真源。
 */
@Mapper
interface AssetMapper {
    /** 正常读取只暴露完成原子落盘的 READY 文件。 */
    AssetService.Stored find(@Param("owner") UUID owner, @Param("id") UUID id);

    /**
     * 查找保留期已经结束且当前无引用的素材。
     * 所有实际关系及有效宫殿导入候选都进入同一 SQL 条件。
     * 不返回内部存储键，预览只能显示公开的元数据。
     */
    List<AssetService.Unused> unused(UUID owner);

    /**
     * 删除仅限用户已确认的标识，并重新运行同一引用判断。
     * 语句返回真正受影响行的存储键，
     * 事务提交后才允许服务清理相应磁盘内容。
     */
    List<String> removeUnused(@Param("owner") UUID owner, @Param("ids") List<UUID> ids);

    /**
     * 文件已经就位后才写入 READY 行，
     * 后续事务可验证关联存在。
     */
    void insert(@Param("owner") UUID owner, @Param("asset") AssetService.Stored asset);
}
