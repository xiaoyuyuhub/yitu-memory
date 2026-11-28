package com.yitu.backup;

import static com.yitu.backup.BackupData.*;

import com.yitu.auth.CurrentOwner;
import com.yitu.common.web.Api;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.web.bind.annotation.*;

/**
 * 备份所有入口继承登录与写入 CSRF 检查。
 * 文件是私有附件，浏览器不会缓存代理中的导出正文。
 * 预检直接传输 ZIP 或旧 JSON，不复用普通小图片的 multipart 上限。
 * 只有明确提交服务端凭证才能覆盖数据。
 */
@RestController
@RequestMapping("/api/v1/backup")
class BackupController {
    /**
     * 应用控制器负责 HTTP 状态、会话清理和内容传输，
     * 事务实例和 ZIP 内容校验集中在服务层。
     * 认证主体从 Spring Security 获取，
     * 任何入口都没有请求体中的所有者参数。
     * 文件传输和 JSON 预检返回分别采用框架适用的响应方式。
     */
    private final BackupService service;
    private final CurrentOwner owners;
    private final SessionRegistry sessions;
    /**
     * 归档名的时间与清单采用同一个应用时钟。
     * 时间信息方便用户在下载目录分辨多个完整备份，
     * 日期和时分秒只用于附件显示。
     * 文件名不是查找数据库快照或授权的依据。
     */
    private final Clock clock;

    BackupController(BackupService service, CurrentOwner owners, SessionRegistry sessions, Clock clock) {
        this.service = service;
        this.owners = owners;
        this.sessions = sessions;
        this.clock = clock;
    }

    /** 下载在当前 Servlet 请求内完成，维护许可覆盖发送期间。 */
    @GetMapping("/export")
    void export(Authentication user, HttpServletResponse response) throws IOException {
        /**
         * 生成成功前无需承诺 HTTP 附件响应头，
         * 如果素材丢失仍可按业务错误反馈。
         * 下载中断会退出这个同步调用，
         * 临时 ZIP 随 finally 清理。
         */
        Path file = service.export(owners.require(user));
        try {
            // 时间后缀区分多次导出，不采用用户提供的文件名。
            // 实际数据的精确导出时刻仍保留在 ZIP 清单。
            String time = OffsetDateTime.now(clock).format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
            send(file, "YITU_BACKUP_" + time + ".zip", response);
        } finally {
            BackupService.delete(file);
        }
    }

    /** 旧全量 JSON 与布局 JSON 由同一转换器识别，预览会显示实际覆盖范围。 */
    @PostMapping(value = "/import/validate", consumes = {"application/zip", "application/json", "application/octet-stream"})
    Api.Result<Preview> validate(Authentication user, HttpServletRequest request) throws IOException {
        /**
         * 由客户端声明的内容类型确定 ZIP 和旧 JSON 的解析分支，
         * 无论分支都会校验实际内容格式。
         * 原始流可以接受比普通图片更大的备份，
         * 字节限制由负责 ZIP 读取的服务执行。
         * 校验使用当前会话的账号，
         * 上传文件自身不能改变这一范围。
         */
        boolean legacy = org.springframework.http.MediaType.APPLICATION_JSON.isCompatibleWith(
                org.springframework.http.MediaType.parseMediaType(request.getContentType()));
        return Api.ok(service.validate(owners.require(user), request.getInputStream(), legacy), request);
    }

    /**
     * 数据提交完成才清理会话。
     * 所有浏览器须重新获取认证和前端快照，避免旧编辑重新写入。
     * 用户的账号和密码保持在目标部署中。
     */
    @PostMapping("/import/{id}/apply")
    Api.Result<Restored> apply(@PathVariable UUID id, Authentication user, HttpServletRequest request) throws IOException {
        /**
         * 恢复写入和文件发布必须先完成，
         * 只有确实提交后才关闭旧会话。
         * 旧浏览器即使持有正确的 CSRF 令牌，
         * 后续请求也需要重新登录。
         * 当前请求完成前仍由维护门保持独占，
         * 避免同时进入的请求沿用恢复前的认证。
         */
        Restored restored = service.apply(owners.require(user), id);
        sessions.getAllSessions(user.getPrincipal(), false).forEach(SessionInformation::expireNow);
        var session = request.getSession(false);
        if (session != null) session.invalidate();
        return Api.ok(restored, request);
    }

    /**
     * 列表只展示本用户已经成功恢复时的预备份，
     * 不把服务器上的临时 ZIP 当作业务记录。
     * 下载 URL 使用不透明标识，
     * 统一门户可在新的应用前缀下继续访问。
     */
    @GetMapping("/recovery")
    Api.Result<List<UUID>> recoveries(Authentication user, HttpServletRequest request) {
        return Api.ok(service.recoveries(owners.require(user)), request);
    }

    @GetMapping("/recovery/{id}")
    void recovery(@PathVariable UUID id, Authentication user, HttpServletResponse response) throws IOException {
        send(service.recovery(owners.require(user), id), "YITU_BEFORE_RESTORE_" + id + ".zip", response);
    }

    /** 临时文件和历史预备份使用相同的下载协议与缓存边界。 */
    private void send(Path file, String name, HttpServletResponse response) throws IOException {
        /**
         * ZIP 的响应不允许由共享代理缓存，
         * 同域的其它应用也不能从其路径取得该文件。
         * 明确传输长度可用于下载状态展示，
         * 文件名由标准附件头公开且不包含存储目录。
         * 文件在持有维护共享许可时直接复制到 Servlet 流，
         * 客户端断开时上层处理正常清理。
         */
        response.setStatus(HttpStatus.OK.value());
        response.setContentType("application/zip");
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(name).build().toString());
        response.setContentLengthLong(Files.size(file));
        Files.copy(file, response.getOutputStream());
    }
}
