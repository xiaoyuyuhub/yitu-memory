package com.yitu.knowledge;

import static com.yitu.knowledge.AiData.*;
import static com.yitu.common.web.Api.conflict;
import static com.yitu.common.web.Api.invalid;
import static com.yitu.common.web.Api.missing;

import com.yitu.asset.AssetService;
import com.yitu.settings.SettingsService;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 所有队列和内容写入的事务入口。
 * 每次操作先锁用户设置，
 * 再校验目标，
 * 最后核对任务租约。
 * 模型线程只领取和回写时进入这里，
 * 不长期持有行锁。
 *
 * 这里有三种不同的持久对象。
 * 原文保留用户最初主动录入的内容。
 * 稿件承载尚未确认的整理结果。
 * 任务保存发起时的输入与执行状态。
 * 整理成功只更新稿件，不自动入库。
 * 成品保持独立的复习安排。
 * 绘图任务可以绑定草稿或成品。
 * 两类任务各自保存尝试次数。
 * 状态也不会因为用户退出页面消失。
 * 浏览器刷新后按已存目标查询。
 * 方法返回前不需要等提供商网络。
 * 提交任务是受限的显式网络动作。
 * 发送许可由部署、设置和对象共同决定。
 * 系统不给使用者默认推送待加工笔记。
 * 任务领取只分配短期执行权。
 * 内容写回应再次核对这份执行权。
 * 如果执行期间编辑，结果不得覆盖。
 * 如果执行期间撤权，结果不能入库。
 * 只有已经清理的 SVG 可以发布。
 * 保存结果继续复用已有知识与资源关系。
 */
@Service
class AiJobs {
    private final AiJobMapper queue;
    private final KnowledgeMapper knowledge;
    private final SettingsService settings;
    private final AssetService assets;
    private final JsonMapper json;
    private final boolean enabled;
    private final String model;
    private final long leaseSeconds;
    private final int maxAttempts;
    private final int queueLimit;

    /**
     * 网络超时预留完成写入的时间，
     * 异常退出由租约回收。
     */
    AiJobs(AiJobMapper queue, KnowledgeMapper knowledge, SettingsService settings, AssetService assets, JsonMapper json,
            @Value("${spring.ai.model.chat}") String provider,
            @Value("${spring.ai.deepseek.api-key:}") String key,
            @Value("${spring.ai.deepseek.chat.model}") String model,
            @Value("${spring.http.clients.read-timeout}") Duration timeout,
            @Value("${yitu.ai.max-attempts}") int maxAttempts,
            @Value("${yitu.ai.queue-limit}") int queueLimit) {
        this.queue = queue;
        this.knowledge = knowledge;
        this.settings = settings;
        this.assets = assets;
        this.json = json;
        this.enabled = provider.equals("deepseek") && !key.isBlank();
        this.model = model;
        this.leaseSeconds = timeout.toSeconds() + 45;
        this.maxAttempts = Math.clamp(maxAttempts, 1, 8);
        this.queueLimit = Math.clamp(queueLimit, 1, 100);
    }

    /**
     * 先区分服务端未配置，再检查用户开关。
     * 这条查询不会发送请求验证密钥。
     * 单条内容授权仍在实际提交时重新检查。
     * 已打开的页面可能在下一次刷新看到新的用户设置。
     */
    Availability availability(UUID owner) {
        if (!enabled) return new Availability(false, AvailabilityReason.SERVER_NOT_CONFIGURED);
        if (!settings.read(owner).aiEnabled()) return new Availability(false, AvailabilityReason.SETTINGS_DISABLED);
        return new Availability(true, AvailabilityReason.READY);
    }

    /**
     * 使用目标 ID 加命令键重放已持久任务，
     * 避免发送两次相同请求。
     */
    @Transactional
    View start(UUID owner, Target target, UUID id, UUID key, boolean autoVisual) {
        boolean allowed = settings.lock(owner).aiEnabled();
        /**
         * 用户级行锁将提交与设置写入串行化。
         * 先查询已有请求键，再生成一条新记录。
         * 客户端可能因为断线无法得到任务 ID。
         * 复用原键可以重新读取原结果。
         * 同键不同目标不是一次合法重放。
         * 自动配图选项也属于请求的语义。
         * 重放不会改变原快照已含的用户选择。
         * 普通图像任务不携带自动配图配置。
         * 新任务完成资格检查后才提交。
         */
        Job previous = queue.byKey(owner, key);
        Kind kind = target == Target.NOTE ? Kind.ANALYZE : Kind.SVG;
        if (previous != null) {
            if (previous.kind() != kind || target(previous) != target || !targetId(previous).equals(id)
                    || from(previous).autoVisual() != autoVisual) throw conflict("请求键已被使用");
            return view(previous);
        }
        requireEnabled(allowed);
        Source source = source(owner, target, id, autoVisual);
        requireAllowed(source);
        return view(enqueue(owner, source, kind, key, null));
    }

    /**
     * 用户图库以现有稿件和卡片绑定为真源，
     * 不显示孤立资源。
     */
    KnowledgeData.Page<Visual> visuals(UUID owner, int page) {
        int size = 18;
        var rows = queue.visuals(owner, size + 1, (page - 1L) * size);
        return new KnowledgeData.Page<>(rows.subList(0, Math.min(size, rows.size())), page, rows.size() > size);
    }

    /**
     * 近期任务在刷新和跨端时可找回，
     * 内容和租约仍只在服务端。
     */
    /**
     * 根据当前目标查询有限条历史。
     * 从不把模型输入发到浏览器。
     * 自动绘图也连回同一个来源笔记。
     * 已终止的执行暂留可读状态。
     * 刷新后前端可继续查询真正活动的任务。
     */
    List<View> recent(UUID owner, Target target, UUID id) {
        return queue.recent(owner, target, id).stream().map(this::view).toList();
    }

    /** 单任务查询不读取任何私人模型输入。 */
    View get(UUID owner, UUID id) {
        return view(required(queue.get(owner, id)));
    }

    /**
     * 取消可排队或运行的任务；
     * 已发送的外部调用不能保证撤回。
     */
    @Transactional
    /**
     * 终止当前任务先确认它属于用户。
     * 可取消等待或正在执行的工作。
     * 数据库清除租约以后不接受旧写回。
     * 已经成功的工作不会被撤消。
     * 由用户是否已有应用结果决定后续处理。
     */
    View cancel(UUID owner, UUID id) {
        settings.lock(owner);
        required(queue.lock(owner, id));
        queue.cancel(owner, id);
        return get(owner, id);
    }

    /**
     * 手动重试保留原始任务输入。
     * 输入或授权已变化时应由用户发起新任务，
     * 防止发送未经确认的新内容。
     *
     * 失败任务允许重新执行同一输入。
     * 不继承此前周期已经消耗的次数上限。
     * 累计次数仍能帮助识别反复失败。
     * 原任务有变更时给出重新发起路径。
     * 更改材料后不会偷偷使用新正文。
     * 每次手工重试都验证用户当前许可。
     * 目标存在不代表可以发送。
     * 同类已经运行也不能再次进入队列。
     */
    @Transactional
    View retry(UUID owner, UUID id) {
        requireEnabled(settings.lock(owner).aiEnabled());
        Job job = required(queue.get(owner, id));
        requireAllowed(current(job));
        if (job.status() != Status.FAILED) throw conflict("只能重试失败任务");
        if (queue.openCount(owner) >= queueLimit || queue.duplicate(owner, current(job), job.kind())) {
            throw conflict("已有同类任务或队列已满");
        }
        queue.retry(owner, id);
        return get(owner, id);
    }

    /**
     * 并行 worker 无空闲槽位时不领取，
     * 避免租约在本地线程池排队消耗。
     */
    @Transactional
    /**
     * 先回收此前未正常归还的租约。
     * 崩溃前的任务可能还没发出调用。
     * 也可能在远程已经完成。
     * 调度器只能保证落库写入至多一次。
     * 无法对第三方 API 费用提供同样保证。
     * 达到本轮上限以后可以由用户重试。
     * 新领取用新的随机执行标记。
     * 旧执行者即使收到结果也会被拒绝。
     * 没有任务时归还执行槽而不等待。
     */
    Job claim() {
        queue.recover(maxAttempts);
        return queue.claim(UUID.randomUUID(), leaseSeconds);
    }

    /**
     * 执行前重新核对授权、源文、已保存稿件及租约。
     * 上锁只覆盖检查，网络发送在方法返回之后开始。
     *
     * 排队的时间可能覆盖若干次编辑保存。
     * 因此入队授权不是永久的发送授权。
     * 进入网络调用前再读用户开关。
     * 目标尚未入库和当前版本也须有效。
     * 检查失败就立即停止本次调用。
     * 离开数据库事务后才发出外部请求。
     * 这样用户仍可在请求期间继续编辑。
     */
    @Transactional
    boolean ready(Job job) {
        if (!enabled || !settings.lock(job.owner()).aiEnabled() || !active(job)) return false;
        return current(job).allowed();
    }

    /**
     * 模型整理不能覆盖执行期间编辑或已确认的数据。
     * 自动配图是独立子任务；
     * 文字稿提交不依赖绘图成功。
     */
    @Transactional
    /**
     * 这不是成品卡片的写入入口。
     * 原文已经保存，在这里不重新生成。
     * 如果没有稿件先创建一个可审核对象。
     * 已有稿件时覆盖只针对未改变的版本。
     * 分类和问答经过模型合同验证。
     * 用户可以在稍后打开结果并再次编辑。
     * 成功任务记录真正的稿件 ID。
     * 选了自动配图才尝试派生独立任务。
     * 配图子任务具有自己的队尾次序。
     * 创建子任务时读取刚提交的文字版本。
     * 槽位满或同类活动时保留文字结果。
     * 独立执行失败不会撤销已经准备好的稿件。
     */
    void suggestion(Job job, Result<Suggestion> result) {
        UUID owner = job.owner();
        boolean allowed = settings.lock(owner).aiEnabled();
        if (!allowed || !current(job).allowed() || !active(job)) {
            fail(job, "SOURCE_CHANGED", "内容或授权已变化，已保留原记录", false, null);
            return;
        }
        var note = required(knowledge.note(owner, job.noteId()));
        var draft = knowledge.draftForNote(owner, note.id());
        if (draft == null) {
            var type = note.requestedType() == KnowledgeData.Type.AUTO ? result.value().memoryType() : note.requestedType();
            knowledge.createDraft(owner, note, type);
            knowledge.setNoteStatus(owner, note.id(), KnowledgeData.NoteStatus.REVIEW_READY);
            draft = knowledge.draftForNote(owner, note.id());
        }
        queue.saveSuggestion(owner, draft.id(), job.version(), result.value());
        queue.success(job, draft.id(), null, result, null);
        if (from(job).autoVisual() && queue.openCount(owner) < queueLimit) {
            Source drawing = source(owner, Target.DRAFT, draft.id(), false);
            if (!queue.duplicate(owner, drawing, Kind.SVG)) enqueue(owner, drawing, Kind.SVG, UUID.randomUUID(), job.id());
        }
    }

    /**
     * 验证租约与目标未失效后，
     * 原子发布已清理图形并绑定到目标。
     */
    @Transactional(rollbackFor = IOException.class)
    /**
     * 绘图过程不改变卡片的提问或参考答案。
     * 图形字节在通过清理后才可绑定。
     * 同样检查任务仍由此次执行者占有。
     * 旧图在任务尚未完成时保持可读。
     * 验证失败也仍保留原有图片。
     * 持久关联更新和文件发布在同一事务。
     * 写入失败后释放刚产生的未引用文件。
     * 训练排期不因为换图而重新初始化。
     */
    void drawing(Job job, Result<Drawing> result) throws IOException {
        boolean allowed = settings.lock(job.owner()).aiEnabled();
        Source target = current(job);
        if (!allowed || !target.allowed() || !active(job)) {
            fail(job, "SOURCE_CHANGED", "内容或授权已变化，已保留原图片", false, null);
            return;
        }
        UUID asset = assets.storeSvg(job.owner(), result.value().svg());
        bind(job.owner(), target, asset);
        queue.success(job, target.draftId(), asset, result, null);
    }

    /**
     * 手工编辑矢量图无需 AI Key，
     * 但仍要检查内容版本和写入范围。
     */
    @Transactional(rollbackFor = IOException.class)
    /**
     * 源码编辑只作用到明确选中的目标。
     * 公开版本由编辑器读取后传回。
     * 两个设备同时编辑时只接受其中一次。
     * 这是本地内容处理，不需要模型密钥。
     * 输出走与模型相同的 SVG 清理。
     * 用户拿到的是实际已经存储的图像。
     */
    UUID editSvg(UUID owner, Target kind, UUID id, long version, String markup) throws IOException {
        settings.lock(owner);
        if (kind == Target.NOTE) throw invalid("请选择草稿或卡片");
        Source target = source(owner, kind, id, false);
        if (version != target.version()) throw conflict("内容已改变，请重新加载");
        UUID asset = assets.storeSvg(owner, markup);
        bind(owner, target, asset);
        return asset;
    }

    /**
     * 暂时错误按尝试次数退避；
     * 用户停止后原领取凭据的更新自然不命中。
     */
    @Transactional
    /**
     * 错误只持久化安全的类别和提示。
     * 无法解析的响应不是暂时网络故障。
     * 网络或服务忙时才考虑安排下次执行。
     * 指数等待减少密集重复调用。
     * 随机扰动避免多个任务同秒恢复。
     * 提供商明确等待时间作为下限。
     * 边界防止异常响应让任务长期沉睡。
     * 已失效的执行标记不会命中更新。
     */
    void fail(Job job, String code, String message, boolean retryable, Integer retryAfter) {
        Integer delay = null;
        if (retryable && job.cycle() < maxAttempts) {
            int jitter = ThreadLocalRandom.current().nextInt(1, 5);
            delay = Math.min(120, Math.max((1 << job.cycle()) + jitter, retryAfter == null ? 0 : retryAfter));
        }
        queue.failure(job, delay, code, message);
    }

    /**
     * 智能整理和绘图以同一数据契约入队，
     * 限制等待规模。
     */
    /**
     * 这一入口也用于派生可选图像任务。
     * 等待上限以用户未结束任务数计算。
     * 同目标同任务类型不能并行修改。
     * 新标识只用于调度与用户查询。
     * 原素材序列化后冻结。
     * 执行者不能自行更换材料。
     * 客户端不需要提交输入快照 JSON。
     */
    private Job enqueue(UUID owner, Source source, Kind kind, UUID key, UUID parent) {
        if (queue.openCount(owner) >= queueLimit || queue.duplicate(owner, source, kind)) {
            throw conflict("已有同类任务或队列已满");
        }
        UUID id = UUID.randomUUID();
        String snapshot = json.writeValueAsString(source.input());
        queue.enqueue(owner, id, key, source, parent, kind, snapshot, digest(snapshot), model);
        return queue.get(owner, id);
    }

    /**
     * 验证既有稿件的版本、原文版本并持有源笔记锁。
     * 成品写入与归档已经按设置锁串行，
     * 不会覆盖并发修改。
     *
     * 已入库知识不能再通过原文入口修改。
     * 原文或稿件路径先锁同一笔记行。
     * 手工保存稿件也使用这条约定。
     * 成品路径使用设置行协调其他写入。
     * 图像用途的输入需要已经存在的问答。
     * 视觉说明来自最近一次保存的内容。
     * 一条卡片可以禁止向模型发送内容。
     * 稿件临时借用来源笔记的完整权限。
     * 完整请求保留引用的版本一同比较。
     * 不单独采纳浏览器自报的许可。
     */
    private Source source(UUID owner, Target target, UUID id, boolean autoVisual) {
        if (target == Target.CARD) {
            var card = required(knowledge.card(owner, id));
            if (card.archived()) throw conflict("归档卡片不可加工");
            VisualHint visual = queue.visualHint(owner, target, id);
            return new Source(null, null, id, Long.parseLong(card.version()), card.allowAi(),
                    new Input(card.title(), card.original(), card.category(), card.memoryType().name(), card.question(),
                            card.answer(), card.mnemonic(), visual.scene(), visual.prompt(), "", false));
        }
        var draft = target == Target.DRAFT ? required(knowledge.draft(owner, id)) : null;
        var note = required(knowledge.lockNote(owner, draft == null ? id : draft.noteId()));
        if (note.status() == KnowledgeData.NoteStatus.DELETED || note.status() == KnowledgeData.NoteStatus.CONVERTED) {
            throw conflict("原文已删除或入库");
        }
        if (draft != null) {
            draft = required(knowledge.draft(owner, id));
            if (draft.question().isBlank() || draft.answer().isBlank()) throw invalid("请先保存完整问答");
            VisualHint visual = queue.visualHint(owner, target, id);
            return new Source(note.id(), id, null, Long.parseLong(draft.version()), note.allowAi(),
                    new Input(draft.title(), note.original(), draft.category(), draft.memoryType().name(),
                            draft.question(), draft.answer(), draft.mnemonic(), visual.scene(), visual.prompt(), note.version(), false));
        }
        var saved = knowledge.draftForNote(owner, note.id());
        return new Source(note.id(), null, null, Long.parseLong(note.version()), note.allowAi(),
                new Input(note.title(), note.original(), note.category(), note.requestedType().name(),
                        "", "", "", "", "", saved == null ? "" : saved.version(), autoVisual));
    }

    /**
     * 核对持久输入仍有效；
     * 删除、归档、版本变化和撤权都阻止发送或写回。
     */
    /**
     * 模型调用期间用户能正常操作。
     * 比较最新版本可以发现非提示内容变化。
     * 比较输入还可以发现来源授权变化。
     * 绘图稿的源文版本也参与一致性校验。
     * 许可不足会阻止发送和结果写入。
     * 若目标已删除则没有可重新构造的快照。
     * 重试应重新发起明确的用户动作。
     */
    private Source current(Job job) {
        Input snapshot = from(job);
        Source source = source(job.owner(), target(job), targetId(job), snapshot.autoVisual());
        return new Source(source.noteId(), source.draftId(), source.cardId(), source.version(),
                source.allowed() && source.version() == job.version() && snapshot.equals(source.input()), source.input());
    }

    /**
     * 并行回收或取消后，
     * 旧 worker 已不持有当前令牌。
     */
    /**
     * 不依赖执行者手中的旧状态副本。
     * 锁定行之后读取当前领取者。
     * 被取消的任务不能再成为成功。
     * 过期即撤销结果写入资格，即使领取标记仍未更换。
     * 使用数据库时钟，与领取和回收的判断来源一致。
     * 检查返回的是授予本事务的资格，故有效后才能继续执行。
     * 标记核验和业务写入共用事务。
     * 不会在锁之外重新相信本地令牌。
     */
    private boolean active(Job job) {
        return queue.holdsLease(job);
    }

    /** 手工及模型生成使用相同绑定事务。 */
    /**
     * 入库前后由不同表持有图像。
     * 稿件图像保存时继续处于可审核状态。
     * 正式卡则只替换指定联想附件。
     * 图片实际来源由服务而非客户端填写。
     * 历史资源可能仍被其他对象引用。
     */
    private void bind(UUID owner, Source target, UUID asset) {
        if (target.cardId() != null) queue.cardSvg(owner, target.cardId(), asset);
        else queue.draftSvg(owner, target.draftId(), asset);
    }

    /**
     * 重新解析数据库持久的原始快照，
     * 不从客户端重新构造。
     */
    /**
     * 数据库 JSON 用同一个结构解析。
     * 它在提交时已被应用结构化。
     * 重试不会把用户新写的草稿当旧请求。
     * 不向模型开放服务端身份对象。
     * 没有发送会话令牌、用户 ID 或附件路径。
     */
    private Input from(Job job) {
        return json.readValue(job.snapshot(), Input.class);
    }

    /**
     * 类型可从唯一目标关系推断，
     * 分析任务只有笔记目标。
     */
    /**
     * 绘图同时保留草稿与来源笔记关系。
     * 仅根据 noteId 不能判定是文字工作。
     * 判断时先看成品和稿件指向。
     * 落库约束保证每种工作只有合法目标。
     * 无效关系不通过外部请求解决。
     */
    private Target target(Job job) {
        return job.cardId() != null ? Target.CARD : job.draftId() != null ? Target.DRAFT : Target.NOTE;
    }

    /**
     * 选择请求的具体目标，
     * 而非 SVG 任务额外记录的来源笔记。
     */
    /**
     * HTTP 请求目标不一定就是来源笔记。
     * 图像任务的主要对象可以是草稿或成品。
     * 使用持久关系辅助控制归属。
     * 对比创建键时也比较这种对象范围。
     * 不会误把调度父任务当成生成的资源。
     */
    private UUID targetId(Job job) {
        return switch (target(job)) {
            case NOTE -> job.noteId();
            case DRAFT -> job.draftId();
            case CARD -> job.cardId();
        };
    }

    /**
     * 未配置、用户暂停使用 AI 时，
     * 手工入口仍可访问。
     */
    private void requireEnabled(boolean allowed) {
        if (!enabled || !allowed) throw conflict("AI 当前未启用");
    }

    /** 区分应用全局开关和每条记录的发送选择。 */
    /**
     * 授权判断是服务端强制操作。
     * 浏览器禁用按钮只能改善交互。
     * 用户通过另一页面同时撤回仍需生效。
     * 旧工作不能因为以前曾允许而继续。
     * 这一步不接收模型生成的布尔值。
     */
    private void requireAllowed(Source target) {
        if (!target.allowed()) throw conflict("此内容未授权发送，或保存的内容已变化");
    }

    /**
     * 统一无法读取目标或任务的错误，
     * 不回显内部 ID。
     */
    private static <T> T required(T value) {
        if (value == null) throw missing();
        return value;
    }

    /** 摘要用于追踪已保存输入，不用于绕过内容许可。 */
    private String digest(String input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("JVM 缺少 SHA-256", error);
        }
    }

    /**
     * 终态返回结果引用，
     * 错误只返回处理过的用户提示。
     */
    /**
     * 面板用枚举确定操作与样式。
     * 尝试次数来自数据库而不是轮询次数。
     * 输出引用需要用户继续按常规入口打开。
     * 异常正文经过处理后才能展示。
     * 不会加入请求快照和模型回包。
     */
    private View view(Job job) {
        return new View(job.id(), job.kind(), job.status(), job.attempt(), job.resultDraft(), job.resultAsset(),
                job.error(), job.message(), job.updatedAt());
    }
}
