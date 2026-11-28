package com.yitu.knowledge;

import static com.yitu.knowledge.AiData.*;

import com.yitu.auth.CurrentOwner;
import com.yitu.common.web.Api;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * 任务入口只提交和查询后台工作，
 * 不等待模型返回。
 * 所有读取范围均来自已认证主体，
 * 不能由客户端指定所有者。
 *
 * 页面可以继续处理其他已保存知识。
 * 队列状态用轻量接口查询。
 * 所有路由的归属由已登录主体推导。
 * 提交结果是 202，不假装生成内容已完成。
 * 手工图像编辑使用 PUT，
 * 与需要等待的模型命令分成两个入口。
 * 已有会话的访问边界与卡库相同。
 * 部署前缀只由 Servlet 和前端管理。
 * 图库只查询成果，不执行任何工作。
 */
@RestController
@RequestMapping("/api/v1")
class AiController {
    private final AiJobs jobs;
    private final CurrentOwner owners;

    /** HTTP 入口和后台 worker 复用同一个持久化服务。 */
    AiController(AiJobs jobs, CurrentOwner owners) {
        this.jobs = jobs;
        this.owners = owners;
    }

    /** 页面区分模型已配置与手工功能可用。 */
    @GetMapping("/ai/status")
    Api.Result<Availability> status(Principal account, HttpServletRequest request) {
        return Api.ok(new Availability(jobs.available(owners.require(account))), request);
    }

    /** 保存原文后才能明确发起知识加工。 */
    @PostMapping("/notes/{id}/analysis-jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    /**
     * 训练或打开卡片不会访问此命令。
     * 它只消费已有对象 ID 和请求键。
     * 自动配图发生在文字稿通过之后。
     * 同一命令可以从数据库恢复。
     * 错误时返回明确的冲突状态。
     */
    Api.Result<View> analyze(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody Options options, Principal account, HttpServletRequest request) {
        return Api.ok(jobs.start(owners.require(account), Target.NOTE, id, key, options.autoVisual()), request);
    }

    /** 草稿和成品共用 SVG 排队规则。 */
    @PostMapping({"/drafts/{id}/svg-jobs", "/cards/{id}/svg-jobs"})
    @ResponseStatus(HttpStatus.ACCEPTED)
    Api.Result<View> draw(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            Principal account, HttpServletRequest request) {
        return Api.ok(jobs.start(owners.require(account), visualTarget(request), id, key, false), request);
    }

    /** 手工源码也走服务端图形验证和版本比较。 */
    @PutMapping({"/drafts/{id}/svg", "/cards/{id}/svg"})
    /**
     * 调用者使用已打开对象的版本。
     * 服务对源码做二次严格处理。
     * 成功只返回新资源的公开 ID。
     * 此前版本不覆盖后来保存的内容。
     * 未经验证的文本不会直接返回给 img。
     */
    Api.Result<UUID> svg(@PathVariable UUID id, @Valid @RequestBody SvgEdit edit,
            Principal account, HttpServletRequest request) throws IOException {
        return Api.ok(jobs.editSvg(owners.require(account), visualTarget(request), id, edit.version(), edit.svg()), request);
    }

    /**
     * 图库使用已出现于当前内容的图片，
     * 不触发任何生成请求。
     */
    @GetMapping("/images")
    Api.Result<KnowledgeData.Page<Visual>> visuals(@RequestParam(defaultValue = "1") @Min(1) int page,
            Principal account, HttpServletRequest request) {
        return Api.ok(jobs.visuals(owners.require(account), page), request);
    }

    /** 近期历史用于刷新后找回执行中的任务。 */
    @GetMapping("/ai-jobs")
    Api.Result<List<View>> recent(@RequestParam Target target, @RequestParam UUID id,
            Principal account, HttpServletRequest request) {
        return Api.ok(jobs.recent(owners.require(account), target, id), request);
    }

    /** 状态查询只暴露可展示投影。 */
    @GetMapping("/ai-jobs/{id}")
    Api.Result<View> get(@PathVariable UUID id, Principal account, HttpServletRequest request) {
        return Api.ok(jobs.get(owners.require(account), id), request);
    }

    /** 用户停止任务，迟到的执行结果不能被发布。 */
    @PostMapping("/ai-jobs/{id}/cancel")
    Api.Result<View> cancel(@PathVariable UUID id, Principal account, HttpServletRequest request) {
        return Api.ok(jobs.cancel(owners.require(account), id), request);
    }

    /** 只有仍匹配已保存内容的失败任务可以重试。 */
    @PostMapping("/ai-jobs/{id}/retry")
    Api.Result<View> retry(@PathVariable UUID id, Principal account, HttpServletRequest request) {
        return Api.ok(jobs.retry(owners.require(account), id), request);
    }

    /** 用应用内路径判别目标，无需依赖部署前缀。 */
    private Target visualTarget(HttpServletRequest request) {
        return request.getRequestURI().substring(request.getContextPath().length()).startsWith("/api/v1/cards/")
                ? Target.CARD : Target.DRAFT;
    }

    /** 能力标记不泄露提供商密钥或内部地址。 */
    record Availability(boolean available) {}
    /** SVG 源码与编辑器当时读取的对象版本一同提交。 */
    record SvgEdit(@Min(1) long version, @NotBlank @Size(max = 1048576) String svg) {}
}
