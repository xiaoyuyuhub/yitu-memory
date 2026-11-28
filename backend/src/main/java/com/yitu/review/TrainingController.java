package com.yitu.review;

import static com.yitu.review.ReviewData.*;

import com.yitu.auth.CurrentOwner;
import com.yitu.common.web.Api;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

/**
 * 训练 HTTP 入口。
 * 调用方只传操作目标、提交版本和必要文本。
 * 实际当前题、份额、归属和时间点都在服务层处理。
 * 将结果映射到明确投影，
 * 避免揭晓前泄露完整卡片内容。
 *
 * 路径参数必须能解析成合法 UUID。
 * 权限来自正在认证的浏览器会话。
 * 请求正文不会携带所有者或用户时区。
 * 版本字段影响训练状态的并发控制。
 * 确认前的页面不能代替服务决定状态转换。
 * 错误响应保留通用状态码与请求标识。
 * 各方法直接调用服务，保持事务只有一个入口。
 */
@RestController
@RequestMapping("/api/v1/training")
class TrainingController {
    private final TrainingService training;
    private final CurrentOwner owners;

    /**
     * 同一身份解析也用于卡库，
     * 用户不能从请求选择访问他人的范围。
     */
    TrainingController(TrainingService training, CurrentOwner owners) {
        this.training = training;
        this.owners = owners;
    }

    /** 预览题数与剩余份额，实际队列由创建事务计算。 */
    @GetMapping("/plan")
    Api.Result<Plan> plan(Principal account, HttpServletRequest request) {
        return Api.ok(training.plan(owners.require(account)), request);
    }

    /** 同一创建键重试复用原会话。 */
    @PostMapping("/sessions")
    Api.Result<View> start(@RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Start input,
            Principal account, HttpServletRequest request) {
        return Api.ok(training.start(owners.require(account), key, input), request);
    }

    /**
     * 读取当前活动会话或 null，
     * 刷新后不能误建第二份。
     */
    @GetMapping("/sessions/active")
    Api.Result<View> active(Principal account, HttpServletRequest request) {
        return Api.ok(training.active(owners.require(account)), request);
    }

    /**
     * 按已知 ID 读取完整进度，
     * 适用于当前会话和完成回看。
     */
    @GetMapping("/sessions/{sid}")
    Api.Result<View> session(@PathVariable UUID sid, Principal account, HttpServletRequest request) {
        return Api.ok(training.session(owners.require(account), sid), request);
    }

    /** 手工保存回忆文本，不进入评分事务。 */
    @PutMapping("/sessions/{sid}/items/{iid}/recall")
    Api.Result<View> recall(@PathVariable UUID sid, @PathVariable UUID iid, @Valid @RequestBody Recall recall,
            Principal account, HttpServletRequest request) {
        return Api.ok(training.recall(owners.require(account), sid, iid, recall), request);
    }

    /**
     * 请求提示后先持久化提示标记，
     * 再返回用于显示的提示。
     */
    @PostMapping("/sessions/{sid}/items/{iid}/hint")
    Api.Result<View> hint(@PathVariable UUID sid, @PathVariable UUID iid, @Valid @RequestBody Version input,
            Principal account, HttpServletRequest request) {
        return Api.ok(training.hint(owners.require(account), sid, iid, input), request);
    }

    /**
     * 仅允许当前题揭晓，
     * 服务根据持久状态决定公开内容。
     */
    @PostMapping("/sessions/{sid}/items/{iid}/reveal")
    Api.Result<View> reveal(@PathVariable UUID sid, @PathVariable UUID iid, @Valid @RequestBody Version input,
            Principal account, HttpServletRequest request) {
        return Api.ok(training.reveal(owners.require(account), sid, iid, input), request);
    }

    /**
     * 实践是独立可持久化的用户内容，
     * 不代替主动回忆评分。
     */
    @PutMapping("/sessions/{sid}/items/{iid}/practice")
    Api.Result<View> practice(@PathVariable UUID sid, @PathVariable UUID iid, @Valid @RequestBody Practice input,
            Principal account, HttpServletRequest request) {
        return Api.ok(training.practice(owners.require(account), sid, iid, input), request);
    }

    /** 跳过不写评分日志，也不消耗今日额度。 */
    @PostMapping("/sessions/{sid}/items/{iid}/skip")
    Api.Result<View> skip(@PathVariable UUID sid, @PathVariable UUID iid, @Valid @RequestBody Version input,
            Principal account, HttpServletRequest request) {
        return Api.ok(training.skip(owners.require(account), sid, iid, input), request);
    }

    /** 评分幂等键与目标、等级及页面版本一同参与核对。 */
    @PostMapping("/sessions/{sid}/items/{iid}/grade")
    Api.Result<GradeResult> grade(@PathVariable UUID sid, @PathVariable UUID iid,
            @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Grade input,
            Principal account, HttpServletRequest request) {
        return Api.ok(training.grade(owners.require(account), sid, iid, key, input), request);
    }

    /** 结束后返回截至当时的完成量，不改动历史评分。 */
    @PostMapping("/sessions/{sid}/end")
    Api.Result<View> end(@PathVariable UUID sid, Principal account, HttpServletRequest request) {
        return Api.ok(training.end(owners.require(account), sid), request);
    }
}
