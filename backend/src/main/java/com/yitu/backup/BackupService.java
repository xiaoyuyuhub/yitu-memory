package com.yitu.backup;

import static com.yitu.backup.BackupData.*;
import static com.yitu.common.web.Api.*;

import com.yitu.asset.AssetService;
import com.yitu.common.web.RestoreGate;
import com.yitu.palace.PalaceData;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * 数据库与媒体通过不可变文件发布协调。
 * 先把新文件复制到媒体卷，再提交引用它们的完整数据库事务。
 * 原文件直到提交成功仍可读取；明确回滚时只清理本次新文件。
 * 确认恢复在单实例维护许可下执行，导出用 PostgreSQL 一致快照。
 */
@Service
class BackupService {
    /**
     * 服务同时协调数据库、磁盘和请求维护许可，
     * 每类低层能力由各自模块持有。
     * 文件归档使用统一的媒体检查，
     * 不会在事务层重复实现解析器。
     * 日志仅记录生成的凭证号和恢复编号，
     * 账号知识原文和上传包内容不进入日志。
     * 备份目录单独挂载，
     * 运行时配置可以移动该目录而不改变媒体键。
     */
    private static final Logger LOG = LoggerFactory.getLogger(BackupService.class);
    private final BackupMapper mapper;
    private final BackupArchive archive;
    private final LegacyMigration legacy;
    private final AssetService assets;
    private final RestoreGate gate;
    private final JsonMapper json;
    private final Clock clock;
    private final Path root;
    private final TransactionTemplate tx;
    private final TransactionTemplate snapshotTx;

    BackupService(BackupMapper mapper, BackupArchive archive, LegacyMigration legacy, AssetService assets, RestoreGate gate,
            JsonMapper json, Clock clock, PlatformTransactionManager transactions, @Value("${yitu.backup.dir}") Path root) {
        this.mapper = mapper;
        this.archive = archive;
        this.legacy = legacy;
        this.assets = assets;
        this.gate = gate;
        this.json = json;
        this.clock = clock;
        this.root = root.toAbsolutePath().normalize();
        /**
         * 短事务分别用于凭证和数据覆盖，
         * 文件校验不需要在数据库事务内解压。
         * 独立的重复读事务只负责导出行快照，
         * 避免多个表读取到不同写入时点。
         * 恢复事务的状态同步器用来区分提交与回滚，
         * 普通只读导出不登记文件同步钩子。
         */
        this.tx = new TransactionTemplate(transactions);
        this.snapshotTx = new TransactionTemplate(transactions);
        snapshotTx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        snapshotTx.setReadOnly(true);
    }

    /**
     * 预检先取得受容量限制的上传副本。
     * 旧原型同样转换到规范档案，以便确认阶段使用同一套检查。
     * 真正执行约束检查但回滚，外键、唯一键与检查约束由 PostgreSQL 证明。
     * 只有完整通过后才发布可以确认的凭证。
     */
    Preview validate(UUID owner, InputStream upload, boolean oldFormat) throws IOException {
        gate.requireExclusive();
        /**
         * 到期时间统一取服务器时钟，
         * 浏览器展示的倒计时不能延长凭证。
         * 扫描到期的待确认记录时带所有者范围，
         * 不会误删其他导入类型的候选。
         * 先提交凭证的过期删除，
         * 再依据返回的标识回收对应 ZIP 文件。
         */
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<UUID> expired = tx.execute(status -> mapper.expire(owner, now));
        for (UUID id : expired) delete(stagedFile(id));

        /**
         * 向上传者分配的是独立的不透明 ID，
         * 其名字不取自上传文件名也不信任表内主键。
         * 暂存目标和解包目录均在备份卷，
         * 预检不会改写正式媒体路径。
         * 确认后存储的候选与待校验原文分开，
         * 便于统一处理正式 ZIP 与原型转换结果。
         */
        UUID id = UUID.randomUUID();
        Path staged = stagedFile(id);
        /**
         * 候选文件与解包目录位于备份卷，
         * 应用或网关容器重建不会清除已提交的预检。
         * 申请单独的暂存目录让并行普通读请求无法误用候选，
         * 清理时也不需要遍历整个正式媒体卷。
         */
        Files.createDirectories(staged.getParent());
        Path scratch = Files.createTempDirectory(staged.getParent(), "check-");
        boolean keep = false;
        try {
            /**
             * 原型输入具有更低的传输上限，
             * 因为 V6 的照片和网格保存在 JSON 里面。
             * ZIP 与旧 JSON 都按实际收到的字节限制，
             * 请求未提供 Content-Length 时规则仍生效。
             * 暂存生命周期由本次是否成功保存凭证决定，
             * 不保留解析失败的用户上传内容。
             */
            Path raw = oldFormat ? scratch.resolve("original.json") : staged;
            try (var output = Files.newOutputStream(raw)) {
                BackupArchive.copy(upload, output, oldFormat ? Math.min(archive.uploadLimit, 16L * 1024 * 1024) : archive.uploadLimit);
            }
            /**
             * 普通 ZIP 的范围是完整业务数据，
             * 上传者不能用清单自定义数据库操作集合。
             * 仅经旧布局格式识别的输入允许局部恢复。
             * 转换警告跟随预检摘要，
             * 用户能够在确认前看到无法映射的内容。
             * 规范化后两种输入使用同一格式与约束检查，
             * 避免兼容入口绕过正式恢复校验。
             */
            Scope scope = Scope.FULL;
            List<String> warnings = List.of();
            if (oldFormat) {
                LegacyMigration.Converted result = legacy.convert(raw, scratch, zone(owner));
                scope = result.scope();
                warnings = result.warnings();
                archive.write(staged, result.rows(), result.media());
            }
            /**
             * 解包后的素材需要先通过计数、摘要和格式检查，
             * 随后数据库才能验证其引用的有效性。
             * 试写发生在短事务里并显式回滚，
             * 真实业务内容不会因预检而变化。
             * 持久化的是验证过的整个归档摘要，
             * 有效期内重复检查依然使用相同字节。
             */
            VerifiedArchive input = archive.read(staged, Files.createDirectory(scratch.resolve("verified")));
            validateRows(owner, input, scope);
            String hash = hash(staged);
            /**
             * 先确认归档已经落盘，
             * 再保存可以读取该归档的凭证。
             * 记录写入失败时不留下可确认的条目，
             * 正常失败产生的临时文件也会删除。
             * 文件先于数据库引用存在，
             * 即使进程中断也不会有指向部分写入的成功凭证。
             */
            force(staged);
            force(staged.getParent());
            var preview = new Preview(id, scope, input.manifest().records(), input.manifest().resourceCount(),
                    OffsetDateTime.now(clock).plusMinutes(30), warnings);
            /**
             * 落库只保留短期凭证及预检结果，
             * 归档主体不重复存进数据库。
             * 确认时从数据库保存的报告读取范围，
             * 避免用户修改请求字段改变恢复模式。
             * 只有事务返回成功才能把候选保留到后续请求。
             */
            tx.executeWithoutResult(status -> mapper.stage(owner, id, hash, json.writeValueAsString(preview), preview.expiresAt()));
            keep = true;
            return preview;
        } finally {
            deleteTree(scratch);
            if (!keep) delete(staged);
        }
    }

    /**
     * 读取凭证及已预检正文，确认前再次核对磁盘字节。
     * 预备份在任何删除前完整生成，且与之后覆盖的是同一状态。
     * 并发写入被维护门拒绝，不会穿过备份与替换的间隙。
     */
    Restored apply(UUID owner, UUID id) throws IOException {
        gate.requireExclusive();
        /**
         * 确认阶段按账号和凭证读取当前状态，
         * 拒绝用旧用户上下文下载或复用候选。
         * 数据库写入事务内还要再次检查锁住的凭证，
         * 保证成功核销与数据替换同一时刻提交。
         * 重复提交不会触发第二份数据切换，
         * 已完成状态与暂存文件清理互相独立。
         */
        Staged job = tx.execute(status -> mapper.staged(owner, id));
        if (job == null) throw missing();
        Path staged = stagedFile(id);
        if (!"VALIDATED".equals(job.status()) || !job.expiresAt().isAfter(OffsetDateTime.now(clock))
                || !Files.isRegularFile(staged)) throw conflict("预检凭证已使用或过期");
        /**
         * 文件哈希绑定上传后确认的精确字节，
         * 单独替换临时文件不会改变已知候选。
         * 读取凭证无需继续信任客户端提交的格式或范围，
         * 两者在预检报告中已经冻结。
         * 重新解包也复核媒体的可读性，
         * 暂存压缩包发生磁盘错误可以在改数据前失败。
         */
        if (!hash(staged).equals(job.hash())) throw conflict("暂存备份已变更，请重新上传");
        Preview preview = json.readValue(job.report(), Preview.class);
        /**
         * 解包到新的隔离目录，
         * 因此确认不依赖已经被清理的预检临时文件。
         * 每次重试都从已验证的 ZIP 重建介质，
         * 上次因数据库错误失败不会污染这次恢复。
         * 文件句柄保持在完成归档检查的范围内，
         * 解包目录由 finally 回收。
         */
        Path scratch = Files.createTempDirectory(staged.getParent(), "restore-");
        try {
            VerifiedArchive input = archive.read(staged, scratch);
            // 完整恢复只在提交后清理被替换的旧文件。
            // 布局导入保留原文件，因为它们可能还被知识卡共用。
            List<Path> retired = preview.scope() == Scope.FULL ? oldMedia(owner) : List.of();
            UUID recovery = UUID.randomUUID();
            /**
             * 预备份包括确认时已有的业务数据，
             * 即使用户在预检之后又编辑了内容也可恢复。
             * 归档写入在替换事务前完成，
             * 预备份文件损坏、缺资源、容量不足时拒绝覆盖。
             * 这条失败路径不需要回滚已有数据，
             * 因为业务表和原文件尚未修改。
             */
            createArchive(owner, recoveryFile(recovery));
            tx.executeWithoutResult(status -> {
                try {
                    /**
                     * 当前业务恢复与消耗凭证属于同一数据库事务，
                     * 中途失败时还能再次确认同一份候选。
                     * 行锁覆盖最终状态回写，
                     * 数据库成功后才对旧文件做清理。
                     * 应用写门另外阻止本地业务请求把状态切回来。
                     */
                    Staged locked = mapper.staged(owner, id);
                    if (locked == null || !"VALIDATED".equals(locked.status())) throw conflict("备份已经处理");
                    /**
                     * 业务主键保持原来的跨表引用，
                     * 真正发布的新文件分配新的随机存储键。
                     * 先确认所有新媒体在目标卷落盘，
                     * 然后替换库中同一批记录的文件引用。
                     * 旧媒体仍供旧事务回滚后继续访问，
                     * 不会在写入新内容时覆盖同 UUID 的原文件。
                     */
                    Map<UUID, String> keys = keys(input);
                    publish(input, keys);
                    replace(owner, input.rows(), preview.scope(), keys);
                    /**
                     * 旧布局凭证绑定恢复前的场景版本，
                     * 因此需要与数据替换一起失效。
                     * 预备份编号写进已成功的确认记录，
                     * 重新登录后可以从设置页再次下载。
                     * 恢复失败时该绑定不会提交，
                     * 旧业务数据和凭证状态仍然一致。
                     */
                    mapper.dropPalaceTickets(owner);
                    mapper.complete(owner, id, recovery);
                } catch (IOException error) {
                    throw new UncheckedIOException(error);
                }
            });
            /**
             * 旧媒体清理在提交成功之后执行，
             * 只能处理切换前的键列表。
             * 删除失败时留作运维清理而不破坏新引用。
             * 备份来源与目标当前目录可能完全不同，
             * UUID 文件键能防止旧路径删除作用到新素材。
             */
            retired.forEach(BackupService::delete);
            delete(staged);
            LOG.info("完成数据恢复，凭证 {}，预备份 {}", id, recovery);
            return new Restored(recovery);
        } catch (UncheckedIOException error) {
            throw error.getCause();
        } catch (DataIntegrityViolationException | org.springframework.jdbc.BadSqlGrammarException error) {
            // 约束失败的数据库详情可能包含用户记录。
            // 只记录凭证及错误类别，HTTP 反馈保留普通的恢复失败语义。
            LOG.error("恢复事务失败，凭证 {}，错误类别 {}", id, error.getMostSpecificCause().getClass().getSimpleName());
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "恢复未完成，原数据仍然可用");
        } finally {
            deleteTree(scratch);
        }
    }

    /** 临时下载文件由同步流发送，调用者离开时删除。 */
    Path export(UUID owner) throws IOException {
        /**
         * 导出生成只供这次同步下载使用的 ZIP，
         * HTTP 写响应失败时也由控制器清理。
         * 预备份使用不同目录长期保留，
         * 不会被普通下载的临时文件清理规则误删。
         */
        Path dir = Files.createDirectories(root.resolve("exports"));
        Path target = Files.createTempFile(dir, "export-", ".zip");
        try {
            createArchive(owner, target);
            return target;
        } catch (IOException | RuntimeException error) {
            delete(target);
            throw error;
        }
    }

    /** 预备份仍需认证，并且只能下载成功恢复留下的同用户记录。 */
    Path recovery(UUID owner, UUID id) {
        Path path = recoveryFile(id);
        /**
         * 重新登录不必携带恢复时的旧 Cookie，
         * 目标账号持久标识用于查询自己的预备份。
         * 下发文件前确认磁盘仍存在，
         * 备份卷若被管理员外部清理会直接返回缺失。
         */
        if (!mapper.hasRecovery(owner, id) || !Files.isRegularFile(path)) throw missing();
        return path;
    }

    List<UUID> recoveries(UUID owner) { return mapper.recoveries(owner); }

    /**
     * 所有 SQL 在同一个重复读事务完成。
     * 事务结束后读取的文件名来自快照；不可变键和共享许可保证其内容稳定。
     * 内部 owner 与文件键先从逻辑归档移除，恢复可使用不同账号 UUID。
     */
    private void createArchive(UUID owner, Path target) throws IOException {
        var rows = json.createObjectNode();
        Map<UUID, Path> files = new HashMap<>();
        /**
         * 按表清单读取 PostgreSQL 快照，
         * 快照范围由本次登录的用户标识限定。
         * 媒体存储键在生产数据库保存，
         * 读取后从业务数据 JSON 移除。
         * 程序只从规范键获取文件，
         * 账号表与历史任务租约根本不参加导出。
         */
        snapshotTx.executeWithoutResult(status -> {
            for (Table table : Table.values()) {
                JsonNode list = json.readTree(mapper.rows(owner, table));
                for (JsonNode value : list) {
                    var row = (ObjectNode) value;
                    row.remove("owner_id");
                    if (table == Table.ASSET) {
                        /**
                         * 尚未完成发布的资源不能参与正规归档，
                         * 出现这种行时应要求重试而非导出损坏包。
                         * 正常上传的写入顺序是文件后关联，
                         * 因此快照内可见的已发布记录应可访问完整文件。
                         * 后续归档器会重新验证这一假设。
                         */
                        if (!"READY".equals(row.path("status").asText())) throw conflict("素材仍处于处理状态");
                        files.put(UUID.fromString(row.path("id").asText()), assets.fileForKey(row.remove("storage_key").asText()));
                    }
                }
                rows.set(table.relation, list);
            }
        });
        Files.createDirectories(target.getParent());
        /**
         * 写入未完成时使用另一个临时文件名，
         * 不能被成功恢复的预备份查询到。
         * 压缩与校验失败都不会替换现有导出文件，
         * 调用者可据此知道没有生成完整包。
         */
        Path temp = Files.createTempFile(target.getParent(), "writing-", ".zip");
        try {
            archive.write(temp, rows, files);
            force(temp);
            /**
             * 临时 ZIP 和最终 ZIP 位于同一父目录，
             * 可在同一挂载上原子移动。
             * 先同步内容，再同步目录中的最终名字，
             * 避免进程退出后只遗留半写入的预备份。
             * 普通下载目标必须已经生成才能读取响应长度。
             */
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            force(target.getParent());
        } finally {
            delete(temp);
        }
    }

    /**
     * 完整执行候选数据库写入后主动回滚。
     * 预检不发布文件，暂时的 UUID 键只满足行约束。
     * 不吞数据库约束细节用于诊断，也不把包含业务数据的 SQL 错误返回界面。
     */
    private void validateRows(UUID owner, VerifiedArchive input, Scope scope) {
        try {
            tx.executeWithoutResult(status -> {
                /**
                 * 试写走与真正恢复同一条 SQL 替换路径，
                 * 数据库检查一套真实外键与记录约束。
                 * 回滚标记在替换前设置，
                 * 预检的暂存媒体从未进入正式卷。
                 * 失败异常在事务结束后统一映射，
                 * 不会在一个已出错的事务里继续读写。
                 */
                status.setRollbackOnly();
                replace(owner, input.rows(), scope, keys(input));
            });
        } catch (DataIntegrityViolationException | org.springframework.jdbc.BadSqlGrammarException error) {
            LOG.warn("备份关系或值验证失败，原因类别 {}", error.getMostSpecificCause().getClass().getSimpleName());
            throw invalid("备份的记录字段或引用不符合当前数据库规则");
        }
    }

    /**
     * 部分布局迁移只替换两个宫殿表并新增该布局资源。
     * 完整恢复先删除依赖，再从父行开始插入。
     * 恢复前冻结的任务不会再次触发模型，处理中原文可主动重新加工。
     */
    private void replace(UUID owner, ObjectNode rows, Scope scope, Map<UUID, String> keys) {
        /**
         * 恢复作用域来自服务器识别的验证结果，
         * 不能由确认请求自行改变。
         * 布局只覆盖场景及物件，
         * 新媒体追加且保留知识卡的旧素材引用。
         * 完整恢复还需要清空旧模型运行任务，
         * 不允许原队列在目标账号恢复后绕过重新确认。
         */
        var tables = scope == Scope.FULL ? List.of(Table.values()) : List.of(Table.ASSET, Table.SCENE, Table.OBJECT);
        if (scope == Scope.FULL) mapper.removeJobs(owner);
        /**
         * 先删除依赖范围再删除被引用父表，
         * 避免用级联删除意外擦掉归档未涉及的数据。
         * 数据库表的逆序对应正向插入，
         * 不同业务主键依旧保持归档中的值。
         * 原事务回滚时删除和插入一起撤销，
         * 并恢复此前会话与记录关系。
         */
        for (int index = tables.size() - 1; index >= 0; index--) {
            Table table = tables.get(index);
            if (scope == Scope.FULL || table != Table.ASSET) mapper.remove(owner, table);
        }
        for (Table table : tables) {
            /**
             * 在临时副本中补充目的用户和正向文件键，
             * 不会污染已验证的原始快照数据。
             * 旧原文 PROCESSING 在恢复时回到可编辑状态，
             * 相关草稿仍单独保留。
             * 记录计数由数据库实际影响行数确认，
             * 完整集合中空表也完成预期替换。
             */
            var data = (JsonNode) rows.path(table.relation).deepCopy();
            for (JsonNode value : data) {
                ObjectNode row = (ObjectNode) value;
                row.put("owner_id", owner.toString());
                if (table == Table.ASSET) row.put("storage_key", keys.get(UUID.fromString(row.path("id").asText())));
                if (table == Table.NOTE && "PROCESSING".equals(row.path("status").asText())) row.put("status", "INBOX");
            }
            if (!data.isEmpty() && mapper.insert(table, data.toString()) != data.size()) {
                throw conflict("备份行数与数据库写入结果不符");
            }
        }
        /**
         * 外键只能验证引用存在，
         * 不能判断图片是否错误指向 GLB 或场景布局是否兼容。
         * 这些跨表业务约束在数据库写入后复核，
         * 并与常规业务使用相同的类型范围。
         * 失败会触发事务回滚，
         * 媒体不会被新数据引用。
         */
        if (!mapper.referencesValid(owner, PalaceData.MAX_OBJECTS)) throw invalid("备份中存在不受支持的素材用途、场景或排期");
    }

    /**
     * 每次尝试分配全新存储键，原文件从未被覆盖。
     * 业务引用中的素材 UUID 保持可移植，
     * 媒体卷的平面文件名则允许重复恢复生成新键。
     * 同一归档预检分配的键不落盘，
     * 不会阻碍实际确认选择另一组键。
     */
    private Map<UUID, String> keys(VerifiedArchive input) {
        Map<UUID, String> result = new HashMap<>();
        input.media().keySet().forEach(id -> result.put(id, UUID.randomUUID().toString()));
        return result;
    }

    /**
     * 先在目标媒体卷复制，再在同卷原子重命名。
     * 显式刷新文件和目录保证数据库提交后的引用指向完整文件。
     * 回滚只撤下本次生成的文件；提交状态不清楚时原样保留。
     */
    private void publish(VerifiedArchive input, Map<UUID, String> keys) throws IOException {
        /**
         * 发布新文件的列表只保存在恢复事务内，
         * 钩子据提交结果判断是否删除。
         * 状态未知可能表示数据库已经真正提交，
         * 这种情况继续保留新媒体更安全。
         * 系统退出遗留的文件不会作为可见资产，
         * 没有数据库记录时普通接口无法读到它们。
         */
        List<Path> published = new ArrayList<>();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) published.forEach(BackupService::delete);
            }
        });
        for (var item : input.media().entrySet()) {
            /**
             * 备份卷和媒体卷可能是不同文件系统，
             * 先复制到目标文件父目录可正确执行原子重命名。
             * 每件素材逐个同步和发布，
             * 确保数据库最后指向完整且可读的文件。
             * 旧素材一直匹配旧库状态，
             * 不会因中途解压或 I/O 异常消失。
             */
            Path target = assets.fileForKey(keys.get(item.getKey()));
            Path parent = Files.createDirectories(target.getParent());
            Path temporary = Files.createTempFile(parent, "restore-", ".part");
            try {
                Files.copy(item.getValue(), temporary, StandardCopyOption.REPLACE_EXISTING);
                force(temporary);
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
                /**
                 * 只有原子重命名完成才加入本次的回滚清单，
                 * 提前失败的临时文件由局部清理负责。
                 * 完成后刷新父目录，
                 * 数据库事务提交前新文件已由正常下载可读取。
                 * 业务数据库尚未出现该新键时，
                 * 仍不会通过授权的素材接口访问它。
                 */
                published.add(target);
                force(parent);
            } finally {
                delete(temporary);
            }
        }
    }

    /**
     * 持维护锁收集旧键，提交以后再删除。
     * 新旧文件的键由程序各自生成，不会复用同一路径。
     * 突然退出可能留下一份旧孤儿文件，但不影响可用数据。
     */
    private List<Path> oldMedia(UUID owner) {
        var result = new ArrayList<Path>();
        for (JsonNode row : json.readTree(mapper.rows(owner, Table.ASSET))) {
            result.add(assets.fileForKey(row.path("storage_key").asText()));
        }
        return result;
    }

    /** 原型日期缺少时区时，以目标账号已保存的时区解释。 */
    private String zone(UUID owner) {
        JsonNode settings = json.readTree(mapper.rows(owner, Table.SETTINGS));
        return settings.path(0).path("zone_id").asText("Asia/Shanghai");
    }

    /**
     * 摘要用于发现校验和确认之间的磁盘变化，
     * 与清单的素材校验属于两个粒度。
     * 无需把 ZIP 额外载入内存，
     * 流式哈希可以直接丢弃读出的字节。
     * 确认重试同样遵循当前部署上限。
     */
    private String hash(Path file) throws IOException {
        return BackupArchive.copy(Files.newInputStream(file), OutputStream.nullOutputStream(), archive.uploadLimit).sha256();
    }

    /**
     * 普通文件用写入通道同步字节，
     * 目录以只读通道同步新名字的落盘信息。
     * 调用失败让恢复提前失败，
     * 优先保留数据库可用的旧状态。
     * 测试使用本机和 Docker 内的真实文件系统路径，
     * 发布要求支持同卷原子移动。
     */
    private static void force(Path file) throws IOException {
        try (var channel = FileChannel.open(file, Files.isDirectory(file) ? StandardOpenOption.READ : StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    private Path stagedFile(UUID id) { return root.resolve("staged").resolve(id + ".zip"); }
    private Path recoveryFile(UUID id) { return root.resolve("recovery").resolve(id + ".zip"); }

    /** 临时路径由服务器自己创建，清理失败保留可定位的日志。 */
    static void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException error) {
            LOG.warn("清理备份临时文件失败，文件键 {}", path.getFileName());
        }
    }

    /**
     * 从子文件向父目录清理归档解包目录，
     * 避免尚有内容时目录删除异常。
     * 清理失败保留文件键供运维诊断，
     * 已经完成或回滚的事务不因此改变状态。
     */
    private void deleteTree(Path path) {
        try (var tree = Files.walk(path)) {
            tree.sorted(java.util.Comparator.reverseOrder()).forEach(BackupService::delete);
        } catch (IOException error) {
            LOG.warn("清理备份暂存目录失败，文件键 {}", path.getFileName());
        }
    }
}
