package com.yitu.common.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Servlet 认证与写请求保护。
 * 配置里的路径相对于 Spring context path，
 * 部署迁移时路由和 Cookie 跟随配置切换，
 * 无需重写过滤链。
 * 前端处理页面导航；
 * API 在认证失败时返回 HTTP 状态，
 * 避免把登录 HTML 混进 JSON。
 *
 * 认证责任划分
 * 认证由框架过滤器完成，
 * 成功时更新 SecurityContext 与 HTTP 会话。
 * 网关只提供同源转发，
 * 不替代任何身份和 CSRF 校验。
 * 应用没有独立的 JWT 签发、公开注册和跨应用共享会话。
 * Session 使用站点内独立名字，
 * 路径和 Secure 属性由运行环境配置。
 * 部署在 HTTPS 门户后，
 * 后端收到的内部 HTTP 不影响外部传输约束。
 * 以相同 HTTP 语义处理浏览器、自动化工具和其他合法客户端请求。
 * 缓存由各认证读取接口显式禁用，
 * 认证结果不经大范围响应缓存。
 */
@Configuration
class SecurityConfiguration {
    /**
     * 跟踪单体进程的认证会话。
     * 用户可同时使用电脑和手机，
     * 改密时可以让所有使用旧凭据的会话失效。
     * 当前应用使用进程内 HttpSession，
     * 注册表与会话有同一生命周期。
     */
    @Bean
    SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    /**
     * 将 Servlet 会话销毁通知传递给注册表。
     * 正常退出和自然过期的会话从索引移除，
     * 避免长期运行积累历史会话。
     */
    @Bean
    HttpSessionEventPublisher sessionEvents() {
        return new HttpSessionEventPublisher();
    }

    /** Argon2id 哈希全部经同一个编码器生成和验证。 */
    @Bean
    PasswordEncoder passwordEncoder() {
        return Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    /**
     * 登录、退出都由 Spring Security 执行。
     * 保留会话固定攻击防护和默认 CSRF 策略。
     * 登录表单使用 URL 编码，由认证过滤器读取；
     * 客户端只依赖状态码与后续身份查询。
     * 健康接口供内部探针读取；
     * 公网网关只把 API 路径交给后端。
     */
    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, SessionRegistry sessions) throws Exception {
        /**
         * 只列出建立会话前必要的入口。
         * 新建业务端点默认继承登录约束。
         * 错误分派要允许框架完成当前响应，
         * 否则已认证客户端的 404 可能变成认证错误。
         * 健康接口由内部容器探测，
         * Nginx 仅代理业务 API，
         * 因此门户不会暴露此端点。
         * 对 CSRF 无效和认证无效使用不同状态，
         * 使前端可以有针对性地更新令牌。
         * 退出操作由框架清除认证并失效会话，
         * 并同步通知浏览器移除已命名的 Cookie。
         * 没有服务端保存的跳转地址，
         * 客户端回跳由明确的 Vue 路由名单限定。
         */
        http.authorizeHttpRequests(requests -> requests
                .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                .requestMatchers("/api/v1/auth/csrf", "/api/v1/auth/login", "/actuator/health").permitAll()
                .anyRequest().authenticated());
        http.sessionManagement(session -> session.maximumSessions(-1).sessionRegistry(sessions)
                .expiredSessionStrategy(event -> writeError(event.getResponse(), 401,
                        "UNAUTHENTICATED", "登录凭据已更新，请重新登录")));
        http.requestCache(cache -> cache.disable());
        http.exceptionHandling(errors -> errors
                .authenticationEntryPoint((request, response, cause) ->
                        writeError(response, 401, "UNAUTHENTICATED", "请登录后继续"))
                .accessDeniedHandler((request, response, cause) ->
                        writeError(response, 403, "FORBIDDEN", "请求未通过校验")));
        /**
         * 认证协议约定
         * 表单字段使用框架默认用户名和密码名称，
         * 客户端通过 URLSearchParams 做转义。
         * 成功返回 204，
         * 浏览器随后调用身份查询拿展示信息，
         * 避免重复定义登录响应。
         * 失败响应故意省略数据库存在性、异常类名与哈希校验详情。
         * 登录成功时会更换会话 ID，
         * 应用无须自行同步匿名会话和已登录会话的 GUID。
         */
        http.formLogin(login -> login.loginProcessingUrl("/api/v1/auth/login")
                .successHandler((request, response, authentication) -> response.setStatus(204))
                .failureHandler((request, response, cause) ->
                        writeError(response, 401, "INVALID_CREDENTIALS", "用户名或密码不正确")));
        http.logout(logout -> logout.logoutUrl("/api/v1/auth/logout")
                .deleteCookies("YITU_SESSION")
                .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204)));
        return http.build();
    }

    /**
     * 过滤器异常发生于 MVC 之前，
     * 直接返回固定的 JSON。
     * 所有字段只来自本类常量，
     * 禁止把框架异常详情或登录参数放入响应。
     */
    private void writeError(HttpServletResponse response, int status, String code, String message)
            throws java.io.IOException {
        /**
         * 响应状态和内容类型在取得 Writer 前设置，
         * 让 Servlet 正确写出中文。
         * 输出文本均由过滤链内的受控字面量生成，
         * 保持最小的认证错误协议。
         * 详细请求链追踪由后续通用错误处理中间件接入；
         * 当前不回显用户名或请求内容。
         */
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("""
                {"code":"%s","message":"%s"}
                """.formatted(code, message));
    }
}
