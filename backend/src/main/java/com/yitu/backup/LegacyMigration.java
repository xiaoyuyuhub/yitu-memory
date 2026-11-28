package com.yitu.backup;

import static com.yitu.backup.BackupData.*;
import static com.yitu.common.web.Api.invalid;

import com.yitu.asset.AssetService;
import com.yitu.review.FsrsScheduler;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * V6 原型只在这一入口解释。
 * 旧字符串 ID 先映射到 UUID，其他表引用映射后的键。
 * 旧评分保留真实等级和时间，正式 FSRS 从新周期开始。
 * 旧简化三角网格能重新封装为静态 GLB，原始纹理不在旧文件中。
 */
@Component
class LegacyMigration {
    /**
     * 旧原型的记忆类型是小写英文键，
     * 迁移通过大小写无关的固定枚举匹配正式类型。
     * 宫殿的物件类型与记忆类型不同，
     * 需要按原型的按钮和演示数据分别识别。
     * 能用当前基本形状表达的模型映射为对应几何，
     * 无法识别的对象写入预检报告。
     * 旧画框在缺少图像时采用保留文字的标签，
     * 有图像时生成正式图片资产。
     */
    private static final Set<String> TYPES = Set.of("CONCEPT", "SEQUENCE", "SCENARIO", "HABIT", "PRINCIPLE");
    private static final Map<String, String> SHAPES = Map.ofEntries(
            Map.entry("label", "LABEL"), Map.entry("painting", "LABEL"), Map.entry("portrait", "LABEL"),
            Map.entry("symbol", "SYMBOL"), Map.entry("animal", "ANIMAL"), Map.entry("book", "BOX"),
            Map.entry("cube", "BOX"), Map.entry("table", "TABLE"), Map.entry("plant", "SPHERE"),
            Map.entry("sofa", "SOFA"), Map.entry("bed", "BED"), Map.entry("fridge", "FRIDGE"),
            Map.entry("shelf", "CABINET"), Map.entry("glb", "GLB"), Map.entry("desk", "DESK"));
    private final JsonMapper json;
    private final AssetService assets;
    private final Clock clock;

    /**
     * 转换器不接管业务事务，
     * 只在暂存目录生成可验证的候选。
     * 创建时间和自然日归属使用注入时钟与目标时区，
     * 避免复用测试和生产存在差异的主机默认时区。
     * 媒体验证复用正式资源服务，
     * 因此迁移与新上传遵循相同的数据边界。
     */
    LegacyMigration(JsonMapper json, AssetService assets, Clock clock) {
        this.json = json;
        this.assets = assets;
        this.clock = clock;
    }

    /**
     * 返回的候选不再携带外部文件名，
     * 记录采用正式数据库列名供统一归档器使用。
     * 预检界面可以显示迁移影响范围和警告，
     * 无需重新请求旧 JSON 的正文。
     */
    record Converted(Scope scope, ObjectNode rows, Map<UUID, Path> media, List<String> warnings) {}

    /**
     * 临时转换状态只属于一次请求，映射表不会跨文件累积。
     * 每次解析持有独立的源 ID 映射，
     * 在遍历历史前先完成原文和卡片转换。
     * 映射只用于原始字符串引用，
     * 不会把原型数据中的任意 ID 当成生产路径。
     * 资源表同样以新的 UUID 归档，
     * 暂存目录移动时可以完整复用这组引用。
     */
    private record Input(ObjectNode rows, Map<UUID, Path> media, List<String> warnings,
                         Map<String, UUID> cards, Map<String, UUID> notes, ZoneId zone, Path scratch) {}

    /**
     * 文件通过原型正式导出的标记选择结构。
     * 布局文件允许只更换宫殿，其余业务数据在确认时保留。
     */
    Converted convert(Path source, Path scratch, String timeZone) throws IOException {
        /**
         * 文件类型通过 JSON 自身的格式标记识别，
         * 上传后的名字只用于浏览器选择传输类型。
         * 根节点必须是对象，
         * 合法但不同格式的 JSON 将在进入数据库前被拒绝。
         * Jackson 对结构解析失败只生成可读的校验提示，
         * 不会回显私人的原始正文。
         */
        JsonNode original;
        try (var stream = Files.newInputStream(source)) {
            original = json.readTree(stream);
        } catch (tools.jackson.core.JacksonException error) {
            throw invalid("原型 JSON 无法读取");
        }
        if (original == null || !original.isObject()) throw invalid("原型 JSON 缺少对象");
        /**
         * 只接受正式记录支持的 V6 全量或布局标记，
         * 不对未提供的旧数据库格式猜测映射。
         * 迁移后的容器仍有全量表目录，
         * 仅凭证里的局部作用域决定不替换其它内容。
         * 原型设置没有自带时区，
         * 已在目标部署保存的时区作为自然日解释依据。
         */
        String marker = original.path("type").asText();
        Scope scope = Set.of("yitu_palace_layout_v1", "yitu_palace_layout_v2").contains(marker) ? Scope.PALACE : Scope.FULL;
        if (scope == Scope.FULL && original.path("version").asInt() != 3) throw invalid("仅支持 V6 原型的 v3 JSON");
        var rows = json.createObjectNode();
        for (Table table : Table.values()) rows.putArray(table.relation);
        ZoneId zone = ZoneId.of(timeZone);
        var input = new Input(rows, new LinkedHashMap<>(), new ArrayList<>(), new HashMap<>(), new HashMap<>(), zone, scratch);
        /**
         * 全量格式按业务依赖分三次转换，
         * 先解析偏好和知识，再处理关联到正式卡的历史。
         * 宫殿对象可选卡片引用需要等待卡片映射完成，
         * 局部布局则没有要覆盖的卡片表。
         * 附加的迁移警告用于明确新旧学习周期，
         * 用户可据此决定是否确认替换。
         */
        if (scope == Scope.FULL) {
            settings(input, original.path("settings"));
            knowledge(input, original);
            history(input, original);
            input.warnings().add("原型复习记录标为 LEGACY。保留旧评分与日期，正式 FSRS 从新周期开始。");
        }
        palace(input, scope == Scope.FULL ? original.path("palace") : original);
        return new Converted(scope, rows, input.media(), List.copyOf(input.warnings()));
    }

    /**
     * 偏好只映射原型实际保存的三个数值。
     * 原型没有时区与模型网络授权，迁移采用当前时区并关闭 AI。
     */
    private void settings(Input input, JsonNode old) {
        /**
         * 原型上限键不同于正式设置字段，
         * 保留日总量和新卡额度之间的约束。
         * 历史版本可能允许非正式的保持率，
         * 迁入前给出回退档位的明确报告。
         * 原型离线演示授权不代表用户允许外部模型，
         * 创建全量候选时默认关闭新环境的该功能。
         */
        int daily = old.path("max").asInt(8);
        int fresh = old.path("newMax").asInt(3);
        double retention = old.path("retention").asDouble(.90);
        if (daily < 1 || daily > 100 || fresh < 0 || fresh > Math.min(30, daily)) throw invalid("原型训练上限超出范围");
        if (retention != .85 && retention != .90 && retention != .95) {
            input.warnings().add("原型目标保持率不是正式档位，恢复为 90%。");
            retention = .90;
        }
        row(input, Table.SETTINGS).put("daily_limit", daily).put("new_limit", fresh).put("desired_retention", retention)
                .put("zone_id", input.zone().getId()).put("ai_enabled", false).put("version", 1)
                .put("updated_at", now(input).toString());
    }

    /** 先建立原文映射，再处理可以明确关联的草稿和正式卡。 */
    private void knowledge(Input input, JsonNode original) throws IOException {
        /**
         * 旧原文的标识先转成正式 UUID，
         * 因此同一文件出现重复标识属于数据错误。
         * 原始创建日期只含年月日时放在本地零点，
         * 以便用户在熟悉的自然日查看记录。
         * 每条原文带自己的幂等命令键，
         * 这个键取自新标识，不会与业务已提交的命令混淆。
         */
        for (JsonNode note : array(original.path("notes"), false)) {
            /**
             * 原型 ID 可能含日期前缀或其它普通字符，
             * 只要求有值且长度适当。
             * 始终生成新的 UUID 保持目标业务契约，
             * 源字符串未被写入数据库主键。
             */
            String oldId = required(note, "id", 200);
            UUID id = newId(input.notes(), oldId);
            JsonNode draft = note.path("aiDraft");
            String title = required(note, "title", 200);
            String text = required(note, "content", 1_000_000);
            String category = field(note, "category", 200);
            String created = when(input, note.path("created")).toString();
            /**
             * 只有可识别的旧加工稿进入正式稿件表，
             * 对应原文仍能在收集箱重新做人工加工。
             * 原型的稿件由浏览器本地规则生成，
             * 因此使用人工来源，不伪造外部模型执行记录。
             * 原文和草稿的版本从初次保存开始，
             * 旧导出不包含可以恢复的并发版本。
             */
            String kind = draft.isObject() ? memoryType(input, draft, title) : null;
            row(input, Table.NOTE).put("id", id.toString()).put("title", title).put("original", text).put("category", category)
                    .put("requested_type", kind == null ? "AUTO" : kind).put("allow_ai", false)
                    .put("status", kind == null ? "INBOX" : "REVIEW_READY").put("create_key", id.toString())
                    .put("create_hash", BackupArchive.digest(note.toString().getBytes(StandardCharsets.UTF_8)))
                    .put("version", 1).put("created_at", created).put("updated_at", created);
            /**
             * 稿件与明确包含它的原文建立外键，
             * 不会按标题相似度猜测两个独立记录关联。
             * 加工状态由可迁移稿件存在与否决定，
             * 既有原文可在目标实例重新打开。
             */
            if (kind != null) {
                var value = row(input, Table.DRAFT).put("id", UUID.randomUUID().toString()).put("note_id", id.toString())
                        .put("source_note_version", 1).put("title", title).put("category", category).put("origin", "MANUAL")
                        .put("version", 1).put("created_at", created).put("updated_at", created);
                value.putArray("warnings");
                content(input, value, draft, kind);
            }
        }
        /**
         * 旧卡片有自己的主键和完整问答，
         * 通过先建立卡片映射恢复后续评分和实践。
         * 原型确认入库时删除源笔记，
         * 导出中通常没有可可靠回连的原文 ID。
         * 原始知识内容仍作为知识卡自身快照保存，
         * 不臆造已经被删除的收集记录。
         */
        for (JsonNode card : array(original.path("knowledge"), true)) {
            String title = required(card, "title", 200);
            String kind = memoryType(input, card, title);
            if (kind == null) continue;
            UUID id = newId(input.cards(), required(card, "id", 200));
            String created = when(input, card.path("created")).toString();
            var value = row(input, Table.CARD).put("id", id.toString()).put("title", title)
                    .put("original", required(card, "original", 1_000_000)).put("category", field(card, "category", 200))
                    .put("created_at", created).put("updated_at", created).put("archived", card.path("archived").asBoolean())
                    .put("version", 1).put("allow_ai", false);
            required(card, "question", 2000);
            required(card, "answer", 10000);
            content(input, value, card, kind);
            /**
             * 旧到期日期仍作为新周期的开始时点，
             * 自然日按照目标时区转换为真实瞬间。
             * 当前调度状态由官方库初始化，
             * 无需把旧演示算法的 stability 或 difficulty 填成 FSRS。
             * 已评分次数从零开始，
             * 历史部分保留在独立来源标记的日志中。
             */
            OffsetDateTime due = when(input, card.path("due"));
            var schedule = row(input, Table.SCHEDULE).put("card_id", id.toString()).put("generation", 1)
                    .put("algorithm", "FSRS-6").put("library_version", "1.0.0").put("policy_version", "v1")
                    .put("state", "NEW").put("due_at", due.toString()).put("review_count", 0).put("lapse_count", 0)
                    .put("version", 1).put("updated_at", now(input).toString());
            schedule.set("scheduler_state", json.readTree(FsrsScheduler.initialize(id, due)));
        }
    }

    /** 原型内置模板采用 LEGACY_SVG，用户上传的图片保留 UPLOAD 来源。 */
    private void content(Input input, ObjectNode row, JsonNode source, String kind) throws IOException {
        /**
         * 草稿可在部分问题缺失时仍然可编辑，
         * 正式成品在调用处另有问答必填校验。
         * 将旧原型的应用场景对应正式实践描述，
         * 并保留生成提示和视觉联想说明。
         * 图像识别完成后只将新的资产 UUID 写入正文，
         * 不在数据库 JSON 保存巨大的 data URL。
         */
        row.put("memory_type", kind).put("question", field(source, "question", 2000)).put("answer", field(source, "answer", 10000))
                .put("mnemonic", field(source, "mnemonic", 4000)).put("practice_scene", field(source, "scene", 4000))
                .put("visual_scene", field(source, "visualScene", 4000)).put("visual_prompt", field(source, "visualPrompt", 6000));
        /**
         * 原型内置 SVG 已经内嵌在导出链接里，
         * 解析后还要走现行 SVG 清理。
         * 生成后的 SVG 来源与真实模型输出分开，
         * 图库标签可以解释图片如何产生。
         * 没有图像时不创建占位文件，
         * 数据库字段仍清楚表示没有素材。
         */
        Asset image = image(input, source.path("image").asText(""));
        row.put("visual_source", image == null ? "NONE" : image.svg() ? "LEGACY_SVG" : "UPLOAD");
        if (image != null) row.put("visual_asset_id", image.id().toString());
    }

    /**
     * 旧等级按用户可见语义逐级对应正式等级。
     * 没有问答、算法前后状态的记录保留 SQL NULL。
     * 旧间隔按当时的本地日历保存为到期日期，不填补新的 FSRS 状态。
     */
    private void history(Input input, JsonNode original) {
        /**
         * 原型历史引用旧知识 ID，
         * 这里只能迁移能找到正式对应卡片的评分。
         * 孤立记录产生警告并保留在原始导出中，
         * 不会把不存在的卡片重新创建成空卡。
         * 评分值由原型用户语义映射，
         * 旧零级是忘记而非未知等级。
         */
        for (JsonNode review : array(original.path("reviews"), false)) {
            UUID card = input.cards().get(review.path("knowledgeId").asText());
            if (card == null) {
                warn(input, "存在找不到知识卡的评分，原记录仍在旧 JSON 文件中。");
                continue;
            }
            /**
             * 从零起算的旧等级加一得到正式存储范围，
             * 后续历史 API 可区分这条记录的来源。
             * 旧纪录可以带提示状态，
             * 这一字段决定用户看到的评分背景。
             * 转换不填写算法输入和输出，
             * 原始问答快照缺失时也保存真实的空值。
             */
            int grade = review.path("grade").asInt(-1);
            if (grade < 0 || grade > 3) throw invalid("原型评分必须是 0 至 3");
            UUID id = UUID.randomUUID();
            OffsetDateTime at = when(input, review.path("at"));
            var value = row(input, Table.REVIEW).put("id", id.toString()).put("card_id", card.toString()).put("generation", 1)
                    .put("rating", grade + 1).put("request_key", id.toString()).put("source", "LEGACY")
                    .put("request_hash", BackupArchive.digest(review.toString().getBytes(StandardCharsets.UTF_8)))
                    .put("reviewed_at", at.toString()).put("first_review", false).put("hint_used", review.path("hint").asBoolean())
                    .put("recall_text", "").put("algorithm", "V6-DEMO").put("library_version", "prototype");
            /**
             * 原型的间隔表示本地日历中的天数，
             * 翻译后的日期给用户复查历史。
             * 这个历史到期和当前正式排期各自保存，
             * 不会在恢复后把卡片退回旧演示状态。
             * 缺失间隔时保持空值，
             * 不根据题目重建原型没有保存的评分结果。
             */
            int interval = review.path("interval").asInt(0);
            if (interval > 0) value.put("next_due_at", at.atZoneSameInstant(input.zone()).toLocalDate().plusDays(interval)
                    .atStartOfDay(input.zone()).toOffsetDateTime().toString());
        }
        /**
         * 实践记录可以脱离同一次评分存在，
         * 建立直接指向对应知识卡的外键。
         * 老原型标记为行动的记录按行动保存，
         * 其余已知实践归入情景类型。
         * 原始时间戳用于创建和更新时间，
         * 恢复时不把所有历史看作今天新发生。
         */
        for (JsonNode old : array(original.path("history"), false)) {
            UUID card = input.cards().get(old.path("knowledgeId").asText());
            if (card == null) {
                warn(input, "存在找不到知识卡的实践，原记录仍在旧 JSON 文件中。");
                continue;
            }
            String at = when(input, old.path("at")).toString();
            row(input, Table.PRACTICE).put("id", UUID.randomUUID().toString()).put("card_id", card.toString())
                    .put("kind", "action".equals(old.path("kind").asText()) ? "ACTION" : "SCENARIO")
                    .put("content", required(old, "note", 10000)).put("version", 1).put("created_at", at).put("updated_at", at);
        }
    }

    /**
     * 坐标保留原值，角度从弧度转换，缺失高度回退到地面。
     * 图像及静态网格有新资产 ID，关联卡片使用同一映射。
     */
    private void palace(Input input, JsonNode old) throws IOException {
        /**
         * 旧布局没有正式宫殿 ID，
         * 转换为同一场景下的一组正式条目。
         * 固定住宅几何继续使用当前的草模版本，
         * 旧导出只拥有物件与简化网格。
         * 创建场景和物件使用同一时间，
         * 排序号沿用原导出顺序。
         */
        UUID scene = UUID.randomUUID();
        String now = now(input).toString();
        row(input, Table.SCENE).put("id", scene.toString()).put("title", "我的记忆宫殿")
                .put("base_layout_version", "apartment-v1").put("revision", 1).put("grid_snap", true)
                .put("created_at", now).put("updated_at", now);
        /**
         * 同一个旧网格键可能被多个实例引用，
         * 把网格重新封装一次即可复用新素材。
         * 每个物件都有独立的新实例键，
         * 因此同一网格仍可使用不同坐标和比例。
         * 显示用图片优先获得真实图像资产，
         * 无需用一张空白模型模拟画框。
         */
        Map<String, UUID> meshIds = new HashMap<>();
        for (JsonNode object : array(old.path("objects"), true)) {
            String name = required(object, "name", 150);
            String kind = SHAPES.get(object.path("type").asText());
            if (kind == null) {
                warn(input, "无法迁移的摆件类型：" + name);
                continue;
            }
            Asset image = image(input, object.path("dataUrl").asText(""));
            UUID media = image == null ? null : image.id();
            if (media != null) kind = "IMAGE";
            /**
             * GLB 在 V6 可能只保留网格顶点和近似颜色，
             * 没有原始模型文件可以逐字节恢复。
             * 已有顶点通过新 GLB 容器继续显示，
             * 无法读取的网格用物件名列入报告。
             * 旧 JSON 中的文件名和键不转成磁盘路径，
             * 缺失时需要用户从原模型文件重新上传。
             */
            if ("GLB".equals(kind)) {
                String key = object.path("assetId").asText();
                media = meshIds.get(key);
                if (media == null) {
                    byte[] model = mesh(old.path("meshes").path(key));
                    if (model == null) {
                        warn(input, "缺少可转换的 GLB 几何，请重新导入原模型：" + name);
                        continue;
                    }
                    media = addAsset(input, model, "GLB", "model/gltf-binary", "V6-model.glb").id();
                    meshIds.put(key, media);
                    warn(input, "GLB 从旧三角网格转换，原始材质、贴图与模型层级需重新导入原文件。");
                }
            }
            /**
             * V6 不同时间生成的布局可能没有 Y 字段，
             * 回退到零米并显示迁移解释。
             * 图片和标签以中心作为位置参考，
             * 基础家具则以底边作为地面参考。
             * 旋转单位在迁移边界转换，
             * 保持原值方向但收敛到业务可接受区间。
             */
            if (!object.has("y")) warn(input, "缺少 Y 高度的摆件已按 0 米迁移。");
            var value = row(input, Table.OBJECT);
            value.put("id", UUID.randomUUID().toString()).put("scene_id", scene.toString())
                    .put("ordinal", input.rows().path(Table.OBJECT.relation).size() - 1)
                    .put("kind", kind).put("name", name).put("text_content", field(object, "text", 2000))
                    .put("x", number(object, "x", 0)).put("y", number(object, "y", 0)).put("z", number(object, "z", 0))
                    .put("rotation_y_degrees", Math.toDegrees(number(object, "rot", 0)) % 360)
                    .put("scale", number(object, "s", 1)).put("hidden", object.path("hidden").asBoolean())
                    .put("locked", object.path("locked").asBoolean()).put("created_at", now).put("updated_at", now)
                    .put("anchor", Set.of("LABEL", "SYMBOL", "IMAGE").contains(kind) ? "CENTER" : "FLOOR");
            /**
             * 原型用零代表部分模型自动尺寸，
             * 迁移时不写入无效零宽或零高。
             * 如果文件提供大于零的尺寸，
             * 让 PostgreSQL 再核对正式范围。
             * 合法颜色用于较简单的图形配色，
             * 未知颜色留给正式编辑器的默认材质。
             */
            double width = number(object, "w", 0);
            double height = number(object, "h", 0);
            if (width > 0) value.put("width", width);
            if (height > 0) value.put("height", height);
            String color = object.path("color").asText();
            if (color.matches("#[0-9a-fA-F]{6}")) value.put("color", color);
            if (media != null) value.put("asset_id", media.toString());
            /**
             * 只在全量原型提供了明确外键时建立卡片关系，
             * 没有提供卡片 ID 的旧物件仍可独立使用。
             * 布局只有对象和模型时不尝试猜测目标账号的卡片，
             * 以免无关知识被绑定。
             */
            UUID card = input.cards().get(object.path("knowledgeCardId").asText());
            if (card != null) value.put("knowledge_card_id", card.toString());
        }
    }

    /**
     * 只支持原型真正使用的 SVG 百分号编码及三种栅格 Base64 图片。
     * 格式声明仍要经过与普通上传一致的检测。
     */
    private Asset image(Input input, String url) throws IOException {
        if (url.isEmpty()) return null;
        /**
         * 图片入口只读 V6 存储的 data URL，
         * 不会从导出中的网址获取远程内容。
         * 媒体类型限定在原型实际支持的几种值，
         * Base64 解码错误得到明确的预检失败。
         * 旧 SVG 使用 URI 编码，
         * 需要与二进制 Base64 类型分别读取。
         */
        int comma = url.indexOf(',');
        if (comma < 0) throw invalid("原型图片数据链接不完整");
        String header = url.substring(0, comma).toLowerCase(Locale.ROOT);
        String content = url.substring(comma + 1);
        try {
            if (header.equals("data:image/svg+xml;charset=utf-8") || header.equals("data:image/svg+xml")) {
                /**
                 * 保留纯展示标签及常见绘图内容，
                 * 先清理再计算正式 SHA。
                 * 清理结果与服务资源接口要求一致，
                 * 后续导出不会把原始不安全标记恢复。
                 * 实际内容不符合图片尺寸或格式时，
                 * 预检整体拒绝这份候选。
                 */
                byte[] clean = assets.cleanLegacySvg(URLDecoder.decode(content.replace("+", "%2B"), StandardCharsets.UTF_8));
                return addAsset(input, clean, "SVG", "image/svg+xml", "V6-image.svg");
            }
            String suffix = switch (header) {
                case "data:image/png;base64" -> "png";
                case "data:image/jpeg;base64" -> "jpeg";
                case "data:image/webp;base64" -> "webp";
                default -> throw invalid("原型图片格式不支持");
            };
            return addAsset(input, Base64.getDecoder().decode(content), "IMAGE", "image/" + suffix, "V6-image." + suffix);
        } catch (IllegalArgumentException error) {
            throw invalid("原型图片编码无效");
        }
    }

    private record Asset(UUID id, boolean svg) {}

    /** 转换文件先放在备份暂存区，确认前不向正式媒体卷发布。 */
    private Asset addAsset(Input input, byte[] bytes, String kind, String mime, String name) throws IOException {
        UUID id = UUID.randomUUID();
        /**
         * 媒体文件暂时由转换器生成而未发布，
         * 新的 UUID 只在本次候选中建立关系。
         * 文件大小和摘要取自最终通过校验的字节，
         * 避免把原型内的名称大致匹配成错误资产。
         */
        Path path = input.scratch().resolve("legacy-" + id);
        Files.write(path, bytes);
        int[] dimensions = assets.checkBackupContent(path, kind, mime, bytes.length);
        /**
         * 资产数据库行只包含验证后的 MIME、长度和摘要，
         * 用户看到的名字来自生成的清楚文件类型。
         * SVG 没有固定像素尺寸时保留空值，
         * 普通图片保存解码取得的尺寸。
         * 归档发布后磁盘键由目标服务生成，
         * 不来自原型的媒体引用。
         */
        var row = row(input, Table.ASSET).put("id", id.toString()).put("kind", kind).put("mime", mime).put("original_name", name)
                .put("sha256", BackupArchive.digest(bytes)).put("byte_size", bytes.length).put("status", "READY")
                .put("created_at", now(input).toString());
        if (dimensions != null) row.put("width", dimensions[0]).put("height", dimensions[1]);
        input.media().put(id, path);
        return new Asset(id, "SVG".equals(kind));
    }

    /**
     * 原型只保存非索引三角形，按 GLB 2.0 的 JSON 和 BIN 两个块封装。
     * 坐标重新计算边界供查看器定位，颜色用旧近似值。
     * 不含纹理和外链，因此恢复不需要浏览器从其他路径获取文件。
     */
    private byte[] mesh(JsonNode old) {
        JsonNode vertices = old.path("vertices");
        if (!vertices.isArray() || vertices.size() < 3 || vertices.size() > 45000 || vertices.size() % 3 != 0) return null;
        /**
         * 原型输出的顶点组织是非索引三角列表，
         * 因此正式容器可按浮点顶点数组处理。
         * GLB 二进制块严格使用小端浮点数，
         * 包围盒根据实际有限顶点计算。
         * 异常坐标不会填充进解码器，
         * 只报告旧模型缺失或不支持。
         */
        ByteBuffer binary = ByteBuffer.allocate(vertices.size() * 12).order(ByteOrder.LITTLE_ENDIAN);
        float[] low = { Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY };
        float[] high = { Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY };
        for (JsonNode point : vertices) {
            if (!point.isArray() || point.size() != 3) return null;
            for (int axis = 0; axis < 3; axis++) {
                float value = (float) point.path(axis).asDouble(Double.NaN);
                if (!Float.isFinite(value)) return null;
                low[axis] = Math.min(low[axis], value);
                high[axis] = Math.max(high[axis], value);
                binary.putFloat(value);
            }
        }
        /**
         * 旧简化模型只保存一个近似配色，
         * 颜色分量被转换成 GLTF 所需的浮点数。
         * 无合法配色时选用原型渲染默认色，
         * 保持几何仍能辨认。
         * 这一转换无法推断纹理、动画或原场景层级，
         * 预检会提示此影响。
         */
        String color = old.path("color").asText("#9a8bb3");
        int rgb = color.matches("#[0-9a-fA-F]{6}") ? Integer.parseInt(color.substring(1), 16) : 0x9a8bb3;
        /**
         * GLTF 描述引用唯一的顶点缓冲区，
         * 原型网格不需要共享外部顶点或素材资源。
         * 材质只保留原型记录的近似颜色，
         * 模型节点以简化几何的方式加入场景。
         * 尺寸边界为 GLTF 查看器创建正确缩放提供数据。
         */
        byte[] descriptor = """
                {"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],
                 "meshes":[{"primitives":[{"attributes":{"POSITION":0},"material":0}]}],
                 "buffers":[{"byteLength":%d}],"bufferViews":[{"buffer":0,"byteLength":%d,"target":34962}],
                 "accessors":[{"bufferView":0,"componentType":5126,"count":%d,"type":"VEC3","min":%s,"max":%s}],
                 "materials":[{"doubleSided":true,"pbrMetallicRoughness":{"baseColorFactor":[%s,%s,%s,1],"metallicFactor":0}}]}
                """.formatted(binary.capacity(), binary.capacity(), vertices.size(), json.writeValueAsString(low),
                    json.writeValueAsString(high), (rgb >> 16) / 255d, ((rgb >> 8) & 255) / 255d, (rgb & 255) / 255d)
                .getBytes(StandardCharsets.UTF_8);
        /**
         * 两个块按规范对齐四字节，
         * JSON 填空格消除附加不可解析内容。
         * 写完 JSON 之后写 BIN 长度和标志，
         * 顶点缓冲不引入任何网络寻址字段。
         * 生成文件随后还会通过正常 GLB 校验器，
         * 只有通过后才生成素材表关系。
         */
        int jsonLength = (descriptor.length + 3) & ~3;
        ByteBuffer glb = ByteBuffer.allocate(28 + jsonLength + binary.capacity()).order(ByteOrder.LITTLE_ENDIAN);
        glb.putInt(0x46546c67).putInt(2).putInt(glb.capacity()).putInt(jsonLength).putInt(0x4e4f534a).put(descriptor);
        while (glb.position() < 20 + jsonLength) glb.put((byte) ' ');
        return glb.putInt(binary.capacity()).putInt(0x004e4942).put(binary.array()).array();
    }

    /** 未识别的类型显式报告，原文可保留，但不会伪造知识类别。 */
    private String memoryType(Input input, JsonNode item, String title) {
        String kind = item.path("type").asText().toUpperCase(Locale.ROOT);
        if (TYPES.contains(kind)) return kind;
        warn(input, "未识别的记忆类型，跳过对应稿件或卡片：" + title);
        return null;
    }

    private void warn(Input input, String description) {
        /**
         * 相同问题在多个物件出现时只显示一次通用提示，
         * 已记录具体物件名的警告仍保留辨认线索。
         * 上限防止逐条转换提示膨胀预检响应，
         * 原始导出始终是未迁移内容的来源。
         */
        if (input.warnings().size() < 100 && !input.warnings().contains(description)) input.warnings().add(description);
    }

    /** 原型自然日按用户时区，已带偏移的时刻保留原瞬间。 */
    private OffsetDateTime when(Input input, JsonNode source) {
        /**
         * 仅含日期的值按目标时区转换到日开始，
         * 已经有偏移量的 ISO 时间直接读取。
         * 时区夏令时由 Java 时间规则处理，
         * 而不是手工加减某个固定小时数。
         */
        String date = source.asText("");
        if (date.isBlank()) return now(input);
        try {
            return date.length() == 10 ? LocalDate.parse(date).atStartOfDay(input.zone()).toOffsetDateTime()
                    : OffsetDateTime.parse(date);
        } catch (java.time.DateTimeException error) {
            throw invalid("原型文件包含无效日期");
        }
    }

    private OffsetDateTime now(Input input) { return OffsetDateTime.now(clock.withZone(input.zone())); }

    private ObjectNode row(Input input, Table table) { return ((ArrayNode) input.rows().path(table.relation)).addObject(); }

    private Iterable<JsonNode> array(JsonNode value, boolean required) {
        /**
         * 旧布局独立文件必须提供对象数组，
         * 原型全量文件允许缺少尚未产生的历史或草稿。
         * 存在但类型不符视为损坏数据，
         * 避免把错误版本解释成空数组后覆盖现有内容。
         */
        if (!required && (value.isMissingNode() || value.isNull())) return List.of();
        if (!value.isArray()) throw invalid("原型记录必须包含列表");
        return value;
    }

    private UUID newId(Map<String, UUID> ids, String legacy) {
        UUID id = UUID.randomUUID();
        /**
         * 原型字符串只作为单次转换中的映射键，
         * 不要求具有正式 UUID 的格式。
         * 同一类记录不能重复原标识，
         * 否则关联到评分或物件时有歧义。
         */
        if (ids.putIfAbsent(legacy, id) != null) throw invalid("原型文件包含重复标识");
        return id;
    }

    private String required(JsonNode node, String key, int max) {
        /**
         * 必填文本为空时无法生成可阅读的知识记录，
         * 拒绝复制成空行供用户日后猜测。
         * 校验范围和正式数据库列尺寸相同，
         * 太长时也不会静默截断原内容。
         */
        String value = field(node, key, max);
        if (value.isBlank()) throw invalid("原型记录缺少必填字段：" + key);
        return value;
    }

    private String field(JsonNode node, String key, int max) {
        String value = node.path(key).asText("");
        if (value.length() > max) throw invalid("原型字段超过支持长度：" + key);
        return value;
    }

    private double number(JsonNode node, String key, double fallback) {
        /**
         * 仅原型未保存数值时才使用类型默认值，
         * 提供了 NaN 或无穷值时明确失败。
         * 相对尺寸与场景位置各使用相应单位，
         * 后续统一由恢复试写检查数据库边界。
         */
        if (!node.hasNonNull(key)) return fallback;
        double value = node.path(key).asDouble(Double.NaN);
        if (!Double.isFinite(value)) throw invalid("原型坐标或尺寸无效：" + key);
        return value;
    }
}
