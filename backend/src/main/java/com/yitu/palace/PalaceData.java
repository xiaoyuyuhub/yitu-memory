package com.yitu.palace;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * 三维业务只持久场景和物件数据。
 * Three.js 内部对象、相机和控制器不进入接口。
 * 位置单位为米，Y 为高度，旋转统一使用度。
 */
public final class PalaceData {
    /**
     * 实施方案以五百个物件作为一份场景的容量样本。
     * 普通保存、布局恢复和完整备份使用同一个数量约束，
     * 避免正常保存的场景在恢复时被另一个入口拒绝。
     * 这里的限制是持久快照的数量，房屋草模并不计入。
     */
    public static final int MAX_OBJECTS = 500;
    /**
     * 固定住宅墙体与持久摆件分开，场景版本选择对应草模。
     * 草模由前端代码生成，
     * 后端用版本标记保证浏览器选择对应的几何。
     * 同一版本共享房间坐标和尺度，
     * 保存的坐标因而能脱离资源渲染独立恢复。
     * 需要调整固定结构时应新增版本，
     * 避免旧布局中的摆放悄悄偏移。
     */
    static final String BASE = "apartment-v1";
    /** 系统绘制的基础物件与用户上传的图片、模型分开。 */
    enum Kind { LABEL, SYMBOL, IMAGE, GLB, BOX, SPHERE, SOFA, TABLE, BED, FRIDGE, CABINET, DESK, ANIMAL }
    /** FLOOR 的位置在底部，CENTER 的位置在形状中心。 */
    enum Anchor { FLOOR, CENTER }

    /** 所有轴在应用端另行拒绝 NaN、无穷值及越界数字。 */
    record Position(double x, double y, double z) {}
    /**
     * 实例变换与图形宽高独立。
     * 图片和模型引用私有资源 ID；知识卡关联可为空。
     * 颜色为六位十六进制 RGB，不接受作为 CSS 表达式的内容。
     */
    /**
     * 对象标识表示一个摆放实例，
     * 同一素材可复制成多个不同位置的实例。
     * 名称用于场景列表与辨认对象，
     * 显示文本可与名称不同。
     * 空宽高代表由类型或素材决定初始尺寸，
     * 比例再作用于整张画框或整个家具。
     * 是否隐藏只影响渲染和命中测试，
     * 不影响保存及导出。
     * 锁定保留编辑保护，
     * 重进页面也能识别。
     * 锚点用于确定位置对应形状的哪个部位，
     * 例如落地家具默认以底边对齐。
     */
    record Item(@NotNull UUID id, @NotNull Kind kind, @NotBlank @Size(max = 150) String name,
            @NotNull @Size(max = 2000) String text, @NotNull Position position,
            double rotationYDegrees, double scale, Double width, Double height,
            @Pattern(regexp = "#[0-9a-fA-F]{6}") String color, @NotNull Anchor anchor,
            boolean hidden, boolean locked, UUID assetId, UUID knowledgeCardId) {
        /** 只替换锁状态，其余属性与服务器持有的对象保持一致。 */
        Item withLock(boolean nextLock) {
            return new Item(id, kind, name, text, position, rotationYDegrees, scale, width, height, color,
                    anchor, hidden, nextLock, assetId, knowledgeCardId);
        }
    }
    /** 版本以十进制字符串传输，避免浏览器整数精度损失。 */
    record Head(UUID id, String title, String baseLayoutVersion, String revision, boolean gridSnap) {}
    /** 场景读取保持持久顺序，属性面板不从 Mesh 推断版本。 */
    record Scene(UUID id, String title, String baseLayoutVersion, String revision, boolean gridSnap, List<Item> objects) {}
    /**
     * 对整个摆件快照 CAS，导入与普通保存共用验证。
     * 版本格式限制便于数据库按整数比较，
     * 也使非法字符串在进入事务前被拒绝。
     * 空对象列表表示明确清空所有未锁对象，
     * 与缺少列表字段的非法请求不同。
     * 布尔包装值区分显式关闭吸附和遗漏字段，
     * 最大规模和逐个校验在入口已有约束。
     */
    record Save(@NotBlank @Pattern(regexp = "[1-9][0-9]{0,17}") String expectedRevision,
            @NotNull Boolean gridSnap, @NotNull @Size(max = MAX_OBJECTS) List<@NotNull @Valid Item> objects) {}
    /**
     * 资源清单便于核对布局依赖，资源字节由已授权内容地址提供。
     * 清单摘要采用素材存储时计算的哈希，
     * 页面无需把所有图片和模型下载一遍。
     * 名称和媒体类型供用户辨认文件。
     * 资源标识只在当前实例有意义，
     * 另一数据库可能不存在对应素材。
     */
    record Resource(UUID id, String kind, String mime, String name, String sha256) {}
    /** 同实例布局文件用原资源 ID，跨实例资产搬运由完整备份负责。 */
    record Layout(int version, @NotBlank String baseLayoutVersion, @NotNull Boolean gridSnap,
            @NotNull @Size(max = MAX_OBJECTS) List<@NotNull @Valid Item> objects, List<Resource> resources) {}
    /** 导入预检凭证绑定当前项目版本，有效期内才能确认。 */
    record Ticket(UUID id, String revision, int objects, int resources, OffsetDateTime expiresAt) {}
    /**
     * 从已成功存储的草稿恢复候选，避免预检后客户端换包。
     * 持久层投影只读取应用所需的字段，
     * 元信息不返回整个候选正文给界面。
     * 到期时间采用带偏移的数据库类型，
     * 避免浏览器和服务器地域改变后产生歧义。
     */
    record Import(UUID id, long targetRevision, String status, String payload, OffsetDateTime expiresAt) {}
    /** 锁定命令也是版本化业务写入。 */
    record Lock(@NotBlank @Pattern(regexp = "[1-9][0-9]{0,17}") String expectedRevision,
            @NotNull Boolean locked) {}
}
