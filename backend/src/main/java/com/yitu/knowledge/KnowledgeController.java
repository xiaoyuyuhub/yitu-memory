package com.yitu.knowledge;

import static com.yitu.knowledge.KnowledgeData.*;

import com.yitu.auth.CurrentOwner;
import com.yitu.common.web.Api;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * 浏览器端知识管理入口。
 * 路径分别对应原文、手工稿件和成品的生命周期。
 * 这里只解析 HTTP 参数、认证主体和回包；
 * 所有阶段转换都交由服务。
 *
 * Spring 对 JSON 约束的检查在进入方法前完成。
 * 请求头的 UUID 由框架统一转换。
 * 客户端漏传请求头不能进入数据库事务。
 * 搜索、分页等 GET 接口只执行读取。
 * 每个命令之后返回真实保存结果。
 * 这样浏览器不用自己推进业务状态。
 * 已发布资源的二进制传输在 AssetController。
 * 修改密码或读取偏好由对应模块独立处理。
 * 源文删除后的详情返回可见性错误。
 * 成品一旦确认要到卡库编辑。
 * 手工加工不走任何模型端点。
 */
@RestController
@RequestMapping("/api/v1")
class KnowledgeController {
    private final KnowledgeService knowledge;
    private final CurrentOwner owners;

    /**
     * 当前身份只从过滤链进入，
     * 与请求数据分开传给服务。
     */
    KnowledgeController(KnowledgeService knowledge, CurrentOwner owners) {
        this.knowledge = knowledge;
        this.owners = owners;
    }

    /**
     * 查询原文与状态，
     * 页大小由接口限制防止大范围批量读取。
     */
    @GetMapping("/notes")
    Api.Result<Page<Note>> notes(@RequestParam(defaultValue = "") @Size(max = 200) String q,
            @RequestParam(required = false) NoteStatus status,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.notes(owners.require(account), q, status, page, size), request);
    }

    /**
     * 保存原文，
     * 调用方重试同次请求时沿用同一个 UUID 幂等键。
     */
    @PostMapping("/notes")
    @ResponseStatus(HttpStatus.CREATED)
    Api.Result<Note> create(@RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody NoteWrite input,
            Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.create(owners.require(account), key, input), request);
    }

    /**
     * 返回原文和最新的加工入口或成品引用，
     * 可直接恢复上次编辑。
     */
    @GetMapping("/notes/{id}")
    Api.Result<NoteDetail> note(@PathVariable UUID id, Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.note(owners.require(account), id), request);
    }

    /**
     * 保存既有原文，
     * 版本校验保护其他页面已经提交的编辑。
     */
    @PutMapping("/notes/{id}")
    Api.Result<Note> update(@PathVariable UUID id, @Valid @RequestBody NoteWrite input,
            Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.update(owners.require(account), id, input), request);
    }

    /**
     * 删除属于原文软删除流程，
     * 成品有独立的归档和删除入口。
     */
    @DeleteMapping("/notes/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id, @RequestParam String version, Principal account) {
        knowledge.delete(owners.require(account), id, version);
    }

    /**
     * 打开人工加工，
     * 存在持久稿件时直接返回同一个 ID。
     */
    @PostMapping("/notes/{id}/manual-draft")
    Api.Result<Draft> openDraft(@PathVariable UUID id, Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.openDraft(owners.require(account), id), request);
    }

    /**
     * 从成品已删除的原文开一份新稿。
     * 客户端在网络重试时沿用同一个命令键，
     * 成功返回的原文 ID 可直接用于恢复新稿。
     * 用户必须自己审核并确认入库。
     */
    @PostMapping("/notes/{id}/rework")
    @ResponseStatus(HttpStatus.CREATED)
    Api.Result<Note> rework(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.rework(owners.require(account), id, key), request);
    }

    /**
     * 刷新正在加工的稿件，
     * 不需要浏览器本地保存业务数据。
     */
    @GetMapping("/drafts/{id}")
    Api.Result<Draft> draft(@PathVariable UUID id, Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.draft(owners.require(account), id), request);
    }

    /**
     * 可先保存未加工完的问答，
     * 确认流程单独检查完整性。
     */
    @PutMapping("/drafts/{id}")
    Api.Result<Draft> saveDraft(@PathVariable UUID id, @Valid @RequestBody DraftWrite input,
            Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.saveDraft(owners.require(account), id, input), request);
    }

    /**
     * 用针对草稿的命令凭据进行确认，
     * 事务范围不由浏览器协调。
     *
     * 接口接收稿件 UUID，
     * 而不是页面上的临时序号。
     * 同一请求需要保留同一版本和命令键。
     * 提交成功时返回正式卡片的实际 ID。
     * 客户端可以立即跳到成品详情。
     * 这条接口没有参数用于控制算法内部状态。
     * 初始排期由后端服务与库共同决定。
     */
    @PostMapping("/drafts/{id}/confirm")
    Api.Result<Card> confirm(@PathVariable UUID id, @RequestHeader("Idempotency-Key") UUID key,
            @Valid @RequestBody Confirm input, Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.confirm(owners.require(account), id, key, input), request);
    }

    /**
     * 卡库默认查询启用中的卡，
     * 归档筛选可读取已停用的内容。
     */
    @GetMapping("/cards")
    Api.Result<Page<Card>> cards(@RequestParam(defaultValue = "") @Size(max = 200) String q,
            @RequestParam(required = false) Type type, @RequestParam(defaultValue = "false") boolean archived,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.cards(owners.require(account), q, type, archived, page, size), request);
    }

    /**
     * 返回独立成品及当前排期，
     * 详情可在刷新后恢复。
     */
    @GetMapping("/cards/{id}")
    Api.Result<Card> card(@PathVariable UUID id, Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.card(owners.require(account), id), request);
    }

    /** 保存成品更改和用户明确选择的重排选项。 */
    @PutMapping("/cards/{id}")
    Api.Result<Card> updateCard(@PathVariable UUID id, @Valid @RequestBody CardWrite input,
            Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.updateCard(owners.require(account), id, input), request);
    }

    /**
     * 删除命令使用详情版本防止覆盖另一窗口的修改。
     * 输入 ID 只定位当前登录用户的成品。
     * 事务完成后返回空响应，客户端据此移除所选卡片。
     * 成品移除也适用于已归档的卡。
     */
    @DeleteMapping("/cards/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteCard(@PathVariable UUID id, @RequestParam String version, Principal account) {
        knowledge.deleteCard(owners.require(account), id, version);
    }

    /** 转换归档状态时继续保留原问答、资源引用和排期。 */
    @PutMapping("/cards/{id}/archive")
    Api.Result<Card> archive(@PathVariable UUID id, @Valid @RequestBody Archive input,
            Principal account, HttpServletRequest request) {
        return Api.ok(knowledge.archive(owners.require(account), id, input), request);
    }
}
