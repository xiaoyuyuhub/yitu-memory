package com.yitu.settings;

import com.yitu.common.web.Api;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 管理训练偏好以及用户级 AI 开关。
 * 每日训练和新知识上限是两条独立约束，
 * 新知识上限不得超过总上限。
 * 设置形成本地用户偏好，
 * 模型是否可用还取决于部署配置与密钥。
 *
 * 设置用单行保存相关字段。
 * 成为业务配置后，界面上的默认值会被持久值覆盖。
 * 新用户第一次读取时允许幂等补建。
 * 已有用户在迁移时已有默认记录。
 * 保持率使用 BigDecimal 做十进制比较。
 * 这样 0.9 和 0.90 表示同一个选项。
 * 时区必须能被当前 Java 运行环境解析。
 * 训练会对此时区内的自然日计算额度。
 * AI 开关表示用户授权，不能代表模型已连接。
 * 业务以后仍须检查部署是否真的启用了 AI。
 */
@Service
public class SettingsService {
    private static final Set<BigDecimal> RETENTIONS =
            Set.of(new BigDecimal("0.85"), new BigDecimal("0.90"), new BigDecimal("0.95"));

    private final SettingsMapper mapper;

    /**
     * Mapper 只承担行级持久化，
     * 业务组合校验集中在服务中。
     */
    SettingsService(SettingsMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 账号首次登录后若尚无偏好，按数据库默认值补建。
     * 查询是常规路径；
     * 已有用户无需执行插入或占用写锁。
     *
     * 如果两个浏览器首次进入偏好页，
     * 只有一个会成功建立默认记录。
     * 另一个可以继续读取同一行。
     * 此处不会在每次读取时重置偏好。
     * 旧实例升级时通过迁移兼容已有账号。
     */
    public Settings read(UUID owner) {
        Settings value = mapper.get(owner);
        if (value != null) return value;
        mapper.initialize(owner);
        return mapper.get(owner);
    }

    /**
     * 保存整个设置快照，读取返回值时维持同一事务。
     * 执行 compare-and-update，
     * 两个页面不能使用同一版本相互覆盖。
     * 时区验证采用 JVM 实际支持的 ZoneId，
     * 后续日期计算复用这一值。
     *
     * 该事务管理设置自身的读写。
     * 在训练模块开始维护每日额度以后，
     * 仍由数据库的设置行作为同一口径入口。
     * 浏览器不能通过自带 zone 修改单次训练日期。
     * 当前只记录偏好，额度扣减不发生在此方法。
     */
    @Transactional
    public Settings update(UUID owner, Change change) {
        /**
         * 先处理交叉字段验证再写数据库。
         * 单字段数值范围在 HTTP 入口已经校验。
         * 后端仍独立检查依赖关系，不能只靠表单。
         * 日期输入没有依赖运行主机默认时区。
         * 更新时要求旧版本精确匹配。
         * 失败的更新不会推进数据库版本。
         * 读回值在同一事务内看到刚写入的偏好。
         */
        if (change.newLimit() > change.dailyLimit()) throw Api.invalid("新知识上限不能超过每日训练上限");
        if (RETENTIONS.stream().noneMatch(value -> value.compareTo(change.desiredRetention()) == 0)) {
            throw Api.invalid("目标保持率须为 85%、90% 或 95%");
        }
        try {
            ZoneId.of(change.zoneId());
        } catch (DateTimeException error) {
            throw Api.invalid("请填写有效时区，例如 Asia/Shanghai");
        }
        read(owner);
        if (mapper.update(owner, change) == 0) throw Api.conflict("设置已变更，请重新加载");
        return mapper.get(owner);
    }

    /**
     * 在调用方事务内获得同一用户的设置行锁。
     * 影响今日额度或排期的命令先走这里，
     * 计算额度和写评分之间不能被同一用户插入第二次提交。
     * 同样要求编辑、归档和重置卡片持有这把锁，
     * 以便会话能按一致的顺序检查旧卡片版本。
     * 未初始化设置的已登录用户先幂等补行。
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    /**
     * 先保证行存在才进入锁定查询。
     * 同一所有者的新会话、评分和改卡共享它。
     * 读取不跨用户取得第二把设置锁。
     * 设置本身更新使用相同行的数据库锁。
     * 已有的事务结束后才释放行锁。
     */
    public Settings lock(UUID owner) {
        read(owner);
        return mapper.lock(owner);
    }

    /**
     * 版本通过字符串传递，
     * 避免 JavaScript 大整数精度影响并发判断。
     */
    public record Settings(int dailyLimit, int newLimit, BigDecimal desiredRetention, String zoneId,
            boolean aiEnabled, String version) {}

    /**
     * 字段独立校验由 Bean Validation 完成，
     * 字段间约束由服务检查。
     */
    public record Change(@NotNull @Min(1) @Max(100) Integer dailyLimit,
            @NotNull @Min(0) @Max(30) Integer newLimit, @NotNull BigDecimal desiredRetention,
            @NotBlank @Size(max = 80) String zoneId, @NotNull Boolean aiEnabled,
            @NotBlank @Pattern(regexp = "[1-9][0-9]{0,17}") String version) {}
}
