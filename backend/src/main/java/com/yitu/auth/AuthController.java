package com.yitu.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.web.authentication.logout.CookieClearingLogoutHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 浏览器认证读取入口。
 * 凭据和会话只交给安全过滤链；
 * Controller 不接触密码哈希。
 * 内容经类型明确的响应返回，
 * 前端由此确认真实会话和写操作所需的 CSRF 令牌。
 *
 * 认证 API 路径
 * 请求统一经 /api/v1/auth 进入；
 * 部署前缀由容器解析并剥离后再做 MVC 映射。
 * 登录表单和退出请求在 MVC 之前被过滤器拦截，
 * 业务 Controller 无需镜像这些操作。
 * 成功响应使用记录类型锁定字段。
 * 后续新增展示信息应同步更新浏览器消费方。
 * 读取会话和令牌标记为 no-store，
 * 使中间节点不会跨用户或跨请求复用响应。
 * 这两条读取接口不执行数据库写入，
 * 身份来源是已经完成认证的会话。
 */
@RestController
@RequestMapping("/api/v1/auth")
class AuthController {
    private final AccountService accounts;
    private final SessionRegistry sessions;

    /**
     * 修改密码委托账号服务，
     * 当前会话的退出仍通过框架处理。
     */
    AuthController(AccountService accounts, SessionRegistry sessions) {
        this.accounts = accounts;
        this.sessions = sessions;
    }

    /**
     * 新密码提交成功后结束所有已注册会话，
     * 前端回到登录页。
     * 当前请求立即清理 Cookie，
     * 其他浏览器下次请求会收到未登录响应。
     * 先更新数据库再改变会话状态，
     * 旧密码验证失败时不影响正常登录。
     * 修改入口默认受到 CSRF 与认证保护，
     * 密码不会进入返回体。
     *
     * 登录上下文提供正在修改的用户名。
     * 账号服务以旧哈希比较作为同步写入条件。
     * 更新失败时请求不会触发退出。
     * 更新成功以后先标记其他认证会话过期。
     * 当前会话立即销毁并清除应用路径下的 Cookie。
     * 前端随后使用正常登录流程验证新凭据。
     */
    @PutMapping("/password")
    ResponseEntity<Void> password(@Valid @RequestBody PasswordChange change,
            org.springframework.security.core.Authentication authentication,
            HttpServletRequest request, HttpServletResponse response) {
        accounts.changePassword(authentication.getName(), change.currentPassword(), change.newPassword());
        sessions.getAllSessions(authentication.getPrincipal(), false).forEach(SessionInformation::expireNow);
        new SecurityContextLogoutHandler().logout(request, response, authentication);
        new CookieClearingLogoutHandler("YITU_SESSION").logout(request, response, authentication);
        return ResponseEntity.noContent().build();
    }

    /** 明确区分用于确认身份的旧口令和首次生效的新口令。 */
    record PasswordChange(@NotBlank @Size(max = 256) String currentPassword,
            @NotBlank @Size(min = 12, max = 256) String newPassword) {}

    /**
     * 在首次登录和会话更新后取出当前令牌。
     * 访问延迟令牌会触发框架生成并保存。
     * 禁止缓存，避免浏览器或网关复用已经过期的令牌。
     */
    @GetMapping("/csrf")
    /**
     * 该接口对未登录浏览器开放，
     * 登录本身也是需要防护的写请求。
     * 框架在创建令牌时可能创建匿名会话，
     * 成功认证后会按默认策略轮换身份。
     * 浏览器每次写操作先读取当前值，
     * 避免将上一个会话的令牌附带进新请求。
     * 响应体包含的是用于防跨站提交的令牌，
     * Session Cookie 仍不可由脚本读取。
     */
    ResponseEntity<Envelope<CsrfData>> csrf(CsrfToken token) {
        var data = new CsrfData(token.getHeaderName(), token.getToken());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Envelope<>(data));
    }

    /**
     * 确认当前浏览器的真实身份。
     * 安全链确保未登录请求在进入 Controller 前返回 401。
     * 只返回当前界面所需的用户名。
     */
    @GetMapping("/me")
    /**
     * 后端认证失败时跳过此方法，
     * 交给过滤器返回稳定的 HTTP 401。
     * 客户端由此区分未登录和上游故障，
     * 受到保护的页面不判断本地布尔标志。
     * 已登录时读取 Principal 防止利用请求参数挑选要查看的账号。
     * 用户名称用于展示；
     * 后续业务所有者应解析持久的账号 ID。
     */
    ResponseEntity<Envelope<AccountData>> me(Principal principal) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Envelope<>(new AccountData(principal.getName())));
    }

    /**
     * 成功响应的数据包装。
     * 通用请求追踪在基础业务阶段补齐。
     */
    record Envelope<T>(T data) {}

    /**
     * 前端使用服务端提供的 headerName，
     * 避免在浏览器代码中重复维护安全配置。
     */
    record CsrfData(String headerName, String token) {}

    /**
     * 已认证账号的展示信息，
     * 凭据字段完全留在认证模块内部。
     */
    record AccountData(String username) {}
}
