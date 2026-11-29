package com.yitu.knowledge;

import static com.yitu.knowledge.AiData.*;

import com.yitu.common.web.RestoreGate;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.net.http.HttpTimeoutException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.deepseek.DeepSeekChatOptions;
import org.springframework.ai.deepseek.api.ResponseFormat;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.Resource;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * 有界模型执行器。
 * 只有两个空闲槽之一可用时才领取记录。
 * 请求模型不在事务内，
 * 不阻塞同用户的修改或取消操作。
 * 提供商故障只记录脱敏类别，
 * 不写入提示词、响应或凭据。
 *
 * 线程池调度只承担实际模型处理。
 * 领取之前检查是否还有空闲工作槽。
 * 避免等待任务堆积在线程池的无界队列。
 * 运行时间包含真正的网络调用。
 * 无需让 Web 线程维持长打开的请求。
 * 部署关闭提供商时这里不创建后台线程。
 * 服务停止不会删除任务表记录。
 * 应用重建可按租约继续挑选遗留记录。
 * 短暂卡顿按尝试次数退避。
 * 非法正文不盲目增加调用次数。
 * 用户可以在页面看到准确的状态标签。
 * 后台异常日志不打印模型输入。
 */
@Component
@EnableScheduling
@ConditionalOnProperty(name = "spring.ai.model.chat", havingValue = "deepseek")
class AiWorker {
    private static final Logger LOG = LoggerFactory.getLogger(AiWorker.class);
    private final AiJobs jobs;
    private final RestoreGate maintenance;
    private final ChatClient client;
    private final JsonMapper json;
    private final String analyzePrompt;
    private final String svgPrompt;
    private final Semaphore slots = new Semaphore(2);
    private final ExecutorService executor = Executors.newFixedThreadPool(2);

    /** 使用官方适配器与本地版本化 System Prompt。 */
    AiWorker(AiJobs jobs, RestoreGate maintenance, ChatClient.Builder client, JsonMapper json,
            @Value("classpath:prompts/knowledge-v2.txt") Resource analyze,
            @Value("classpath:prompts/svg-v2.txt") Resource svg) throws IOException {
        this.jobs = jobs;
        this.maintenance = maintenance;
        this.client = client.build();
        this.json = json;
        this.analyzePrompt = analyze.getContentAsString(StandardCharsets.UTF_8);
        this.svgPrompt = svg.getContentAsString(StandardCharsets.UTF_8);
    }

    /** 固定轮询间隔与槽位共同约束应用并行度。 */
    @Scheduled(fixedDelay = 500)
    /**
     * 工作槽数与本机执行线程数相同。
     * 领到任务之后尽快调度执行。
     * 没有任务时释放槽位。
     * 执行异常或正常完成同样释放。
     * 队列表可以保留更多待运行任务。
     * 本轮没有任务不阻塞 HTTP 线程。
     */
    void poll() {
        if (!slots.tryAcquire()) return;
        // 领取和外部调用共用一个维护许可；恢复不会把运行中的旧任务带进新数据。
        // 任务服务仍分别提交数据库事务，模型网络等待期间不占用数据库连接。
        try {
            executor.execute(() -> {
                try {
                    maintenance.work(() -> {
                        Job job = jobs.claim();
                        if (job != null) execute(job);
                    });
                } finally {
                    slots.release();
                }
            });
        } catch (RuntimeException error) {
            slots.release();
            throw error;
        }
    }

    /**
     * 发送前确认还在有效授权范围。
     * 返回后由事务服务检查租约。
     * 错误只通过持久任务回报，
     * 原始输入不从工作线程修改。
     *
     * 执行者拿到一个当前持久快照。
     * 首先确认授权和版本依旧一致。
     * 完成确认之后不在数据库事务内发送。
     * 文本与图像采用不同形式的提示词。
     * 两类结果使用明确的 Java 记录。
     * 正常回应还需要通过长度和内容规则。
     * 响应写回比对当前所持执行标记。
     * 主控制流不写业务原文或计划。
     */
    private void execute(Job job) {
        try {
            if (!jobs.ready(job)) {
                jobs.fail(job, "SOURCE_CHANGED", "内容或授权已变化，任务已停止", false, null);
                return;
            }
            // 两类结果都使用已冻结的输入，重试不因浏览器切换视图改变材料。
            // 解析持久快照而不是再次取表单；普通文本只作为输入数据使用。
            Input source = json.readValue(job.snapshot(), Input.class);
            if (job.kind() == Kind.ANALYZE) {
                analyze(job, source);
            } else {
                draw(job, source);
            }
        } catch (AccessDeniedException error) {
            // 图片上传和联想图共用媒体卷，向用户区分本地写入权限和模型授权。
            jobs.fail(job, "MEDIA_PERMISSION", "联想图保存失败，请检查媒体目录的读写权限", false, null);
        } catch (ResponseStatusException error) {
            jobs.fail(job, "INVALID_SOURCE_OR_RESULT", "内容已变化或模型结果无效，请检查后重新发起", false, null);
        } catch (tools.jackson.core.JacksonException | InvalidOutput error) {
            jobs.fail(job, "INVALID_OUTPUT", "模型没有返回完整有效的结果", false, null);
        } catch (Exception error) {
            retryOrFail(job, error);
        }
    }

    /**
     * 同一份编号素材始终生成一张卡。
     * 缺项时终止写回，已有草稿不会被较短的结果覆盖。
     * 无明确连续编号时依赖提示词按主题整理，并由用户审核。
     */
    private void analyze(Job job, Input source) {
        /**
         * 编号计数来自服务端，与作为不可信素材发送给模型的正文分开。
         * 多轮重试仍从同一版本提取预期，避免靠模型自己声明覆盖率。
         * 完整性检查发生在写回事务之前。
         * 非空但不完整的答复作为可重试业务失败，避免反复自动调用。
         */
        int expected = NumberedKnowledge.items(source.original()).size();
        // 一次处理只生成一个建议对象，不为每个编号创建额外任务。
        // 编号总量放在系统提示中，避免标题影响模型对覆盖范围的判断。
        // 这项检查只约束确认过的数字编号与结构，不当作事实正确性的保证。
        String prompt = expected == 0 ? analyzePrompt
                : analyzePrompt + "\n已识别 " + expected + " 个一级编号；答案也必须保留这 " + expected + " 个编号。";
        Result<Suggestion> result = validate(request(job, prompt, Suggestion.class));
        /**
         * 模型以正常结束返回也可能主动概括，因此消息结束原因不代表覆盖成功。
         * 对编号结果再检查连续性及解释是否存在。
         * 不完整的结果不请求后续图片，也不推进草稿版本。
         */
        if (expected > 0 && !NumberedKnowledge.complete(expected, NumberedKnowledge.items(result.value().answer()))) {
            jobs.fail(job, "INCOMPLETE_COVERAGE", "原文有 " + expected + " 条，生成结果未逐条覆盖。原文和已有草稿已保留，可重试或手动整理。",
                    false, null);
            return;
        }
        jobs.suggestion(job, result);
    }

    /**
     * 编号明确的答案用本地布局生成稳定的记忆路标，原顺序不会被模型重新归纳。
     * 普通问答继续交给模型按概念或场景配图。
     * 本地生成不消耗模型额度，结果不记录模型或 token 用量。
     * 两种方式共享 SVG 校验、版本和素材写入规则。
     */
    private void draw(Job job, Input source) throws IOException {
        // 回忆线索取审核过的答案而非旧原文，手工修订和顺序会反映到图上。
        var items = NumberedKnowledge.items(source.answer());
        // 只有确切看到编号结构才使用固定布局，旧稿和非编号材料仍可配场景图。
        Result<Drawing> result = items.isEmpty()
                ? request(job, svgPrompt, Drawing.class)
                : new Result<>(new Drawing(NumberedKnowledge.draw(source.title(), items)), null, null, null);
        // 两种产物都沿用同一大小边界，字符内容仍要经资源层清理。
        // 发布仍核对租约和草稿版本，绘图期间的编辑不会被覆盖。
        text(result.value().svg(), 1024 * 1024, true);
        jobs.drawing(job, result);
    }

    /**
     * 非思考模式加 JSON 输出。
     * 只有正常结束才解析模型内容。
     * 保留结构化用量，
     * 避免为了诊断保存私人原文响应。
     *
     * 调用 Starter 支持的实际返回值。
     * 模型名从当前任务保留的配置取得。
     * 复用从入队时冻结的版本化素材。
     * 普通输出与推理模式明确分开。
     * 完成原因不正常就不能接收部分稿件。
     * 空内容不会被转换成一个空卡片。
     * 只留下后续展示需要的类型化值。
     * 用量或模型标识可用于复查一次调用。
     */
    private <T> Result<T> request(Job job, String prompt, Class<T> type) {
        var options = DeepSeekChatOptions.builder().disableThinking()
                .responseFormat(ResponseFormat.builder().type(ResponseFormat.Type.JSON_OBJECT).build());
        options.model(job.model());
        var response = client.prompt().system(prompt).user(job.snapshot()).options(options).call().chatResponse();
        if (response == null || response.getResult() == null
                || !"stop".equalsIgnoreCase(response.getResult().getMetadata().getFinishReason())) throw new InvalidOutput();
        String body = response.getResult().getOutput().getText();
        if (body == null || body.isBlank()) throw new InvalidOutput();
        T parsed = json.readValue(body, type);
        if (parsed == null) throw new InvalidOutput();
        var usage = response.getMetadata().getUsage();
        return new Result<>(parsed, response.getMetadata().getModel(),
                usage.getPromptTokens(), usage.getCompletionTokens());
    }

    /** 同模型字段交给与人工输入相同的长度与类型规则。 */
    /**
     * 标题要适合成品表单的长度。
     * 核心问答是确认入库的最低要求。
     * 分类缺省时使用兼容的空值。
     * 枚举不能含原文收集用的自动选项。
     * 视觉场景和图形提示不是实际附件。
     * 后续要由独立图形任务处理。
     */
    private Result<Suggestion> validate(Result<Suggestion> result) {
        Suggestion value = result.value();
        if (value.memoryType() == null || value.memoryType() == KnowledgeData.Type.AUTO) throw new InvalidOutput();
        Suggestion checked = new Suggestion(text(value.title(), 200, true), text(value.category(), 200, false),
                value.memoryType(), text(value.question(), 2000, true), text(value.answer(), 10000, true),
                text(value.mnemonic(), 4000, false), text(value.practiceScene(), 4000, false),
                text(value.visualScene(), 4000, false), text(value.visualPrompt(), 6000, false));
        return new Result<>(checked, result.model(), result.inputTokens(), result.outputTokens());
    }

    /**
     * 可选模型遗漏采用空字符串；
     * 必要字段或越界结果作失败处理。
     */
    private String text(String value, int max, boolean required) {
        if (value == null) value = "";
        if (value.length() > max || (required && value.isBlank())) throw new InvalidOutput();
        return value;
    }

    /**
     * 只在确认可恢复的错误下自动重新执行。
     * 网络调用可能已经完成并计费，
     * 尝试次数始终留在任务记录。
     *
     * 错误转换需要沿包装异常查找原因。
     * 可读取实际 HTTP 状态时优先按它分类。
     * 超时和连接失败走明确的暂时失败路径。
     * 拒绝、坏配置与鉴权错误直接结束。
     * 服务返回限流等待时间时按协议解析。
     * 日志只记录异常类名与任务标识。
     * 界面使用安全失败描述。
     * 原始提供商错误正文不直接返回给用户。
     */
    private void retryOrFail(Job job, Exception failure) {
        Integer status = null;
        Integer delay = null;
        boolean transientFailure = false;
        for (Throwable current = failure; current != null && current != current.getCause(); current = current.getCause()) {
            if (current instanceof RestClientResponseException http) {
                status = http.getStatusCode().value();
                String retry = http.getResponseHeaders() == null ? null : http.getResponseHeaders().getFirst("Retry-After");
                delay = retryAfter(retry);
            }
            transientFailure |= current instanceof HttpTimeoutException || current instanceof SocketTimeoutException
                    || current instanceof ConnectException
                    || current instanceof org.springframework.ai.retry.TransientAiException;
        }
        // 应用无法从模型错误正文安全提炼提示，按协议类别返回固定文案。
        // 限流和临时故障沿用原退避规则，认证、余额不足需要用户处理。
        boolean retryable = status == null ? transientFailure : status == 429 || status >= 500;
        LOG.warn("AI 任务 {} 失败：{}", job.id(), failure.getClass().getSimpleName());
        // 认证和账户余额问题交给运维处理，避免自动重复发送同一个请求。
        if (status != null && (status == 401 || status == 403 || status == 402)) {
            boolean balance = status == 402;
            jobs.fail(job, balance ? "MODEL_BALANCE" : "MODEL_AUTH",
                    balance ? "模型账户余额不足，请检查服务商账户后重试"
                            : "模型服务拒绝授权，请检查服务端密钥和模型权限后重试",
                    false, null);
            return;
        }
        jobs.fail(job, retryable ? "TEMPORARY_FAILURE" : "CALL_FAILED",
                retryable ? "模型暂时不可用，任务可重试" : "模型处理失败，请检查配置或输入", retryable, delay);
    }

    /**
     * Retry-After 支持秒数和标准 HTTP 日期，
     * 并限制等待上界。
     */
    /**
     * 秒数按提供商标准头处理。
     * 超过等待上限采用可解释的上界。
     * 日期形式从当前时点算出剩余秒数。
     * 无效值沿用本系统的本地退避。
     * 不因错误头解析失败丢弃原任务。
     */
    private Integer retryAfter(String value) {
        if (value == null) return null;
        try {
            return Math.clamp(Integer.parseInt(value), 0, 120);
        } catch (NumberFormatException ignored) {
            try {
                var at = java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME);
                return (int) Math.clamp(java.time.Duration.between(java.time.Instant.now(), at.toInstant()).toSeconds(), 0, 120);
            } catch (java.time.DateTimeException invalid) {
                return null;
            }
        }
    }

    /**
     * 取消本地工作线程，
     * 不删除尚未结束的数据库队列。
     */
    @PreDestroy
    /**
     * 停止信号阻止本地继续排队。
     * 正在进行的请求会尝试中断。
     * 不由停机钩子篡改其他实例的执行权。
     * 持久任务由短期租约自行恢复。
     * 已成功提交的稿件保留。
     */
    void stop() {
        executor.shutdownNow();
    }

    /** 异常不携带模型文本，防止运行日志泄漏输出。 */
    private static class InvalidOutput extends RuntimeException {}
}
