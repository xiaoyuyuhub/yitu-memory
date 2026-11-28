package com.yitu.settings;

import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 设置只有一个用户范围内的数据库真源。
 * 按所有者主键读写，
 * 比较版本的更新语句是并发修改的最终判断。
 *
 * 设置的唯一键就是当前用户 ID。
 * 并行打开空白设置不会建立两条记录。
 * 更新只修改已知的偏好列。
 * 版本值匹配是唯一的写入前提。
 * 返回状态供服务转为成功或冲突响应。
 */
@Mapper
interface SettingsMapper {
    /**
     * 幂等补建新账号的默认设置；
     * 旧账号在迁移时已经补齐。
     */
    void initialize(UUID owner);

    /** 返回保存过的偏好和用于下次写入的版本。 */
    SettingsService.Settings get(UUID owner);

    /** 按所有者锁定设置行，训练额度和卡片编辑以此为统一的第一把锁。 */
    SettingsService.Settings lock(UUID owner);

    /**
     * 更新已验证的字段。
     * 命中一行表示整个设置快照已经提交，
     * 返回零行说明另一个页面先更新了设置。
     */
    int update(@Param("owner") UUID owner, @Param("settings") SettingsService.Change settings);
}
