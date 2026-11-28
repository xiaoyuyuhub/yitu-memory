package com.yitu.asset;

import com.yitu.common.web.Api;
import com.yitu.common.web.RestoreGate;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 管理本机持久化资源。
 * 磁盘文件使用服务生成的 UUID 键，
 * 上传名只作为界面展示与下载文件名。
 * 内容验证、哈希和原子移动完成后才发布数据库 READY 记录。
 *
 * 文件服务维护两类彼此关联的状态。
 * 磁盘文件不可变，数据库行可供查询。
 * 上传只发布资源，不触发任何卡片更新。
 * 用户随后保存卡片时才建立关联。
 * 资源解绑后磁盘文件可能仍被另处引用。
 * 因此解绑只改关系，设置页的清理需要明确确认。
 * 数据库提供所有者、内容类型和大小。
 * 磁盘提供实际内容，不决定权限。
 * 下载首先从数据库查当前用户范围。
 * 路径由生成的 UUID 组装，不依赖扩展名。
 * 原始上传名只保留给浏览器展示。
 * 存储根路径在启动时解析为绝对路径。
 * 配置改变时需要迁移正式挂载数据。
 * 文件校验和重复读会发生在请求线程。
 * 文件长度上限限制了单次请求的开销。
 * 实际解码前的尺寸检查限制像素内存。
 * 新格式接入时应同时定义 MIME 和读取方式。
 * GLB 可上传，但不会进入知识卡联想槽位。
 * 内容不可用时返回缺失，不恢复成别的文件。
 */
@Service
public class AssetService {
    private static final Logger LOG = LoggerFactory.getLogger(AssetService.class);
    private static final long MIB = 1024L * 1024;
    private static final long MAX_PIXELS = 20_000_000;
    private final AssetMapper mapper;
    // 独占清理防止另一请求在数据库提交与文件删除之间打开旧路径。
    private final RestoreGate maintenance;
    private final JsonMapper json;
    private final Path root;
    private final long imageLimit;
    private final long modelLimit;

    /**
     * 所有文件都在同一挂载内暂存，
     * 保证发布可以使用原子重命名。
     */
    AssetService(AssetMapper mapper, RestoreGate maintenance, JsonMapper json, @Value("${yitu.assets.dir}") Path root,
            @Value("${yitu.assets.max-image-mb}") int imageMb, @Value("${yitu.assets.max-glb-mb}") int glbMb) {
        this.mapper = mapper;
        this.maintenance = maintenance;
        this.json = json;
        this.root = root.toAbsolutePath().normalize();
        this.imageLimit = imageMb * MIB;
        this.modelLimit = glbMb * MIB;
    }

    /**
     * 从控制器接收单个文件。错误返回前清除临时文件。
     * 如果数据库提交失败，
     * 事务同步器撤销已经完成的文件原子移动。
     * 正常路径的磁盘与数据库失败可恢复；
     * 进程硬退出偶尔可能留下孤儿文件，
     * 但不会向用户发布缺少已落盘内容的附件记录。
     */
    @Transactional(rollbackFor = IOException.class)
    public Metadata upload(UUID owner, MultipartFile file) throws IOException {
        String name = safeName(file.getOriginalFilename());
        Format format = detect(name);
        long size = file.getSize();
        if (size <= 0 || size > (format == Format.GLB ? modelLimit : imageLimit)) {
            throw Api.invalid("文件为空或超过该格式的大小限制");
        }
        var declaredMime = file.getContentType();
        if (declaredMime != null && !declaredMime.equals("application/octet-stream")
                && !declaredMime.equals(format.mime)) {
            throw Api.invalid("文件 MIME 与扩展名不匹配");
        }

        /**
         * 先创建 staging 与 assets 两个目录。
         * 两个目录必须位于同一个持久化文件系统。
         * 临时文件名称由系统生成，避免并行碰撞。
         * 源文件名不参与临时文件或正常文件路径。
         * 留在暂存区的文件不会被查询接口找到。
         * 之后只有校验通过的内容才有发布资格。
         * 若格式异常，finally 尝试删除暂存文件。
         * 发布成功后临时路径因重命名自动消失。
         */
        Path staging = Files.createDirectories(root.resolve("staging"));
        Path directory = Files.createDirectories(root.resolve("assets"));
        Path temporary = Files.createTempFile(staging, "asset-", ".part");
        try {
            String hash = copyAndHash(file, temporary);
            Dimensions dimensions = format == Format.GLB ? glb(temporary, size) : image(temporary, format);
            /**
             * 原子重命名确保后续读请求只看到完整文件。
             * 事务同步器随后登记已创建文件的归属。
             * 可能的回滚情形包括唯一约束或连库失败。
             * 事务确认回滚时，资源没有可见引用。
             * 删除的是本次请求生成且未复用的路径。
             * 如果事务状态未知则仍然保留文件。
             * 异常中断留下的孤儿文件由维护流程处理。
             * 登记后数据库记录保存 SHA-256 和尺寸。
             * 这些字段用于下载、迁移以及备份校验。
             * 响应只有在事务提交完成后才交给客户端。
             */
            UUID id = UUID.randomUUID();
            Path target = directory.resolve(id.toString());
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            deleteAfterRollback(target);
            Stored stored = new Stored(id, format == Format.GLB ? "GLB" : "IMAGE", format.mime,
                    name, id.toString(), hash, size, dimensions.width(), dimensions.height());
            mapper.insert(owner, stored);
            return stored.metadata();
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /**
     * 将清理后的 SVG 作为不可变资源发布。
     * 生成与编辑使用同一清理器，下载和预览读取实际存储结果。
     * 保持在调用方事务内，关联写入如果失败则清理本次文件。
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY, rollbackFor = IOException.class)
    /**
     * 最终资源哈希与实际清理内容对应。
     * 文件先写在现有媒体卷的暂存路径。
     * 原子移动后就能完整读取。
     * 数据库回滚时只删除本次发布文件。
     * 已有资源可以被其他记录复用。
     * 绑定没有改变时不能删掉旧图。
     * 命名不采用模型返回的内容。
     */
    public UUID storeSvg(UUID owner, String markup) throws IOException {
        byte[] bytes = SvgMarkup.clean(markup);
        Path staging = Files.createDirectories(root.resolve("staging"));
        Path directory = Files.createDirectories(root.resolve("assets"));
        Path temporary = Files.createTempFile(staging, "svg-", ".part");
        UUID id = UUID.randomUUID();
        Path target = directory.resolve(id.toString());
        try {
            Files.write(temporary, bytes);
            Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            deleteAfterRollback(target);
            mapper.insert(owner, new Stored(id, "SVG", "image/svg+xml", "记忆联想.svg", id.toString(),
                    sha256(bytes), bytes.length, null, null));
            return id;
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** 对最终可查看的清理字节做摘要，而非存储模型原始内容。 */
    /**
     * hash 对应发布后的实际内容。
     * 不会留存清理前原始模型文档。
     * 写回关联失败后按事务清理新文件。
     * 已存在文件不参加这次回滚。
     * 相同内容可仍归属不同有效资源。
     */
    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("JVM 缺少 SHA-256", failure);
        }
    }

    /**
     * 返回 owner 内已发布元数据，
     * 响应中不包含磁盘路径或文件存储键。
     */
    public Metadata metadata(UUID owner, UUID id) {
        return stored(owner, id).metadata();
    }

    /**
     * 草稿和卡片可绑定图片，
     * GLB 资源仅供三维场景使用。
     */
    public void requireImage(UUID owner, UUID id) {
        String kind = stored(owner, id).kind();
        if (!kind.equals("IMAGE") && !kind.equals("SVG")) throw Api.invalid("只能绑定图片");
    }

    /**
     * 内容读取用服务端生成的文件键定位实际文件，
     * 避免受用户上传名影响。
     * 限定所有者并验证存在性，
     * 缺失数据以 404 响应。
     *
     * 预览和附件下载走同一个资源检查。
     * 调用者不能通过改变响应格式扩大读取权限。
     * 发送正文之前数据库确认文件已发布。
     * 如果磁盘损坏或卷没有挂载，
     * 仅让这次读取失败，避免返回其他资源。
     * 存储键保持为生成路径，目录可按环境调整。
     */
    public Download download(UUID owner, UUID id) {
        Stored stored = stored(owner, id);
        Path path = fileForKey(stored.storageKey());
        if (!Files.isRegularFile(path)) throw Api.missing();
        return new Download(stored.metadata(), new FileSystemResource(path));
    }

    /**
     * 预览读当前数据库状态，不占用页面维护许可。
     * 普通上传刚发布时还可能没有关系，
     * 保留期给尚未保存的表单或暂存场景留出时间。
     */
    List<Unused> unused(UUID owner) {
        return mapper.unused(owner);
    }

    /**
     * 只能在获得维护许可后的普通事务中删除当前仍未使用的资源。
     * 数据库外键依旧保护所有持久引用。
     * 先将实际文件键从删除结果中转换为受控路径，
     * 事务提交后只删除这些真实落盘文件。
     * 数据库回滚时文件保持原样，磁盘故障仅记录生成的文件键，
     * 便于排查残留文件，不会让已经提交的资源关系出现悬空引用。
     */
    @Transactional
    int cleanup(UUID owner, List<UUID> ids) {
        maintenance.requireExclusive();
        /**
         * 预览时无引用的文件可能已被保存到稿件或场景，
         * 因此在正式删除的 SQL 中再次执行相同条件。
         * 文件 ID 列表只包含用户明确确认的批次。
         * 数据库实际删掉的行决定需要清理的物理路径，
         * 不能直接根据请求 ID 推导文件位置，
         * 因为跨实例恢复后资源 ID 和存储键可能不同。
         */
        List<Path> files = mapper.removeUnused(owner, ids).stream().map(this::fileForKey).toList();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                for (Path file : files) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException error) {
                        LOG.warn("清理未引用素材失败，文件键 {}", file.getFileName());
                    }
                }
            }
        });
        return files.size();
    }

    /**
     * 用户筛选条件由服务端固定，列表只展示必要的确认信息。
     * 文件大小在磁盘删除之前仍以正式上传时的记录为准。
     */
    public record Unused(UUID id, String originalName, long byteSize) {}

    /**
     * 备份恢复可让业务 ID 指向新发布的文件键。
     * 旧文件在新事务成功之前仍受旧记录引用。
     * 任何来自数据库的文件键也必须是规范的 UUID，
     * 避免异常元数据造成目录越界。
     */
    public Path fileForKey(String key) {
        UUID parsed = UUID.fromString(key);
        if (!parsed.toString().equals(key)) throw new IllegalArgumentException("素材存储键不是规范 UUID");
        return root.resolve("assets").resolve(key);
    }

    /**
     * 在归档的摘要通过后复用正式上传的内容识别器。
     * 下载响应中的媒体类型必须与实际文件一致。
     * 备份不会通过导入入口绕过图片、SVG 或 GLB 的上限和清理规则。
     * 返回正向内容尺寸供旧原型补全缺少的元数据。
     */
    public int[] checkBackupContent(Path file, String kind, String mime, long size) throws IOException {
        /**
         * 模型和普通图像有独立配额，
         * SVG 作为文档还必须证明经过正式清理器。
         * 二次清理的字节应与归档一致，
         * 防止恢复后资源变得不同或绕开防护。
         * 大小判断提前限制解析内存，
         * 实际内容与 MIME 仍要各自匹配。
         */
        if ("SVG".equals(kind) && "image/svg+xml".equals(mime)) {
            if (size > 1024 * 1024) throw Api.invalid("备份 SVG 超过大小限制");
            byte[] original = Files.readAllBytes(file);
            byte[] clean = SvgMarkup.clean(new String(original, StandardCharsets.UTF_8));
            if (!java.util.Arrays.equals(clean, original)) throw Api.invalid("备份包含未经清理的 SVG");
            return null;
        }
        if (size < 1 || size > (kind.equals("GLB") ? modelLimit : imageLimit)) {
            throw Api.invalid("备份素材超过大小限制");
        }
        /**
         * 模式由正式资源允许的枚举推导，
         * 来自归档声明的任意类型都不能直接作为下载响应。
         * GLB 检查复用普通导入的缓冲与嵌入引用规则，
         * 图片路径则通过已选解码器确认实际签名和像素。
         * 返回实际尺寸供迁移生成元数据，
         * 备份导入还会把它与以前保存的值比较。
         */
        Format format = java.util.Arrays.stream(Format.values()).filter(value -> value.mime.equals(mime))
                .findFirst().orElseThrow(() -> Api.invalid("备份素材格式不支持"));
        if (kind.equals("GLB") != (format == Format.GLB) || !java.util.Set.of("IMAGE", "GLB").contains(kind)) {
            throw Api.invalid("备份素材类型与内容类型不一致");
        }
        Dimensions found = format == Format.GLB ? glb(file, size) : image(file, format);
        return found.width() == null ? null : new int[]{found.width(), found.height()};
    }

    /**
     * 原型内置图像来自本地 SVG 模板。
     * 迁移时先清理模板再计算摘要，以安全字节作为正式资产。
     * 当前正常上传的 PNG、JPEG、WebP 仍走原来的验证流程。
     */
    public byte[] cleanLegacySvg(String markup) throws IOException {
        return SvgMarkup.clean(markup);
    }

    /**
     * 元数据查询天然约束归属，
     * 关联方不能借由猜测 ID 获得文件。
     */
    private Stored stored(UUID owner, UUID id) {
        Stored stored = mapper.find(owner, id);
        if (stored == null) throw Api.missing();
        return stored;
    }

    /**
     * 只允许文件名出现在序列化元数据中，
     * 清除分隔符与控制字符。
     * 实际路径用生成的 ID，
     * 因此这里无需尝试从原文件名解析目录。
     */
    private static String safeName(String raw) {
        if (raw == null || raw.isBlank()) throw Api.invalid("上传文件缺少原始文件名");
        String name = raw.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("\\p{Cntrl}", "");
        if (name.isBlank() || name.length() > 255) throw Api.invalid("文件名为空或过长");
        return name;
    }

    /**
     * 扩展名缩小待验格式；
     * 实际字节仍由解码器和结构校验确认。
     *
     * 使用小写规范化处理不同平台的扩展名。
     * 扩展名既限定白名单又决定大小策略。
     * 声明 MIME 缺失的客户端仍要经过实际检查。
     * 验证成功以后才采用服务器生成的正式 MIME。
     * 下载端不会根据用户脚本参数改变返回类型。
     * 格式与扩展不匹配时提示用户重选。
     */
    private static Format detect(String name) {
        int dot = name.lastIndexOf('.');
        if (dot < 0) throw Api.invalid("仅支持 PNG、JPG、WebP 和 GLB");
        return switch (name.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "png" -> Format.PNG;
            case "jpg", "jpeg" -> Format.JPEG;
            case "webp" -> Format.WEBP;
            case "glb" -> Format.GLB;
            default -> throw Api.invalid("仅支持 PNG、JPG、WebP 和 GLB");
        };
    }

    /**
     * 一次流式复制同时计算 SHA-256，
     * 避免为计算摘要再读取上传的完整字节数组。
     * 暂存是唯一可变文件；
     * 发布后文件作为不可变资产由业务实体引用。
     */
    private static String copyAndHash(MultipartFile file, Path temporary) throws IOException {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(file.getInputStream(), sha)) {
                Files.copy(input, temporary, StandardCopyOption.REPLACE_EXISTING);
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException("JVM 缺少 SHA-256", failure);
        }
    }

    /**
     * 使用可识别的实际格式解码。先读尺寸再读像素，
     * 限定解压后资源开销。
     * WebP 使用 ImageIO SPI，
     * 与 PNG 和 JPEG 共用同一处理路径。
     */
    private static Dimensions image(Path path, Format expected) throws IOException {
        /**
         * 读图使用实际格式 Reader 识别参数。
         * 例如把 JPEG 改名为 PNG 仍会被拒绝。
         * 先用头部读取宽高，防止压缩小图展开过大。
         * 像素上限采用 long 进行乘法以避免溢出。
         * 完整解码可发现格式头合法但数据损坏的图片。
         * 解码成功只保留宽高，像素无需驻留服务器。
         * 无论校验结论如何，
         * 流与 Reader 都会关闭。
         */
        try (var input = ImageIO.createImageInputStream(path.toFile())) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw Api.invalid("图像内容无法识别");
            var reader = readers.next();
            try {
                if (!reader.getFormatName().equalsIgnoreCase(expected.name())) {
                    throw Api.invalid("实际图片格式与文件名不符");
                }
                reader.setInput(input, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || (long) width * height > MAX_PIXELS) {
                    throw Api.invalid("图像尺寸过大");
                }
                reader.read(0).flush();
                return new Dimensions(width, height);
            } catch (javax.imageio.IIOException invalid) {
                throw Api.invalid("图像内容无法解码");
            } finally {
                reader.dispose();
            }
        }
    }

    /**
     * 验证 GLB 版本、长度和 JSON chunk，
     * 拒绝依赖远程 URL 的模型。
     * 模型自带贴图与缓冲可继续由 Three.js 使用，
     * 不会请求门户的其他路径。
     * 完整模型、材质和性能验收在场景编辑阶段完成。
     */
    private Dimensions glb(Path path, long size) throws IOException {
        /**
         * GLB 头部为小端序编码。
         * 总长度必须与客户端实际上传长度一致。
         * 首个 chunk 应为以四字节对齐的 JSON。
         * 只有符合大小限制才读入 JSON 字节。
         * 不把未知二进制块解析成应用配置。
         * 可能存在的第二段是 BIN 数据。
         * 这里检查边界，渲染期再交给 Three.js。
         * JSON 的图片或 buffer 不可请求 HTTP 地址。
         * 否则同一模型在不同前缀下会解析到不同资源。
         * 文件格式错误由调用方改选文件解决。
         */
        try (var stream = Files.newInputStream(path)) {
            byte[] bytes = stream.readNBytes(20);
            if (bytes.length != 20) throw Api.invalid("GLB 文件头不完整");
            ByteBuffer header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            if (header.getInt() != 0x46546c67 || header.getInt() != 2 || header.getInt() != size) {
                throw Api.invalid("仅支持完整的 GLB 2.0 模型");
            }
            int jsonLength = header.getInt();
            if (header.getInt() != 0x4e4f534a || jsonLength <= 0 || jsonLength % 4 != 0 || jsonLength > size - 20) {
                throw Api.invalid("GLB JSON 段不合法");
            }
            JsonNode description;
            try {
                description = json.readTree(stream.readNBytes(jsonLength));
            } catch (tools.jackson.core.JacksonException invalid) {
                throw Api.invalid("GLB 模型描述无法解析");
            }
            if (description == null || !"2.0".equals(description.path("asset").path("version").asText())) {
                throw Api.invalid("GLB 缺少有效的模型描述");
            }
            verifyEmbedded(description.path("images"));
            verifyEmbedded(description.path("buffers"));
            long remaining = size - 20 - jsonLength;
            if (remaining != 0) {
                byte[] chunk = stream.readNBytes(8);
                if (chunk.length != 8) throw Api.invalid("GLB 二进制段不完整");
                ByteBuffer bin = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN);
                int payload = bin.getInt();
                if (payload < 0 || payload % 4 != 0 || payload != remaining - 8 || bin.getInt() != 0x004e4942) {
                    throw Api.invalid("GLB 二进制段结构错误");
                }
            }
            return new Dimensions(null, null);
        }
    }

    /**
     * 数据 URI 或 GLB 内置 bufferView 可用，
     * 外部资源地址超出当前资源边界。
     */
    private static void verifyEmbedded(JsonNode items) {
        for (JsonNode item : items) {
            if (item.has("uri") && !item.path("uri").asText().startsWith("data:")) {
                throw Api.invalid("GLB 必须内嵌贴图和缓冲数据");
            }
        }
    }

    /**
     * 仅对明确回滚清理刚发布的文件。
     * 提交结果未知时保留，
     * 避免误删可能已经被数据库提交的文件。
     *
     * 事务登记只处理刚刚创建的文件。
     * 回滚不是业务解绑，不能触及已有附件。
     * 未知提交结果比单纯回滚更加保守。
     * 若文件可能已被成功引用，必须保留。
     * 清理失败日志只输出生成的文件键。
     * 日志不包含用户原始文件名和正文。
     */
    private static void deleteAfterRollback(Path file) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) return;
                try {
                    Files.deleteIfExists(file);
                } catch (IOException error) {
                    LOG.warn("清理回滚的未引用附件失败，文件键 {}", file.getFileName(), error);
                }
            }
        });
    }

    /**
     * 资源接口返回可展示元数据，
     * 字节长度不从客户端请求重建。
     */
    public record Metadata(UUID id, String kind, String mime, String originalName, String sha256,
            long byteSize, Integer width, Integer height) {}
    /**
     * 内容传输包含磁盘 Resource，
     * 用 Spring MVC 直接流式响应。
     */
    public record Download(Metadata metadata, FileSystemResource resource) {}
    /**
     * 数据库映射和公共 DTO 分开，
     * 存储键始终留在后端。
     */
    record Stored(UUID id, String kind, String mime, String originalName, String storageKey, String sha256,
            long byteSize, Integer width, Integer height) {
        Metadata metadata() {
            return new Metadata(id, kind, mime, originalName, sha256, byteSize, width, height);
        }
    }
    /**
     * 非图像格式允许空尺寸，
     * 但使用同一个元数据响应。
     */
    private record Dimensions(Integer width, Integer height) {}
    /**
     * 媒体类型由真实格式白名单决定，
     * 下载响应不信任客户端 MIME。
     */
    private enum Format {
        PNG("image/png"), JPEG("image/jpeg"), WEBP("image/webp"), GLB("model/gltf-binary");
        private final String mime;
        Format(String mime) {
            this.mime = mime;
        }
    }
}
