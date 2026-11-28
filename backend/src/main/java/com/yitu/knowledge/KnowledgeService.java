package com.yitu.knowledge;

import static com.yitu.knowledge.KnowledgeData.*;

import com.yitu.asset.AssetService;
import com.yitu.common.web.Api;
import com.yitu.settings.SettingsService;
import com.yitu.review.FsrsScheduler;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 从原文收到手工加工再到正式知识卡。
 * 原文、稿件和排期的写入边界集中于本服务，
 * 避免浏览器调用多条接口模拟需要原子提交的业务动作。
 * 本阶段没有模型依赖，
 * 任何外部模型不可用均不影响这些操作。
 *
 * 读取部分围绕三个独立业务实体。
 * 笔记保留最初输入及用户的 AI 选择。
 * 可恢复的稿件加工标题、问答与联想。
 * 确认后成品拥有可独立更新的数据。
 * 编辑成品不反向修改入库前的输入历史。
 * 常规写入路径先验证资源属于同一用户。
 * 后端确认时无需等待外部模型或文件上传。
 * 此时资源已经通过独立上传进入 READY。
 * 服务事务对数据库命令提供原子边界。
 * 序列化排期由 FSRS 库提供初始形式。
 * 训练评分与排队会以这份状态继续开发。
 */
@Service
class KnowledgeService {
    private final KnowledgeMapper mapper;
    private final AssetService assets;
    private final SettingsService settings;
    private final Clock clock;

    /**
     * 图片归属验证调用资产服务，
     * 关系写入仍由当前业务事务完成。
     */
    KnowledgeService(KnowledgeMapper mapper, AssetService assets, SettingsService settings, Clock clock) {
        this.mapper = mapper;
        this.assets = assets;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * 页面查询多取一条，
     * 避免按总数执行额外统计 SQL。
     */
    Page<Note> notes(UUID owner, String query, NoteStatus status, int page, int size) {
        return page(mapper.listNotes(owner, query, status, size + 1, offset(page, size)), page, size);
    }

    /**
     * 原文、稿件和关联卡片用数据库快照读取，
     * 避免响应混用两次提交。
     */
    @Transactional(readOnly = true, isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    NoteDetail note(UUID owner, UUID id) {
        return new NoteDetail(visible(mapper.note(owner, id)),
                mapper.draftForNote(owner, id), mapper.cardForNote(owner, id));
    }

    /**
     * 创建请求带 UUID 幂等键。先原子尝试插入，
     * 再比较持久的摘要，
     * 即使另一请求刚好先提交，也只生成一条笔记。
     * 软删除保留去重凭据，
     * 因此重试旧命令不会复活数据。
     */
    @Transactional
    Note create(UUID owner, UUID key, NoteWrite input) {
        // 普通收集继续沿用既有摘要，兼容已经落盘的幂等凭据。
        return create(owner, key, input, fingerprint(input, ""));
    }

    /**
     * 两种收集命令复用原子创建和旧凭据检查。
     * 摘要由上层提供，以明确区分独立采集和原文重新加工。
     */
    private Note create(UUID owner, UUID key, NoteWrite input, String hash) {
        /**
         * 这条命令允许使用同一个键安全恢复。
         * 唯一约束按用户隔离，防止两条并行插入。
         * 若数据库命中重复，读取先到达者的摘要。
         * 摘要不相等时说明客户端复用了错误命令。
         * 有意创建相同内容仍可选择使用新键。
         * 如果旧记录已经删除，返回不可见状态。
         * 这里不会把被删除的记录重新插入数据库。
         */
        UUID id = UUID.randomUUID();
        if (mapper.createNote(owner, id, key, hash, input) == 0) {
            CreateReceipt receipt = mapper.receipt(owner, key);
            if (!hash.equals(receipt.createHash())) throw Api.conflict("保存请求键已被不同内容使用");
            id = receipt.id();
        }
        return visible(mapper.note(owner, id));
    }

    /**
     * 编辑原文只影响收集箱快照。已有草稿保留，
     * 若原文发生变化，确认入库前需要再保存一次稿件。
     */
    @Transactional
    Note update(UUID owner, UUID id, NoteWrite input) {
        /**
         * 在修改前锁定源笔记的持久状态。
         * 这样手工确认和源文编辑不会读到中间版本。
         * 调用方必须带自己打开时收到的版本。
         * 草稿使用独立计数，不因原文编辑而直接失效。
         * 审核者再次保存草稿才会确认源文新版本。
         */
        Note note = writable(mapper.lockNote(owner, id));
        requireVersion(note.version(), input.version());
        mapper.updateNote(owner, id, input);
        return mapper.note(owner, id);
    }

    /**
     * 直接删除仅适用于尚未入库的笔记，
     * 并检查当前版本。
     */
    @Transactional
    void delete(UUID owner, UUID id, String version) {
        Note note = writable(mapper.lockNote(owner, id));
        requireVersion(note.version(), version);
        mapper.setNoteStatus(owner, id, NoteStatus.DELETED);
    }

    /**
     * 首次人工加工以原有分类为默认值；
     * 原文选 AUTO 时默认概念，
     * 用户可在稿件表单改成其他类型。
     */
    @Transactional
    Draft openDraft(UUID owner, UUID id) {
        Note note = writable(mapper.lockNote(owner, id));
        Draft existing = mapper.draftForNote(owner, id);
        if (existing != null) return existing;
        Type type = note.requestedType() == Type.AUTO ? Type.CONCEPT : note.requestedType();
        mapper.createDraft(owner, note, type);
        mapper.setNoteStatus(owner, id, NoteStatus.REVIEW_READY);
        return mapper.draftForNote(owner, id);
    }

    /**
     * 只有原卡确实删除后才开放重新加工。
     * 新原文使用新主键，保留旧卡、确认凭据和历史的原有归属。
     * 当次动作绑定原文和命令键，超时重试只恢复第一次创建的副本。
     * 复制原文和创建草稿在同一个事务内完成。
     * 用户继续填写新问答，新成品入库时才从全新排期开始。
     * 即便原文允许 AI，这个动作也只使用人工稿入口。
     */
    @Transactional
    Note rework(UUID owner, UUID sourceId, UUID key) {
        /**
         * 与删卡和训练命令共享用户锁，等待删除事务提交后再读取原文和原卡。
         * 已入库源文的写操作统一拒绝，因此复制字段在这里保持稳定。
         * 已经归档的成品仍有可见卡片 ID，会被下面的状态检查拦截。
         */
        settings.lock(owner);
        Note source = visible(mapper.note(owner, sourceId));
        // 未入库原文继续用普通加工；归档卡仍可在原卡详情恢复或编辑。
        if (source.status() != NoteStatus.CONVERTED || mapper.cardForNote(owner, sourceId) != null) {
            throw Api.conflict("请处理当前原文或打开原知识卡");
        }
        NoteWrite copy = new NoteWrite(source.title(), source.original(), source.category(),
                source.requestedType(), source.allowAi(), null);
        // 对命令来源做哈希，保持与普通收集一样的存储长度。
        Note result = create(owner, key, copy, fingerprint(copy, "rework:" + sourceId));
        // 重放可能发生在用户已经处理完副本之后，此时只返回现存结果。
        if (result.status() == NoteStatus.INBOX) openDraft(owner, result.id());
        return visible(mapper.note(owner, result.id()));
    }

    /**
     * 直接访问稿件也需要源笔记仍可见，
     * 软删除后不再暴露稿件。
     */
    Draft draft(UUID owner, UUID id) {
        Draft draft = required(mapper.draft(owner, id));
        visible(mapper.note(owner, draft.noteId()));
        return draft;
    }

    /**
     * 读取关联 ID 后先锁原文再重读稿件版本。
     * 所有编辑都通过原文锁协调，
     * 同一稿件不能一边确认一边写入。
     *
     * 如果原文在打开草稿之后变化，
     * 重新保存稿件表示用户接受新的源文快照。
     * 更新过程中也要验证选中的附件。
     * 即使卡片已经上传到本地磁盘，
     * 只有所有者可将 READY 文件写入关系。
     * 稿件尚未确认时允许不完整的问答。
     * 这种持久的中间状态可在另一个设备继续。
     * 确认过程单独检查源版本和正文完整性。
     */
    @Transactional
    Draft saveDraft(UUID owner, UUID id, DraftWrite input) {
        Note source = writable(mapper.lockNote(owner, draft(owner, id).noteId()));
        requireVersion(required(mapper.draft(owner, id)).version(), input.version());
        validateContent(owner, input.content(), false);
        mapper.updateDraft(owner, id, source.version(), input.content());
        return mapper.draft(owner, id);
    }

    /**
     * 稿件版本、原文版本和确认凭据均在持有原文锁时检查。
     * 同键同版本可以在响应丢失后重放。
     * 卡片、排期和收集箱状态一起提交，
     * 任何一步失败都会回滚，原始知识仍可重新加工。
     */
    @Transactional
    KnowledgeData.Card confirm(UUID owner, UUID id, UUID key, Confirm input) {
        Note source = visible(mapper.lockNote(owner, draft(owner, id).noteId()));
        Draft selected = required(mapper.draft(owner, id));
        /**
         * 优先读取已确认结果，再执行首次确认校验。
         * 客户端可能没收到上一条 200 响应。
         * 此时原文状态已变，单纯比较原文会误报冲突。
         * 相同键和相同稿件版本说明是同一命令。
         * 重复提交返回同一成品 ID，不生成新排期。
         * 其他键代表另一次动作，应提示已入库。
         * 两个不同源文误用同一键由全用户唯一约束处理。
         */
        Confirmation previous = mapper.confirmation(owner, id);
        if (previous != null) {
            if (previous.key().equals(key) && previous.version().equals(input.version())) {
                return card(owner, mapper.cardForNote(owner, source.id()));
            }
            throw Api.conflict("草稿已确认入库");
        }
        requireVersion(selected.version(), input.version());
        requireVersion(source.version(), mapper.draftSourceVersion(owner, id));
        if (selected.question().isBlank() || selected.answer().isBlank()) {
            throw Api.invalid("请先填写问题和参考答案");
        }
        if (mapper.confirmedDraftForKey(owner, key) != null) throw Api.conflict("确认请求键已被使用");
        try {
            mapper.markConfirmed(owner, id, key, input.version());
        } catch (DuplicateKeyException conflict) {
            // 不同原文的并行确认可能同时抢同一凭据，数据库唯一约束给出最终结论。
            throw Api.conflict("确认请求键已被使用");
        }
        /**
         * 最后才生成成品与排期。
         * 失败时事务必须保留原文和当前稿件。
         * 存储成品原文时使用锁定后的源文。
         * 问答来自同一事务读到的草稿快照。
         * 确认后的收集箱只允许查询，不再原地编辑。
         * 全部写入成功时前端可以显示卡库引用。
         */
        UUID card = UUID.randomUUID();
        mapper.createCard(owner, card, source, selected);
        resetSchedule(owner, card);
        mapper.setNoteStatus(owner, source.id(), NoteStatus.CONVERTED);
        return card(owner, card);
    }

    /**
     * 卡库只返回数据库现存成品，
     * 可从筛选条件恢复列表。
     */
    Page<KnowledgeData.Card> cards(UUID owner, String query, Type type, Boolean archived, int page, int size) {
        return page(mapper.listCards(owner, query, type, archived, size + 1, offset(page, size)), page, size);
    }

    /**
     * 详情直接从用户归属读取，
     * 可查询已归档卡片。
     */
    KnowledgeData.Card card(UUID owner, UUID id) {
        // 确认命令的历史凭据还在，但原成品删除后重放也应返回不可见。
        if (id == null) throw Api.missing();
        return required(mapper.card(owner, id));
    }

    /**
     * 成品更新始终检查版本。
     * 用户明确要求重排时同时写入新的 generation，
     * 否则保留卡片此前的学习状态。
     * 纯图片移除不删除底层资源。
     *
     * 保存成品的请求不会搬动或复制源稿件。
     * 编辑者可能只改图片，也可能改问答。
     * 业务通过明确的 resetSchedule 区分两种决策。
     * 默认保存可复用训练原先的调度状态。
     * 用户选择重置时同时推进 generation。
     * 这使旧历史以后还能按旧周期检索。
     * 同一成品并发修改时后提交的旧版本返回冲突。
     * 调用方可以先加载最新卡片再决定如何合并。
     */
    @Transactional
    KnowledgeData.Card updateCard(UUID owner, UUID id, CardWrite input) {
        // 按额度行、卡片、排期的顺序协调训练写入。
        // 非训练写入无需锁定会话，但不能反向拿额度锁。
        settings.lock(owner);
        card(owner, id);
        validateContent(owner, input.content(), true);
        if (mapper.updateCard(owner, id, input) == 0) throw Api.conflict("知识卡已更新，请重新加载");
        if (input.resetSchedule()) resetSchedule(owner, id);
        return card(owner, id);
    }

    /**
     * 从卡库移除成品，保留已经发生的学习历史及原文。
     * 先取得与训练、AI 回写和宫殿写入共用的用户锁，
     * 旧题会失效，处理中任务也不能再为该卡发布结果。
     * 比对用户确认时的成品版本，避免删除另一窗口刚保存的数据。
     * 摆件仅解除引用，只有关联发生变化时才推进场景版本。
     * 两个动作在一次提交中生效，避免界面看到已删卡片的悬空关联。
     */
    @Transactional
    void deleteCard(UUID owner, UUID id, String version) {
        settings.lock(owner);
        requireVersion(card(owner, id).version(), version);
        mapper.deleteCard(owner, id);
        mapper.detachPalaceCard(owner, id);
    }

    /**
     * 归档可逆且保留排期，
     * 防止展示筛选影响持久历史。
     *
     * 归档以版本管理的单次命令完成。
     * 已经归档的卡继续可从详情读取。
     * 恢复使它重新参与以后的选卡逻辑。
     * 归档和恢复都不触碰 FSRS 对象。
     * 原文、图片和问题仍由同一成品持有。
     * 训练模块以后可以在列表之外检查归档状态。
     */
    @Transactional
    KnowledgeData.Card archive(UUID owner, UUID id, Archive input) {
        // 归档与评分互斥，避免先判定为活跃、再给已归档快照评分。
        settings.lock(owner);
        card(owner, id);
        if (mapper.archiveCard(owner, id, input) == 0) throw Api.conflict("知识卡已更新，请重新加载");
        return card(owner, id);
    }

    /**
     * 库的卡片 ID 仅为算法状态局部值，
     * 正式外键仍用数据库 UUID。
     */
    private void resetSchedule(UUID owner, UUID card) {
        /**
         * 同一次读取的 UTC 时间用于数据库和算法对象。
         * 显式提供到期时间以绕过算法库的默认时钟。
         * 首版创建后未经评分，
         * 用数据库状态 NEW 区分。
         * FSRS 内部对象此时处于初学起点。
         * 重置把这一相同的起点写进新的 generation。
         * 用户以后仍可从旧 generation 查询真实历史。
         */
        OffsetDateTime now = OffsetDateTime.now(clock);
        String state = FsrsScheduler.initialize(card, now);
        mapper.initializeSchedule(owner, card, now, state);
    }

    /**
     * 检查稿件公共规则，
     * 确认和成品编辑要求问答均非空。
     *
     * 成品保存执行与确认等价的完整度约束。
     * AUTO 只适合记录原始输入的不确定类型。
     * 手工草稿后续必须由用户选择具体类型。
     * 图片验证不参与知识文本的语义判断。
     * 可通过留空图像继续保存文字内容。
     */
    private void validateContent(UUID owner, Content content, boolean complete) {
        if (content.memoryType() == Type.AUTO) throw Api.invalid("请选择一种具体的记忆类型");
        if (complete && (blank(content.question()) || blank(content.answer()))) {
            throw Api.invalid("请填写问题和参考答案");
        }
        if (content.visualAssetId() != null) assets.requireImage(owner, content.visualAssetId());
    }

    /**
     * 数据库读取为空时停止写入，
     * 保持统一的缺失语义。
     */
    private static <T> T required(T value) {
        if (value == null) throw Api.missing();
        return value;
    }

    /**
     * 软删除会隐藏原文和稿件，
     * 幂等记录仍保存在数据库。
     */
    private static Note visible(Note value) {
        Note note = required(value);
        if (note.status() == NoteStatus.DELETED) throw Api.missing();
        return note;
    }

    /**
     * 成品拥有自己的编辑路径，
     * 不回写已确认的原文。
     */
    private static Note writable(Note value) {
        Note note = visible(value);
        if (note.status() == NoteStatus.CONVERTED) throw Api.conflict("已入库，请在知识卡库编辑");
        return note;
    }

    /** 客户端漏传版本和修改冲突给出不同错误状态。 */
    private static void requireVersion(String actual, String supplied) {
        if (supplied == null) throw Api.invalid("缺少记录版本");
        if (!actual.equals(supplied)) throw Api.conflict("记录内容已变化，请重新核对并保存");
    }

    /** 明确空字符串与 null 都不能满足正式问答条件。 */
    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    /**
     * 使用 long 表达分页偏移，
     * 避免参数乘法溢出。
     */
    private static long offset(int page, int size) {
        return (page - 1L) * size;
    }

    /**
     * 与查询的多取一行配合，
     * 只向前端返回约定页大小。
     */
    private static <T> Page<T> page(List<T> rows, int page, int size) {
        return new Page<>(rows.subList(0, Math.min(rows.size(), size)), page, rows.size() > size);
    }

    /**
     * 字段用长度分隔，
     * 标题与正文中包含分隔符也不会产生同一串摘要输入。
     * 分类 null 和空串在存储中等价，
     * 因此这里同样用空串规范化。
     *
     * 命令摘要包含影响原文持久化的五个字段。
     * 不包含首次创建时没有意义的编辑版本。
     * 同一内容使用新键仍可创建不同笔记。
     * 摘要并不承担身份验证，
     * 身份范围依然由当前账号决定。
     */
    private static String fingerprint(NoteWrite input, String scope) {
        try {
            var sha = MessageDigest.getInstance("SHA-256");
            // 非空命令范围以额外字段参与摘要，原有创建凭据字节保持一致。
            sha.update(scope.getBytes(StandardCharsets.UTF_8));
            for (String field : List.of(input.title(), input.original(), Objects.toString(input.category(), ""),
                    input.requestedType().name(), input.allowAi().toString())) {
                sha.update((field.length() + ":").getBytes(StandardCharsets.UTF_8));
                sha.update(field.getBytes(StandardCharsets.UTF_8));
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("JVM 缺少 SHA-256", error);
        }
    }
}
