package com.yitu.backup;

import static com.yitu.backup.BackupData.*;
import static com.yitu.common.web.Api.invalid;

import com.yitu.asset.AssetService;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 归档只读写明确的三个目录级别。
 * 校验以实际解压字节计数，并与数据库素材摘要相互印证。
 * 文件名来自资源 ID 和白名单 MIME，从不拼接用户文件名。
 * 解析后的资源暂时存在备份卷，正式数据库仍指向旧数据。
 */
@Component
class BackupArchive {
    /**
     * 压缩包存在固定的数据入口和清单入口，
     * 方便在读取媒体前先核对数据库版本。
     * 资源名用固定媒体类型推导扩展名，
     * 它只作为 ZIP 内的可读文件名，
     * 不能参与正式媒体卷上的存储路径选择。
     * 清单和数据库正文有各自的字节上限，
     * 数千个 ZIP 条目的组合由总量约束。
     * 不同限制分别约束磁盘、内存和对象数，
     * 不能只检查用户上传的压缩大小。
     */
    private static final String DATA = "database/data.json";
    private static final String MANIFEST = "manifest.json";
    private static final long MIB = 1024L * 1024;
    private static final int MAX_FILES = 5000;
    private static final Map<String, String> EXT = Map.of("image/png", "png", "image/jpeg", "jpg",
            "image/webp", "webp", "image/svg+xml", "svg", "model/gltf-binary", "glb");
    private final JsonMapper json;
    private final Clock clock;
    private final AssetService assets;
    final long uploadLimit;
    private final long expandedLimit;
    // 正文预算也受整个展开预算约束，较小实例可以降低两者。
    private final long dataLimit;

    /**
     * 备份配置在启动时转换成字节，
     * 压缩上限、数据正文和解压上限分别由部署注入。
     * 正文限额的实际值由配置与展开预算的较小值决定，
     * 提升它不会放松 ZIP 外层大小或资产限制。
     * 解压限额小于压缩限额没有实际用途，
     * 应用会尽早报告这种无效配置。
     * 历史文件仍受当前实例的约束，
     * 源实例和目标实例应使用兼容的资源限额。
     */
    BackupArchive(JsonMapper json, Clock clock, AssetService assets,
            @Value("${yitu.backup.max-zip-mb}") int zipMib, @Value("${yitu.backup.max-expanded-mb}") int expandedMib,
            @Value("${yitu.backup.max-data-mb}") int dataMib) {
        if (zipMib < 1 || expandedMib < zipMib || dataMib < 1) throw new IllegalArgumentException("备份大小配置无效");
        this.json = json;
        this.clock = clock;
        this.assets = assets;
        this.uploadLimit = zipMib * MIB;
        this.expandedLimit = expandedMib * MIB;
        this.dataLimit = Math.min(dataMib * MIB, this.expandedLimit);
    }

    /**
     * 先写数据和资源，再写根据实际字节构建的清单。
     * 文件摘要不信任数据库中的旧值，发现磁盘损坏时导出失败。
     * ZIP 在磁盘准备完成后才作为 HTTP 附件发送。
     */
    void write(Path zip, ObjectNode rows, Map<UUID, Path> files) throws IOException {
        if (files.size() > MAX_FILES) throw invalid("备份素材数量超过限制");
        /**
         * 归档条目的声明按写入顺序保存，
         * 排查数据和媒体时可直接对应清单。
         * 写出每个 ZIP 条目结束后再进入下一个，
         * 避免内容在压缩流里跨条目累积。
         * 摘要按原始字节计算，不依赖压缩算法，
         * 目标实例解压后才能独立核对。
         */
        Map<String, Entry> entries = new LinkedHashMap<>();
        try (var output = new ZipOutputStream(Files.newOutputStream(zip))) {
            output.putNextEntry(new ZipEntry(DATA));
            /**
             * Jackson 输出经过限长和摘要后直接进入 ZIP 条目，
             * 不为大型评分历史再创建一块完整字节数组。
             * 计数是真实 UTF-8 字节数，不能从词数或字符数推算。
             * 包装流不拥有 ZIP，Jackson 完成正文后仍可写媒体和清单。
             * 任一条目超限都会使整个临时文件无法发布。
             */
            var body = new DataWriter(output, dataLimit);
            json.writeValue(body, rows);
            output.closeEntry();
            Entry database = body.summary();
            entries.put(DATA, database);
            long total = database.bytes();
            /**
             * 素材是归档表中的完整业务集合，
             * 即使当前没有关联也可能供用户再次使用。
             * 正文文件按该集合逐个复制，
             * 不会将磁盘中的孤儿或私有系统文件打包。
             * 文件元数据中的长度先与文件系统核对，
             * 再在实际读出时验证不会越界。
             * 媒体不可变，因此导出读取它时不必锁数据库连接，
             * 归档失败会整包丢弃。
             */
            for (JsonNode asset : rows.path(Table.ASSET.relation)) {
                UUID id = assetId(asset);
                /**
                 * 素材行由持久查询确定，
                 * 文件系统不会额外枚举卷中的用户文件。
                 * 先按快照中的长度进行跨层核对，
                 * 输出写入仍按独立限长硬性停止。
                 * 这能够检出未完成文件或错误存储卷映射，
                 * 让应用保留失败而非成功返回不完整备份。
                 */
                Path file = files.get(id);
                long size = size(asset);
                if (file == null || !Files.isRegularFile(file) || Files.size(file) != size) {
                    throw invalid("素材缺失或长度变化，无法创建完整备份");
                }
                total += size;
                if (total > expandedLimit) throw invalid("备份解压大小超过限制");
                String name = name(asset);
                output.putNextEntry(new ZipEntry(name));
                /**
                 * 读取时重新计算摘要，
                 * 避免文件静默损坏后还生成看似有效的备份。
                 * 发现实际内容或尺寸与数据库记录不一致，
                 * 整个导出失败并保留当前数据。
                 * 这样恢复端不会收到缺少依赖的成功包，
                 * 源实例也能及时定位丢失素材问题。
                 */
                Entry entry = copy(Files.newInputStream(file), output, size);
                output.closeEntry();
                verify(entry, size, asset.path("sha256").asText());
                entries.put(name, entry);
            }
            /**
             * 清单报告 ZIP 所采用的格式和数据库架构版本，
             * 允许目标实例拒绝不兼容的表格式。
             * 导出时间取应用时钟，与运行机器本地显示无关。
             * 记录数重新从实际写出的快照统计，
             * 避免并发业务导致统计来自不同快照。
             */
            var manifest = new Manifest(FORMAT, APP, SCHEMA, OffsetDateTime.now(clock), counts(rows), files.size(), entries);
            byte[] metadata = json.writeValueAsBytes(manifest);
            if (metadata.length + total > expandedLimit) throw invalid("备份解压大小超过限制");
            /**
             * 清单最后写入，
             * 文件列表和摘要已经由实际输出确定。
             * ZIP 完成后再检查压缩包最终体积，
             * 包括压缩容器本身的目录和头部开销。
             * 超出上限的归档不能用于目标实例上传，
             * 因此直接拒绝导出。
             */
            output.putNextEntry(new ZipEntry(MANIFEST));
            output.write(metadata);
        }
        if (Files.size(zip) > uploadLimit) throw invalid("备份压缩包超过上传限制");
    }

    /**
     * 严格比对 ZIP 中央目录、清单和实际入口。
     * 冗余条目、同名条目、相对路径与无关联素材都按失败处理。
     * 先读取有限的 JSON，再按白名单逐个流式解压媒体。
     */
    VerifiedArchive read(Path source, Path scratch) throws IOException {
        /**
         * 读取中央目录后才能判断所有条目集合，
         * 包括文件末尾附加的额外条目。
         * 建立索引同时检查重复名称，
         * 因此同一个逻辑素材只能对应一个正文。
         * 归档不包含空目录，
         * 所有允许条目都为明确的实际文件。
         * 无论入口有无目录穿越字符串，
         * 它都不会作为磁盘路径使用。
         */
        try (ZipFile zip = new ZipFile(source.toFile())) {
            Map<String, ZipEntry> index = new HashMap<>();
            if (zip.size() > MAX_FILES + 2) throw invalid("备份文件数量超过限制");
            var all = zip.entries();
            /**
             * 按中央目录逐项索引名称，
             * 减少核对时反复搜索整个压缩包。
             * 禁止目录条目是因为格式只定义文件条目，
             * 不存在依靠目录创建路径的需求。
             * 同名条目没有可选的正确版本，
             * 读取前即判为格式错误。
             */
            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();
                if (entry.isDirectory() || index.putIfAbsent(entry.getName(), entry) != null) {
                    throw invalid("备份含重复或不支持的 ZIP 条目");
                }
            }
            /**
             * 清单先通过较小上限读取，
             * 超额包不必再解码业务数据。
             * 必须看到清单声明与中央目录对应后，
             * 才会把正文限长解压至暂存文件。
             * 正文单独验证 SHA-256，
             * 并按照服务端白名单检查对象字段集合。
             * 摘要通过仍只是文件完整，
             * 还要由后续数据库事务检查引用关系。
             */
            byte[] meta = readSmall(zip, index.get(MANIFEST), MIB);
            Manifest manifest = json.readValue(meta, Manifest.class);
            verifyManifest(manifest, index, meta.length);
            JsonNode body = readDatabase(zip, index.get(DATA), manifest.files().get(DATA), scratch);
            if (!(body instanceof ObjectNode rows) || !counts(rows).equals(manifest.records())) {
                throw invalid("备份数据库记录数量与清单不符");
            }
            /**
             * 解压素材保存在服务端生成的临时目录，
             * 生命周期由备份协调服务管理。
             * ZIP 文件打开期间解压全部需要的内容，
             * 归档句柄关闭后服务只使用临时文件。
             * 读取异常不返回部分恢复候选，
             * 后续数据库或媒体发布因此不会开始。
             */
            Map<UUID, Path> media = extract(zip, index, manifest, rows, scratch);
            return new VerifiedArchive(rows, media, manifest);
        } catch (java.util.zip.ZipException | tools.jackson.core.JacksonException error) {
            throw invalid("备份 ZIP 或 JSON 格式无法读取");
        }
    }

    /**
     * 清单仅为格式与容量声明，不能替代对实际数据的流式检查。
     * 目录集合必须与清单精确一致，且每个文件必须具有合法摘要。
     */
    private void verifyManifest(Manifest manifest, Map<String, ZipEntry> index, long metadataSize) {
        /**
         * ZIP 格式保持一致，数据库快照兼容 V6 和 V7。
         * V6 中缺省的删除时间在恢复时由 PostgreSQL 填为空值。
         * 格式版本描述 ZIP 契约，
         * 架构版本描述数据库快照的形态。
         * 导出环境的应用版本用于诊断，
         * 不作为账号、时区或凭据的来源。
         */
        if (manifest == null || manifest.formatVersion() != FORMAT || manifest.schemaVersion() < OLDEST_SCHEMA
                || manifest.schemaVersion() > SCHEMA
                || manifest.exportedAt() == null || manifest.appVersion() == null || manifest.records() == null
                || manifest.files() == null || !manifest.files().containsKey(DATA)
                || manifest.resourceCount() < 0 || manifest.resourceCount() != manifest.files().size() - 1
                || index.size() != manifest.files().size() + 1) throw invalid("备份格式或版本不兼容");
        /**
         * 累计值从已验证过的范围内相加，
         * 不会让单个负值抵消其余文件大小。
         * 清单条目也计入展开总量，
         * 而且必须能在真实目录中找到。
         * 声明的每条长度和 SHA 形态先被验证，
         * 计算每项实际摘要之前即可拒绝损坏目录。
         */
        long total = metadataSize;
        for (var file : manifest.files().entrySet()) {
            ZipEntry entry = index.get(file.getKey());
            Entry expected = file.getValue();
            if (entry == null || expected == null || expected.bytes() < 1 || expected.bytes() > expandedLimit
                    || expected.bytes() != entry.getSize() || expected.sha256() == null
                    || !expected.sha256().matches("[0-9a-f]{64}") || file.getKey().equals(MANIFEST)) {
                throw invalid("备份条目缺失或清单无效");
            }
            total += expected.bytes();
            if (total > expandedLimit) throw invalid("备份解压大小超过限制");
        }
    }

    /**
     * 资源清单和数据库必须严格互相覆盖。
     * 解压文件名始终是验证过的 UUID，归档自己的路径不能决定写入点。
     * 摘要通过后继续检查实际图片、SVG 或 GLB 格式。
     */
    private Map<UUID, Path> extract(ZipFile zip, Map<String, ZipEntry> index, Manifest manifest,
            ObjectNode rows, Path scratch) throws IOException {
        /**
         * 建立资源 UUID 到暂存文件的映射，
         * 后续发布无需使用上传者指定的路径。
         * 同一个素材只能拥有一条数据库行，
         * 因此遇到重复标识在数据库前直接失败。
         * 资源扩展名由类型白名单重新生成，
         * 路径名不能借 ZIP 里别的同名文件替换。
         */
        Map<UUID, Path> media = new LinkedHashMap<>();
        for (JsonNode asset : rows.path(Table.ASSET.relation)) {
            UUID id = assetId(asset);
            String name = name(asset);
            Entry spec = manifest.files().get(name);
            /**
             * 清单和表里要同时存在相同的长度和摘要，
             * 以免只修改其中一处即可换内容。
             * 每项根据业务素材类型定位，
             * 后缀不由 MIME 之外的原始文件名决定。
             * 剩余条目不能成为新的未授权磁盘文件。
             */
            long expected = size(asset);
            if (media.containsKey(id) || spec == null || spec.bytes() != expected
                    || !spec.sha256().equals(asset.path("sha256").asText())) throw invalid("备份素材引用或摘要无效");
            /**
             * 暂存文件名只由已规范化的 UUID 决定，
             * 最终资源名还会再次由目标程序独立分配。
             * 复制过程中如发现比声明更多的真实字节，
             * 立即停止并清理整个暂存目录。
             * 哈希与长度验证完才调用相应格式解码，
             * 防止把伪装文件发布成可预览媒体。
             */
            Path file = scratch.resolve(id.toString());
            try (OutputStream output = Files.newOutputStream(file)) {
                verify(copy(zip.getInputStream(index.get(name)), output, expected), spec);
            }
            /**
             * 复用普通上传的媒体检查，
             * 不会用恢复入口绕过 SVG 清理或 GLB 内嵌限制。
             * 普通图片的实际解码尺寸写在元数据中，
             * 尺寸声明与真实内容不一致时不给凭证。
             * 只有 ZIP 文件数与素材表严格对应时，
             * 才允许下一步验证业务引用。
             */
            int[] dimensions = assets.checkBackupContent(file, asset.path("kind").asText(), asset.path("mime").asText(), expected);
            if (dimensions != null && (dimensions[0] != asset.path("width").asInt()
                    || dimensions[1] != asset.path("height").asInt())) throw invalid("备份图片尺寸与元数据不一致");
            media.put(id, file);
        }
        if (media.size() != manifest.resourceCount()) throw invalid("备份素材清单存在未引用条目");
        return media;
    }

    /**
     * 所有表均以数组表示，包括没有数据的表。
     * 额外键不自动进入数据库，以便明确版本兼容边界。
     */
    Map<String, Integer> counts(ObjectNode rows) {
        /**
         * 只接收这个架构版本所支持的表集合，
         * 不存在从 JSON 读取未知表名做 SQL 的路径。
         * 每张表可以是一项空数组，
         * 意味着完整恢复时这类数据应被清空。
         * 来源账号与存储键一律移除，
         * 目的账号只从受认证的会话解析。
         */
        if (rows.size() != Table.values().length) throw invalid("备份数据库表清单不完整");
        Map<String, Integer> result = new LinkedHashMap<>();
        for (Table table : Table.values()) {
            JsonNode items = rows.path(table.relation);
            if (!items.isArray()) throw invalid("备份表必须包含记录列表");
            for (JsonNode item : items) if (!item.isObject() || item.has("owner_id") || item.has("storage_key")) {
                throw invalid("备份行包含非法所有者或文件路径");
            }
            result.put(table.relation, items.size());
        }
        return result;
    }

    /** 不接受负值、浮点或未声明的文件长度。 */
    private long size(JsonNode asset) {
        /**
         * 长度字段必须是 JSON 整数，
         * 拒绝把小数强制取整后继续校验。
         * 真实 ZIP 项的未压缩长度匹配该值时，
         * 流读取仍采取独立的按字节限制。
         * 这样处理目录错误和实际展开异常是同一条边界。
         */
        JsonNode value = asset.path("byte_size");
        if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 1
                || value.asLong() > expandedLimit) throw invalid("备份素材长度无效");
        return value.asLong();
    }

    /** 资源 ID 采用规范的 UUID 文本，拒绝别名和路径。 */
    private UUID assetId(JsonNode asset) {
        String value = asset.path("id").asText();
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equals(value)) return id;
        } catch (IllegalArgumentException ignored) {
            // 数据来自上传的归档时，非法标识只返回正常校验错误。
        }
        throw invalid("备份素材标识无效");
    }

    private String name(JsonNode asset) {
        /**
         * 扩展名和 MIME 的组合限制了可发布的文件类型，
         * 后续实际格式检查还会识别字节签名。
         * 清单名需要准确匹配这条从元数据得到的路径，
         * 多出的媒体不能被当作未关联资源接受。
         */
        String suffix = EXT.get(asset.path("mime").asText());
        if (suffix == null) throw invalid("备份素材媒体类型不支持");
        return "assets/" + assetId(asset) + "." + suffix;
    }

    /**
     * JSON 读取使用真实字节上界，防止错误的中央目录长度触发无限解压。
     * 清单上限比业务数据上限更小，参考最大素材数量。
     */
    private byte[] readSmall(ZipFile zip, ZipEntry entry, long limit) throws IOException {
        if (entry == null || entry.getSize() < 1 || entry.getSize() > limit) throw invalid("备份 JSON 缺失或过大");
        /**
         * 最多多读一字节作为长度异常证据，
         * 无需把不确定的解压流整体载入内存。
         * 最终读取长度必须等于中央目录值。
         * 上级调用再核对清单摘要，
         * 从三个来源交叉比对同一份内容。
         */
        try (InputStream input = zip.getInputStream(entry)) {
            byte[] value = input.readNBytes((int) entry.getSize() + 1);
            if (value.length != entry.getSize()) throw invalid("备份 JSON 长度不一致");
            return value;
        }
    }

    /**
     * 大型数据库正文先解压到本次私有暂存文件。
     * 通过实际长度和摘要检查后才开始解析 JSON，
     * 避免对所声明的超大正文先分配整块堆内存。
     * 文件长度取自已经核对过的清单，
     * 拷贝仍会在读到越界段时立即失败，
     * 并在解析之前验证实际 SHA-256。
     * 因此不存在半份表集合被当成有效预览的中间状态。
     * 此文件与素材解压结果一起由恢复服务回收，
     * 从 ZIP 中取得的名称从不用于构造本地路径。
     */
    private JsonNode readDatabase(ZipFile zip, ZipEntry entry, Entry expected, Path scratch) throws IOException {
        if (entry == null || expected.bytes() > dataLimit) throw invalid("备份数据库正文超过配置的大小限制");
        Path file = scratch.resolve("database.json");
        try (var output = Files.newOutputStream(file)) {
            verify(copy(zip.getInputStream(entry), output, expected.bytes()), expected);
        }
        try (var input = Files.newInputStream(file)) {
            return json.readTree(input);
        }
    }

    /**
     * 只计量数据库 ZIP 条目的流式输出。
     * 外层方法拥有真正的 ZIP 流，
     * 这个包装不会在序列化一个表集合后结束整个归档。
     * 计数和摘要只覆盖当前条目，
     * 后续资产内容使用独立的校验逻辑。
     * 响应头不会从这里发送，
     * 导出文件完整写好并同步后才成为可下载对象。
     * 因为只保留增量摘要和计数，
     * 这里不会把 ZIP 或业务 JSON 常驻到另一块缓冲区。
     */
    private static final class DataWriter extends OutputStream {
        private final OutputStream target;
        private final MessageDigest digest = sha();
        private final long limit;
        private long written;

        /**
         * 每次导出独立克隆计数与哈希状态。
         * 同一方法可并发导出两个不同时点的快照。
         * 缓冲由 Jackson 和 ZIP 流提供，
         * 本层不复制它们传来的字节区间。
         */
        DataWriter(OutputStream target, long limit) {
            this.target = target;
            this.limit = limit;
        }

        /** 单字节与批量写入遵守相同配额。 */
        @Override
        public void write(int value) throws IOException {
            count(1);
            digest.update((byte) value);
            target.write(value);
        }

        /**
         * 先检查批次是否使真实字节数越界，
         * 避免超限字节进入已准备的归档。
         * 摘要使用这一段而非底层数组的未使用空间。
         */
        @Override
        public void write(byte[] data, int offset, int length) throws IOException {
            count(length);
            digest.update(data, offset, length);
            target.write(data, offset, length);
        }

        /**
         * 大小限制以真实序列化字节计量，
         * 无需信任数据库字符长度或压缩比例。
         * 后续输出一旦失败则由调用方删除临时 ZIP。
         */
        private void count(int bytes) {
            written += bytes;
            if (written > limit) throw invalid("备份数据库正文超过 " + (limit / MIB) + " MiB");
        }

        /** 只有序列化完整结束才为清单生成这一项摘要。 */
        Entry summary() { return new Entry(written, HexFormat.of().formatHex(digest.digest())); }
    }

    /** 单向复制同时计算 SHA；本方法只关闭输入，输出的生命周期由调用者控制。 */
    static Entry copy(InputStream input, OutputStream output, long limit) throws IOException {
        /**
         * 使用固定缓冲以适配较大 GLB 和 ZIP，
         * 内存开销与文件体积不直接成正比。
         * 封装的摘要流只以实际经过的输入更新摘要，
         * 网络或磁盘提前结束会反映在返回长度里。
         * 复制输出端由调用者选择文件、ZIP 或空设备，
         * 不必为计算摘要另外分配大数组。
         */
        MessageDigest digest = sha();
        try (var source = new DigestInputStream(input, digest)) {
            byte[] buffer = new byte[65536];
            long size = 0;
            for (int n; (n = source.read(buffer)) != -1;) {
                size += n;
                /**
                 * 每次写到目的地前更新并核对累计长度，
                 * 保证超过限制的最后一块不会落盘。
                 * 请求大小未知时依然有实时上界，
                 * 传输层的 Content-Length 只作辅助。
                 * 扩展开销通过每项和总量共同约束，
                 * 不会信任上传的 ZIP 压缩比例。
                 */
                if (size > limit) throw invalid("备份上传或解压大小超过限制");
                output.write(buffer, 0, n);
            }
            return new Entry(size, HexFormat.of().formatHex(digest.digest()));
        }
    }

    private void verify(Entry actual, Entry expected) {
        verify(actual, expected.bytes(), expected.sha256());
    }

    /**
     * 摘要比较使用规范的小写十六进制值，
     * 避免同一文件产生多种清单表示。
     * 长度异常与摘要异常都意味着归档不能确认，
     * 这里不返回可能涉及业务正文的具体哈希。
     * 校验失败后的清理由协调服务统一执行。
     */
    private void verify(Entry actual, long size, String hash) {
        if (actual.bytes() != size || !actual.sha256().equals(hash)) throw invalid("备份文件 SHA-256 或长度不匹配");
    }

    static String digest(byte[] bytes) { return HexFormat.of().formatHex(sha().digest(bytes)); }

    private static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("JVM 缺少 SHA-256", error);
        }
    }
}
