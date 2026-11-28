package com.yitu.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * 单实例维护门。正常 API 与模型执行持共享锁。
 * 备份验证、恢复和素材清理使用独占锁，避免文件切换期间有其他读写。
 * HTTP 响应完成才释放许可，文件下载也受保护。
 * 注册早于认证，排除恢复后携带旧认证结果继续写入的竞态。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RestoreGate extends OncePerRequestFilter {
    /**
     * 独占条件只使用 Servlet 已解析的应用路径，
     * 匹配规则从不包含代理上的域名或固定部署前缀。
     * 恢复服务另查当前线程确实获得独占许可，
     * 避免绕开匹配后执行删除操作。
     * 初始模板面向 Compose 的单应用容器，
     * 同一账户的数据写操作都经过这道进程内门。
     */
    private static final java.util.regex.Pattern APPLY =
            java.util.regex.Pattern.compile("/api/v1/backup/import/[^/]+/apply");
    private final ReentrantReadWriteLock gate = new ReentrantReadWriteLock();
    private final JsonMapper json;

    RestoreGate(JsonMapper json) { this.json = json; }

    /**
     * Worker 调用期间只持 JVM 许可，外部模型请求仍在数据库事务之外。
     * 恢复已开始时本轮跳过，由正常轮询处理剩余任务。
     * 工作执行异常仍由 Worker 的调用边界处理。
     */
    public void work(Runnable action) {
        /**
         * AI 领取和模型执行受同一个共享许可，
         * 确认恢复时数据库队列不会同时被工作线程改变。
         * 未获许可的线程直接结束本轮，
         * 不会占住执行槽排队。
         * 外部请求没有数据库事务，
         * 这把锁只协调单进程内的维护操作。
         */
        var lock = gate.readLock();
        if (!lock.tryLock()) return;
        try {
            action.run();
        } finally {
            lock.unlock();
        }
    }

    /** 服务复核独占许可，路径改写或直接调用也不能绕过维护边界。 */
    public void requireExclusive() {
        /**
         * 只读和写锁分别由同一个外层 Servlet 请求取得，
         * 内部不能在持共享许可时隐式升级。
         * 直接调用恢复服务如果没有外层独占事务边界，
         * 立即拒绝，防止普通请求路径覆盖数据。
         */
        if (!gate.isWriteLockedByCurrentThread()) throw Api.conflict("维护请求未取得独占许可");
    }

    /**
     * 独占请求不排长队。已有写入或模型调用时保留凭证，用户可以重试。
     * 请求路径去掉 Servlet context path，门控规则不依赖部署前缀。
     * 健康检查继续可用，运维仍可判断容器是否存活。
     */
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        /**
         * 不检查静态和健康入口，
         * 备份期间仍能快速健康探测。
         * 相同后端可用不同的应用前缀启动，
         * 差异由 Servlet context path 承担。
         * 不让压缩包入口根据上传文件名决定是否保有维护许可。
         */
        String path = request.getServletPath();
        if (!path.startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }
        /**
         * 普通写入、读取和下载都应观察单一数据库代，
         * 只要请求还未结束就保留共享许可。
         * 校验阶段会运行试写事务，
         * 因此也需要在实际事务周围拥有独占权限。
         * 确认与预检分别可能返回暂时忙，
         * 候选状态在该分支未被消费。
         */
        // 清理预览允许共享访问，仅明确的提交才暂停相邻读写。
        boolean exclusive = (path.equals("/api/v1/assets/cleanup") && "POST".equals(request.getMethod()))
                || path.equals("/api/v1/backup/import/validate")
                || APPLY.matcher(path).matches();
        java.util.concurrent.locks.Lock lock = exclusive ? gate.writeLock() : gate.readLock();
        /**
         * 繁忙时响应 503 并建议短暂等待，
         * 用户可继续使用已经拿到的恢复凭证重试。
         * 不让 HTTP 线程等待可能持续较久的模型网络调用，
         * 也避免在维护期间让旧编辑积压到恢复之后。
         * 输出沿用统一的业务错误包装，
         * 不会泄露另一个进行中的请求内容。
         */
        if (!lock.tryLock()) {
            response.setStatus(503);
            response.setHeader("Retry-After", "2");
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            json.writeValue(response.getOutputStream(), new Api.Failure("MAINTENANCE",
                    "当前有请求正在处理，请稍后重试维护操作", request.getRequestId(), List.of()));
            return;
        }
        try {
            /**
             * 认证和实际写入在整个独占范围内执行，
             * 过期会话需要重新从认证过滤器判断。
             * 同步下载直到输出结束才退出本调用，
             * 媒体不能在浏览器仍在读时被成功恢复删除。
             * 发生异常也会释放许可，
             * 包括网络断开、文件错误和事务回滚。
             */
            chain.doFilter(request, response);
        } finally {
            lock.unlock();
        }
    }
}
