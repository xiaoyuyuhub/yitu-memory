package com.yitu.palace;

import static com.yitu.palace.PalaceData.*;

import com.yitu.auth.CurrentOwner;
import com.yitu.common.web.Api;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;

/**
 * 记忆宫殿只从认证主体选择个人场景。
 * WebGL 只在浏览器运行，这里交换可读、可验证的数据快照。
 */
@RestController
@RequestMapping("/api/v1/palace")
class PalaceController {
    /**
     * 场景写入的入口统一委托领域服务，
     * 读取时允许服务在事务中建立示例场景。
     * 这里不接收客户端提供的用户标识，
     * 持久化所有者由安全层识别。
     * 请求对象仅用于回传统一的请求追踪号，
     * 避免单独维护一套错误响应格式。
     */
    private final PalaceService palace;
    private final CurrentOwner owners;

    /** HTTP 入口保持无状态，版本冲突由服务层统一决定。 */
    PalaceController(PalaceService palace, CurrentOwner owners) {
        this.palace = palace;
        this.owners = owners;
    }

    /** 读取或初始化用户住宅。 */
    @GetMapping("/scene")
    Api.Result<Scene> get(Principal user, HttpServletRequest request) {
        return Api.ok(palace.get(owners.require(user)), request);
    }

    /**
     * 仅保存已经通过基本 DTO 校验的完整物件快照。
     * 把吸附状态与物件按照同一版本接收，
     * 允许浏览器在一次拖拽结束后批量提交。
     * 对象级的约束先由 DTO 完成，
     * 依赖关系仍需读取当前用户的持久状态。
     * 版本冲突作为独立的响应状态返回，
     * 客户端可据此保留现场。
     */
    @PutMapping("/scene")
    Api.Result<Scene> save(@Valid @RequestBody Save input, Principal user, HttpServletRequest request) {
        return Api.ok(palace.save(owners.require(user), input), request);
    }

    /** 显式锁定操作同样要求场景版本。 */
    @PutMapping("/objects/{id}/lock")
    Api.Result<Scene> lock(@PathVariable UUID id, @Valid @RequestBody Lock input,
            Principal user, HttpServletRequest request) {
        return Api.ok(palace.lock(owners.require(user), id, input), request);
    }

    /** 分享布局文件同时列出所需资源摘要。 */
    @GetMapping("/layout/export")
    Api.Result<Layout> export(Principal user, HttpServletRequest request) {
        return Api.ok(palace.export(owners.require(user)), request);
    }

    /**
     * 验证文件并返回待确认的布局摘要。
     * 客户端提交版本化布局正文，
     * 服务器确认关联资源仍然存在，
     * 再返回等待确认的凭证。
     * 浏览器可以将这次预检作为摘要展示，
     * 让用户看清替换范围后再应用。
     * 后续确认不再从网络读取文件正文。
     */
    @PostMapping("/layout/import/validate")
    Api.Result<Ticket> validate(@Valid @RequestBody Layout input, Principal user, HttpServletRequest request) {
        return Api.ok(palace.validateImport(owners.require(user), input), request);
    }

    /** 只接收预检凭证，不能临时替换导入正文。 */
    @PostMapping("/layout/import/{id}/apply")
    Api.Result<Scene> apply(@PathVariable UUID id, Principal user, HttpServletRequest request) {
        return Api.ok(palace.apply(owners.require(user), id), request);
    }
}
