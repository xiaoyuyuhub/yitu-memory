package com.yitu.settings;

import com.yitu.auth.CurrentOwner;
import com.yitu.common.web.Api;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.security.Principal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 训练和 AI 偏好入口。
 * 设置只从会话的用户归属读取，
 * 不允许调用方传入要修改的 owner ID。
 *
 * 设置页可直接访问，也可刷新恢复。
 * 读取结果只属于会话中的所有者。
 * 写入体不包含账号名称或数据库 ID。
 * 失败时不改变客户端的现有保存版本。
 * 改密使用认证模块，避免训练设置接触凭据。
 */
@RestController
@RequestMapping("/api/v1/settings")
class SettingsController {
    private final SettingsService settings;
    private final CurrentOwner owners;

    /** 装配 HTTP 到业务服务的短调用链。 */
    SettingsController(SettingsService settings, CurrentOwner owners) {
        this.settings = settings;
        this.owners = owners;
    }

    /**
     * 首次打开设置或刷新时获取最新版本，
     * 后续写入附带此值。
     */
    @GetMapping
    Api.Result<SettingsService.Settings> get(Principal account, HttpServletRequest request) {
        return Api.ok(settings.read(owners.require(account)), request);
    }

    /**
     * 保存有效值并返回数据库的新版本，
     * 避免客户端自行推算版本。
     */
    @PutMapping
    Api.Result<SettingsService.Settings> put(@Valid @RequestBody SettingsService.Change change,
            Principal account, HttpServletRequest request) {
        return Api.ok(settings.update(owners.require(account), change), request);
    }
}
