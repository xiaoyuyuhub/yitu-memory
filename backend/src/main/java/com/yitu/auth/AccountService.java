package com.yitu.auth;

import com.yitu.common.web.Api;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * 按数据库账号认证，并在空库启用唯一的初始账号。
 * Spring Security 负责执行密码校验、会话和失败处理，
 * 本服务封装持久化与初始化规则。
 */
@Service
class AccountService implements UserDetailsService, ApplicationRunner {
    /**
     * 服务的调用方有两类
     * 启动器在所有 Bean 准备后运行，
     * 负责补齐空库所需的账号。
     * 认证提供器在每次新登录时查询哈希，
     * 校验成功后由框架建立会话。
     * 账号表内只能有一行，
     * 因此首次成功写入建立了当前部署的身份边界。
     * 同一进程重启会丢失内存会话；
     * 账号及其密码哈希随 PostgreSQL 数据卷恢复。
     * 已有账号时，初始环境变量只起历史配置作用，
     * 避免重启意外改变口令。
     * 未来需要多用户时应调整数据归属和初始化迁移，
     * 本服务的假设不适用于注册系统。
     */
    private final AccountMapper accounts;
    private final PasswordEncoder encoder;
    private final String initialUsername;
    private final String initialPassword;

    /**
     * 部署参数只用于第一次启动。
     * 已有账号时更改环境变量不会绕过正常的密码修改流程。
     * 接收的明文仅进入哈希计算，
     * 不参与数据库参数和错误日志。
     */
    AccountService(AccountMapper accounts, PasswordEncoder encoder,
            @Value("${yitu.auth.initial-username}") String initialUsername,
            @Value("${yitu.auth.initial-password}") String initialPassword) {
        this.accounts = accounts;
        this.encoder = encoder;
        this.initialUsername = initialUsername;
        this.initialPassword = initialPassword;
    }

    /**
     * 认证过滤器按用户名读取凭据。
     * 无记录时抛出框架异常，
     * 由认证提供器统一返回失败。
     * authority 只供单用户认证链使用，
     * 业务数据由后续服务使用账号归属进行限定。
     */
    @Override
    public UserDetails loadUserByUsername(String username) {
        /**
         * 登录名按数据库中的精确值匹配，
         * 应用没有自行复制一个大小写不同的索引。
         * 认证提供器会隐藏用户未找到和密码不匹配的具体差异。
         * 前端只能获取拒绝结果，
         * 数据库哈希留在 Spring Security 的凭据边界。
         * 授权后的请求从认证上下文读取主体，
         * 避免把客户端自报的用户名当身份。
         */
        String hash = accounts.findPasswordHash(username);
        if (hash == null) {
            throw new UsernameNotFoundException("登录凭据无效");
        }
        return User.withUsername(username).password(hash).authorities("YITU_USER").build();
    }

    /**
     * 在 Flyway 建表完成后创建账号。
     * 已有数据时直接退出，
     * 因此维护重启无需保留初始密码。
     * 空库必须显式设置初始密码，
     * 防止空密码或者共用默认密码进入个人知识库。
     * 若两个实例并行通过 exists，
     * 数据库唯一索引仍只允许第一个写入成功。
     */
    @Override
    public void run(ApplicationArguments args) {
        /**
         * 先检查数据库再验证部署参数，
         * 使空库和已有库的启动条件清晰可区分。
         * 读取已初始化状态无需大事务；
         * 真正的写入是独立的单条原子 SQL。
         * 两个同步首次启动可能各自计算一次哈希，
         * 数据库会拒绝第二条账号记录。
         * 配置不合法时抛出异常，
         * 部署者可修正外部参数后用同一数据卷重启。
         * 哈希操作由应用完成，数据库只接受哈希结果，
         * SQL 监测可避免收集明文。
         */
        if (accounts.exists()) {
            return;
        }
        if (initialUsername.isBlank() || initialUsername.length() > 64 || initialPassword.length() < 12
                || initialPassword.isBlank()) {
            throw new IllegalStateException("首次启动需要合法用户名和至少 12 个字符的初始密码");
        }
        accounts.insertInitial(initialUsername, encoder.encode(initialPassword));
    }

    /**
     * 校验旧口令后更新哈希。
     * 编码放在 SQL 原子更新之前，
     * 以免密码散列耗时延长数据库加锁时间。
     * 旧值比较覆盖并行修改；
     * 第二个提交应重新登录再尝试。
     *
     * 哈希只在认证层读取和比对。
     * 旧口令校验失败给出可修复的输入提示。
     * 新的哈希采用相同的 Argon2id 编码器。
     * 数据库 CAS 以此前读取的哈希作为匹配条件。
     * 因此并行提交不能用同一个旧口令改写两次。
     * 会话失效由 HTTP 安全入口在成功后执行。
     */
    void changePassword(String username, String previous, String next) {
        String hash = accounts.findPasswordHash(username);
        if (hash == null || !encoder.matches(previous, hash)) throw Api.invalid("当前密码不正确");
        if (accounts.changePassword(username, hash, encoder.encode(next)) == 0) {
            throw Api.conflict("登录密码已更新，请重新登录");
        }
    }
}
