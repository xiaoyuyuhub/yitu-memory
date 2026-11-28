package com.yitu.asset;

import com.yitu.auth.CurrentOwner;
import com.yitu.common.web.Api;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * 资源上传与读取的 HTTP 边界。
 * 浏览器只传资源 UUID，
 * 预览和下载共享同一个归属校验。
 *
 * 资源接口既供表单上传也供卡片读取。
 * 上传成功后的 ID 可以临时留在用户表单。
 * 只有后续保存请求会真正建立业务关联。
 * 原始媒体类型从检测结果读取而非 URL 解析。
 * 预览和下载的权限校验一致。
 * 前者在同页显示，后者附有文件名提示。
 * 共享代理不应为二进制内容启用缓存。
 * 资源路径用于前端媒体 URL，仍通过应用前缀。
 */
@RestController
@RequestMapping("/api/v1/assets")
class AssetController {
    private final AssetService assets;
    private final CurrentOwner owners;

    /**
     * 依赖实际资源服务，
     * 控制器不读取用户文件路径。
     */
    AssetController(AssetService assets, CurrentOwner owners) {
        this.assets = assets;
        this.owners = owners;
    }

    /**
     * 上传 multipart 文件，
     * 返回可绑定的资源 ID。
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    Api.Result<AssetService.Metadata> upload(@RequestParam MultipartFile file,
            Principal account, HttpServletRequest request) throws IOException {
        return Api.ok(assets.upload(owners.require(account), file), request);
    }

    /**
     * 预览仅返回当前满足清理条件的前一百项。
     * 页面展示文件名和大小，用户确认后只提交它看见的标识。
     */
    @GetMapping("/cleanup")
    Api.Result<List<AssetService.Unused>> unused(Principal account, HttpServletRequest request) {
        return Api.ok(assets.unused(owners.require(account)), request);
    }

    /**
     * 清理写操作要求登录、CSRF 和维护许可。
     * 服务会重新核对当前引用，不直接采信预览期间的结果。
     * 返回实际移除的记录数，便于页面处理已经重新关联的附件。
     */
    @PostMapping("/cleanup")
    Api.Result<Integer> cleanup(@Valid @RequestBody Selection input, Principal account, HttpServletRequest request) {
        return Api.ok(assets.cleanup(owners.require(account), input.ids()), request);
    }

    /**
     * 浏览器只传已经明确确认的资源标识。
     * 每次不超过一百项，也不允许空选择触发隐式全量清理。
     */
    record Selection(@NotEmpty @Size(max = 100) List<@NotNull UUID> ids) {}

    /**
     * 获取尺寸和原文件名供图片表单预览，
     * 仍校验归属。
     */
    @GetMapping("/{id}")
    Api.Result<AssetService.Metadata> metadata(@PathVariable UUID id, Principal account,
            HttpServletRequest request) {
        return Api.ok(assets.metadata(owners.require(account), id), request);
    }

    /**
     * 对已验证图片使用内联预览，
     * 文件类型来自持久元数据。
     */
    @GetMapping("/{id}/content")
    ResponseEntity<Resource> content(@PathVariable UUID id, Principal account) {
        return file(assets.download(owners.require(account), id), false);
    }

    /**
     * 作为附件传输，
     * 中文名称按 Content-Disposition 规范编码。
     */
    @GetMapping("/{id}/download")
    ResponseEntity<Resource> download(@PathVariable UUID id, Principal account) {
        return file(assets.download(owners.require(account), id), true);
    }

    /**
     * 私有资源不经共享缓存，
     * 避免退出后由门户缓存直接提供此前文件。
     * 下载 filename 由 Spring 序列化，
     * 清理后的名称不参与磁盘路径。
     */
    private ResponseEntity<Resource> file(AssetService.Download download, boolean attachment) {
        var metadata = download.metadata();
        var disposition = attachment ? ContentDisposition.attachment() : ContentDisposition.inline();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition
                        .filename(metadata.originalName(), StandardCharsets.UTF_8).build().toString())
                // 即使用户将联想图作为独立文档打开，也限制脚本与外部依赖。
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; sandbox")
                .contentType(MediaType.parseMediaType(metadata.mime()))
                .contentLength(metadata.byteSize()).body(download.resource());
    }
}
