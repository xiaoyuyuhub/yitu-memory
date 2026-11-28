package com.yitu.palace;

import static com.yitu.common.web.Api.conflict;
import static com.yitu.common.web.Api.invalid;
import static com.yitu.common.web.Api.missing;
import static com.yitu.palace.PalaceData.*;

import com.yitu.asset.AssetService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import com.yitu.settings.SettingsService;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 用户住宅的持久化边界。每个用户一个场景，墙体草模与可编辑物件分开。
 * 写操作先锁场景头，再校验并写物件，最后回读同一事务的版本。
 * 场景版本冲突时不改变任何摆件；前端可以保留自己的本地草稿。
 */
@Service
class PalaceService {
    /**
     * 数据库行锁仅覆盖当前场景的读写，
     * 没有全局阻塞其它账号。
     * 媒体检查只读取已经入库的元数据，
     * 不在场景事务中访问网络或等待大文件解码。
     * 注入时钟确保预检创建与应用遵循相同的时间源，
     * JSON 序列化复用项目选定的配置。
     */
    private final PalaceMapper mapper;
    private final AssetService assets;
    private final JsonMapper json;
    private final Clock clock;
    private final SettingsService settings;

    /**
     * 资源和时钟复用已有应用基建，不从用户路径直接读取文件。
     * 写操作先取得用户锁，使成品删除与摆件绑定按提交顺序处理。
     */
    PalaceService(PalaceMapper mapper, AssetService assets, JsonMapper json, Clock clock, SettingsService settings) {
        this.mapper = mapper;
        this.assets = assets;
        this.json = json;
        this.clock = clock;
        this.settings = settings;
    }

    /**
     * 首次访问创建默认摆件，此后即使全部删除也不重新播种。
     * 场景头和对象需要来自同一保存结果，
     * 否则 UI 可能获取到旧版本以及新的坐标。
     * 对本用户场景加锁期间读取全部对象，
     * 保证这个版本能作为后续写入依据。
     * 首次初始化还需要同一个事务协调唯一键，
     * 因此查询的事务不可标为只读。
     */
    @Transactional
    Scene get(UUID owner) {
        return snapshot(owner, lockedHead(owner));
    }

    /**
     * 完整快照与版本共同提交。一处失败会回滚整个场景。
     * 这里承接 HTTP 提交的完整摆件集合，
     * 需要加锁后再读取现有对象判断差异。
     * 同一个 revision 只能被成功消费一次，
     * 行锁释放后重试的请求会看到更新版本。
     * 移除、排序和吸附设置协同提交，
     * 不会出现开关保存而坐标未保存的情况。
     */
    @Transactional
    Scene save(UUID owner, Save input) {
        // 用户锁在场景锁之前取得，避免和解绑动作形成反向等待。
        settings.lock(owner);
        return save(owner, lockedHead(owner), input);
    }

    /** 锁定只改变一个字段，避免多个界面各自发明不同的锁语义。 */
    @Transactional
    Scene lock(UUID owner, UUID id, Lock input) {
        // 用户锁在场景锁之前取得，避免和解绑动作形成反向等待。
        settings.lock(owner);
        Head head = lockedHead(owner);
        requireVersion(head, input.expectedRevision());
        /**
         * 先获取已经保存的顺序和原始属性，
         * 避免按钮动作覆盖浏览器没有显示的字段。
         * 若另一窗口刚修改对象，
         * 前面的版本断言会拒绝继续操作。
         * 修改锁位后仍走普通写入校验，
         * 服务两条路径因此遵循相同约束。
         */
        var items = rows(owner);
        if (items.stream().noneMatch(item -> item.id().equals(id))) throw missing();
        return save(owner, head, new Save(head.revision(), head.gridSnap(), items.stream()
                .map(item -> item.id().equals(id) ? item.withLock(input.locked()) : item).toList()));
    }

    /**
     * 导出当前快照及资源校验清单；媒体字节仍由认证下载接口负责。
     * 布局由当前事务内的一致快照生成，
     * 因此清单和物件同时反映同一版数据。
     * 原文件凭据和内部存储地址不会被打包，
     * 只记录素材标识用于同实例恢复。
     * 对资源清单排序后，
     * 多次导出可预期地排列相同条目。
     */
    @Transactional
    Layout export(UUID owner) {
        Scene scene = snapshot(owner, lockedHead(owner));
        return new Layout(1, scene.baseLayoutVersion(), scene.gridSnap(), scene.objects(),
                dependencies(owner, scene.objects(), List.of()).values().stream()
                        .sorted(java.util.Comparator.comparing(Resource::id)).toList());
    }

    /** 预检不覆盖场景，使用十分钟凭证绑定当前版本与原始候选。 */
    @Transactional
    Ticket validateImport(UUID owner, Layout layout) {
        Head head = lockedHead(owner);
        if (layout.version() != 1 || !BASE.equals(layout.baseLayoutVersion())) throw invalid("不支持的宫殿布局版本");
        checkItems(owner, layout.objects());
        requireLockedItems(rows(owner), layout.objects());
        /**
         * 只为当前对象实际使用的资源建立清单，
         * 同一文件被多处引用也只占一项。
         * 预检期间存储候选而不推进场景版本，
         * 当前界面可以继续查看原场景。
         * 过期背景数据随用户下一次提交清理，
         * 避免空闲时为单机部署引入额外定时器。
         * 凭证指向规范化后的保存命令，
         * 验证后的布局不需要重新依赖客户端文件。
         */
        var refs = dependencies(owner, layout.objects(), layout.resources());
        OffsetDateTime now = OffsetDateTime.now(clock);
        mapper.clearExpired(owner, now);
        UUID id = UUID.randomUUID();
        String payload = json.writeValueAsString(new Save(head.revision(), layout.gridSnap(), layout.objects()));
        OffsetDateTime expires = now.plusMinutes(10);
        mapper.stage(owner, id, head.revision(), payload, digest(payload), expires);
        return new Ticket(id, head.revision(), layout.objects().size(), refs.size(), expires);
    }

    /**
     * 确认只应用已经预检并绑定同一版本的候选。
     * 此入口不走后台任务，
     * 仅应用规模受限的本地候选。
     * 修改状态和场景采用同一事务，
     * 读取失败时不会留下假成功的凭证。
     * 同时提交两次确认时，
     * 先完成的一次被第二次识别为已经用过。
     */
    @Transactional
    Scene apply(UUID owner, UUID id) {
        // 用户锁在场景锁之前取得，避免和解绑动作形成反向等待。
        settings.lock(owner);
        Head head = lockedHead(owner);
        /**
         * 先锁场景保持全局一致的锁顺序，
         * 再定位这个账号的待确认凭证。
         * 状态和值都由服务器判断，
         * 确认按钮显示可用也必须再次检查。
         * 目标版本绑定防止覆盖预检后产生的新编辑，
         * 材料快照回读后仍经过通用保存规则。
         * 提交完成才将这次凭证标记结束，
         * 事务失败时不会把未完成的命令标作已应用。
         */
        Import staged = mapper.pending(owner, id);
        if (staged == null) throw missing();
        if (!"VALIDATED".equals(staged.status()) || !staged.expiresAt().isAfter(OffsetDateTime.now(clock))) {
            throw conflict("导入凭证已使用或过期");
        }
        requireVersion(head, Long.toString(staged.targetRevision()));
        Save input = json.readValue(staged.payload(), Save.class);
        Scene scene = save(owner, head, input);
        mapper.applied(owner, id);
        return scene;
    }

    /**
     * 插入结果说明本事务是否首次创建。
     * 已存在场景时跳过写入，不会补回用户删掉的对象。
     */
    private Head lockedHead(UUID owner) {
        var head = mapper.head(owner, true);
        if (head != null) return head;
        /**
         * 同一个账号可能同时打开两个浏览器页签，
         * 最先插入者负责一次性创建默认内容。
         * 另一个事务跟随数据库唯一键等待，
         * 随后读取已存在的场景和版本。
         * 事务任一步失败会连同默认摆件回退，
         * 不会留下空的半成品场景头。
         */
        boolean created = mapper.initialize(owner, BASE) == 1;
        head = mapper.head(owner, true);
        if (created) mapper.upsert(owner, head.id(), defaults());
        return head;
    }

    /** 使用已经持有的场景锁作为 CAS 与物件写入的共同边界。 */
    private Scene save(UUID owner, Head head, Save input) {
        /**
         * 在执行资源及旧数据检查前先比较版本，
         * 过期请求可以尽早结束。
         * 更新前验证生成的坐标、类型和附件，
         * 防止先删后查时触发难以定位的半途失败。
         * 删除和批量写在同一个事务边界中，
         * 行数异常会连同版本推进一并回滚。
         * 返回前重新从持久层读取，
         * 保证客户端收到实际写入的顺序和版本。
         */
        requireVersion(head, input.expectedRevision());
        checkItems(owner, input.objects());
        requireLockedItems(rows(owner), input.objects());
        dependencies(owner, input.objects(), List.of());
        if (mapper.advance(owner, head.revision(), input.gridSnap()) != 1) throw conflict("宫殿已在另一窗口修改");
        mapper.removeAbsent(owner, input.objects());
        if (!input.objects().isEmpty() && mapper.upsert(owner, head.id(), input.objects()) != input.objects().size()) {
            throw conflict("物件标识已被占用");
        }
        return snapshot(owner, mapper.head(owner, false));
    }

    /** 拒绝重复标识、不一致的图片或 GLB 类型、越界坐标及无效卡片。 */
    private void checkItems(UUID owner, List<Item> items) {
        if (items == null || items.size() > MAX_OBJECTS) throw invalid("物件数不能超过 " + MAX_OBJECTS);
        index(items);
        /**
         * 验证卡片时按标识去重，
         * 多件物品可以指向同一张卡且无需重复查询。
         * 坐标沿用 Y 向上约定，
         * 宽高按对象类型留空时保留默认渲染行为。
         * 所有位置和比例在进入 SQL 前验证边界，
         * 即使 JSON 转换器接收异常浮点也会被拒绝。
         * 只有图片和 GLB 才允许带资源标识，
         * 资源是否同类由后续的库存投影判断。
         */
        var cards = new java.util.HashSet<UUID>();
        for (Item item : items) {
            Position point = item.position();
            range(point.x(), -1000, 1000);
            range(point.y(), -1000, 1000);
            range(point.z(), -1000, 1000);
            range(item.rotationYDegrees(), -360, 360);
            range(item.scale(), .05, 10);
            if (item.width() != null) range(item.width(), .1, 5);
            if (item.height() != null) range(item.height(), .1, 5);
            boolean media = item.kind() == Kind.IMAGE || item.kind() == Kind.GLB;
            if (media != (item.assetId() != null)) throw invalid("物件类型和资源不匹配");
            UUID card = item.knowledgeCardId();
            if (card != null && cards.add(card) && !mapper.hasCard(owner, card)) throw invalid("关联卡片不存在");
        }
    }

    /** 同一个资源可用于多个对象，元数据只读一次，再逐项检查用途。 */
    private Map<UUID, Resource> dependencies(UUID owner, List<Item> items, List<Resource> expected) {
        Map<UUID, Resource> result = new HashMap<>();
        for (Item item : items) {
            if (item.assetId() == null) continue;
            var resource = result.computeIfAbsent(item.assetId(), id -> {
                var stored = assets.metadata(owner, id);
                return new Resource(id, stored.kind(), stored.mime(), stored.originalName(), stored.sha256());
            });
            if (item.kind() == Kind.GLB ? !"GLB".equals(resource.kind())
                    : !List.of("SVG", "IMAGE").contains(resource.kind())) throw invalid("文件类型不能用于该物件");
        }
        /**
         * 缺少清单时仍从真实素材验证当前草稿，
         * 例如窗口版本冲突后下载的草稿可重新预检。
         * 布局清单给出摘要后逐项核对资源依赖，
         * 避免替换了文件却仍然拿旧摘要确认。
         */
        if (expected != null) for (Resource listed : expected) {
            if (listed == null || !result.containsKey(listed.id())
                    || !result.get(listed.id()).sha256().equals(listed.sha256())) throw invalid("布局资源校验不匹配");
        }
        return result;
    }

    /** 锁定对象可单独解锁，解锁请求里不能顺带编辑或删除它。 */
    private void requireLockedItems(List<Item> current, List<Item> incoming) {
        /**
         * 只检查现存锁定对象的替换语义，
         * 普通未锁定对象仍允许在同一请求更新。
         * 对比时允许单独变化锁位，
         * 其它字段必须与服务端投影一致。
         * 如果传入列表漏掉了锁定对象，
         * 按隐式删除处理并拒绝整个写入。
         */
        Map<UUID, Item> byId = index(incoming);
        for (Item old : current) {
            if (!old.locked()) continue;
            Item next = byId.get(old.id());
            if (next == null || !old.withLock(next.locked()).equals(next)) {
                throw conflict("请先解锁物件：" + old.name());
            }
        }
    }

    /** 界面生成 UUID 防止离线编辑冲突，服务器仍单独拒绝重复记录。 */
    private Map<UUID, Item> index(List<Item> items) {
        Map<UUID, Item> result = new HashMap<>();
        for (Item item : items) {
            if (result.putIfAbsent(item.id(), item) != null) throw invalid("物件标识重复");
        }
        return result;
    }

    /**
     * 浮点值必须有限，边界与数据库检查一起生效。
     * 范围检查是持久化前的通用边界，
     * 位置、缩放、尺寸和角度各自传入不同阈值。
     * 对无穷和非数字先执行显式判断，
     * 避免其绕开普通范围比较。
     * 整数样式的输入仍以浮点存储，
     * 保留精确摆放需要的小数。
     */
    private void range(double value, double low, double high) {
        if (!Double.isFinite(value) || value < low || value > high) throw invalid("物件坐标或尺寸超出允许范围");
    }

    /** 返回正在编辑的那份场景，保留后端顺序和版本。 */
    private Scene snapshot(UUID owner, Head head) {
        return new Scene(head.id(), head.title(), head.baseLayoutVersion(), head.revision(), head.gridSnap(), rows(owner));
    }

    /** 将平面 JDBC 行转换成公开坐标结构。 */
    private List<Item> rows(UUID owner) {
        return mapper.items(owner).stream().map(PalaceMapper.FlatItem::item).toList();
    }

    /** 所有修改入口统一用同一个版本冲突语义。 */
    private void requireVersion(Head head, String revision) {
        if (!head.revision().equals(revision)) throw conflict("宫殿已更新，请重新加载或导出当前草稿");
    }

    /** 将预检的确切候选以摘要伴随存储。 */
    private String digest(String payload) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("JVM 缺少 SHA-256", failure);
        }
    }

    /** 草模使用约定的房间坐标，示例物件本身可以自由移除。 */
    private List<Item> defaults() {
        /**
         * 家具中心和路标取自统一部件坐标，
         * 能以米为单位和浏览器楼层对齐。
         * 家具位置是接地高度，
         * 玄关与厨房的文字说明刻意抬离地面。
         * 每条初始记录生成独立标识，
         * 第一份导出和后续修改能据此识别同一实例。
         */
        return List.of(
                seed(Kind.SOFA, "客厅沙发", -3.0, 0, 1.6, "#877cad"),
                seed(Kind.TABLE, "客厅茶几", -1.3, 0, 1.7, "#906b50"),
                seed(Kind.DESK, "办公桌", -4.5, 0, .0, "#8f7248"),
                seed(Kind.BED, "卧室床", -3.4, 0, -2.6, "#879cb5"),
                seed(Kind.CABINET, "卧室柜", -1.25, 0, -3.75, "#9f785b"),
                seed(Kind.FRIDGE, "厨房冰箱", 2.7, 0, -2.9, "#c3cedb"),
                seed(Kind.LABEL, "玄关检查牌", 4.4, 1.55, 2.95, "#4956a4"),
                seed(Kind.LABEL, "厨房步骤牌", 3.8, 1.35, -3.8, "#376f76"));
    }

    /** 示例色彩及文字是可编辑的普通数据。 */
    private Item seed(Kind kind, String name, double x, double y, double z, String color) {
        return new Item(UUID.randomUUID(), kind, name, name, new Position(x, y, z), 0, 1,
                null, null, color, y == 0 ? Anchor.FLOOR : Anchor.CENTER, false, false, null, null);
    }
}
