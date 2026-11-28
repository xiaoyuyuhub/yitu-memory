package com.yitu.insights;

import static com.yitu.insights.InsightData.*;

import com.yitu.auth.CurrentOwner;
import com.yitu.common.web.Api;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

/**
 * 工作台、复习分析与卡片历史的只读边界。
 * 页大小受服务器限制，
 * 查询范围只从当前会话推断。
 *
 * 即使只查询聚合值也需要登录。
 * 查询者归属只从已认证主体解析。
 * 分页参数交由框架做边界检查。
 * 使用历史接口可以验证分析数值。
 * 预览接口不传回算法或策略 JSON。
 * 今日计划走独立的训练查询入口。
 * 工作台的详情跳转保留应用前缀。
 */
@RestController
@RequestMapping("/api/v1")
class InsightController {
    private final InsightService insights;
    private final CurrentOwner owners;

    /** 共用读模型，避免同一指标在两个入口重复实现。 */
    InsightController(InsightService insights, CurrentOwner owners) {
        this.insights = insights;
        this.owners = owners;
    }

    /** 工作台和分析概览使用相同的指标定义。 */
    @GetMapping({"/dashboard", "/insights/summary"})
    Api.Result<Summary> summary(Principal account, HttpServletRequest request) {
        return Api.ok(insights.summary(owners.require(account)), request);
    }

    /** 返回七个有序日期及实际评分数。 */
    @GetMapping("/insights/review-trend")
    Api.Result<List<DayCount>> trend(Principal account, HttpServletRequest request) {
        return Api.ok(insights.trend(owners.require(account)), request);
    }

    /** 预测只覆盖现有卡片当前排期。 */
    @GetMapping("/insights/due-forecast")
    Api.Result<List<DayCount>> forecast(Principal account, HttpServletRequest request) {
        return Api.ok(insights.forecast(owners.require(account)), request);
    }

    /** 返回可回到卡库复核的真实待巩固信息。 */
    @GetMapping("/insights/weak-cards")
    Api.Result<List<WeakCard>> weak(Principal account, HttpServletRequest request) {
        return Api.ok(insights.weak(owners.require(account)), request);
    }

    /** 单卡跨学习代的实际评分，最新记录排在前面。 */
    @GetMapping("/cards/{id}/reviews")
    Api.Result<List<CardReview>> reviews(@PathVariable UUID id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Principal account, HttpServletRequest request) {
        return Api.ok(insights.reviews(owners.require(account), id, page, size), request);
    }

    /**
     * 评分与实践分别作为持久历史，
     * 不将只有实践的题伪造成已评分。
     */
    @GetMapping("/cards/{id}/practices")
    Api.Result<List<CardPractice>> practices(@PathVariable UUID id,
            @RequestParam(defaultValue = "1") @Min(1) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size,
            Principal account, HttpServletRequest request) {
        return Api.ok(insights.practices(owners.require(account), id, page, size), request);
    }
}
