package com.yitu.common.web;

import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * 统一业务 HTTP 响应。
 * Service 使用明确的状态表达业务失败，
 * Controller 返回具类型的数据；
 * 数据库异常不会把 SQL 文本暴露出去。
 *
 * 请求处理分为 MVC 之前和 MVC 之后。
 * 未登录和令牌无效由 Security 报告。
 * 业务异常到达这里时认证已经通过。
 * 请求标识取自容器而非任意客户端输入。
 * 它可用于关联同一请求中的返回值。
 * 客户端只应依赖 code 做自动判断。
 * message 面向用户，可以随需求改写。
 * 字段校验和状态校验有不同修复路径。
 * 前者定位表单，后者通常要重新读取。
 * 成功写入不包含请求体的完整副本。
 * 请求正文可有知识原文或敏感字段。
 * 资源正文单独走 Resource 流式处理。
 * 这样二进制资源无需编码进 JSON。
 * 数据访问故障使用独立错误边界。
 * PostgreSQL 异常可能带失败行和绑定文本，
 * 统一响应只使用请求号，日志只保留异常类别。
 */
@RestControllerAdvice
public class Api {
    /** 请求级跟踪号定位数据库失败，无需在应用日志复制用户原文。 */
    private static final Logger LOG = LoggerFactory.getLogger(Api.class);

    /**
     * 包装成功结果并关联该次 Servlet 请求，
     * 供前端定位失败链路。
     */
    public static <T> Result<T> ok(T value, HttpServletRequest request) {
        return new Result<>(value, request.getRequestId());
    }

    /**
     * 列表和详情使用同一个外层契约，
     * 二进制内容直接返回。
     */
    public record Result<T>(T data, String requestId) {}
    /**
     * 错误体附带请求定位和可定位到表单字段的结构，
     * 不带输入原文。
     */
    public record Failure(String code, String message, String requestId, List<Field> fieldErrors) {}
    /** 字段名用于前端高亮校验失败的控件。 */
    public record Field(String field, String message) {}

    /**
     * 找不到资源与已删除资源共用 404，
     * 不泄露其他归属范围是否存在。
     */
    public static ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "记录不存在或已删除");
    }

    /**
     * 版本冲突提示用户读取最新状态，
     * 再决定是否重做编辑。
     */
    public static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }

    /** 校验失败保持合法请求之外的数据不会进入写事务。 */
    public static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    /**
     * 处理服务层显式分类的预期错误。
     * 错误 code 来自 HTTP 状态枚举。
     */
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<Failure> serviceError(ResponseStatusException error, HttpServletRequest request) {
        String code = HttpStatus.valueOf(error.getStatusCode().value()).name();
        return ResponseEntity.status(error.getStatusCode()).body(
                new Failure(code, error.getReason(), request.getRequestId(), List.of()));
    }

    /**
     * 意外数据库故障在事务退出后才到达 HTTP 层。
     * 保持正常 500 语义，前端不会把失败当作保存成功。
     * 日志关联请求号和异常类型，
     * 避免例外文本包含 SQL 参数、稿件正文或训练快照。
     * 声明式业务冲突仍由原有错误处理返回 409。
     */
    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<Failure> persistenceError(DataAccessException error, HttpServletRequest request) {
        String id = request.getRequestId();
        LOG.error("数据库操作失败，请求 {}，错误类型 {}", id, error.getClass().getSimpleName());
        return ResponseEntity.internalServerError().body(
                new Failure("INTERNAL_ERROR", "保存或读取失败，请稍后重试", id, List.of()));
    }

    /**
     * 校验消息保留字段线索，
     * 但不会原样返回密码、原文或二进制内容。
     *
     * 字段路径可包含嵌套稿件的层级。
     * 客户端可以据此显示哪一部分需调整。
     * 约束消息不应把用户提供的值回显。
     * 尤其避免密码输入或整条知识文本进入错误体。
     * 这里不捕获持久化异常并伪装为成功。
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<Failure> validationError(MethodArgumentNotValidException error, HttpServletRequest request) {
        var fields = error.getBindingResult().getFieldErrors().stream()
                .map(item -> new Field(item.getField(), item.getDefaultMessage())).toList();
        return ResponseEntity.badRequest().body(
                new Failure("VALIDATION_ERROR", "请检查输入字段", request.getRequestId(), fields));
    }

    /**
     * 超出容器上传限制时统一返回 413，
     * 便于区分传输失败和文件格式错误。
     *
     * 这项限制由 Servlet 在进入上传方法前处理。
     * 在请求超过上限时服务不会创建暂存文件。
     * 入口代理也应设置适合的上传总量。
     * 客户端可以通过提示选择尺寸更小的文件。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    ResponseEntity<Failure> uploadTooLarge(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CONTENT_TOO_LARGE).body(
                new Failure("FILE_TOO_LARGE", "上传文件超过大小限制", request.getRequestId(), List.of()));
    }
}
