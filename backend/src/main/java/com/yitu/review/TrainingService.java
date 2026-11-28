package com.yitu.review;

import static com.yitu.common.web.Api.conflict;
import static com.yitu.common.web.Api.invalid;
import static com.yitu.common.web.Api.missing;
import static com.yitu.review.ReviewData.*;

import com.yitu.settings.SettingsService;
import com.yitu.settings.SettingsService.Settings;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.function.BiConsumer;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * 管理一次日常训练从选卡到评分的持久流程。
 * 任一用户同时只能拥有一个活动会话。
 * 服务依序处理设置锁、会话和题目、卡片及排期。
 * 归档、重置和设置保存使用同一用户锁，
 * 所以在锁内读取的版本不会被另一业务写入改变。
 * 队列成员和版本只在开始时确定，
 * 回包始终使用数据库状态。
 * 只有评分使用真实成功日志扣额度，
 * 中途放弃不会浪费额度。
 *
 * 一次评分同时改变四种持久状态。
 * 设置保存每日额度和当前时区。
 * 会话头标明本轮的日期与终态。
 * 队列行记录用户已经完成哪些题。
 * 排期行代表单张卡的最新学习状态。
 * 评分快照保留完成当时看到的问答。
 * 每种状态各有边界，互不冒充。
 * 创建会话不会初始化新的安排。
 * 训练队列只引用已经入库的卡片。
 * 它可以跨设备恢复，但有自然日边界。
 * 题目排序冻结后不能被页面重排。
 * 首次跳过是用户主动改变队尾顺序。
 * 只有用户提交评分才运行 FSRS。
 * 提示和揭晓期间不修改安排日期。
 * 同一用户的设置行负责串行协调。
 * 它不会阻塞另一个所有者的训练。
 * 表级唯一约束作为额外保护。
 * 回放不调用模型，不读取当前安排。
 * 回放返回日志保存的历史回包。
 * 失败回滚覆盖刚写入的所有状态。
 */
@Service
class TrainingService {
    private final ReviewMapper mapper;
    private final SettingsService settings;
    private final Clock clock;
    private final JsonMapper json;

    /**
     * 同一 Clock 还用于效果分析，
     * 避免日期与评分时间采用不同机制。
     */
    TrainingService(ReviewMapper mapper, SettingsService settings, Clock clock, JsonMapper json) {
        this.mapper = mapper;
        this.settings = settings;
        this.clock = clock;
        this.json = json;
    }

    /**
     * 训练预览只读取实际已使用次数和可选范围。
     * 预览不预留任何题目，正式创建再在锁内计算。
     *
     * 预览不会取得写入队列的锁。
     * 正在进行的会话仍按已存成员恢复。
     * 因此计划中的可选数量会随其他操作变化。
     * 创建动作重新读取即时份额，
     * 避免根据旧页面预览透支当天次数。
     */
    Plan plan(UUID owner) {
        Settings preference = settings.read(owner);
        TrainingCalendar time = TrainingCalendar.at(preference, clock);
        return mapper.plan(owner, time.now(), preference.dailyLimit(), preference.newLimit(), usage(owner, time));
    }

    /**
     * 创建使用客户端的持久请求键，
     * 首次提交冻结成员。
     * 在尝试创建前清理过期会话，
     * 以便当天继续开始训练。
     * 同一个命令可重放到已结束的会话，
     * 新的请求键则按当前额度执行。
     * 有活动会话时直接拒绝另开一份，
     * 页面可重新取得现有会话。
     */
    @Transactional
    View start(UUID owner, UUID key, Start input) {
        Settings preference = settings.lock(owner);
        TrainingCalendar time = TrainingCalendar.at(preference, clock);
        expire(owner, mapper.active(owner), time);
        /**
         * 创建键归属于一次具体的选卡请求。
         * 重复传相同键时先校验请求摘要。
         * 同样的内容也可以使用不同键。
         * 需要先结束已有活动会话才能再建。
         * 不满足条件时不保存空会话。
         * 卡片与排期版本复制到各个题目。
         * 这些版本以后会被实时比对。
         * 会话日期按用户时区转换后保存。
         * 自然日或时区与当前不同时结束旧轮次。
         */
        String hash = digest(input.mode(), input.limit(), input.cardId());
        Session previous = mapper.byKey(owner, key);
        if (previous != null) {
            sameHash(previous.hash(), hash);
            return view(owner, previous);
        }
        if (mapper.active(owner) != null) throw conflict("已有训练会话，请继续或先结束");
        List<Candidate> queue = select(owner, input, preference, time);
        if (queue.isEmpty()) throw conflict("当前模式没有可训练的卡片或额度不足");
        UUID id = UUID.randomUUID();
        mapper.create(owner, id, key, hash, input, time.day(), time.zone().getId(), time.now());
        mapper.queue(owner, id, queue);
        return view(owner, mapper.session(owner, id));
    }

    /**
     * 获取活动会话同时关闭过期记录。
     * 次日不会继续消费昨日的卡片和时间窗。
     * 改时区后也重新建队列，
     * 已保存的评分和实践照常保留。
     */
    @Transactional
    View active(UUID owner) {
        TrainingCalendar time = TrainingCalendar.at(settings.lock(owner), clock);
        Session session = mapper.active(owner);
        if (session == null || expire(owner, session, time)) return null;
        return view(owner, session);
    }

    /** 历史或直接打开的会话按当前时区检查是否需要结束。 */
    @Transactional
    View session(UUID owner, UUID id) {
        TrainingCalendar time = TrainingCalendar.at(settings.lock(owner), clock);
        Session session = found(mapper.session(owner, id));
        if (expire(owner, session, time)) session = mapper.session(owner, id);
        return view(owner, session);
    }

    /**
     * 回忆只在答案揭晓前编辑。
     * 留空可以完成纯脑内训练；
     * 统计仍以评分与是否使用提示为依据。
     *
     * 允许用户先输入几句再暂时离开。
     * 只接受处在答案公开之前的题目。
     * 已用提示的状态不随文本改动而复位。
     * 文本存储使用已有训练题的主键。
     * 再次恢复仍明确显示上一次保存结果。
     */
    @Transactional
    View recall(UUID owner, UUID session, UUID item, Recall input) {
        return change(owner, session, item, input.version(), true, (current, time) -> {
            if (current.state() == State.REVEALED) throw conflict("揭晓后不能修改回忆文本");
            mapper.recall(owner, item, input.text());
        });
    }

    /**
     * 提示必须先记录使用状态，
     * 公开回包才可以展示提示内容。
     */
    /**
     * 和评分统计有关的标记先在数据库持久化。
     * 随后可以提供依据记忆类型选择的提示。
     * 不重复推进已记录过的提示版本。
     * 后续换端或移到队尾不会改变这个标记。
     * 这样独立准确率的分母可以从历史审计。
     */
    @Transactional
    View hint(UUID owner, UUID session, UUID item, Version input) {
        return change(owner, session, item, input.version(), true, (current, time) -> {
            if (current.state() == State.REVEALED) throw conflict("答案已经揭晓");
            mapper.hint(owner, item);
        });
    }

    /**
     * 揭晓先写数据库再组装公开回包。
     * 页面刷新仍可以看到已经揭晓的信息，
     * 无需依赖本地标识。
     *
     * 不能用浏览器传入的字段替换原答案。
     * 用户成功揭晓后方能查看参考文本和图像。
     * 揭晓时间已存在时沿用较早记录。
     * 保留回忆文本帮助用户对照答案。
     * 重新读取已揭晓题不会形成评分。
     */
    @Transactional
    View reveal(UUID owner, UUID session, UUID item, Version input) {
        return change(owner, session, item, input.version(), true,
                (current, time) -> mapper.reveal(owner, item, time.now()));
    }

    /**
     * 每题实践作为独立记录持久化。
     * 同一题编辑不会产生第二条历史，
     * 跳过或退出不撤销已经保存的实践。
     *
     * 此处只记录用户主动输入的实践。
     * 具体实践分类根据卡片自身的类型决定。
     * 习惯对应行动，情景对应模拟；
     * 其他类型记为迁移练习。
     * 允许练习的状态从训练题本身判断。
     * 编辑实践无需改变历史问答的快照。
     */
    @Transactional
    View practice(UUID owner, UUID session, UUID item, Practice input) {
        return change(owner, session, item, input.version(), true, (current, time) -> {
            if (current.state() != State.REVEALED) throw conflict("请先揭晓答案");
            String kind = switch (current.type()) {
                case "HABIT" -> "ACTION";
                case "SCENARIO" -> "SCENARIO";
                default -> "TRANSFER";
            };
            mapper.practice(owner, current, kind, input.text());
        });
    }

    /**
     * 第一次跳过移动到末尾，第二次退出该题。
     * 卡片发生并发变更时仍可跳过旧题，
     * 避免卡住整个会话。
     * 提示和先前保存的文字保留到再次出现时。
     *
     * 同一题的首次跳过和最终跳过是不同状态。
     * 第一次使用一个未占用的新序号。
     * 第二次跳过保留原序号以便审计。
     * 用户仍可看到原先保存的实际实践。
     * 跳过题不会进入历史评分和额度计数。
     */
    @Transactional
    View skip(UUID owner, UUID session, UUID item, Version input) {
        return change(owner, session, item, input.version(), false, (current, time) -> mapper.skip(owner, session, current));
    }

    /**
     * 结束训练时只标记未处理题目，
     * 已经评分的数据不发生变化。
     */
    /**
     * 结束指令不依赖客户端提供队列成员。
     * 只改还未处理的真实题目行。
     * 已经评分的题保持原标记。
     * 历史响应可以反复读取。
     * 不会为了回放而再次结束会话。
     */
    @Transactional
    View end(UUID owner, UUID id) {
        TrainingCalendar time = TrainingCalendar.at(settings.lock(owner), clock);
        Session session = found(mapper.session(owner, id));
        if (session.status() == Status.ACTIVE && !expire(owner, session, time)) {
            mapper.skipRemaining(owner, id);
            mapper.finish(owner, id, Status.ENDED, time.now());
        }
        return view(owner, mapper.session(owner, id));
    }

    /**
     * 首次评分锁内校验份额、快照和题状态，
     * 再执行一次调度。
     * 已处理的请求优先返回原回包，
     * 在原会话已结束时仍可重放。
     * 评分后的学习状态、题目、会话进度和审计快照原子提交。
     * 评分前后问答从同一合法快照取得，
     * 不会混入另一版本。
     */
    @Transactional
    GradeResult grade(UUID owner, UUID session, UUID item, UUID key, Grade input) {
        Settings preference = settings.lock(owner);
        String hash = digest(session, item, input.version(), input.rating());
        /**
         * 读取历史收据优先于活动状态校验。
         * 因为首次回包可能在传输中断时遗失。
         * 如果之前已完成，当前题甚至已经不存在。
         * 摘要由会话、题目、旧版本和等级组成。
         * 同一键加不同等级不是同一个命令。
         * 客户端只需复用同一个请求体和键。
         * 此时不能再次扣除今日的份额。
         * 也不能返回已经变化的当前队列。
         */
        Receipt previous = mapper.receipt(owner, key);
        if (previous != null) {
            sameHash(previous.hash(), hash);
            return json.readValue(previous.response(), GradeResult.class);
        }
        TrainingCalendar time = TrainingCalendar.at(preference, clock);
        requireActive(owner, session, time);
        Item current = requireCurrent(owner, session, item, input.version(), true);
        if (current.state() != State.REVEALED) throw conflict("请先揭晓答案再评分");
        /**
         * 排期读取与题目校验同在设置锁内。
         * 此时另一个用户动作无法重置本卡。
         * 版本来自曾经展示给用户的问题快照。
         * 只允许已经通过揭晓动作的当前题评分。
         * 设置更新后训练还要重新判断份额。
         * 归档会导致旧题不再可评分。
         * 新学习资格来自当前排期的 NEW 状态。
         * 后续分钟级学习仍然占用总评分额度。
         * 只有每一学习代的首次评分占用新卡额。
         */
        Schedule before = found(mapper.schedule(owner, current.cardId()));
        Usage used = usage(owner, time);
        if (used.graded() >= preference.dailyLimit()
                || ("NEW".equals(before.state()) && used.fresh() >= preference.newLimit())) {
            throw conflict("今日训练额度已用完，可结束会话或调整设置");
        }
        /**
         * 同一个题目会产生固定的扰动种子。
         * 实际到期时间取库的调度结果。
         * 这里不手工推算间隔或改写评级。
         * 等级附带原始库映射数值进入日志。
         * 更新后的安排包含可直接查询的列。
         * 完整算法对象也用于以后连续评分。
         * 如果日志落盘失败，事务撤销其他写入。
         * 事务成功后回包才表示已经计入历史。
         */
        int seed = item.hashCode();
        Decision next = FsrsScheduler.review(before, input.rating(), time.now(), preference.desiredRetention(), seed);
        mapper.reschedule(owner, current.cardId(), next, time.now());
        mapper.graded(owner, item);
        Progress progress = afterAction(owner, session, time);
        GradeResult result = new GradeResult(UUID.randomUUID(), input.rating(), time.now(),
                next.due(), Long.toString(before.version() + 1), progress);
        mapper.log(owner, current, key, hash, input.rating().getValue(), before, next,
                FsrsScheduler.policy(preference.desiredRetention(), seed), result, json.writeValueAsString(result));
        return result;
    }

    /**
     * 普通题目操作共用当前题和版本核对。
     * 清理旧日期不能混在抛异常的事务里，
     * 因此失败的写入提示刷新，
     * 读取路径负责持久化 EXPIRED。
     *
     * 这条内部路径继承调用者的事务。
     * 普通用户动作在同一设置锁下执行。
     * 不把客户端路径 ID 当成当前题的证明。
     * 检查顺序为所属会话、队首、题目版本。
     * 揭晓、回忆和实践还需核对卡版本。
     * 只有跳过允许处理已经变化的快照。
     * 文本和提示不会向另一个题位置写入。
     * 延后题保留已经存储的回忆。
     * 离开题目时仍能读取旧实践历史。
     * 提交完成以后重新投影队首。
     */
    private View change(UUID owner, UUID session, UUID item, String version, boolean checkCard,
            BiConsumer<Item, TrainingCalendar> action) {
        TrainingCalendar time = TrainingCalendar.at(settings.lock(owner), clock);
        requireActive(owner, session, time);
        Item current = requireCurrent(owner, session, item, version, checkCard);
        action.accept(current, time);
        afterAction(owner, session, time);
        return view(owner, mapper.session(owner, session));
    }

    /**
     * 智能队列先取已学到期卡，再用剩余额度填新卡。
     * 随机只看已经学过的卡；
     * 单卡也按首次评分扣新卡份额。
     * 任何队列上限都以今日剩余总量截断。
     */
    private List<Candidate> select(UUID owner, Start input, Settings preference, TrainingCalendar time) {
        /**
         * 单卡模式唯一确定目标主动卡。
         * 其他模式不接受额外卡片过滤条件。
         * 待复习优先处理已经开始学习的卡片。
         * 新卡只有首次通过额度检查才会加入。
         * 随机巩固使用 SQL 对符合条件的题候选取样。
         * 队列实际长度可小于最初请求值。
         * 最大值受到每日总评分额度限制。
         * 没有足够新卡时不补入未来到期的旧卡。
         */
        boolean single = input.mode() == Mode.SINGLE;
        if (single != (input.cardId() != null)) throw invalid("单卡训练必须提供卡片 ID");
        Usage used = usage(owner, time);
        int limit = Math.min(input.limit(), Math.max(0, preference.dailyLimit() - used.graded()));
        int fresh = Math.max(0, preference.newLimit() - used.fresh());
        if (limit == 0) return List.of();
        List<Candidate> learned = mapper.candidates(owner, input.mode(), false, input.cardId(), time.now(), single ? 1 : limit);
        if (single && fresh == 0) return learned.stream().filter(row -> !row.fresh()).toList();
        if (input.mode() != Mode.SMART || learned.size() == limit || fresh == 0) return learned;
        var result = new ArrayList<>(learned);
        result.addAll(mapper.candidates(owner, Mode.SMART, true, null, time.now(), Math.min(limit - learned.size(), fresh)));
        return result;
    }

    /**
     * 统计范围从用户的今日零点到次日零点。
     * 调整额度即时生效，
     * 既有活动会话允许继续或主动结束，
     * 但随后的首次评分仍要重新核对当前总量与新卡上限。
     *
     * 校验剩余额度使用数据库真实日志。
     * 不会用当前队列中分配的题数代替。
     * 离开一次训练可以保留未用份额。
     * 新学习额只在本学习代首评时产生。
     * 同一天对同一张卡重学仍记总额。
     */
    private Usage usage(UUID owner, TrainingCalendar time) {
        return mapper.usage(owner, time.startOf(time.day()), time.startOf(time.day().plusDays(1)));
    }

    /**
     * 只公开允许展示的当前题投影。
     * 回忆时不会返回原始答案、完整联想、图片或应用情景。
     * 如果卡已更新则用失效标记替代新正文，
     * 方便用户跳过。
     */
    private View view(UUID owner, Session session) {
        /**
         * 展示模型读取队列的事实，而非维护前端计数。
         * 跳过题可计进完成度，但不能计进评分。
         * 答复字段在应用层才能决定是否公开。
         * 内部题目查询同时读取卡片正文和实时版本。
         * 序列化只使用公开的 Question 和 Reveal。
         * 版本冲突后不会直接给用户一份新的混合快照。
         * 客户端仍获得可跳过旧题的题目 ID。
         * 题列空且完成时回包不附下一道题。
         */
        Progress progress = mapper.progress(owner, session.id(), session.status());
        Item item = session.status() == Status.ACTIVE ? mapper.current(owner, session.id()) : null;
        Question current = null;
        if (item != null) {
            boolean stale = item.stale();
            Reveal revealed = !stale && item.state() == State.REVEALED
                    ? new Reveal(item.answer(), item.mnemonic(), item.practiceScene(), item.imageId(), item.practice())
                    : null;
            current = new Question(item.id(), item.cardId(), stale ? null : item.question(), item.category(),
                    item.type(), item.recall(), item.hintUsed(), item.hintUsed() ? cue(item.type()) : null,
                    item.skipCount(), item.version(), stale, revealed);
        }
        return new View(session.id(), session.mode(), session.requestedLimit(), progress, current);
    }

    /**
     * 提示是依记忆类型选择的回忆策略，
     * 而非裁剪用户的答案。
     * 完整的私人联想需等到揭晓。
     * 这样即使联想中包含答案也不会提前发送。
     */
    private String cue(String type) {
        return switch (type) {
            case "SEQUENCE" -> "先想起第一步，再按前后关系往下串联。";
            case "SCENARIO" -> "回想当时的人、场景和交流目标。";
            case "HABIT" -> "想一想，当时有哪些动作或环境线索会触发它？";
            case "PRINCIPLE" -> "先举一个适用场景，再回忆其中的共同规则。";
            default -> "从类别和用途开始，再尝试说出它的核心定义。";
        };
    }

    /**
     * 只有可处理的题全部结束才自然完成会话。
     * 首次跳过留下 DEFERRED，
     * 因此还占用队列位置。
     *
     * 成绩之外的动作也可能结束最后一道题。
     * 例如最后一题被第二次跳过。
     * 同一计数判断适用于普通动作和评分。
     * 当前语句能读到本事务已经更新的题。
     * 完成后写回会话终态和同一个时点。
     * 最后一条评分的回包包含完成态。
     * 如果后来查询其他会话也不重算这份收据。
     */
    private Progress afterAction(UUID owner, UUID session, TrainingCalendar time) {
        Progress value = mapper.progress(owner, session, Status.ACTIVE);
        if (value.total() != value.graded() + value.skipped()) return value;
        mapper.finish(owner, session, Status.COMPLETED, time.now());
        return new Progress(value.total(), value.graded(), value.skipped(), Status.COMPLETED);
    }

    /**
     * 当前终态在读取或新建时持久化，
     * 保留过去的评分和实践。
     */
    /**
     * 过期只影响仍处于活动态的会话。
     * 结束状态的日期不应被再次覆盖。
     * 跨日或换区时同样关闭队列。
     * 未完成成员设为停止而非伪评分。
     * 已经结束的成员不着手修改。
     * 如果新建失败整笔事务仍会回滚。
     * 刷新活动会话能够独立提交旧轮次结束。
     * 历史会话可返回结束状态和原进度。
     */
    private boolean expire(UUID owner, Session session, TrainingCalendar time) {
        if (session == null || session.status() != Status.ACTIVE || !outdated(session, time)) return false;
        mapper.skipRemaining(owner, session.id());
        mapper.finish(owner, session.id(), Status.EXPIRED, time.now());
        return true;
    }

    /** 已结束或过期的会话只允许读取和重放成功评分。 */
    private void requireActive(UUID owner, UUID id, TrainingCalendar time) {
        Session session = found(mapper.session(owner, id));
        if (session.status() != Status.ACTIVE || outdated(session, time)) {
            throw conflict("会话已结束或日期已变化，请刷新训练");
        }
    }

    /** 比较队首、用户看到的版本以及冻结卡片和排期的有效性。 */
    /**
     * 训练题与源卡片的版本彼此独立。
     * 练习文字更新会推进题目自己的版本。
     * 源卡片编辑会推进成品版本。
     * 重置计划会同时推进排期版本。
     * 已经完成的题目不再处于队首。
     * 后端不会根据任意历史题目 ID 写入。
     * 卡片变更时仍允许明确跳过旧题。
     * 版本校验是避免关联错误答案的必要条件。
     */
    private Item requireCurrent(UUID owner, UUID session, UUID item, String version, boolean checkCard) {
        Item current = mapper.current(owner, session);
        if (current == null || !current.id().equals(item) || !current.version().equals(version)) {
            throw conflict("训练进度已变化，请重新加载");
        }
        if (checkCard && current.stale()) throw conflict("卡片已变更，请跳过该题或结束训练");
        return current;
    }

    /**
     * 同时冻结日期和时区身份，
     * 不会把两套日历的限额混用。
     */
    /**
     * 存储时区作为会话边界的一部分。
     * 如果用户改变设置，新的训练属于新日历。
     * 同样日期但时区不同亦需重建。
     * 这样不会从旧队列推导新日历失败的额度。
     * 已经提交的评分保持原绝对时点。
     */
    private boolean outdated(Session session, TrainingCalendar time) {
        return !session.trainingDay().equals(time.day()) || !session.zoneId().equals(time.zone().getId());
    }

    /** 记录查不到时保持统一的所有者隔离语义。 */
    private static <T> T found(T value) {
        if (value == null) throw missing();
        return value;
    }

    /**
     * 幂等键不是授权令牌，
     * 匹配同一个业务输入才能重放。
     */
    private static void sameHash(String expected, String actual) {
        if (!actual.equals(expected)) throw conflict("请求键已由不同内容使用");
    }

    /**
     * 训练命令只传 UUID、受限整数和枚举，
     * 分隔符不会出现在输入中。
     * 加入目标和版本可以识别同键跨会话或跨题的误用。
     */
    private static String digest(Object... parts) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            for (Object part : parts) {
                sha.update(String.valueOf(part).getBytes(StandardCharsets.UTF_8));
                sha.update((byte) 0);
            }
            return HexFormat.of().formatHex(sha.digest());
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("JVM 缺少 SHA-256", error);
        }
    }
}
