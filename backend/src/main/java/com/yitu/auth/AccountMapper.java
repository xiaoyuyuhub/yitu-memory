package com.yitu.auth;

import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * 服务层访问账号的数据库边界。
 * SQL 放在同名 XML，
 * Mapper 只提供明确的查询与写入结果。
 * 口令哈希只在认证链使用，
 * 禁止传出 Controller。
 */
@Mapper
interface AccountMapper {
    /**
     * 查找指定登录名的哈希。
     * 不存在时返回 null，
     * 交给标准认证流程统一处理。
     */
    String findPasswordHash(@Param("username") String username);

    /**
     * 启动时确认实例是否已经完成初始化，
     * 已有账号继续沿用原口令。
     */
    boolean exists();

    /**
     * 只尝试写入首个账号。
     * 单用户唯一索引处理并行启动，
     * 冲突时返回零行。
     * 使用命名绑定参数；
     * Java 层无需拼接 SQL 或替换用户输入。
     *
     * 返回值允许调用方和集成测试区分一次真实插入与唯一性冲突。
     * 索引约束由 Flyway 建立，
     * 对所有写入者生效，
     * 避免依靠 JVM 锁协调进程。
     * 账号 UUID 由数据库生成，
     * 交易边界只传入登录名和已经处理的哈希。
     * 后续改变初始化规则时应追加迁移，
     * 已运行的第一版 SQL 不回写。
     */
    int insertInitial(@Param("username") String username, @Param("passwordHash") String passwordHash);

    /**
     * 从认证主体解析稳定归属 ID，
     * 业务表永远用 ID 范围查询。
     */
    UUID findId(@Param("username") String username);

    /**
     * 比较已读取的哈希再更新，
     * 阻止另一个并发改密请求覆盖已经生效的新密码。
     * 仅在匹配时推进认证版本，不改变数据归属 ID。
     */
    int changePassword(@Param("username") String username, @Param("previous") String previous,
            @Param("next") String next);
}
