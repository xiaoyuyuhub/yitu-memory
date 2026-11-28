package com.yitu.auth;

import com.yitu.common.web.Api;
import java.security.Principal;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 从安全上下文建立业务所有者范围。
 * Controller 只接收由 Spring Security 填充的 Principal，
 * 不采纳请求体中的用户 ID。
 * UUID 与用户名分离，
 * 资源外键因而不依赖登录时使用的字符串。
 *
 * 认证身份的名字只用于查账号记录。
 * 知识业务以账号主键作为资源归属。
 * 已经登录的请求仍可能遇到账号删除。
 * 这种情况下不使用默认所有者补救。
 * 数据库范围由后端导出而非前端传递。
 * 这也便于后续扩展独立业务账号。
 */
@Component
public class CurrentOwner {
    private final AccountMapper accounts;

    /**
     * 通过同一账号 Mapper 查归属，
     * 避免为只读身份再增加一套持久化入口。
     */
    CurrentOwner(AccountMapper accounts) {
        this.accounts = accounts;
    }

    /**
     * 正常情况下由认证过滤链保证主体存在。
     * 若数据库维护中已移除账号，业务操作立即结束，
     * 不读取任何资源。
     */
    public UUID require(Principal principal) {
        UUID owner = accounts.findId(principal.getName());
        if (owner == null) throw Api.missing();
        return owner;
    }
}
