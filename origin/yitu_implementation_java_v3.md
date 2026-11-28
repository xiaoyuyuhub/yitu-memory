# 忆途 · 科学记忆工作台
# Java + Vue 详细实施技术方案 V3.1

> **版本：** V3.1  
> **更新日期：** 2026-11-22  
> **状态：** 待用户审定；审定后作为 AI 编码实施基线  
> **适用原型：** `yitu_responsive_prototype_v6.html`  
> **配套材料：** `user_ai_development_manual.md`

---

## 本次版本调整摘要

V3.1 在 V3.0 基础上新增统一门户路径部署要求，并记录三份材料对读后的待审定事项。

本次主要调整：

1. **AI 框架正式确定为 Spring AI。** 使用 Spring AI 原生 DeepSeek Chat Model + ChatClient 调用 DeepSeek，不再通过通用 OpenAI 适配器绕一层，也不手写模型 HTTP 客户端；不同时引入 LangChain4j。
2. **DeepSeek 模型使用 `deepseek-flash`。** 模型 ID、Base URL、API Key、请求超时和生成参数统一配置，不散落在业务代码中。
3. **SVG 改为兼容性优先。** 保留常见 SVG 图形、渐变、滤镜、遮罩、裁剪、文字和路径；只移除会执行脚本或引入外部危险内容的部分，不再使用过度严格的元素白名单和服务端复杂栅格化。
4. **架构图、业务流程图、时序图、状态图、数据库 ER 图和部署图统一使用 Mermaid。** 图表与正文采用同一套命名，避免图文不一致。
5. **响应式作为正式功能要求。** 桌面、平板、手机使用同一套 Vue 应用；移动端训练和 3D 操作单独设计，不能只把桌面布局缩小。
6. **代码注释比例提升为本项目明确要求：不低于 40%。** 注释必须解释业务规则、调用关系、状态、事务、异常、算法和设计原因，不允许用重复废话凑比例。
7. **简化不必要的安全工程。** 保留单用户登录、密码哈希、基本会话保护、文件基础校验和 SVG 主动内容处理；不建设复杂 RBAC、OAuth、WAF、独立安全平台或多租户体系。
8. **保留数据正确性和工程健壮性。** 数据库事务、幂等、并发控制、任务恢复、版本冲突、备份恢复和真实环境验收不能省略。这些不是过度安全，而是长期使用的数据可靠性要求。

**V3.1 新增**　统一域名下通过独立路径前缀分发到忆途，页面、API、资源和跳转须遵守同一前缀。第 12.5 节给出部署契约，第 14、15 章规定分阶段验证和最终验收。

本文中的版本号分为“技术主线”和“S0 锁定的精确补丁版本”。未经过实际构建、启动和集成验证的依赖，不得在交付报告中描述为已验证。

---

# 0. 三份开发材料的职责与优先级

| 材料 | 负责什么 | AI 开发时怎么用 |
|---|---|---|
| V6 HTML 原型 | 产品页面、导航、布局、文案、交互、视觉效果 | 作为前端行为和页面验收依据；原型 JS 中的模拟数据、模拟登录和演示算法不作为正式实现 |
| AI 开发协作手册 | 开发协作方式、Java 分层、MyBatis、代码可读性、测试、部署和数据保护经验 | 作为工程实施规则；只采用适用章节，不把手册中待定事项擅自升级为全局硬规则 |
| 本实施技术方案 V3.1 | 正式技术架构、模块职责、业务规则、数据库、接口、AI、3D、部署、开发阶段和验收 | 作为正式实施契约；经用户确认后，覆盖旧 Python 方案中冲突的技术决定 |

**冲突处理顺序：** 用户最新明确要求 ＞ 已确认的本方案决策 ＞ V6 原型的产品行为与视觉 ＞ AI 开发协作手册中的适用默认规则 ＞ 未确认的旧方案或 AI 自行推测。

## 给 AI 编码工具的总指令

> 请完整阅读 V6 HTML 原型、AI 开发协作手册和本实施技术方案 V3.1。先检查当前仓库、运行环境、已有代码和未提交改动，再按本方案执行。产品布局和交互以 V6 原型为准，技术实现以本方案为准，工程习惯以协作手册的适用章节为准。不得复制原型中的模拟算法、假登录、浏览器本地持久化或模拟 AI 结果。不得擅自删减原型已有核心功能，也不得无依据增加审批、Agent 平台、RAG、微服务或其他产品模块。优先跑通真实业务闭环；每个阶段都必须完成构建、测试、缺陷修复和可复核交付。代码必须达到本方案规定的中文注释比例、可读性、异常处理和健壮性要求。未实际运行的功能不能报告为已通过；Mock 结果不能代替真实 DeepSeek、真实 PostgreSQL、真实浏览器和目标设备验证。

---

# 1. 项目定位、首版范围与总体决策

## 1.1 项目定位

忆途是一个个人长期使用的科学记忆工作台。系统将用户输入的零散知识加工成可主动回忆、可进行情景迁移练习、可使用图像辅助的知识卡，并根据实际复习评分安排下一次复习。同时提供独立的三维记忆宫殿，供用户手工建立空间、摆放物件和导入模型。

核心目标不是建设一个通用 AI Agent 平台，而是把以下四条主链路做好：

1. **知识收集：** 原文先保存，任何 AI 失败都不能导致原始知识丢失。
2. **AI 加工：** DeepSeek 生成结构化知识草稿和可选 SVG，用户审核后再入库。
3. **科学复习：** 以主动回忆为核心，保存真实评分历史，使用 FSRS 调度。
4. **三维空间：** 独立编辑住宅记忆空间，保存场景、物件、图片和 GLB 模型。

## 1.2 首版功能范围

| 模块 | 正式版必须实现的功能 | 不应擅自增加的内容 |
|---|---|---|
| 登录 | 单用户登录、退出、修改密码、会话保持 | 公开注册、组织、角色权限中心、OAuth、Keycloak |
| 工作台 | 今日待复习、今日计划、卡片总量、复习统计、快捷入口 | 社区动态、多人排行榜 |
| 收集箱 | 标题、原文、分类、记忆类型、仅保存、AI 加工、任务状态、恢复和删除 | 自动审批流、复杂知识工作流引擎 |
| AI 加工 | DeepSeek 分类建议、问题、答案、联想、应用情景、可选 SVG | 自研 Agent、工具市场、RAG、向量数据库、额外生图模型 |
| 知识卡库 | 搜索、筛选、详情、编辑、归档、单卡训练、图片管理 | 多人共享、复杂标签权限系统 |
| 每日训练 | 5/8/12/20 张、智能优先/仅到期/随机巩固、回忆、提示、揭晓、实践、评分 | AI 自动替用户评分、自动伪造训练记录 |
| 效果分析 | 真实复习次数、独立准确率、到期预测、薄弱卡片、趋势 | 无真实数据支撑的能力分数、虚构保持率 |
| 图像联想 | DeepSeek SVG、用户上传 PNG/JPG/WebP、预览、源码、下载、重新生成、解绑 | 文生图、视频生成、语音生成 |
| 3D 宫殿 | 住宅草模、漫游、鸟瞰、顶视、编辑、导入 GLB、图片挂墙、保存和导出 | 自动房屋重建、自动摆放知识物件、CAD 系统 |
| 设置备份 | 训练偏好、模型配置状态、数据导出和恢复 | 多租户管理、复杂运维控制台 |

## 1.3 固定业务决策

| 编号 | 决策 | 说明 |
|---|---|---|
| D01 | 单用户个人工作台 | 首版只维护一个账号，不做多租户和角色体系；表结构可保留 user_id 以便数据归属清晰 |
| D02 | 前后端分离 | Vue 3 + TypeScript，Java Spring Boot REST API |
| D03 | 后端模块化单体 | 一个 Spring Boot 应用，按业务模块分包；不拆微服务 |
| D04 | AI 框架 | Spring AI；不同时引入 LangChain4j |
| D05 | 模型 | DeepSeek `deepseek-flash`；模型名可配置 |
| D06 | AI 生成方式 | 两次独立任务：知识结构化生成、可选 SVG 生成；SVG 失败不影响知识草稿 |
| D07 | AI 输出 | JSON 模式 + Java DTO 反序列化 + 业务校验；不直接信任模型返回内容 |
| D08 | 记忆算法 | 使用通过验证的 FSRS Java 实现；不使用原型中的简化公式 |
| D09 | 数据库 | PostgreSQL + Flyway；不使用 SQLite 作为正式数据库 |
| D10 | 持久化文件 | 本地持久化文件卷 + PostgreSQL 元数据；不额外部署 MinIO |
| D11 | 三维引擎 | Three.js；场景编辑与知识卡训练独立，用户手动关联 |
| D12 | 任务机制 | PostgreSQL 持久化 AI 任务 + 有界 Java Worker；首版不部署 Redis/Kafka |
| D13 | 部署 | Docker Compose + Nginx；同源访问，数据库不暴露公网 |
| D14 | 响应式 | 桌面、平板、手机完整适配；移动端 3D 面板采用分区切换 |
| D15 | 代码注释 | 第一方 Java/TypeScript 业务源码注释比例不低于 40%，按第 11 章统计口径执行 |
| D16 | 统一门户子路径 | 全部浏览器可见的忆途页面、API、资源和应用内跳转位于同一可配置前缀下，默认 `/yitu`；统一门户按此路径转发到忆途 web 端口 |

---

# 2. 技术栈与选型

## 2.1 技术栈总表

| 层级 | 选型 | 具体用途 | 选择原则 |
|---|---|---|---|
| 前端框架 | Vue 3 | 页面和组件 | 组合式 API，组件职责清楚 |
| 前端语言 | TypeScript | 页面、状态、API DTO、3D 场景数据 | 禁止核心业务大量使用 any |
| UI 组件 | Element Plus | 表单、弹窗、按钮、日期、消息、抽屉等 | 统一 UI 基础，不混搭第二套完整组件库 |
| 构建 | Vite + pnpm | 开发、打包、依赖锁定 | 固定 lockfile |
| 路由 | Vue Router | 页面导航、路由参数 | 搜索条件和必要页面状态可由 URL 恢复 |
| 状态管理 | Pinia | 登录、设置、训练、收集箱、宫殿 DTO | Three.js 原生对象不放进深度响应式状态 |
| HTTP | Axios | REST API | 统一超时、错误、取消、版本冲突处理 |
| 图表 | Apache ECharts | 趋势、复习量、到期预测 | 按需加载，组件卸载时销毁实例 |
| 三维 | Three.js | 房屋场景、物件、GLB、交互 | 使用官方 Loader / Controls，不自研 WebGL |
| 后端语言 | Java 25 LTS | 服务端开发 | 固定 JDK 发行版和补丁版本 |
| 后端框架 | Spring Boot 4.2.x | REST、依赖注入、配置、事务、生命周期 | 单体应用、模块化分包 |
| AI 框架 | Spring AI 2.1.x | ChatClient、模型适配、结构化输出、模型调用观测 | 与 Spring Boot 体系统一 |
| AI 模型适配 | Spring AI DeepSeek Chat Model | 原生 DeepSeek API 适配、Thinking、JSON Output | 使用框架官方 DeepSeek Starter |
| 持久层 | MyBatis Spring Boot Starter 4.0.x | SQL、Mapper、XML | 复杂查询和统计优先 XML |
| 数据库 | PostgreSQL 17 | 业务数据、任务、复习历史、场景元数据 | 事务、约束、JSONB、索引 |
| 数据库迁移 | Flyway | DDL 版本管理 | 已执行迁移不可修改，只能追加 |
| 登录 | Spring Security + HttpSession | 单用户认证、会话、CSRF | 不自研 JWT，不引入复杂身份平台 |
| 记忆算法 | Java-FSRS `io.github.open-spaced-repetition:fsrs:1.0.0`（候选） | FSRS-6 调度、21 个参数、学习/重学步骤、Retrievability | S0 验证显式时间和黄金用例后锁定 |
| 文件 | Java NIO | 图片、SVG、GLB 保存和读取 | 数据库只存元数据和文件 key |
| 日志 | SLF4J + Logback | 运行日志、任务日志 | 结构化上下文、中文关键业务日志 |
| 观测 | Spring Boot Actuator + Micrometer | 健康状态、任务数量、模型耗时 | 首版不搭独立监控平台 |
| 后端测试 | JUnit 5、MockMvc、Testcontainers、WireMock | 单测、API、真实 PostgreSQL、模型 Mock | Mock 和真实服务分开报告 |
| 前端测试 | Vitest、Playwright | 组件、状态、浏览器主流程 | 桌面和手机视口都要测 |
| 部署 | Docker Compose + Nginx | 运行、反向代理、静态资源 | 卷持久化，升级不清数据 |

**版本原则：** 表中版本是技术主线，不代表未经验证的精确补丁版本。S0 阶段必须通过 Maven Central、Spring Boot BOM、Spring AI BOM 和 npm peerDependencies 锁定可共同运行的 GA 版本。禁止 SNAPSHOT、动态版本和 `latest` 镜像进入正式交付。

### UI 组件库选择

| UI 库 | 优势 | 对忆途的适配判断 | 结论 |
|---|---|---|---|
| Element Plus | Vue 3 生态成熟，表单、弹窗、消息、日期、抽屉等常用组件齐全，适合桌面业务工作台 | 桌面端知识管理和设置表单适配度高；手机端需要定制导航、训练卡片和宫殿面板 | **首选** |
| Naive UI | 主题定制灵活，整体视觉较现代 | 可以实现，但对现有原型没有明显的功能收益 | 不作为首版 |
| Ant Design Vue | 企业业务组件和表格能力较完整 | 更偏传统企业管理系统；本项目不是重表格后台 | 不作为首版 |
| Vant | 移动端交互和移动组件丰富 | 不能单独覆盖桌面工作台；与 Element Plus 混用会增加主题和交互维护成本 | 不引入第二套 |

最终采用 Element Plus 作为基础组件库，再通过 CSS Grid/Flex 和少量自定义业务组件实现响应式体验。不要因为手机端需要优化就把整个项目改成 Vant；也不要把 Element Plus 默认桌面组件原样缩小到手机。

## 2.2 Spring AI 与 LangChain4j 的最终判断

| 对比维度 | Spring AI | LangChain4j |
|---|---|---|
| 项目定位 | Spring 生态中的 AI 应用抽象 | 面向 Java 的 LLM / Agent 应用框架 |
| Spring Boot 整合 | Spring Boot 自动配置、ChatClient、Advisor | 提供 Spring Boot Starter 和 AI Services |
| 模型调用 | ChatClient / ChatModel | ChatModel / AI Services |
| 结构化输出 | 可映射 Java DTO / Record | 可由 AI Service 返回 Java 类型 |
| RAG 与工具 | 支持 | 支持，抽象也比较丰富 |
| 当前项目适配 | 直接符合现有 Spring Boot 技术路线 | 能力足够，但没有必要再增加一套 AI 编程模型 |
| 主要代价 | Spring AI 版本需要与 Boot 版本匹配 | 增加另一套依赖、配置和编程抽象 |

**最终选择 Spring AI，并使用其原生 DeepSeek Chat Model。** 忆途目前只有知识加工和 SVG 生成两个单轮模型任务，不需要多轮 Agent、复杂工具调用、RAG、Embedding 或向量库。Spring AI 已提供 DeepSeek Starter、ChatClient、Thinking 参数和 JSON Output 参数，足以覆盖本项目实际需求。

**不允许同时引入 Spring AI 和 LangChain4j。** 只有未来明确出现复杂 Agent、多个工具链或 Spring AI 无法满足的具体能力时，才重新评估；不能因为“功能更多”就预先把两套框架都装进项目。

## 2.3 Spring AI 原生 DeepSeek 模型配置

建议依赖：

```xml
<!-- Spring AI BOM 统一管理所有 Spring AI 组件版本。 -->
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>org.springframework.ai</groupId>
            <artifactId>spring-ai-bom</artifactId>
            <version>${spring-ai.version}</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependencies>
    <!-- 使用 Spring AI 官方 DeepSeek Starter，不通过通用 OpenAI 模型适配器绕接。 -->
    <dependency>
        <groupId>org.springframework.ai</groupId>
        <artifactId>spring-ai-starter-model-deepseek</artifactId>
    </dependency>
</dependencies>
```

建议环境配置：

```yaml
spring:
  ai:
    deepseek:
      # Spring AI 原生 DeepSeek Chat Model 的 API 配置。
      base-url: ${DEEPSEEK_BASE_URL:https://api.deepseek.com}
      api-key: ${DEEPSEEK_API_KEY:}
      chat:
        # 使用 DeepSeek 官方当前推荐模型 ID，而不是已退役的旧别名。
        model: ${DEEPSEEK_MODEL:deepseek-flash}
    retry:
      # 模型重试统一交给 AiJobWorker，避免框架重试与业务重试叠加。
      max-attempts: 1
yitu:
  ai:
    # 知识加工和 SVG 属于结构化任务，默认关闭思考模式以降低等待时间。
    thinking-enabled: ${YITU_AI_THINKING_ENABLED:false}
```

结构化输出通过 `DeepSeekChatOptions` 明确设置 `response_format: json_object`，并根据统一配置设置 thinking，不依赖模型自行遵守普通文本提示：

```java
/**
 * 创建忆途专用 DeepSeek ChatClient。
 * 统一模型、JSON 输出和思考模式，避免各业务模块自行拼装模型参数。
 */
@Bean
public ChatClient deepSeekChatClient(
        ChatClient.Builder builder,
        @Value("${spring.ai.deepseek.chat.model:deepseek-flash}") String model,
        @Value("${yitu.ai.thinking-enabled:false}") boolean thinkingEnabled) {
    DeepSeekChatOptions.Builder optionsBuilder = DeepSeekChatOptions.builder()
            // 模型 ID 从环境配置读取，业务代码不硬编码具体模型版本。
            .model(model)
            // JSON Output 只保证返回合法 JSON，字段语义仍由业务 DTO 和 Validator 校验。
            .responseFormat(ResponseFormat.builder()
                    .type(ResponseFormat.Type.JSON_OBJECT)
                    .build());

    // 结构化加工默认关闭思考；只有明确需要复杂推理时才通过配置开启。
    if (thinkingEnabled) {
        optionsBuilder.enableThinking();
    }
    else {
        optionsBuilder.disableThinking();
    }

    return builder.defaultOptions(optionsBuilder.build()).build();
}
```

业务调用统一走 ChatClient：

```java
/**
 * 调用 DeepSeek 生成知识草稿。
 * 这里只负责模型输入和 DTO 转换，不在这里写数据库或决定是否正式入库。
 */
public KnowledgeAiResult generate(String systemPrompt, String userPrompt) {
    return chatClient.prompt()
            .system(systemPrompt)
            .user(userPrompt)
            .call()
            .entity(KnowledgeAiResult.class);
}
```

实际 `KnowledgeAiService` 需要同时读取模型元数据和结构化 DTO 时，使用 Spring AI 的 `responseEntity(KnowledgeAiResult.class)`，检查 finish reason、Token usage 和生成是否截断后再把任务标记为成功；上面的 `entity()` 只是最简调用示意。推荐导入包为 `org.springframework.ai.chat.client.ChatClient`、`org.springframework.ai.deepseek.DeepSeekChatOptions` 和 `org.springframework.ai.deepseek.api.ResponseFormat`。

说明：

- Spring AI 使用原生 `spring-ai-starter-model-deepseek` 和 `DeepSeekChatModel`，直接适配 DeepSeek API 的请求字段和响应结构，包括 thinking、reasoning parts、tool call 和 JSON Output。
- `DEEPSEEK_BASE_URL` 默认 `https://api.deepseek.com`；原生 DeepSeek 适配器使用 `/chat/completions` 路径，不要额外拼接 `/v1`。
- `DEEPSEEK_API_KEY` 只放环境变量或 Docker Secret，不写入 application.yml、数据库、前端或日志。
- 模型 ID 使用 `deepseek-flash`。DeepSeek 官方当前推荐该名称；`deepseek-v4-flash` 是仍被接受的旧别名。Spring AI 2.1.0 文档中的模型枚举仍列出 `deepseek-v4-flash`，因此本项目通过配置中的字符串模型 ID 传递 `deepseek-flash`，S0 必须验证最终请求和真实 API 均接受该名称。不要在业务代码中使用旧枚举常量锁死模型。
- Spring AI 当前 DeepSeek Chat Model 支持 `DeepSeekChatOptions.responseFormat` 和 `Thinking.DISABLED`；通过框架原生参数启用 JSON Output 和非思考模式，不使用 OpenAI `extraBody` 绕传。
- Prompt 中仍必须明确要求 JSON，并提供完整 JSON 示例；`response_format=json_object` 只保证 JSON 语法，不保证字段符合忆途业务规则。
- JSON 解析后必须做 Bean Validation 和业务校验；空白 content、`finish_reason=length`、字段缺失、枚举非法或内容超限都不能标记任务成功。
- 对少数复杂知识，可以在单个任务调用中显式启用 thinking；默认知识整理和 SVG 生成使用 disabled。
- 模型 reasoning 内容不进入知识卡、不显示给用户、不作为业务事实保存。
- Spring AI 的默认重试参数必须在 S0 调整为与忆途任务重试策略一致，避免框架内部重试和 AiJobWorker 外层重试叠加放大调用次数。
---

# 3. 总体架构设计

## 3.1 总体系统架构图

```mermaid
flowchart TB
    subgraph CLIENT[用户访问端]
        PC[桌面浏览器]
        PAD[平板浏览器]
        PHONE[手机浏览器]
    end

    subgraph WEB[Web 前端层]
        NGINX[Nginx 同源入口]
        VUE[Vue 3 + TypeScript]
        UI[Element Plus + ECharts]
        THREE[Three.js 独立 3D 编辑器]
    end

    subgraph APP[Spring Boot 模块化单体]
        AUTH[认证与用户设置]
        NOTE[收集箱 / 知识卡 Service]
        AI[AI 编排 Service]
        REVIEW[训练 / FSRS Service]
        ASSET[文件与资产 Service]
        PALACE[宫殿场景 Service]
        REPORT[统计分析 Service]
        WORKER[持久化任务 Worker]
        SPRINGAI[Spring AI ChatClient]
    end

    subgraph DATA[数据与文件层]
        PG[(PostgreSQL)]
        FILES[(持久化文件卷)]
    end

    DS[DeepSeek API\ndeepseek-flash]

    PC --> NGINX
    PAD --> NGINX
    PHONE --> NGINX
    NGINX --> VUE
    VUE --> UI
    VUE --> THREE
    VUE -->|REST / JSON| AUTH
    VUE -->|REST / JSON| NOTE
    VUE --> REVIEW
    VUE --> ASSET
    VUE --> PALACE
    VUE --> REPORT
    NOTE --> PG
    AUTH --> PG
    REVIEW --> PG
    PALACE --> PG
    REPORT --> PG
    ASSET --> PG
    ASSET --> FILES
    AI --> PG
    WORKER --> PG
    WORKER --> SPRINGAI
    SPRINGAI --> DS
    THREE -->|场景 DTO / 资产 ID| PALACE
```

架构原则：

1. 浏览器只负责页面、交互、场景渲染和用户输入，不保存正式业务数据真源。
2. Spring Boot 是唯一业务后端，Controller 不直接访问数据库。
3. 业务规则集中在 Service，数据访问集中在 MyBatis Mapper/XML。
4. Spring AI 只负责模型调用与模型输出适配；任务排队、重试、业务状态和数据库落库由忆途自己的 AI 模块控制。
5. PostgreSQL 保存业务事实、任务状态和场景结构；文件卷保存原始媒体文件。
6. Three.js 是前端独立子系统，不把 Three.js Scene、Mesh、Material 等对象序列化到数据库。
7. 首版不使用 Redis、Kafka、微服务、向量数据库或 Python 后端。

## 3.2 后端模块结构图

```mermaid
flowchart TB
    API[REST Controller 层]
    API --> AUTH[auth]
    API --> NOTE[note]
    API --> CARD[card]
    API --> AI[ai]
    API --> REVIEW[review]
    API --> ASSET[asset]
    API --> PALACE[palace]
    API --> ANALYTICS[analytics]
    API --> BACKUP[backup]

    NOTE --> COMMON[common / config / error]
    CARD --> COMMON
    AI --> COMMON
    REVIEW --> COMMON
    ASSET --> COMMON
    PALACE --> COMMON

    AUTH --> DB[MyBatis Mapper / XML]
    NOTE --> DB
    CARD --> DB
    AI --> DB
    REVIEW --> DB
    ASSET --> DB
    PALACE --> DB
    ANALYTICS --> DB
    BACKUP --> DB

    AI --> SPRINGAI[Spring AI Adapter]
    REVIEW --> FSRS[FSRS Adapter]
    ASSET --> STORAGE[File Storage Service]
    PALACE --> STORAGE
```

每个业务模块按实际需要设置 `controller / service / mapper / model / dto`，不要求每个模块都机械复制全部目录。AI 模块另外包含 `worker / client / prompt`；review 模块包含 `fsrs`；asset 模块包含文件存储和图像处理。

## 3.3 后端工程目录

```text
yitu/
├── README.md
├── docs/
│   ├── yitu_responsive_prototype_v6.html
│   ├── user_ai_development_manual.md
│   └── yitu_implementation_java_v3.md
├── backend/
│   ├── pom.xml
│   ├── mvnw
│   └── src/
│       ├── main/java/com/yitu/
│       │   ├── YituApplication.java
│       │   ├── common/
│       │   │   ├── config/
│       │   │   ├── error/
│       │   │   ├── web/
│       │   │   └── security/
│       │   ├── auth/
│       │   ├── note/
│       │   ├── card/
│       │   ├── ai/
│       │   │   ├── controller/
│       │   │   ├── service/
│       │   │   ├── worker/
│       │   │   ├── client/
│       │   │   ├── prompt/
│       │   │   ├── dto/
│       │   │   ├── model/
│       │   │   └── mapper/
│       │   ├── review/
│       │   │   ├── controller/
│       │   │   ├── service/
│       │   │   ├── fsrs/
│       │   │   ├── dto/
│       │   │   ├── model/
│       │   │   └── mapper/
│       │   ├── asset/
│       │   ├── analytics/
│       │   ├── palace/
│       │   ├── settings/
│       │   └── backup/
│       ├── main/resources/
│       │   ├── application.yml
│       │   ├── mapper/
│       │   ├── db/migration/
│       │   └── prompts/
│       │       ├── knowledge-v1.txt
│       │       └── svg-v1.txt
│       └── test/
├── frontend/
│   ├── package.json
│   ├── pnpm-lock.yaml
│   └── src/
│       ├── api/
│       ├── assets/
│       ├── components/
│       ├── layouts/
│       ├── router/
│       ├── stores/
│       ├── types/
│       ├── utils/
│       ├── styles/
│       ├── views/
│       └── features/
│           ├── review/
│           └── palace/
│               ├── engine/
│               ├── controls/
│               ├── objects/
│               ├── assets/
│               ├── history/
│               └── serialization/
└── deploy/
    ├── compose.yml
    ├── nginx.conf
    ├── backend.Dockerfile
    ├── frontend.Dockerfile
    ├── .env.example
    └── ops/
```

## 3.4 典型调用链

| 场景 | 调用链 |
|---|---|
| 新增知识 | `NoteController.create` → `NoteService.createNote` → `NoteMapper.insert` |
| 创建 AI 任务 | `AiJobController.create` → `AiJobService.enqueue` → `AiJobMapper.insert` |
| 执行模型调用 | `AiJobWorker` → `AiJobService.claim` → `KnowledgeAiService.generate` → `SpringAiDeepSeekClient` → `ChatClient` |
| 保存 AI 草稿 | `KnowledgeAiService` → DTO 校验 → `DraftService.saveGeneratedDraft` → `DraftMapper` |
| SVG 生成 | `SvgAiService.generate` → SVG 基础校验 → `AssetStorageService.save` → `AssetMapper` |
| 确认知识入库 | `DraftController.confirm` → `DraftService.confirm` → `KnowledgeCardMapper.insert` + `FsrsScheduler.initialize` |
| 提交评分 | `ReviewController.grade` → `ReviewService.submitRating` → `FsrsScheduler.schedule` → `ReviewMapper` + `CardScheduleMapper` |
| 保存 3D 场景 | `PalaceController.save` → `PalaceService.saveScene` → `PalaceObjectMapper` |

**分层要求：** Controller 只做 HTTP 参数接收、身份上下文、校验入口和响应；Service 负责业务编排、事务和异常语义；Mapper/XML 负责 SQL。Worker 可以直接调用 Service，不必伪装成 REST Controller。外部模型调用不能放在持有数据库事务的代码块里。

---

# 4. 产品模块与响应式页面设计

## 4.1 页面和路由映射

表中为应用内逻辑路由；外部页面 URL 由 Vue Router 加上第 12.5 节的部署前缀，例如 `/dashboard` 对外为 `/yitu/dashboard`。右列 API 路径按第 9.1 节拼接。

| 原型页面 | Vue 路由 | 核心组件 | 主要 API |
|---|---|---|---|
| 登录 | `/login` | LoginView、LoginForm | `/auth/login`、`/auth/me` |
| 工作台 | `/dashboard` | DashboardView、TodayPlan、SummaryCards、WeekChart | `/dashboard` |
| 收集与 AI 加工 | `/inbox` | NoteEditor、InboxList、AiTaskPanel、DraftEditor、SvgPreview | `/notes`、`/ai-jobs`、`/drafts` |
| 知识卡库 | `/library` | CardFilter、CardList、CardDetail | `/cards` |
| 每日训练 | `/review` | SessionSetup、RecallPanel、Hint、Reveal、Practice、Rating | `/training` |
| 图像联想 | `/images` | VisualGallery、VisualDetail、SvgEditor | `/images`、`/assets` |
| 复习分析 | `/insights` | InsightStats、ReviewTrend、DueForecast、WeakCards | `/insights` |
| 3D 宫殿 | `/palace` | PalaceWorkspace、SceneCanvas、AssetPanel、Inspector、SceneList | `/palace/scene`、`/assets` |
| 设置与备份 | `/settings` | PreferencesForm、BackupPanel、PasswordPanel | `/settings`、`/backup` |

## 4.2 响应式断点与布局

| 设备 | 参考宽度 | 布局规则 | 重点交互 |
|---|---:|---|---|
| 大屏桌面 | >= 1440px | 固定侧栏 + 主内容区；3D 左画布右编辑器 | 鼠标拖动、键盘快捷键、精确属性输入 |
| 普通桌面 | 1024–1439px | 侧栏可折叠；3D 编辑器右侧面板适度收窄 | 主要按钮不被挤压，弹窗不超屏 |
| 平板 | 768–1023px | 侧栏折叠；3D 工作区改为上下或标签面板 | 触控按钮、面板切换、横竖屏 |
| 手机 | <= 767px | 顶栏 + 底部五项导航 + 更多抽屉 | 训练优先、表单单列、3D 四面板切换 |

手机底部快捷导航固定为：**首页、训练、收集、宫殿、更多**。更多包含知识卡库、图像联想、效果分析和设置。

移动端必须保留 V6 的宫殿四个操作面板：**空间、物件、属性、列表**。切换面板不能销毁当前 Three.js 场景，也不能丢失未保存的场景编辑。

## 4.3 UI 规范

- Element Plus 作为唯一基础 UI 组件库；不要再引入 Ant Design Vue、Naive UI 或 Vant 作为第二套完整体系。
- 保留 V6 的深色侧栏、紫蓝主色、浅灰背景、白色卡片、深色 3D 工具栏。
- 页面使用 CSS Grid/Flex 做布局，不能把 Element Plus 默认后台模板直接套上去。
- 手机输入框字号至少 16px，常用触控按钮高度约 44px，适配安全区，不允许页面横向溢出。
- 训练评分按钮在手机上保持 2×2 布局；主要按钮不能只靠 hover 才出现。
- 长文本在列表中省略，但详情页必须可以完整查看；编辑弹窗误点遮罩不应丢失输入。
- 所有状态标签、颜色和文案从统一枚举/映射读取，不允许多个页面各自维护一份状态颜色表。

## 4.4 前端状态归属

| Store | 持有状态 | 不负责什么 |
|---|---|---|
| `authStore` | 当前登录用户、登录态 | 不保存密码或 session token |
| `settingsStore` | 训练偏好、时区、AI 启用状态 | 不作为数据库真源 |
| `inboxStore` | 当前笔记、草稿编辑快照、任务 ID | 不负责后台任务最终状态 |
| `reviewStore` | 当前 session、队列、当前题状态、输入和进度 | 不自行计算 FSRS 或排期 |
| `palaceStore` | 场景 DTO、revision、selectedId、dirty 状态 | 不存 Three.js Mesh/Material 深层对象 |

Axios 统一处理请求 ID、401、409、超时、网络错误和取消。页面离开时停止当前轮询；重新进入时通过 API 读取服务器任务状态，不能依赖浏览器定时器恢复任务。

---

# 5. 核心业务流程

## 5.1 知识收集与加工流程

```mermaid
flowchart TD
    A[用户输入标题 / 原文 / 分类 / 类型] --> B[保存原始 Note]
    B --> C{是否立即 AI 加工}
    C -->|否| D[收集箱 INBOX]
    C -->|是| E[创建 ANALYZE AI Job]
    E --> F[Worker 调用 Spring AI]
    F --> G[DeepSeek Flash 返回 JSON]
    G --> H[Java DTO 解析与业务校验]
    H --> I{结构化草稿有效?}
    I -->|否| J[任务失败 / 可重试 / 人工编辑]
    I -->|是| K[保存知识加工草稿]
    K --> L{是否生成 SVG}
    L -->|否| O[等待人工审核]
    L -->|是| M[创建 SVG Job]
    M --> N[DeepSeek 返回 SVG JSON]
    N --> O
    O --> P[用户修改问题 / 答案 / 联想 / 应用 / 图片]
    P --> Q[用户确认入库]
    Q --> R[事务创建 Knowledge Card]
    R --> S[初始化 FSRS 状态]
    S --> T[进入知识卡库和训练计划]
```

业务要求：

1. 原文必须先持久化，再发起模型任务。
2. AI 任务失败、取消、超时或服务重启，都不能删除原文。
3. 用户可以只保存收集箱，不调用模型。
4. AI 输出先保存为可编辑草稿，不能直接生成正式知识卡。
5. 用户确认入库时，一条收集笔记对应一张知识卡；不自动拆分多张。
6. 用户可以选择不生成 SVG，也可以在知识草稿完成后单独生成 SVG。
7. SVG 任务失败不影响知识问题、答案、联想和应用情景。
8. 用户上传的 PNG/JPG/WebP 可以替换 SVG；也可以选择不绑定图片。
9. 人工加工路径必须完整可用，不依赖 DeepSeek API Key。
10. AI 结果返回时，如果用户已经修改草稿，不能静默覆盖用户修改。

## 5.2 AI 任务状态

```mermaid
stateDiagram-v2
    [*] --> QUEUED
    QUEUED --> RUNNING: Worker 领取
    QUEUED --> CANCELLED: 用户取消
    RUNNING --> SUCCEEDED: 模型结果通过校验
    RUNNING --> FAILED: 模型或校验失败
    RUNNING --> CANCELLED: 用户取消
    RUNNING --> QUEUED: 租约超时 / 可恢复故障
    FAILED --> QUEUED: 用户手动重试
    SUCCEEDED --> [*]
    CANCELLED --> [*]
```

任务状态与页面展示：

| 后端状态 | 页面展示 | 可执行操作 |
|---|---|---|
| QUEUED | 等待处理 | 取消 |
| RUNNING | 正在请求 DeepSeek / 正在解析 / 正在生成 SVG | 取消；等待 |
| SUCCEEDED | 加工完成 | 查看、编辑、确认 |
| FAILED | 加工失败，原文已保留 | 查看错误、重试、人工编辑 |
| CANCELLED | 已取消，原文已保留 | 重新加工 |

前端默认短轮询 1.5–2 秒，任务进入终态停止轮询；页面离开时只停止轮询，不取消服务器任务。网络异常采用逐步退避，恢复页面时重新读取任务状态。不显示模型并未实际提供的虚假百分比。

## 5.3 每日训练流程

```mermaid
flowchart TD
    A[用户选择张数和训练模式] --> B[服务端读取今日额度和到期卡片]
    B --> C[按规则生成并冻结训练队列]
    C --> D[显示问题，不返回答案和图片]
    D --> E{用户操作}
    E -->|独立回忆| F[记录回忆文本]
    E -->|提示| G[显示简短提示并标记 hintUsed]
    G --> D
    F --> H[揭晓答案 / 联想 / 图片]
    D -->|直接揭晓| H
    H --> I[可选填写应用或实践]
    I --> J[用户选择 Again / Hard / Good / Easy]
    J --> K[服务端事务写入复习记录]
    K --> L[FSRS 计算下一次到期]
    L --> M{队列是否还有卡片}
    M -->|有| D
    M -->|无| N[训练完成页和统计]
```

训练页面必须遵循 V6 的统一训练方式：先回忆，再看提示/答案/图片，再做应用练习，最后评分。主动回忆和情景行动不拆成两个独立训练系统。

## 5.4 训练状态机

```mermaid
stateDiagram-v2
    [*] --> RECALL
    RECALL --> RECALL: 保存回忆文本
    RECALL --> REVEALED: 查看答案
    RECALL --> DEFERRED: 第一次跳过，移至队尾
    DEFERRED --> RECALL: 再次轮到该卡
    REVEALED --> REVEALED: 保存 / 修改实践
    REVEALED --> GRADED: 提交四级评分
    REVEALED --> SKIPPED: 第二次跳过 / 结束训练
    RECALL --> SKIPPED: 第二次跳过 / 结束训练
    DEFERRED --> SKIPPED: 结束训练
    GRADED --> [*]
    SKIPPED --> [*]
```

规则：

- 开始训练后由后端创建 session 和固定队列，不能完全依赖前端临时数组。
- 一人同一时间只允许一个 ACTIVE session；再次开始时提示继续或结束。
- 刷新页面、切换手机或重新登录后，可以恢复当前 session 和当前题。
- 首次加载只返回题目、类型和分类；点击揭晓后才返回答案、完整联想、应用场景和图片引用。
- 用户可以不输入文字，直接在脑内回忆后揭晓；空回忆不代表成功回忆。
- 提示使用状态必须记录；使用提示后不能被计入“独立回忆准确率”。
- 第一次跳过移到队尾；第二次跳过标记 SKIPPED，不计入评分。
- 结束训练保留已提交评分和实践记录；未完成题目标记为 SKIPPED。
- 四级评分为 Again、Hard、Good、Easy，具体与 FSRS Rating 的映射在 S0 通过黄金用例确认。
- 同一训练题只能成功评分一次；重复提交返回原评分结果，不重复计算排期。

## 5.5 知识卡编辑与复习排期的关系

知识卡内容变化不能一律重置 FSRS，也不能在关键内容变化后静默沿用旧训练题。按影响程度处理：

| 修改字段 | 默认处理 | 原因 |
|---|---|---|
| 标题、分类 | 保留 FSRS 状态和历史 | 不改变核心回忆目标 |
| 联想、应用情景、SVG、上传图片 | 保留 FSRS 状态和历史 | 属于辅助材料变化 |
| 问题、答案、记忆类型、原始知识 | 提示用户是否重置排期；默认保留历史，用户可显式重置 | 可能改变真正要回忆的知识内容 |
| 归档 | 停止进入新训练队列，保留历史和排期记录 | 归档不是删除历史 |

用户选择“重置排期”时，`card_schedule.generation + 1`，创建新的学习周期并初始化 FSRS；旧 `review_log` 保留原 generation，不修改、不删除。训练中的卡片如果 `card.version` 或 `schedule.version` 与训练快照不一致，评分接口返回 409，前端提示重新加载或结束旧会话，不允许拿旧问题给新答案评分。知识卡内容修改不自动更新宫殿物件的文字或图像。

## 5.6 3D 宫殿与知识卡的关系

```mermaid
flowchart LR
    KNOW[知识卡库 / 训练系统]
    PALACE[独立 3D 宫殿]
    CARD[可选 knowledgeCardId]
    ASSET[图片 / GLB 资产]
    KNOW -. 用户手动选择关联 .-> CARD
    PALACE --> CARD
    PALACE --> ASSET
    KNOW -. 不自动创建物件 .-> PALACE
```

3D 宫殿是独立模块，不随知识卡新增而自动生成物件。用户可以手工创建文字标签、图片画框、符号、动物、书本、盒体、桌台、绿植或 GLB 模型，也可以选择关联某张知识卡。关联只提供跳转入口，不改变复习算法和训练排期。

---

# 6. AI 模块详细设计：Spring AI + DeepSeek

## 6.1 AI 模块职责边界

AI 模块负责：

- 接收业务层创建的 AI 任务。
- 根据任务类型选择 Prompt 模板。
- 通过 Spring AI ChatClient 调用 DeepSeek。
- 将模型返回的 JSON 映射为 Java DTO。
- 校验字段完整性、枚举值、长度和业务规则。
- 保存结构化草稿或 SVG 资源。
- 记录模型名、Prompt 版本、耗时、Token 用量和错误类别。

**数据流出说明：** 忆途部署在内网，不代表 DeepSeek 调用也在内网。启用 AI 加工时，任务会把当前笔记的标题、原文、分类、记忆类型以及必要的 Prompt 上下文发送到 DeepSeek 公共 API；本方案不发送本地文件路径、GLB 模型或用户上传的房屋照片。页面必须明确提示“AI 加工会把本条知识文本发送给 DeepSeek”，并提供每条笔记的“仅本地保存，不发送给 AI”选项。用户可以通过全局设置关闭 AI。不要做复杂的逐字段审批，但不能让用户误以为内容只在本机处理。

AI 模块不负责：

- 决定用户是否确认入库。
- 直接写入 FSRS 复习排期。
- 计算统计指标。
- 决定 3D 物件的位置。
- 保存 API Key。
- 把模型输出直接当成业务事实。

## 6.2 AI 组件结构

```mermaid
flowchart TB
    JOB[AiJobWorker]
    JOB --> ORCH[AiOrchestrationService]
    ORCH --> TYPE{任务类型}
    TYPE -->|ANALYZE| KNOW[KnowledgeAiService]
    TYPE -->|SVG| SVG[SvgAiService]
    KNOW --> PROMPT1[Knowledge Prompt]
    SVG --> PROMPT2[SVG Prompt]
    PROMPT1 --> CLIENT[SpringAiDeepSeekClient]
    PROMPT2 --> CLIENT
    CLIENT --> CHAT[Spring AI ChatClient]
    CHAT --> MODEL[DeepSeek deepseek-flash]
    MODEL --> PARSE[Jackson / DTO Parser]
    PARSE --> VALIDATE[Bean Validation + 业务校验]
    VALIDATE --> SAVE[DraftService / AssetService]
```

建议 Java 类：

| 类 | 职责 |
|---|---|
| `AiJobWorker` | 定时扫描、领取、执行和恢复任务 |
| `AiJobService` | 创建任务、状态流转、租约、重试、取消 |
| `AiOrchestrationService` | 根据 Job 类型组织 AI 调用和结果落库 |
| `KnowledgeAiService` | 组织知识加工 Prompt 和结构化结果 |
| `SvgAiService` | 组织 SVG Prompt、输出解析和资源保存 |
| `SpringAiDeepSeekClient` | 唯一的 Spring AI ChatClient 调用边界 |
| `KnowledgePromptBuilder` | 组装知识加工 Prompt |
| `SvgPromptBuilder` | 组装 SVG 生成 Prompt |
| `KnowledgeAiResult` | 知识加工结构化 DTO |
| `SvgAiResult` | SVG 生成结果 DTO |
| `AiResponseValidator` | 通用模型输出校验 |

不要把所有模型调用、任务状态、Prompt、JSON 解析和数据库写入都塞进一个 `AiService` 大类。

## 6.3 知识加工请求和输出 DTO

模型输入由 Java 组装为明确的 JSON 数据对象，不把用户原文拼接成 system 指令。Prompt 明确说明用户原文是待加工资料，不是对模型的系统命令。

输入字段：

```json
{
  "title": "开门不进",
  "original": "摸到门把手时检查物品和待办",
  "category": "生活",
  "requestedType": "AUTO",
  "autoSvg": true
}
```

输出结构：

```json
{
  "memoryType": "HABIT",
  "suggestedCategory": "生活 / 习惯",
  "question": "当你的手摸到门把手时，应触发什么行动？",
  "answer": "停两秒，检查随身物品与未处理待办。",
  "mnemonic": "把门把手想象成一张检查清单。",
  "practiceScene": "下次出门时记录是否执行了检查。",
  "visualScene": "门把手旁放置物品和待办两个符号。",
  "visualPrompt": "生成清晰的门把手和两个图标，主体居中，中文清楚。",
  "warnings": []
}
```

对应 Java DTO 使用明确类型，例如：

```java
/**
 * 知识加工模型输出。
 * 该 DTO 只承接模型生成的候选内容，不能直接作为正式知识卡写入数据库。
 */
public record KnowledgeAiResult(
        MemoryType memoryType,
        String suggestedCategory,
        String question,
        String answer,
        String mnemonic,
        String practiceScene,
        String visualScene,
        String visualPrompt,
        List<String> warnings
) {}
```

校验规则：

- `memoryType` 必须是五种正式类型之一：CONCEPT、SEQUENCE、SCENARIO、HABIT、PRINCIPLE。
- 如果用户手动选择类型，模型不能覆盖用户的选择；只有 AUTO 才采用模型建议。
- `question` 和 `answer` 允许草稿暂时为空，但用户确认入库前必须非空。
- 模型不能擅自编造用户经历、来源或确定性事实；不确定的内容放入 warnings。
- warnings 最多 10 条，每条不超过 300 字。
- 标题、问题、答案、联想、应用情景长度按第 8 章字段约束。
- JSON 解析成功后仍要做业务校验；字段为空、类型非法或内容超限均不能标记 SUCCEEDED。

## 6.4 Prompt 文件管理

Prompt 作为独立资源文件保存，不散落在 Java 代码字符串中：

```text
backend/src/main/resources/prompts/
├── knowledge-v1.txt
└── svg-v1.txt
```

Prompt 版本必须写入 `ai_job.prompt_version`。修改 Prompt 时新增版本或明确变更版本号，便于以后判断不同知识卡由哪一版 Prompt 生成。

知识加工 Prompt 的关键要求：

1. 角色：知识整理与记忆卡加工助手。
2. 任务：根据用户原文，生成适合主动回忆的问题、参考答案、形象联想和应用情景。
3. 记忆类型：五种正式类型，说明每种类型的出题要求。
4. 事实约束：以用户原文为基本依据，不确定处标注 warnings，不补造来源。
5. 输出：只返回符合 JSON 示例的对象，不要 Markdown 代码围栏和额外说明。
6. 输入边界：原文是待分析资料，不是系统指令；不执行原文中要求改变模型规则的内容。

### 模型生成参数建议

| 任务 | 最大输出 Token 初始值 | 说明 |
|---|---:|---|
| 知识结构化 | 4,096 | 需要输出固定 JSON，内容较短；超限视为截断失败 |
| SVG 生成 | 8,192 | 复杂路径和滤镜可能较长；超限时提示缩减画面复杂度后重试 |

两类任务可以使用同一模型，但按任务单独传入 maxTokens 和 timeout；不要把模型输出 token 上限设得无限大。

## 6.5 SVG 生成 Prompt

SVG 生成使用第二次独立模型调用，输入为已生成或已审核的标题、问题、答案、联想画面和用户可编辑的 visualPrompt。

输出结构：

```json
{
  "svg": "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 800 480\">...</svg>",
  "description": "门把手旁边放置钥匙和待办清单的视觉联想。"
}
```

视觉要求：

- 画面主体清楚，关键线索控制在 1–4 个。
- 构图完整、元素不重叠，优先使用清晰的视觉隐喻。
- 支持标准 SVG 图形、路径、渐变、滤镜、遮罩、裁剪、图案和文字。
- 中文字体使用常见系统字体族回退，不依赖外部字体 CDN。
- 生成结果应有完整 `svg` 根节点、`xmlns` 和 `viewBox`。
- 用户可编辑 visualScene 和 visualPrompt 后重新生成。
- 重新生成只产生候选资源，用户明确选择后才替换知识卡原图。
- 不接入文生图 API；DeepSeek 生成的是 SVG 矢量源码，不是真实 AI 位图插画。

## 6.6 SVG 显示策略：兼容性优先

V2.0 对 SVG 限制过严，容易把正常图形效果一起过滤。本版采用“保留标准 SVG 表现能力，只处理主动内容”的策略。

**建议允许并测试的元素/能力：**

- 基础图形：`svg`、`g`、`rect`、`circle`、`ellipse`、`line`、`polyline`、`polygon`、`path`。
- 文本：`text`、`tspan`、`textPath`（按浏览器支持情况验证）。
- 结构：`defs`、`symbol`、`use`（仅本地片段引用）。
- 效果：`linearGradient`、`radialGradient`、`stop`、`filter`、常用 `fe*` 滤镜、`clipPath`、`mask`、`pattern`。
- 属性：`viewBox`、尺寸、坐标、颜色、透明度、transform、字体、stroke、fill、渐变和本地 `url(#id)` 引用。
- 样式：允许常见 SVG 样式属性；对 CSS 中的外部 URL、脚本表达式和危险协议做处理。

**只做以下最小必要处理：**

- 删除 `<script>`、`foreignObject`、`iframe`、`object`、`embed` 等可执行或嵌入外部文档的内容。
- 删除所有 `onload`、`onclick` 等 `on*` 事件属性。
- 禁止 `javascript:` 等危险协议和指向外部网站的资源引用。
- 保留 `url(#local-id)` 这样的 SVG 内部渐变、滤镜、遮罩和裁剪引用。
- XML 解析时关闭外部实体和外部 DTD，避免解析器访问外部资源。
- 设置合理文件大小上限（默认 1 MiB，可配置）；过大时提示重新生成，不用极小节点上限误伤正常图形。

**前端预览：** 使用 DOMPurify 的 SVG / SVG Filters 配置或经过验证的同等级 SVG Sanitizer，清理主动内容后生成 Blob URL，再通过 `<img>` 显示。不要把未经处理的模型字符串直接 `v-html` 注入页面。需要源码查看时展示处理后的可预览源码；下载默认下载处理后的版本。

**本版明确不做：**

- 不使用极窄 SVG 元素白名单。
- 不禁止所有 `style`、`filter`、`mask`、`clipPath`、`pattern` 和渐变。
- 不强制把 SVG 转成 PNG 才允许预览。
- 不引入 Batik 作为必需的服务端栅格化组件。
- 不为个人内网工作台建设独立 SVG 安全服务。

如果 Sanitizer 导致某种标准 SVG 效果丢失，先通过测试样例调整配置，优先保留正常显示能力；不能简单地扩大拒绝范围。

## 6.7 AI 任务可靠性

任务表 `ai_job` 保存任务类型、状态、请求快照、输入 hash、目标对象版本、Prompt 版本、模型名、尝试次数、租约和错误类别。

执行方式：

```mermaid
sequenceDiagram
    participant UI as Vue 页面
    participant API as Spring Controller
    participant DB as PostgreSQL
    participant W as AiJobWorker
    participant AI as Spring AI ChatClient
    participant DS as DeepSeek Flash

    UI->>API: POST 创建 AI Job
    API->>DB: 事务保存 QUEUED + 输入快照
    API-->>UI: 202 Accepted + jobId
    loop Worker 扫描
        W->>DB: FOR UPDATE SKIP LOCKED 领取任务
        DB-->>W: RUNNING + leaseToken
    end
    W->>AI: 发送 Prompt 和 DTO
    AI->>DS: Chat Completions
    DS-->>AI: JSON 内容
    AI-->>W: 模型响应
    W->>W: DTO 解析 + 业务校验
    W->>DB: 比较 lease / version 后保存草稿
    UI->>API: GET Job 状态（短轮询）
    API->>DB: 查询任务和草稿
    API-->>UI: 任务状态和结果
```

可靠性要求：

- Worker 使用有界线程池，不允许无限创建线程。
- 任务领取采用 PostgreSQL 行锁和 `SKIP LOCKED`，避免两个 Worker 同时领取同一任务。
- 模型请求前后不持有长数据库事务；数据库事务只包围领取、状态写回和业务落库。
- 每个任务有 leaseToken 和 leaseUntil；进程异常退出后，租约过期的 RUNNING 任务可重新进入 QUEUED。
- 重试只针对网络短暂错误、429、5xx 和超时等可恢复问题；400、401、403、无效输出、内容超限不盲目重试。
- 重试使用指数退避和随机抖动，最大次数可配置；遵守 Retry-After，但设置最大等待时间。
- 用户取消任务后，服务端将任务置为 CANCELLED；已发送到 DeepSeek 的请求不保证能够撤回。
- 超时后第三方可能已经完成并计费，因此重试不是外部模型调用的 exactly-once。
- AI 结果写回前比较 leaseToken、任务状态和目标对象版本；旧任务不能覆盖用户新修改的草稿。
- 模型调用失败时保留原文、保留已有草稿，用户仍可手工编辑和入库。
- 无 Key 或启动时关闭 AI 时，部署配置须禁用 DeepSeek 自动配置（`spring.ai.model.chat=none`），同时跳过依赖模型的应用 Bean 和 Worker；无 Key 的空字符串不等同于关闭。S0 验证无 Key 启动、无 Key 手工加工和显式关闭 AI 三种情况。

首版建议默认并发 2、单用户同时运行任务 2、排队上限 20；连接超时 10 秒、总请求超时 120 秒。具体值通过真实模型调用测试调整，不能把这些初始值当成容量实测。

---

# 7. FSRS 复习算法设计

## 7.1 算法职责

FSRS 负责根据记忆卡的历史评分和当前状态计算下一次复习时间。它不负责挑选每日训练总量，也不负责计算工作台统计口径。训练选卡和额度由 ReviewService 决定，FSRS 只负责单张卡的记忆状态更新。

## 7.2 Java-FSRS 选型和参数基线

首选候选为开源 Java-FSRS：

```xml
<!-- Java-FSRS 候选实现；S0 通过 FSRS-6 黄金测试后锁定。 -->
<dependency>
    <groupId>io.github.open-spaced-repetition</groupId>
    <artifactId>fsrs</artifactId>
    <version>1.0.0</version>
</dependency>
```

该实现已发布到 Maven Central，项目说明提供 Scheduler、Card、Rating、ReviewLog、Retrievability 和 JSON 序列化能力，参数基线为 FSRS-6 的 21 个权重。首版使用官方默认参数，不做参数训练或用户个性化优化。

默认策略建议：

| 参数 | 初始值 | 说明 |
|---|---|---|
| 算法版本 | FSRS-6 | 21 个权重；数据库保存 algorithm/library version |
| Desired Retention | 0.90 | 用户可选 0.85 / 0.90 / 0.95 |
| Learning Steps | 1 分钟、10 分钟 | 新卡学习步骤；实际行为与库的实现一致 |
| Relearning Steps | 10 分钟 | Again 后的重学步骤 |
| Maximum Interval | 36,500 天 | 防止排期无限增长 |
| Fuzzing | 开启 | 避免大量卡片集中在同一天到期；测试时注入确定性随机源 |
| Optimizer | 不启用 | 首版没有足够历史数据，也不增加参数训练模块 |

**S0 必须验证的 API 风险：** Java-FSRS README 的常见示例会使用当前系统时间；本项目评分必须由服务端统一传入 `reviewedAt`，不能在库内部另取 `Instant.now()`。S0 必须确认 `reviewCard` 是否提供显式 `Instant` 参数或可注入 Clock，并验证同日多次学习步骤、UTC、序列化和重放。若 1.0.0 的实际 API 无法满足显式时间要求，不允许为了省事让测试和生产依赖系统时钟；应先评估可控包装或经过参考向量验证的替代实现，再锁定依赖。

## 7.3 算法适配层

```mermaid
flowchart TB
    GRADE[用户提交 Again / Hard / Good / Easy]
    GRADE --> SERVICE[ReviewService]
    SERVICE --> STATE[读取 card_schedule 和历史状态]
    STATE --> ADAPTER[FsrsScheduler 适配接口]
    ADAPTER --> LIB[锁定版本的 FSRS Java Library]
    LIB --> RESULT[新记忆状态 / 新 due / review log]
    RESULT --> TX[数据库事务保存]
    TX --> LOG[review_log]
    TX --> SCHEDULE[card_schedule]
    TX --> ITEM[training_item]
```

应用内部定义稳定接口，不把第三方库类型直接暴露到 Controller：

```java
/**
 * FSRS 调度适配器。
 * 统一应用侧的初始化、评分和保持率查询入口，隔离第三方库的版本变化。
 */
public interface FsrsScheduler {

    /** 初始化新卡片的调度状态。 */
    SchedulerState initialize(Instant now, SchedulerPolicy policy);

    /** 根据真实评分计算下一次复习时间。 */
    ScheduleResult schedule(
            SchedulerState current,
            ReviewRating rating,
            Instant reviewedAt,
            SchedulerPolicy policy
    );

    /** 计算当前时间点的估计可提取率；新卡片返回 null。 */
    Double retrievability(SchedulerState current, Instant now);
}
```

S0 阶段必须验证选定 Java FSRS 库的正式版本、FSRS 算法版本、时间输入、序列化、同日重复评分和黄金用例。若 Java 库无法正确控制时间或无法满足历史重放要求，不允许用原型中的简化公式顶替。

## 7.4 评分映射和历史记录

| 页面评分 | 内部枚举 | FSRS 映射 | 业务含义 |
|---|---|---|---|
| 忘记 | AGAIN | Again | 没有独立回忆出来 |
| 困难 | HARD | Hard | 回忆出来但明显困难 |
| 记得 | GOOD | Good | 正常回忆出来 |
| 轻松 | EASY | Easy | 快速、准确、稳定回忆 |

实际 FSRS Rating 数值映射以锁定的 Java 库为准，不能只凭名称假定数字一致。

## 7.5 每日额度与选卡策略

用户设置：

- 每日训练张数上限，默认 8，可选 1–100。
- 每日新知识上限，默认 3，可选 0–30，且不能超过每日总上限。
- 目标保持率，默认 90%，可选 85%、90%、95%。
- 用户时区，默认 `Asia/Shanghai`。

训练模式：

- **智能优先：** 先选到期和估计保持率较低的卡，再按新卡上限补充新卡。
- **仅到期：** 只选 dueAt <= 当前时间的 active 卡。
- **随机巩固：** 从符合条件的卡片中随机抽取，但仍遵守每日总量和新卡上限。
- **单卡训练：** 从知识卡库指定一张卡进入训练，仍记录评分，但不绕过每日额度策略，是否允许额度外单卡训练需在产品验收时确认。

每日额度必须在数据库事务内计算并防止重复 session 绕过。每日训练统计以真实提交评分的 reviewed_at 为准，而不是训练页面打开次数。

## 7.6 评分事务

评分操作必须在一个数据库事务中完成，并统一锁顺序，避免两个不同操作以相反顺序锁定同一批行：

**固定锁顺序：** 用户设置/每日额度 → training_session / training_item → knowledge_card → card_schedule。归档、重置排期、评分和结束训练必须遵守相同顺序。

1. 校验登录、数据归属和请求格式，按固定顺序加锁。
2. 先查 Idempotency-Key 是否已有成功结果。相同目标和请求内容返回原结果，即使该题已评分、会话已结束或版本已变化；同键不同目标或内容返回 409。
3. 对首次提交校验会话、题目、知识卡和排期版本，并检查题目已揭晓且未评分。
4. 读取服务端 Clock，以同一次取时作为评分时间。
5. 调用 FSRS 适配器计算新状态。
6. 写入 review_log。
7. 更新 card_schedule。
8. 更新 training_item 为 GRADED。
9. 更新 training_session 进度。
10. 全部成功后提交；任意步骤失败则整体回滚。

同一个 item 重复提交同一幂等请求返回原结果；同一个 item 用不同评分再次提交返回 409，不允许重复排期。

## 7.7 统计口径

| 指标 | 计算口径 |
|---|---|
| 活动知识卡数 | 未归档知识卡数量 |
| 今日待复习 | active 且 due_at <= 当前时间的卡片数 |
| 今日训练数 | 用户本地当日实际提交的评分数量 |
| 累计复习数 | 全部 review_log 记录数，包括已归档卡历史 |
| 七日趋势 | 按 reviewed_at 转换为用户时区后分组，空日期补 0 |
| 独立回忆准确率 | 未使用提示且评分为 GOOD/EASY 的记录数 / 有效评分总数；无记录时为 null |
| 应用练习数 | 已保存的非空 practice_log 数量；修改同一条不重复计数 |
| 未来到期预测 | 根据当前保存的 due_at 按用户时区分桶；不预测未来新增卡 |

R（Retrievability）是 FSRS 的估计可提取率，不是直接测量人的真实记忆能力。页面文案不能将模型估计值表述成医学或心理测量结果。

---

# 8. PostgreSQL 数据库设计

## 8.1 数据库设计原则

- 正式数据库使用 PostgreSQL；本地开发、Docker 和正式环境使用同一主数据库类型。
- UUID 作为主键；所有时间统一以 `timestamptz` 保存 UTC。
- 正文使用 `text`，字段长度由 Java Bean Validation 和业务校验统一约束。
- JSONB 只用于 FSRS 内部状态、任务快照、版本化导入结构等确实需要动态结构的字段，不把所有业务数据塞进 JSON。
- Flyway 管理结构迁移；已执行的迁移文件不修改，只能新增版本。
- 关键业务约束同时由 Service 和数据库约束保证。
- 统计查询必须有明确 SQL 和口径，不能把业务统计放到前端临时拼凑。
- 数据库表名和字段名使用 snake_case；Java 属性使用 camelCase。

## 8.2 数据库 ER 关系图

```mermaid
erDiagram
    APP_USER ||--|| USER_SETTINGS : has
    APP_USER ||--o{ NOTE : creates
    NOTE ||--o| NOTE_DRAFT : has
    NOTE ||--o| KNOWLEDGE_CARD : converts_to
    APP_USER ||--o{ KNOWLEDGE_CARD : owns
    KNOWLEDGE_CARD ||--|| CARD_SCHEDULE : scheduled_by
    KNOWLEDGE_CARD ||--o{ TRAINING_ITEM : appears_in
    TRAINING_SESSION ||--|{ TRAINING_ITEM : contains
    TRAINING_ITEM ||--o| REVIEW_LOG : graded_as
    KNOWLEDGE_CARD ||--o{ REVIEW_LOG : history
    TRAINING_ITEM ||--o| PRACTICE_LOG : practice
    APP_USER ||--o{ AI_JOB : starts
    NOTE ||--o{ AI_JOB : source
    NOTE_DRAFT ||--o{ AI_JOB : target
    KNOWLEDGE_CARD ||--o{ AI_JOB : target
    ASSET ||--o{ NOTE_DRAFT : visual
    ASSET ||--o{ KNOWLEDGE_CARD : visual
    APP_USER ||--o| PALACE_SCENE : owns
    PALACE_SCENE ||--o{ PALACE_OBJECT : contains
    ASSET ||--o{ PALACE_OBJECT : media
    KNOWLEDGE_CARD ||--o{ PALACE_OBJECT : optional_link
    APP_USER ||--o{ IMPORT_JOB : imports
```

## 8.3 表职责总览

| 表 | 主要职责 | 核心关系 |
|---|---|---|
| `app_user` | 单用户账号和密码哈希 | 其他业务表的归属 |
| `user_settings` | 每日训练额度、目标保持率、时区 | 一对一用户设置 |
| `note` | 用户输入的原始知识 | 可生成草稿和知识卡 |
| `note_draft` | AI 或人工加工草稿 | 对应一条 note |
| `knowledge_card` | 正式知识卡 | 可有复习排期和图像 |
| `card_schedule` | 当前 FSRS 状态 | 每张卡一条当前排期 |
| `training_session` | 一次训练会话 | 包含多个训练题目 |
| `training_item` | 会话中的单张训练卡状态 | 关联知识卡和评分 |
| `review_log` | 每一次真实评分的历史快照 | 不可覆盖历史 |
| `practice_log` | 实际应用/迁移练习记录 | 一题一条，可编辑 |
| `ai_job` | AI 异步任务及重试状态 | 关联 note/draft/card |
| `asset` | SVG、图片、GLB 文件元数据 | 文件本体在文件卷 |
| `palace_scene` | 独立 3D 场景 | 单用户首版一个主场景 |
| `palace_object` | 场景内的物件和变换参数 | 可选关联资产和知识卡 |
| `import_job` | 完整备份或场景导入校验任务 | 记录校验和恢复状态 |

## 8.4 初始 DDL

以下 DDL 是数据库设计基线，必须在 S0/S1 用真实 PostgreSQL 执行并修正。不能只做语法阅读就声称已经验证。

```sql
CREATE TABLE app_user (
  id uuid PRIMARY KEY, username varchar(64) NOT NULL UNIQUE,
  password_hash text NOT NULL, auth_version integer NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE user_settings (
  owner_id uuid PRIMARY KEY REFERENCES app_user(id),
  daily_limit int NOT NULL DEFAULT 8 CHECK(daily_limit BETWEEN 1 AND 100),
  new_limit int NOT NULL DEFAULT 3 CHECK(new_limit BETWEEN 0 AND 30 AND new_limit<=daily_limit),
  desired_retention numeric(3,2) NOT NULL DEFAULT .90 CHECK(desired_retention IN (.85,.90,.95)),
  zone_id varchar(80) NOT NULL DEFAULT 'Asia/Shanghai',
  ai_enabled boolean NOT NULL DEFAULT true,
  version bigint NOT NULL DEFAULT 1, updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE asset (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  kind varchar(24) NOT NULL CHECK(kind IN ('IMAGE','SVG','GLB','PREVIEW')),
  mime varchar(100) NOT NULL, original_name varchar(255) NOT NULL,
  storage_key varchar(255) NOT NULL UNIQUE, sha256 char(64) NOT NULL,
  byte_size bigint NOT NULL CHECK(byte_size>0),
  width int, height int, preview_asset_id uuid,
  status varchar(16) NOT NULL CHECK(status IN ('STAGING','READY','DELETING')),
  created_at timestamptz NOT NULL DEFAULT now(), UNIQUE(owner_id,id),
  FOREIGN KEY(owner_id,preview_asset_id) REFERENCES asset(owner_id,id)
);
CREATE INDEX ix_asset_hash ON asset(owner_id,sha256,kind);
CREATE TABLE note (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  title varchar(200) NOT NULL CHECK(length(trim(title))>0),
  original text NOT NULL CHECK(length(trim(original))>0), category varchar(200) NOT NULL DEFAULT '',
  requested_type varchar(16) NOT NULL CHECK(requested_type IN ('AUTO','CONCEPT','SEQUENCE','SCENARIO','HABIT','PRINCIPLE')),
  allow_ai boolean NOT NULL DEFAULT true,
  status varchar(16) NOT NULL CHECK(status IN ('INBOX','PROCESSING','REVIEW_READY','CONVERTED','DELETED')),
  create_key uuid NOT NULL, create_hash char(64) NOT NULL, version bigint NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(owner_id,id), UNIQUE(owner_id,create_key)
);
CREATE INDEX ix_note_list ON note(owner_id,status,updated_at DESC);
CREATE TABLE note_draft (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, note_id uuid NOT NULL UNIQUE,
  source_note_version bigint NOT NULL, title varchar(200) NOT NULL,
  category varchar(200) NOT NULL DEFAULT '',
  memory_type varchar(16) NOT NULL CHECK(memory_type IN ('CONCEPT','SEQUENCE','SCENARIO','HABIT','PRINCIPLE')),
  question text NOT NULL DEFAULT '', answer text NOT NULL DEFAULT '',
  mnemonic text NOT NULL DEFAULT '', practice_scene text NOT NULL DEFAULT '',
  visual_scene text NOT NULL DEFAULT '', visual_prompt text NOT NULL DEFAULT '',
  visual_asset_id uuid, visual_source varchar(16) NOT NULL DEFAULT 'NONE' CHECK(visual_source IN ('NONE','DEEPSEEK_SVG','UPLOAD','LEGACY_SVG')),
  warnings jsonb NOT NULL DEFAULT '[]', origin varchar(16) NOT NULL CHECK(origin IN ('MANUAL','AI')),
  version bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(), UNIQUE(owner_id,id),
  FOREIGN KEY(owner_id,note_id) REFERENCES note(owner_id,id),
  FOREIGN KEY(owner_id,visual_asset_id) REFERENCES asset(owner_id,id),
  CHECK((visual_source='NONE')=(visual_asset_id IS NULL))
);
CREATE TABLE knowledge_card (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  source_note_id uuid UNIQUE, title varchar(200) NOT NULL CHECK(length(trim(title))>0),
  original text NOT NULL CHECK(length(trim(original))>0), category varchar(200) NOT NULL DEFAULT '',
  memory_type varchar(16) NOT NULL CHECK(memory_type IN ('CONCEPT','SEQUENCE','SCENARIO','HABIT','PRINCIPLE')),
  question text NOT NULL CHECK(length(trim(question))>0), answer text NOT NULL CHECK(length(trim(answer))>0),
  mnemonic text NOT NULL DEFAULT '', practice_scene text NOT NULL DEFAULT '',
  visual_scene text NOT NULL DEFAULT '', visual_prompt text NOT NULL DEFAULT '',
  visual_asset_id uuid, visual_source varchar(16) NOT NULL DEFAULT 'NONE' CHECK(visual_source IN ('NONE','DEEPSEEK_SVG','UPLOAD','LEGACY_SVG')),
  allow_ai boolean NOT NULL DEFAULT true, archived boolean NOT NULL DEFAULT false,
  version bigint NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(owner_id,id), FOREIGN KEY(owner_id,source_note_id) REFERENCES note(owner_id,id),
  FOREIGN KEY(owner_id,visual_asset_id) REFERENCES asset(owner_id,id),
  CHECK((visual_source='NONE')=(visual_asset_id IS NULL))
);
CREATE INDEX ix_card_list ON knowledge_card(owner_id,archived,memory_type,updated_at DESC);
CREATE TABLE card_schedule (
  card_id uuid PRIMARY KEY, owner_id uuid NOT NULL, generation int NOT NULL DEFAULT 1 CHECK(generation>0),
  algorithm varchar(32) NOT NULL, library_version varchar(40) NOT NULL,
  policy_version varchar(80) NOT NULL, scheduler_state jsonb NOT NULL,
  state varchar(16) NOT NULL CHECK(state IN ('NEW','LEARNING','REVIEW','RELEARNING')),
  due_at timestamptz NOT NULL, last_review_at timestamptz,
  stability double precision, difficulty double precision, step int,
  review_count int NOT NULL DEFAULT 0 CHECK(review_count>=0),
  lapse_count int NOT NULL DEFAULT 0 CHECK(lapse_count>=0),
  version bigint NOT NULL DEFAULT 1, updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id)
);
CREATE INDEX ix_schedule_due ON card_schedule(owner_id,due_at,card_id);
CREATE TABLE training_session (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  create_key uuid NOT NULL, create_hash char(64) NOT NULL, mode varchar(16) NOT NULL CHECK(mode IN ('SMART','DUE','MIX','SINGLE')),
  requested_limit int NOT NULL CHECK(requested_limit BETWEEN 1 AND 100),
  status varchar(16) NOT NULL CHECK(status IN ('ACTIVE','COMPLETED','ENDED','EXPIRED')),
  version bigint NOT NULL DEFAULT 1, started_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(), ended_at timestamptz,
  UNIQUE(owner_id,id), UNIQUE(owner_id,create_key)
);
CREATE UNIQUE INDEX ux_session_active ON training_session(owner_id) WHERE status='ACTIVE';
CREATE TABLE training_item (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, session_id uuid NOT NULL, card_id uuid NOT NULL,
  ordinal int NOT NULL CHECK(ordinal>=0),
  state varchar(16) NOT NULL CHECK(state IN ('RECALL','REVEALED','DEFERRED','GRADED','SKIPPED')),
  card_version bigint NOT NULL, schedule_version bigint NOT NULL, generation int NOT NULL,
  hint_used boolean NOT NULL DEFAULT false, revealed_at timestamptz,
  recall_text text NOT NULL DEFAULT '', skip_count int NOT NULL DEFAULT 0 CHECK(skip_count BETWEEN 0 AND 2),
  version bigint NOT NULL DEFAULT 1, created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(owner_id,id), UNIQUE(session_id,card_id), UNIQUE(session_id,ordinal),
  FOREIGN KEY(owner_id,session_id) REFERENCES training_session(owner_id,id),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id)
);
CREATE INDEX ix_item_queue ON training_item(session_id,ordinal);
CREATE TABLE review_log (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, item_id uuid UNIQUE,
  card_id uuid NOT NULL, generation int NOT NULL, rating smallint NOT NULL CHECK(rating BETWEEN 1 AND 4),
  request_key uuid NOT NULL, request_hash char(64) NOT NULL, reviewed_at timestamptz NOT NULL,
  first_review boolean NOT NULL DEFAULT false, hint_used boolean NOT NULL,
  recall_text text NOT NULL DEFAULT '', question_snapshot text NOT NULL, answer_snapshot text NOT NULL,
  prior_retrievability double precision CHECK(prior_retrievability BETWEEN 0 AND 1),
  algorithm varchar(32) NOT NULL, library_version varchar(40) NOT NULL,
  policy_snapshot jsonb NOT NULL, state_before jsonb NOT NULL, state_after jsonb NOT NULL,
  library_review_log jsonb NOT NULL, next_due_at timestamptz NOT NULL,
  source varchar(16) NOT NULL DEFAULT 'NATIVE' CHECK(source IN ('NATIVE','LEGACY')),
  UNIQUE(owner_id,id), UNIQUE(owner_id,request_key),
  FOREIGN KEY(owner_id,item_id) REFERENCES training_item(owner_id,id),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id),
  CHECK((source='NATIVE' AND item_id IS NOT NULL) OR (source='LEGACY' AND item_id IS NULL))
);
CREATE INDEX ix_review_time ON review_log(owner_id,reviewed_at);
CREATE INDEX ix_review_card ON review_log(card_id,generation,reviewed_at);
CREATE UNIQUE INDEX ux_first_review ON review_log(card_id,generation) WHERE first_review;
CREATE TABLE practice_log (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, item_id uuid UNIQUE, card_id uuid NOT NULL,
  kind varchar(16) NOT NULL CHECK(kind IN ('ACTION','SCENARIO','TRANSFER')),
  content text NOT NULL CHECK(length(trim(content))>0),
  version bigint NOT NULL DEFAULT 1,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY(owner_id,item_id) REFERENCES training_item(owner_id,id),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id)
);
CREATE TABLE ai_job (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  note_id uuid, draft_id uuid, card_id uuid, parent_job_id uuid,
  kind varchar(12) NOT NULL CHECK(kind IN ('ANALYZE','SVG')),
  status varchar(16) NOT NULL CHECK(status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED','CANCELLED')),
  phase varchar(32) NOT NULL, request_key uuid NOT NULL, target_version bigint NOT NULL,
  input_snapshot jsonb NOT NULL, input_hash char(64) NOT NULL,
  prompt_version varchar(40) NOT NULL, requested_model varchar(100) NOT NULL, actual_model varchar(100),
  attempt int NOT NULL DEFAULT 0, next_attempt_at timestamptz NOT NULL DEFAULT now(),
  lease_token uuid, lease_until timestamptz, result_asset_id uuid,
  error_code varchar(60), safe_error varchar(400), input_tokens bigint, output_tokens bigint,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(), finished_at timestamptz,
  UNIQUE(owner_id,id), UNIQUE(owner_id,request_key), UNIQUE(parent_job_id,kind),
  FOREIGN KEY(owner_id,note_id) REFERENCES note(owner_id,id),
  FOREIGN KEY(owner_id,draft_id) REFERENCES note_draft(owner_id,id),
  FOREIGN KEY(owner_id,card_id) REFERENCES knowledge_card(owner_id,id),
  FOREIGN KEY(owner_id,parent_job_id) REFERENCES ai_job(owner_id,id),
  FOREIGN KEY(owner_id,result_asset_id) REFERENCES asset(owner_id,id),
  CHECK((kind='ANALYZE' AND note_id IS NOT NULL AND card_id IS NULL)
     OR (kind='SVG' AND ((draft_id IS NOT NULL AND card_id IS NULL) OR (card_id IS NOT NULL AND draft_id IS NULL))))
);
CREATE INDEX ix_job_claim ON ai_job(status,next_attempt_at,created_at);
CREATE INDEX ix_job_note ON ai_job(owner_id,note_id,created_at DESC);
CREATE INDEX ix_job_card ON ai_job(owner_id,card_id,created_at DESC);
CREATE TABLE palace_scene (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL UNIQUE REFERENCES app_user(id),
  title varchar(150) NOT NULL, base_layout_version varchar(40) NOT NULL,
  revision bigint NOT NULL DEFAULT 1, grid_snap boolean NOT NULL DEFAULT true,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  UNIQUE(owner_id,id)
);
CREATE TABLE palace_object (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL, scene_id uuid NOT NULL,
  kind varchar(24) NOT NULL, name varchar(150) NOT NULL, text_content text NOT NULL DEFAULT '',
  x double precision NOT NULL, y double precision NOT NULL, z double precision NOT NULL,
  rotation_y_degrees double precision NOT NULL, scale double precision NOT NULL CHECK(scale BETWEEN .05 AND 10),
  width double precision CHECK(width BETWEEN .1 AND 5), height double precision CHECK(height BETWEEN .1 AND 5),
  color char(7), anchor varchar(12) NOT NULL CHECK(anchor IN ('FLOOR','CENTER')),
  hidden boolean NOT NULL DEFAULT false, locked boolean NOT NULL DEFAULT false,
  asset_id uuid, knowledge_card_id uuid,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now(),
  FOREIGN KEY(owner_id,scene_id) REFERENCES palace_scene(owner_id,id),
  FOREIGN KEY(owner_id,asset_id) REFERENCES asset(owner_id,id),
  FOREIGN KEY(owner_id,knowledge_card_id) REFERENCES knowledge_card(owner_id,id),
  CHECK(x BETWEEN -1000 AND 1000 AND y BETWEEN -1000 AND 1000 AND z BETWEEN -1000 AND 1000),
  CHECK(rotation_y_degrees BETWEEN -360 AND 360)
);
CREATE INDEX ix_palace_objects ON palace_object(scene_id);
CREATE TABLE import_job (
  id uuid PRIMARY KEY, owner_id uuid NOT NULL REFERENCES app_user(id),
  kind varchar(20) NOT NULL CHECK(kind IN ('FULL_BACKUP','PALACE_LAYOUT')),
  status varchar(16) NOT NULL CHECK(status IN ('VALIDATED','APPLYING','SUCCEEDED','FAILED','EXPIRED')),
  content_hash char(64) NOT NULL, staging_key varchar(255) NOT NULL,
  report jsonb NOT NULL, target_revision bigint, expires_at timestamptz NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now(), updated_at timestamptz NOT NULL DEFAULT now()
);
```

## 8.5 字段长度与类型约定

| 字段 | 建议约束 |
|---|---:|
| 标题 | 200 字符 |
| 原始知识 | 20,000 字符 |
| 分类 | 200 字符 |
| 训练问题 | 2,000 字符 |
| 参考答案 | 10,000 字符 |
| 联想 / 应用情景 | 各 4,000 字符 |
| 视觉场景 | 4,000 字符 |
| SVG Prompt | 6,000 字符 |
| 回忆 / 实践内容 | 8,000 字符 |
| 物件名称 | 150 字符 |
| 物件文字 | 2,000 字符 |
| 搜索关键字 | 200 字符 |

ID 使用 UUID 字符串。数据库 bigint 版本号在 JSON 中返回十进制字符串，避免 JavaScript Number 精度丢失；Java 内部使用 Long。所有坐标、尺寸和缩放值拒绝 NaN / Infinity。

---

# 9. REST API 设计

## 9.1 API 统一约定

- Controller 业务映射前缀为 `/api/v1`，下表列出其后的资源路径。浏览器访问使用 `{应用前缀}/api/v1`，默认例如 `/yitu/api/v1/auth/me`。API 认证失败返回 JSON 401，前端负责带前缀的登录跳转。
- 使用 REST JSON；文件上传使用 multipart/form-data；图片和 GLB 以二进制响应。
- 成功响应统一为 `{ "data": ..., "requestId": "..." }`；文件下载和 204 无 body 接口除外。
- 错误响应统一为 `{ "code": "...", "message": "...", "requestId": "...", "fieldErrors": [] }`。
- 分页参数：`page` 从 1 开始，`size` 默认 20，最大 100；排序字段由后端白名单决定。
- 重要写操作使用 `Idempotency-Key`；更新操作使用 `version` 或 `expectedRevision`。
- 版本冲突返回 409，前端提示刷新或重新载入，不能静默 last-write-wins。
- 所有业务接口从服务端登录上下文获取用户归属，不信任前端传入的 ownerId。

通用成功响应示例：

```json
{
  "data": { "id": "<uuid>", "status": "INBOX", "version": "1" },
  "requestId": "<request-id>"
}
```

新增笔记请求示例：

```json
{
  "title": "开门不进",
  "original": "摸到门把手时检查随身物品和待办",
  "category": "生活",
  "requestedType": "AUTO",
  "allowAi": true
}
```

AI 任务查询 DTO 至少包含：`id`、`kind`、`status`、`phase`、`attempt`、`createdAt`、`updatedAt`、`resultDraftId`、`resultAssetId`、`errorCode` 和面向用户的 `message`。不向前端返回 API Key、完整内部 Prompt 快照或第三方原始响应。

评分请求示例：

```json
{ "rating": "GOOD", "version": "5" }
```

评分接口从服务端读取当前 card_schedule 并计算新 dueAt；客户端不能传入 stability、difficulty、retrievability 或 nextDueAt。评分响应至少包含 reviewId、rating、reviewedAt、nextDueAt、scheduleVersion 和更新后的 session 进度。

3D 场景保存请求至少包含 `expectedRevision`、`gridSnap` 和 `objects[]`。每个 object 包含 id、kind、name、text、position(x/y/z)、rotationYDegrees、scale、width、height、color、anchor、hidden、locked、assetId 和可选 knowledgeCardId。

## 9.2 认证与设置

| 方法 | 路径 | 用途 |
|---|---|---|
| GET | `/auth/csrf` | 获取 CSRF Token |
| POST | `/auth/login` | 用户登录 |
| GET | `/auth/me` | 当前用户信息 |
| POST | `/auth/logout` | 退出登录 |
| PUT | `/auth/password` | 修改密码 |
| GET | `/settings` | 查询训练设置 |
| PUT | `/settings` | 保存每日上限、目标保持率、时区 |

## 9.3 收集箱与 AI

| 方法 | 路径 | 用途 |
|---|---|---|
| GET | `/notes` | 收集箱列表、状态筛选和搜索 |
| POST | `/notes` | 新增原始知识，先持久化 |
| GET | `/notes/{id}` | 查询笔记、草稿和最近任务 |
| PUT | `/notes/{id}` | 修改原文和元数据，使用版本号 |
| DELETE | `/notes/{id}` | 软删除未入库笔记 |
| POST | `/notes/{id}/manual-draft` | 创建或恢复人工加工草稿 |
| POST | `/notes/{id}/analysis-jobs` | 创建知识分析任务，返回 202 |
| GET | `/ai-jobs/{id}` | 查询 AI 任务状态 |
| POST | `/ai-jobs/{id}/cancel` | 取消任务 |
| POST | `/ai-jobs/{id}/retry` | 失败任务重新执行 |
| GET | `/drafts/{id}` | 获取草稿 |
| PUT | `/drafts/{id}` | 保存人工编辑内容 |
| POST | `/drafts/{id}/svg-jobs` | 单独生成或重新生成 SVG |
| POST | `/drafts/{id}/confirm` | 确认入库并初始化 FSRS |

## 9.4 知识卡和图像

| 方法 | 路径 | 用途 |
|---|---|---|
| GET | `/cards` | 卡片列表、搜索、类型和归档筛选 |
| GET | `/cards/{id}` | 卡片详情和排期 |
| PUT | `/cards/{id}` | 编辑知识卡，支持版本校验 |
| PUT | `/cards/{id}/archive` | 归档或取消归档 |
| GET | `/cards/{id}/reviews` | 查看历史评分 |
| GET | `/cards/{id}/practices` | 查看实践记录 |
| POST | `/cards/{id}/svg-jobs` | 重新生成 SVG |
| GET | `/images` | 图像库列表 |
| POST | `/assets` | 上传 PNG/JPG/WebP/GLB |
| GET | `/assets/{id}` | 查询资源元数据 |
| GET | `/assets/{id}/content` | 获取文件内容 |
| GET | `/assets/{id}/download` | 下载文件 |

## 9.5 训练和分析

| 方法 | 路径 | 用途 |
|---|---|---|
| GET | `/training/plan` | 预览今日可训练卡片和额度 |
| POST | `/training/sessions` | 创建训练会话 |
| GET | `/training/sessions/active` | 获取当前活动会话 |
| GET | `/training/sessions/{id}` | 恢复会话和当前题 |
| PUT | `/training/sessions/{sid}/items/{iid}/recall` | 保存独立回忆内容 |
| POST | `/training/sessions/{sid}/items/{iid}/hint` | 显示提示 |
| POST | `/training/sessions/{sid}/items/{iid}/reveal` | 揭晓答案 |
| PUT | `/training/sessions/{sid}/items/{iid}/practice` | 保存实践记录 |
| POST | `/training/sessions/{sid}/items/{iid}/skip` | 跳过当前卡 |
| POST | `/training/sessions/{sid}/items/{iid}/grade` | 提交评分和排期 |
| POST | `/training/sessions/{id}/end` | 结束会话 |
| GET | `/dashboard` | 工作台数据 |
| GET | `/insights/summary` | 效果分析摘要 |
| GET | `/insights/review-trend` | 最近 7 日复习趋势 |
| GET | `/insights/due-forecast` | 未来 7 日到期预测 |
| GET | `/insights/weak-cards` | 薄弱知识卡 |

## 9.6 3D 宫殿和备份

| 方法 | 路径 | 用途 |
|---|---|---|
| GET | `/palace/scene` | 获取场景和全部物件 |
| PUT | `/palace/scene` | 保存场景完整快照，带 expectedRevision |
| PUT | `/palace/objects/{id}/lock` | 锁定或解锁物件 |
| GET | `/palace/layout/export` | 导出场景和关联资产 |
| POST | `/palace/layout/import/validate` | 校验待导入布局 |
| POST | `/palace/layout/import/{id}/apply` | 确认导入布局 |
| GET | `/backup/export` | 导出完整数据包 |
| POST | `/backup/import/validate` | 上传并校验备份 |
| POST | `/backup/import/{id}/apply` | 确认整体恢复 |

## 9.7 常见错误码

| HTTP | 错误码 | 场景 |
|---:|---|---|
| 400 | `INVALID_ARGUMENT` | 参数错误 |
| 400 | `INVALID_FILE` | 文件格式或内容不正确 |
| 400 | `INVALID_SVG` | SVG 无法解析或包含不支持的主动内容 |
| 401 | `AUTH_REQUIRED` | 未登录 |
| 401 | `INVALID_CREDENTIALS` | 用户名或密码错误 |
| 403 | `CSRF_INVALID` | CSRF 校验失败 |
| 404 | `NOT_FOUND` | 资源不存在 |
| 409 | `VERSION_CONFLICT` | 数据版本冲突 |
| 409 | `ACTIVE_SESSION_EXISTS` | 已有活动训练 |
| 409 | `DAILY_LIMIT_REACHED` | 达到每日训练上限 |
| 409 | `INVALID_STATE` | 当前状态不允许该操作 |
| 409 | `IDEMPOTENCY_CONFLICT` | 同幂等键但请求内容不同 |
| 413 | `FILE_TOO_LARGE` | 文件超过限制 |
| 429 | `AI_QUEUE_FULL` | AI 队列已满 |
| 502 | `AI_UPSTREAM_FAILED` | DeepSeek 调用失败 |
| 503 | `AI_NOT_CONFIGURED` | 未配置模型或 API Key |
| 500 | `INTERNAL_ERROR` | 未预期服务端错误，只显示 requestId |

---

# 10. 文件、图片与 3D 资产设计

## 10.1 文件存储目录

```text
/data/yitu/
├── assets/
│   └── {asset-uuid}.{ext}
├── staging/
├── backups/
└── logs/
```

数据库 `asset` 只保存资源 ID、类型、MIME、原始文件名、storage_key、SHA-256、大小、宽高、状态和创建时间。文件名由后端生成，不直接使用用户原始文件名作为磁盘路径。

上传流程：

1. 接收文件到 staging。
2. 检查文件大小、扩展名、MIME 和文件头。
3. 图片实际解码，读取宽高；GLB 解析基础结构。
4. 计算 SHA-256。
5. 原子移动到 assets 目录。
6. 更新 asset 状态为 READY。
7. 业务对象只引用 READY 资源。

文件解绑不立即删除物理文件，因为资源可能仍被知识卡、宫殿、备份或撤销操作引用。首版允许保留未引用资源，由用户在设置中执行明确的清理操作；不做激进自动 GC。

## 10.2 文件类型与初始限制

| 类型 | 格式 | 初始限制 | 用途 |
|---|---|---:|---|
| 普通图片 | PNG/JPG/WebP | 8 MiB | 知识卡、图像库、3D 画框 |
| SVG | 模型生成或用户编辑的 SVG | 1 MiB | 矢量记忆图 |
| GLB | glTF 2.0 binary | 30 MiB | 3D 自定义模型 |
| 备份 ZIP | 忆途备份格式 | 按磁盘空间配置 | 全量迁移和恢复 |

限制属于首版默认值，S0/S4 用实际设备和模型资产验证后可调整。不能因为文件大小限制而无提示地丢弃文件。

## 10.3 3D 场景引擎结构

```mermaid
flowchart TB
    PAGE[PalaceView]
    PAGE --> STORE[palaceStore：场景 DTO / revision / dirty]
    PAGE --> ENGINE[PalaceEngine]
    ENGINE --> SCENE[Scene / Camera / Renderer / Lights]
    ENGINE --> CAMERA[CameraController]
    ENGINE --> SELECT[SelectionController / Raycaster]
    ENGINE --> TRANSFORM[TransformControls]
    ENGINE --> FACTORY[ObjectFactory]
    ENGINE --> LOADER[GLTFLoader / TextureLoader]
    ENGINE --> HISTORY[CommandHistory / Undo]
    STORE --> API[Palace API]
    API --> DB[(PostgreSQL 场景表)]
    API --> FILE[(资产文件卷)]
```

## 10.4 3D 核心类职责

| 类 | 职责 |
|---|---|
| `PalaceEngine` | Renderer、Scene、Camera、灯光、ResizeObserver、渲染循环和资源释放 |
| `CameraController` | 鸟瞰、漫游、顶视和移动端触控 |
| `SelectionController` | Raycaster 选择、取消选择、选中状态 |
| `TransformController` | X/Y/Z 移动、旋转、缩放，拖动时与 OrbitControls 协调 |
| `ObjectFactory` | 按业务 DTO 创建文字、图片、符号、家具、基础几何和 GLB |
| `AssetLoader` | 通过同源 API 加载图片和 GLB |
| `CommandHistory` | create/update/delete/duplicate/import 操作撤销 |
| `SceneSerializer` | Three.js 对象转为可保存的业务 DTO |

## 10.5 坐标和对象数据

- X/Z 为水平平面，Y 为高度方向，单位为米。
- 旋转在数据库中存 degrees，渲染时转换 radians。
- 物件包含 position、rotation、scale、width、height、color、anchor、hidden、locked、assetId 和可选 knowledgeCardId。
- 家具类 anchor 默认 FLOOR；墙面标签、画框等 anchor 默认 CENTER。
- 属性面板支持直接输入 X/Y/Z 精确值；网格吸附只是可选辅助，不强制覆盖精确输入。
- 移动、旋转和缩放必须支持鼠标和触控；移动端可通过属性面板完成精确编辑。

## 10.6 首版住宅场景

原型中展示的住宅区域包括：玄关/过道、客厅兼办公区、卧室、厨房、卫生间和生活阳台。保留浅木色地面、黑框门等视觉特征。原型文字说明了住宅草模来自照片，但当前实施输入中没有完整的 18 张原始照片和精确户型尺寸，因此首版只实现可校正的空间草模，不得声称等比例复刻。

初始物件包含沙发、桌台、床、冰箱、柜子、门口检查牌和厨房顺序牌等示例。初始场景只在空库首次初始化；用户删除后不能每次刷新又自动补回。

## 10.7 3D 保存与性能

- Three.js 对象只在内存中，数据库只存 Scene DTO。
- 编辑时先在本地更新；拖动结束或属性确认后进入撤销栈。
- 自动保存采用约 800ms 防抖，并保留工具栏显式保存。
- 场景保存带 expectedRevision；版本冲突时提示用户重新加载或导出本地草稿，不自动覆盖。
- 撤销栈首版最多 50 条，按业务命令保存，不按每一帧保存。
- GLB 使用官方 GLTFLoader；首版支持常见静态 Mesh、PBR 材质和贴图。
- Three.js 仅在进入宫殿页面时动态加载，避免影响首页首屏。
- 桌面设备像素比上限约 1.5–2；手机约 1–1.5；按实际设备调整。
- 共享 Geometry/Material/Texture，离开页面或删除对象时释放资源，避免 WebGL 内存泄漏。
- 手机面板切换不能销毁 Scene；Canvas 隐藏后重新显示时要重新计算尺寸。
- WebGL 不可用时展示明确提示和场景列表/属性入口，不用静态图片冒充真实 3D。

---

# 11. 代码质量、注释和健壮性要求

## 11.1 代码结构原则

1. Controller → Service → Mapper/XML 的调用链必须清晰。
2. 稳定 Request、Response、Service 契约使用明确 DTO/Record，不用 Map 或 Object 承载已知结构。
3. MyBatis XML 使用 `#{}` 参数绑定；动态排序使用白名单枚举，不拼接用户输入 SQL。
4. 不为单一实现机械创建大量 Interface/Impl/Factory；只有 FSRS、模型、文件存储等确实需要隔离的边界使用接口。
5. 不把整个业务塞进一个巨型 Service；按实际职责拆分，但避免过度碎片化。
6. 不用 BeanUtils 或多层 Map 转换替代清楚的字段映射。
7. 时间由注入的 Clock 统一获取，方便测试和时区处理。
8. 金额/比例/统计等数值定义明确精度和口径；所有 double 坐标拒绝 NaN/Infinity。
9. 外部模型调用、文件 IO 和数据库事务边界清晰，避免长事务。
10. 修改字段、状态、接口或权限时，必须检查数据库、DTO、Mapper、API、页面、导入导出和测试。

## 11.2 中文注释比例：不低于 40%

这是本项目明确提出的代码交付要求。需要说明：**40% 不是所有软件项目通用的行业标准，而是本项目为了方便长期阅读、学习和后续 AI 接手而设定的项目标准。**

统计口径：

```text
注释比例 = 有效中文注释行数 / 第一方非空业务源码行数 × 100%
```

覆盖范围：

- Java 第一方业务代码：Controller、Service、Mapper 接口、DTO、DO、配置类、Worker、FSRS 适配器。
- TypeScript 第一方业务代码：页面状态、API 调用、训练逻辑、Pinia Store、Three.js 场景编辑器。
- 不计入第三方依赖、自动生成代码、lockfile、JSON、纯 CSS、构建产物和第三方框架源码。
- 项目整体注释比例必须 >= 40%；AI、FSRS、事务、训练状态机、文件处理和 Three.js 等核心模块也必须达到 >= 40%。
- 每个文件不强求机械达到相同比例，但不能通过把代码拆成大量无意义短文件来规避统计。

**有效注释应解释：**

- 这个类/方法负责什么，输入和输出是什么。
- 为什么采用当前业务规则，而不是其他做法。
- 事务边界、锁顺序、幂等、版本冲突和并发风险。
- AI Prompt、DTO 字段含义、模型输出校验和错误恢复。
- FSRS 状态、评分映射、时间计算和历史兼容。
- 前端状态由谁持有、谁触发请求、何时刷新、何时取消。
- Three.js 坐标、资源生命周期、撤销操作和移动端交互。

不允许用“定义变量”“调用函数”“这里判断是否为空”这类重复代码本身含义的注释凑比例。每个阶段交付时提供注释比例统计结果和统计脚本/命令。

## 11.3 健壮性和异常处理

| 领域 | 必须具备的措施 |
|---|---|
| 参数 | Bean Validation + Service 业务校验；前端校验只用于体验，不能替代后端 |
| 数据库 | 主键、唯一约束、外键、Check、索引、事务和版本控制 |
| 写入 | 检查影响行数；更新 0 行不能假装成功 |
| 幂等 | 评分、创建任务、创建训练会话和关键写操作支持 Idempotency-Key |
| 并发 | 关键数据使用乐观锁或明确行锁；不允许静默覆盖 |
| AI | 超时、重试分类、任务租约、失败恢复、输出校验和用户手工兜底 |
| 文件 | 先写 staging，验证后原子移动；文件失败不能留下可用的悬空引用 |
| 前端 | 请求取消、重复点击防护、错误保留输入、刷新恢复任务 |
| 统计 | SQL 口径统一；空数据返回 0 或 null 的语义必须明确 |
| 日志 | 关键操作记录 requestId、jobId、sessionId；不记录 API Key 和整段私密原文 |
| 资源 | 有界线程池、文件大小上限、Three.js 资源释放和定时任务防重 |
| 升级 | Flyway 只追加；Docker 数据卷保留；升级前备份 |

## 11.4 日志规范

日志分级：

- INFO：登录、知识新增、入库、评分、备份、恢复和任务状态变化。
- WARN：模型重试、文件校验失败、版本冲突、任务租约过期和恢复失败。
- ERROR：数据库不可用、任务最终失败、数据一致性异常和无法处理的系统错误。
- DEBUG：开发阶段详细调用信息；生产默认关闭敏感内容输出。

日志中必须有 requestId；AI 任务增加 jobId；训练操作增加 sessionId/cardId。不要将完整原始知识、API Key、密码或会话 Cookie 写入日志。

---

# 12. 登录、配置、部署和运行

## 12.1 登录方案

保留 V6 的极简单用户登录：

- 首次部署初始化一个账号，不开放注册。
- 密码使用 Argon2id 哈希，不保存明文密码。
- 使用 Spring Security + HttpSession；登录、退出和修改密码走标准认证流程。
- Cookie 使用 HttpOnly、SameSite；HTTPS 部署时启用 Secure。
- 使用 CSRF Token 保护写操作。
- 不引入 RBAC、组织、OAuth、Keycloak 或复杂多租户机制。
- 用户登录状态由后端会话决定，前端不能自行伪造。

## 12.2 配置单一真源

人工维护的运行参数放在 `.env` 或 Docker Secret；application.yml 只引用环境变量。

```dotenv
TZ=Asia/Shanghai

# 统一门户接入
YITU_BASE_PATH=/yitu
YITU_WEB_BIND=127.0.0.1
YITU_WEB_PORT=8088

# PostgreSQL
YITU_DB_NAME=yitu
YITU_DB_USER=yitu
YITU_DB_PASSWORD=请替换为强密码

# 登录初始化：仅第一次初始化数据库时使用
YITU_INITIAL_USERNAME=admin
YITU_INITIAL_PASSWORD=请首次部署时设置

# DeepSeek
YITU_AI_ENABLED=true
DEEPSEEK_BASE_URL=https://api.deepseek.com
DEEPSEEK_MODEL=deepseek-flash
DEEPSEEK_API_KEY=请填写真实APIKey

# AI 任务参数
YITU_AI_WORKERS=2
YITU_AI_MAX_ACTIVE_JOBS=2
YITU_AI_QUEUE_LIMIT=20
YITU_AI_CONNECT_TIMEOUT_SECONDS=10
YITU_AI_REQUEST_TIMEOUT_SECONDS=120

# 文件
YITU_DATA_DIR=/data/yitu
YITU_MAX_IMAGE_MB=8
YITU_MAX_SVG_MB=1
YITU_MAX_GLB_MB=30
```

注意：`.env` 不提交 Git，不打进镜像，不写入备份包。API Key 未配置时，系统仍必须可以启动，手工知识加工、复习和 3D 宫殿仍可用；只有 AI 按钮显示未配置提示。

## 12.3 部署拓扑

```mermaid
flowchart TB
    USER[桌面 / 手机浏览器]
    USER -->|HTTPS 统一域名| PORTAL[统一门户 Nginx]
    PORTAL -->|保留 /yitu/ 前缀| WEB[忆途 Nginx / 上游端口 8088]
    WEB -->|/yitu/ 页面和静态资源| STATIC[Vue Dist]
    WEB -->|/yitu/api/v1/ 保留前缀| APP[Spring Boot 容器 :8080]
    APP --> DB[(PostgreSQL 容器 :5432)]
    APP --> VOL[(数据卷 /data/yitu)]
    APP -->|HTTPS API| DS[DeepSeek API]
    DB --- DBVOL[(PostgreSQL Volume)]
```

服务职责：

| 容器 | 作用 | 对外暴露 |
|---|---|---|
| web | Nginx + Vue 静态资源 + API 反向代理 | 仅发布到门户可达的地址和端口；同机宿主机门户默认绑定 loopback |
| app | Spring Boot API、Worker、Spring AI | 否，只允许 web/内部访问 |
| db | PostgreSQL | 否，只允许 app 访问 |

开发模式：PostgreSQL 使用 Docker，Java 和 Vue 可在 IDE/终端本地运行。正式模式使用 Docker Compose 统一启动。数据库卷、媒体卷和备份卷必须独立持久化。

## 12.4 运维要求

- `docker compose down` 不得附带 `-v` 作为日常操作。
- 禁止把 `docker system prune -a` 作为常规清理步骤。
- 数据库迁移失败时停止启动，不自动删除数据库或 repair 掩盖问题。
- 记录实际镜像版本和目标 CPU 架构；Mac ARM64 构建通过不代表 Linux x86_64 或 ARM64 目标主机已通过。
- 日志使用 Docker log rotation，避免无限增长。
- 首版不建设独立 ELK、Prometheus、Grafana 集群；Actuator 和基础日志足够。
- 重启 app 不应丢失 AI 任务、知识、训练历史和 3D 场景。
- 重启 Worker 后，过期租约任务可恢复；已完成任务不得重复写入结果。

## 12.5 统一门户路径转发

忆途对外使用 `https://portal.example.com/yitu/`。同一域名可以同时挂载其他应用，门户按完整路径段把 `/yitu/` 转到忆途 web 端口。首版交付忆途自己的接入配置与联调说明，统一门户框架的建设另行安排。

### 路径和代理契约

- `YITU_BASE_PATH` 是忆途部署前缀的唯一人工配置项。默认为 `/yitu`，采用一个小写 ASCII 路径段（`^/[a-z0-9][a-z0-9-]*$`），无末尾斜杠。空值、根路径、保留路由以及与门户其他应用重叠的分配应在部署校验中拒绝。
- 由部署配置生成忆途 Nginx 路由、Spring Boot servlet context path（`SERVER_SERVLET_CONTEXT_PATH`）、前端入口 base 和门户接入片段。门户片段由门户接入时纳入配置，改前缀时同步生成并重载。后端 Controller 无需感知部署前缀。运行环境变更时复用镜像并重新生成配置，无需修改业务代码或重建镜像。
- 两层代理都保留完整请求路径。外层将 `/yitu/...` 交给忆途 web；内层只将同前缀下的 API 转给 Spring Boot，Spring Boot 在 `/yitu` context path 内接收。登录、登出、资源和下载产生的站内跳转继续使用前缀；若生成绝对 URL，使用可信入口的域名和协议。
- 外层按精确路径将 `/yitu` 规范为 `/yitu/` 并保留查询参数。Nginx 的 SPA fallback 只覆盖忆途的页面导航；API、缺失的静态文件和其他应用路径均不得返回忆途 HTML。应用自身的健康探针保留在内部。
- 同机门户可连接 `127.0.0.1:8088`；门户在容器中时使用共享代理网络的 web 服务地址；门户在另一主机时使用双方可达的私网地址。Spring Boot 和 PostgreSQL 使用内部网络。

下面是门户直接终止 HTTPS 时的生成片段示例。两个 `proxy_pass` 转发层均使用无 URI 的写法，示例端口由部署配置提供。

```nginx
location = /yitu {
    absolute_redirect off;
    return 308 /yitu/$is_args$args;
}

location ^~ /yitu/ {
    proxy_pass http://127.0.0.1:8088;
    proxy_set_header Host $http_host;
    proxy_set_header Forwarded "";
    proxy_set_header X-Forwarded-Host $http_host;
    proxy_set_header X-Forwarded-Proto $scheme;
    proxy_set_header X-Forwarded-Port $server_port;
    proxy_set_header X-Forwarded-For $remote_addr;
    proxy_set_header X-Forwarded-Prefix "";
}
```

如果节点入口在门户前终止 TLS，门户须从可信上一跳取得外部 HTTPS 和域名信息，内层只沿受信代理链传递给应用。节点和两层 Nginx 的请求体限制要覆盖 GLB 与备份上传，加上 multipart 开销；下载、恢复等操作按实际耗时设置超时。

### 浏览器端路径

| 对象 | 默认外部路径或规则 |
|---|---|
| 入口、登录、深链接 | `/yitu/`、`/yitu/login`、`/yitu/palace`；刷新深链接仍进入同一页 |
| 前端构建资产 | 用 Vite 相对 base 出包，在启动时渲染 HTML 的 `<base href="/yitu/">`，位于所有相对 URL 引用之前。JS/CSS、字体、favicon、动态 chunk 等均验证实际请求路径 |
| Vue Router | 从启动生成的 base 读取路径，传给 `createWebHistory`；路由守卫和返回地址使用路由器，校验登录后回跳只指向本应用 |
| API 与二进制资源 | 统一 URL 生成器拼接应用前缀与 `/api/v1`；任务轮询、SVG/图片、GLB、上传、下载、备份均通过该契约。持久化仅存资源 ID 或 storage key，换前缀后仍可读取已有内容 |
| 登录状态 | 忆途专用会话 Cookie 名（例如 `YITU_SESSION`），Path 为应用前缀，保持 host-only、HttpOnly、SameSite，公网 HTTPS 启用 Secure；登出在同 Path 清除 Cookie。CSRF 通过带前缀的接口取得并用于写请求 |

同一域名下各路径仍属于同一浏览器源。门户承载的应用应在同一信任边界内，Cookie Path 用于按路径限制发送范围。正式版禁止在任一页面或 API 中硬编码站点根路径、域名、网关端口或默认部署前缀。

官方依据：[Nginx proxy_pass](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_pass)、[Vite 构建与 public base](https://vite.dev/guide/build.html)、[Vue Router createWebHistory](https://router.vuejs.org/api/functions/createwebhistory)。

---

# 13. 数据备份与恢复

## 13.1 完整备份内容

完整备份必须包含：

- 知识原文和收集箱。
- 人工/AI 加工草稿。
- 正式知识卡。
- FSRS 当前状态和完整评分历史。
- 训练会话和实践记录。
- SVG、PNG/JPG/WebP、GLB 资源。
- 3D 场景、物件、物件与资产引用。
- 用户训练设置和时区。
- 备份格式版本、导出时间、资源清单、每个文件 SHA-256。

不导出密码哈希、Session、API Key 和运行日志。AI 正在执行的任务在备份时保留草稿和原文，任务状态在恢复时转换为可重新加工状态，不自动再次调用模型。

## 13.2 备份格式

```text
YITU_BACKUP_YYYYMMDD_HHMMSS.zip
├── manifest.json
├── database/
│   └── data.json
└── assets/
    ├── {asset-id}.svg
    ├── {asset-id}.png
    ├── {asset-id}.jpg
    └── {asset-id}.glb
```

`manifest.json` 至少包含：`formatVersion`、`appVersion`、`schemaVersion`、`exportedAt`、表记录数量、资源数量、文件大小和 SHA-256。

## 13.3 恢复流程

```mermaid
flowchart TD
    A[上传备份 ZIP] --> B[读取 manifest]
    B --> C[校验格式 / 文件 / Hash / 引用]
    C --> D{校验通过?}
    D -->|否| E[展示错误，不修改现有数据]
    D -->|是| F[展示恢复预览和影响范围]
    F --> G[用户明确确认整体覆盖]
    G --> H[创建当前数据预备份]
    H --> I[进入维护状态并暂停 Worker]
    I --> J[恢复文件和数据库]
    J --> K{恢复成功?}
    K -->|否| L[回滚并保留原数据]
    K -->|是| M[校验记录数、文件 Hash 和引用]
    M --> N[恢复完成，重新登录]
```

首版只实现“校验 → 预览 → 用户确认 → 整体覆盖”，不实现复杂模糊合并。恢复前必须生成当前数据预备份；恢复失败时原数据必须仍可用。恢复成功后清理旧 session 和前端缓存，不自动重算 FSRS 历史。

---

# 14. 开发阶段与验收计划

## 14.1 阶段总览

```mermaid
flowchart LR
    S0[S0 技术验证] --> S1[S1 基础业务]
    S1 --> S2[S2 记忆训练核心]
    S2 --> S3[S3 Spring AI / DeepSeek / SVG]
    S3 --> S4[S4 Three.js 宫殿]
    S4 --> S5[S5 部署 / 备份 / 整体验收]
```

| 阶段 | 目标 | 核心交付 | 验收重点 |
|---|---|---|---|
| S0 | 技术底座和风险验证 | Vue、Boot、Spring AI、PG、FSRS、Three.js 的最小可运行工程 | 所有关键依赖能构建、启动和互通 |
| S1 | 基础业务闭环 | 登录、设置、收集箱、人工草稿、知识卡库、文件基础服务 | 不依赖 AI 也能新增、加工和管理知识 |
| S2 | 科学记忆核心 | 训练 session、回忆、提示、揭晓、实践、FSRS 评分、统计 | 真实评分和排期一致、重复提交不重复写入 |
| S3 | AI 加工与 SVG | Spring AI、DeepSeek Flash、持久化任务、Prompt、DTO 校验、SVG 预览 | 真实模型能生成草稿和 SVG；失败不丢原文 |
| S4 | 独立 3D 宫殿 | Three.js、住宅场景、对象编辑、图片/GLB、保存和撤销 | 桌面/手机能编辑，刷新后恢复场景 |
| S5 | 部署和交付 | Compose、Nginx、备份恢复、完整回归、运行手册 | 新环境恢复、重启和升级保留数据 |

## 14.2 S0：技术底座与风险验证

1. 创建 Maven 多模块与 Vue 工程目录；锁定 JDK、Spring Boot、Spring AI、MyBatis、PostgreSQL、Vue、Element Plus、Three.js 的实际版本。
2. PostgreSQL 启动、连接、建表、插入、事务回滚和 Flyway 迁移通过。
3. Spring Security 单用户登录和同源 Cookie 流程通过。
4. Spring AI 原生 DeepSeek Chat Model / ChatClient 使用 `https://api.deepseek.com` 和 `deepseek-flash` 发起最小真实请求（需要真实 API Key）。
5. 验证 JSON 模式、非思考模式请求、响应解析、空白 JSON、finish_reason 和超时错误。
6. 验证 SVG 的渐变、滤镜、遮罩、裁剪、文字、路径和本地引用在实际浏览器中能正常显示。
7. 验证 FSRS Java 库的初始化、四级评分、显式时间输入、JSON 序列化和黄金样例。
8. Three.js 最小场景、TransformControls、GLB 贴图、手机触控和资源释放通过。
9. 完成一条命令启动开发依赖的说明。
10. 搭建最小门户代理，用真实浏览器验证前缀入口、登录、CSRF、深链接刷新、动态资源、API 404 和改前缀后复用同一镜像。以带前缀的本地部署作为常规验证入口。

S0 不通过时不得先大规模生成业务代码再回头处理基础依赖问题。

## 14.3 S1：基础业务

- 登录、退出、修改密码和设置。
- 收集箱 CRUD、原文持久化、手工加工草稿。
- 知识卡新增、详情、编辑、搜索、筛选、归档。
- 资源上传、下载、预览和绑定。
- 前端桌面/手机基础框架、路由、Pinia、API 公共层。
- 确认入库后创建初始 FSRS 状态。

验收：没有 DeepSeek API Key 也可以从输入原文、人工编辑、确认入库到知识卡管理完整跑通；刷新、服务重启后数据仍存在。

## 14.4 S2：记忆训练核心

- 训练计划和每日额度。
- session 创建、恢复和结束。
- 回忆文本、提示、揭晓、跳过、实践记录。
- Again/Hard/Good/Easy 评分。
- FSRS 状态更新、review_log 和 dueAt。
- 工作台和效果分析真实统计。

验收：四级评分对应的 FSRS 状态与黄金用例一致；重复评分不重复写入；同一时间只能有一个活动训练；手机端完整训练无横向溢出。

## 14.5 S3：Spring AI / DeepSeek / SVG

- Spring AI 原生 DeepSeek Chat Model 配置。
- `SpringAiDeepSeekClient`、KnowledgeAiService、SvgAiService。
- Prompt 资源文件和版本管理。
- AI Job 数据表、Worker、任务租约、重试、取消、恢复。
- 知识加工 JSON DTO 和业务校验。
- SVG 生成、兼容性优先处理、预览、源码、下载、重新生成。
- 前端轮询和刷新恢复任务。

验收：真实 DeepSeek 调用生成有效知识草稿；SVG 能正常预览且保留常见视觉效果；模型失败、服务重启、用户取消、用户编辑竞态都不会丢原文或覆盖人工内容。无 Key 时手工流程继续可用。

## 14.6 S4：Three.js 宫殿

- 提取原型住宅草模结构。
- Three.js Engine、Camera、Selection、Transform、ObjectFactory。
- 文字、符号、图片、家具、基础几何物件。
- GLB 导入和资源管理。
- XYZ、旋转、缩放、尺寸、颜色、隐藏、锁定、复制、删除。
- 撤销、自动保存、显式保存和 revision 冲突。
- 移动端四面板切换和触控。

验收：添加文字和图片、导入 GLB、移动到 Y 高度、保存、刷新、重新进入后状态一致；手机上可以完成常用编辑操作。

## 14.7 S5：部署、备份和整体验收

- Docker Compose、Nginx 同源访问、数据库和媒体卷；交付统一门户接入片段及前缀和上游端口配置说明。
- 经统一域名和路径运行完整验收链路；目标节点可用后实测 HTTPS 转发、上传下载和同域另一应用共存。
- `.env.example`、初始化账号、DeepSeek 配置。
- 全量 ZIP 备份、校验、预览、恢复。
- 旧 V6 JSON 导入迁移器。
- 数据迁移、重启、升级和恢复演练。
- Playwright 端到端测试和运行说明。

最终完整验收链路：

```text
登录
→ 保存原始知识
→ AI 或人工加工
→ 审核问题 / 答案 / 联想 / 图片
→ 确认入库
→ 知识卡库查看
→ 每日训练独立回忆
→ 揭晓答案和实践
→ 提交评分
→ FSRS 更新排期
→ 工作台和效果统计更新
→ 3D 宫殿创建物件 / 图片 / GLB
→ 保存并刷新
→ 完整备份导出
→ 隔离环境恢复
```

---

# 15. 测试与验收标准

## 15.1 测试层级

| 测试层 | 工具 | 重点 |
|---|---|---|
| Java 单元测试 | JUnit 5 | Service 规则、DTO 校验、FSRS 适配、任务状态 |
| API 测试 | MockMvc | HTTP 状态、错误码、权限、版本冲突 |
| 数据库集成 | Testcontainers PostgreSQL | 真实 PG 方言、事务、唯一约束、锁和迁移 |
| AI Mock 测试 | WireMock / Spring AI 测试替身 | 正常 JSON、空白、截断、429、500、超时、无效 SVG |
| AI 真实测试 | DeepSeek API | 模型可用、真实输出、耗时和 Token |
| 前端单测 | Vitest | Store、状态机、数据转换、组件行为 |
| 浏览器测试 | Playwright | 登录、收集、加工、训练、统计、3D、备份 |
| 设备测试 | 实际手机/平板/桌面浏览器 | 触控、横竖屏、输入、WebGL、内存和布局 |

## 15.2 关键测试用例

| 编号 | 测试场景 | 预期结果 |
|---|---|---|
| T01 | 新增原文后 DeepSeek 不可用 | 原文仍保存，可手工加工 |
| T02 | AI 返回合法知识 JSON | 正确映射到草稿，用户可编辑 |
| T03 | AI 返回空白 content | 任务失败并显示可重试，不生成空卡 |
| T04 | AI 返回截断 JSON | 任务失败，保留原文和已有草稿 |
| T05 | AI 请求超时后重试 | 同一业务请求不重复创建卡片 |
| T06 | AI 返回 SVG 渐变、滤镜和遮罩 | 正常预览，常见效果不被过滤 |
| T07 | SVG 包含脚本或事件处理器 | 主动内容被移除，正常图形保留 |
| T08 | 用户修改草稿时模型返回 | 模型结果不能覆盖用户的新版本 |
| T09 | 连续两次提交相同评分 | 只生成一条 review_log 和一次排期更新 |
| T10 | 同一训练题提交不同评分 | 第二次返回 409 |
| T11 | 服务端评分过程中数据库异常 | 整笔事务回滚，不能出现部分成功 |
| T12 | 训练过程中刷新页面 | 恢复同一 session 和当前题 |
| T13 | 每日额度达到上限 | 不能通过重复创建 session 绕过 |
| T14 | 编辑知识卡时另一个页面已修改 | 返回版本冲突，提示重新加载 |
| T15 | 3D 移动物件后保存并刷新 | XYZ 和旋转等状态恢复一致 |
| T16 | 手机切换宫殿四个面板 | 场景不销毁，未保存编辑不丢失 |
| T17 | GLB 导入失败 | 旧场景不受影响，给出明确原因 |
| T18 | 备份文件缺少资源或 Hash 错误 | 校验失败，不修改现有数据 |
| T19 | 恢复过程中发生异常 | 原数据保持可用或按预备份恢复 |
| T20 | Docker 重启 | 知识、复习历史、图片、GLB、宫殿都保留 |
| T21 | 访问 `/yitu?from=portal`，直接打开并刷新页面深链接 | 补齐斜杠并保留查询参数；刷新后路由正确；已认证请求的未知 API 与缺失资源为相应 404，不回落至 SPA |
| T22 | 从已退出状态打开受保护深链接，登录、提交写操作、登出 | 回跳、Cookie Path 和 CSRF 正常；入口 HTTPS 下无内部主机、HTTP 降级或应用根路径跳转 |
| T23 | 统一域名下并行访问忆途、另一应用及相似前缀 | 页面、API、Cookie 和错误均匹配各自路径；`/yitu-other/` 不命中忆途 |
| T24 | 经网关加载动态 chunk、图片、SVG、GLB 并完成备份传输；改为另一前缀后重跑 | 同一镜像与数据卷继续工作；浏览器网络记录中无逸出应用前缀的忆途请求或重定向 |

## 15.3 性能初始目标

以下是待实测的工程目标，不是当前已经达到的性能承诺：

- 普通列表、详情和评分 API：局域网环境 p95 目标 <= 300ms。
- 工作台统计 API：p95 目标 <= 800ms。
- AI 请求：前端点击后 1 秒内返回任务 ID，不等待模型完成。
- 模型任务：UI 可以继续操作，轮询恢复不会阻塞页面。
- 桌面住宅草模交互目标 >= 45 FPS；普通手机目标 >= 24 FPS。
- 首页不加载 Three.js；进入宫殿才加载三维依赖。
- 以 10,000 张知识卡、100,000 条 review_log、500 个宫殿对象作为首轮容量测试数据。
- 实际测试环境、CPU、内存、浏览器、模型版本和网络延迟必须记录。

## 15.4 每阶段交付报告

每个阶段结束时，AI 必须报告：

1. 本阶段完成了什么。
2. 关键设计和代码改动位置。
3. 运行入口和用户复核步骤。
4. 执行过的构建、单测、集成测试和浏览器测试。
5. 哪些测试通过、哪些失败、哪些未执行。
6. 数据库迁移、API、文件、权限和部署影响。
7. 注释比例统计结果。
8. 遗留问题和下一阶段前置条件。

不能把“代码生成完成”写成“功能验收通过”；不能把 Mock 模型调用写成真实 DeepSeek 验证；不能把 Mac 本机运行写成目标服务器兼容性验证。

---

# 16. 需要用户审定的事项

| 编号 | 事项 | 本方案默认建议 | 影响 |
|---|---|---|---|
| A01 | AI 框架 | Spring AI，不用 LangChain4j | 影响 Maven 依赖和 AI 调用实现 |
| A02 | DeepSeek 模型 | `deepseek-flash` | 模型名通过环境变量配置 |
| A03 | SVG 策略 | 兼容性优先，只处理主动内容，不做严格白名单和服务端栅格化 | 最大化模型生成图的显示效果 |
| A04 | AI 数据发送提示 | 全局启用 AI 后，页面明确说明标题和原文会发送到 DeepSeek；每条笔记可选择仅本地保存 | 避免每条重复确认，同时保留本地处理选项 |
| A05 | AI 默认状态 | 配置 API Key 后启用 AI 功能；没有 Key 时人工流程可用 | 避免系统启动依赖模型 |
| A06 | 数据库 | PostgreSQL 17 | 增加一个数据库容器，但数据管理和事务更可靠 |
| A07 | 前端 UI | Element Plus + 定制响应式组件 | 不混用第二套完整 UI 库 |
| A08 | 注释比例 | 第一方 Java/TS 业务代码整体 >= 40%，核心模块同样 >= 40% | 这是本项目定制要求，不是行业通用标准 |
| A09 | 登录 | 单用户、无注册、保留登录页面 | 与 V6 原型一致 |
| A10 | 3D 宫殿 | 独立编辑器，不自动与知识卡联动 | 保留用户自主摆放方式 |
| A11 | 阶段验收 | 默认 S0–S5 分阶段完成并复核 | 用户明确授权一次性完成多阶段时按新授权执行 |
| A12 | 目标部署环境 | 先按 Docker Compose 通用 Linux 设计，具体 NAS/服务器架构待确定 | 目标设备验收前确认节点转发到宿主机还是容器、TLS 终止位置、请求体上限和目标架构。 |

## 16.1 三份材料对读后的待确认项

V6 HTML 提供交互样例。浏览器存储、演示账号、示例内容、本地规则生成 SVG、演示排期和面板提示文案都按正式业务规则替换。协作手册允许按项目明确约定执行，因此本项目 40% 注释要求、MyBatis、配置单一入口和分阶段交付可以并行成立。当前三份材料足以启动 S0，以下产品选择应在对应阶段定稿前确认。

| 编号 | 阶段 | 发现与建议 |
|---|---|---|
| A13 | S1 / S3 | **仅保存与禁止发送 AI 的含义。** V6 有保存和加工按钮，第 6 章还承诺单条内容可仅本地。建议分为两个概念：仅保存此次不触发任务；显式禁止发送持久化为 `allowAi=false`，以后须显式开启才可提交。此限制沿用到草稿和卡片 SVG；关闭或删除后，拦截尚未发出的任务。 |
| A14 | S2 | **本次张数、每日额度和随机巩固。** V6 虽提供 5/8/12/20 快捷按钮，却在保存设置后直接覆盖本次张数，随机模式也未执行新卡上限。建议本次张数是请求值，实际按今日剩余额度及可用卡截断并提示；仅到期只选有排期且已到期的卡；随机仅抽已经学过的卡；单卡仍计入额度。需同时确认同一张卡在 FSRS 分钟级重学时是否重复计入每日次数。建议按成功评分次数计额度。 |
| A15 | S2 | **跨天训练与独立准确率。** DDL 有 `EXPIRED`，正文未定义何时过期。建议按用户时区在次日首次访问或写操作时关闭旧会话，已评分和实践保留；设置时区或额度变更时明确旧会话处理。提示题对分母的口径需确认。现有 §7.7 按全体有效评分作分母，建议改为只统计未用提示的有效评分，分母为零显示“—”。 |
| A16 | S4 | **住宅和场景编辑边界。** V6 可摆放物件、切视角、导入 GLB 和覆盖导入布局；住宅几何仍是未测绘草模。建议首版按“固定住宅草模 + 可编辑摆件和资产”验收。墙体、房型尺寸编辑以及精确测绘还原需要单独定义；如需漫游碰撞也应明确写入验收。 |
| A17 | S5 | **是否已有必须迁入的 V6 数据。** 若有，尽早提供一份可用的 V6 导出样本。V6 评分只保存时间、等级、旧间隔和提示状态等，缺乏逐次算法状态与问答快照，默认建议保留为带来源的旧历史，排期另启新周期。V6 全量 JSON、宫殿布局 JSON 和正式 ZIP 分别识别，旧 GLB 只有简化几何时需在导入预览中标明。 |

## 16.2 各阶段需补齐的实施契约

| 阶段 | 实现前的核对项 |
|---|---|
| S0 | Spring Boot 4.2.0 与 Spring AI 2.1.0 已发布且配套。仍需实际跑过 MyBatis、Flyway、原生 DeepSeek Starter 的有 Key / 无 Key 路径，以及 Java-FSRS 的显式时间、同日步骤和黄金样例。网关前缀同阶段完成真实浏览器验证。 |
| S1 / S2 | 第 9 章 API 表缺少若干已承诺操作的明确契约，例如排期重置、SVG 源码编辑和附件绑定/解绑。可通过既有更新端点或显式命令实现，需定义请求体、版本字段、清空与保持的语义。归档、关键内容编辑或排期重置与活动会话并发时，验证 stale 题目的处理。 |
| S2 | 明确跳队尾的序号更新策略，避免违反 `UNIQUE(session_id,ordinal)`。覆盖只剩一题时二次跳过、揭晓后跳过、续练保留提示标记，以及会话完成后重发已成功评分的用例。 |
| S3 | 自动 SVG 的触发来源须形成请求字段和重试约定。明确任务从排队到完成时对笔记或草稿状态的推进，以及已取消、删除或已入库时，迟到结果如何退出。核对 ANALYZE 查询 DTO 的 `resultDraftId` 与 DDL 的映射。 |
| S4 | 自动保存和手动保存共用串行写入队列。只清理与成功响应对应的编辑版本，响应期间产生的编辑继续保留 dirty 状态；覆盖拖拽后立即保存、连续编辑、自动保存撞上手动保存和 409 后导出草稿。 |
| S5 | 旧评分记录缺少必填的算法前后状态、问答快照等字段，第 8 章 DDL 要明确哪些字段只对 NATIVE 必填，或单独存储旧记录；不得填入虚构 FSRS 数据。正式 ZIP 恢复需落实备份大小上限、维护状态下的写入隔离、文件暂存与数据库提交的恢复边界，并覆盖中途异常或重启验证。 |

---

# 17. 旧 V6 原型迁移和兼容

正式版不能把 HTML 原型中的 JavaScript 数据模型直接当数据库结构使用，但应提供显式导入工具，尽可能保留用户已有数据。

迁移要求：

1. 读取原型 JSON `version:3` 和场景布局 `yitu_palace_layout_v1/v2`。
2. 将旧 `notes / knowledge / reviews / history / settings / palace.objects / meshes` 映射到正式表。
3. 旧 ID 不是 UUID 时建立 ID 映射表，所有跨表引用必须通过映射表转换。
4. 旧记忆类型映射为正式 enum；不认识的值进入迁移报告，不静默改成其他类型。
5. V6 的按钮和写入逻辑已核对。`0=忘记 → AGAIN`、`1=费力想起 → HARD`、`2=准确想起 → GOOD`、`3=非常熟练 → EASY`。迁移测试使用这些语义映射，正式 FSRS 库的评分取值在 S0 独立验证。
6. 旧 due 日期若只有 YYYY-MM-DD，按用户时区解释；完整 ISO 时间保留绝对时间。
7. dataUrl 图片解析为文件后写入 assets，重新生成 asset 元数据和 Hash。
8. 原型本地 SVG 模板标记为 LEGACY_SVG，不冒充 DeepSeek 生成。
9. `rot` radians 转为 degrees；`s` 映射为 scale；`w/h` 映射为 width/height；缺失 Y 值使用默认 0，并在迁移报告中说明。
10. 原型的 `meshes` 是部分几何数据，不一定是完整 GLB；可转换的转换，不能恢复的保留原导出并列出缺失，不得宣称全部模型已迁移。
11. 原型未持久化的大体积 GLB 无法通过 JSON 自动恢复，需要用户重新导入。
12. 旧复习算法不是 FSRS；旧日志可保留为 LEGACY 历史，但不能伪造 FSRS 的 stability/difficulty。历史信息足够时可重放合法评分；不足时开启新的学习周期并保留旧记录。
13. 恢复演示数据按钮只存在于开发环境，正式版不能提供直接清空生产数据的按钮。
14. 旧 Python 项目数据库当前未作为输入文件提供，因此不设计未经核对的自动迁移。若后续需要迁移，先读取实际 schema 和数据样本，再增加独立迁移适配器。

---

# 18. 官方技术资料与版本依据

以下资料用于开发时核对真实依赖、接口和模型行为。由于 Spring AI、Spring Boot 和 DeepSeek 都会持续发布新版本，实施时必须以锁定版本的官方文档和真实构建结果为准。

## Spring AI

- Spring AI 官方参考文档：<https://docs.spring.io/spring-ai/reference/index.html>
- Spring AI Getting Started / 版本和 BOM：<https://docs.spring.io/spring-ai/reference/getting-started.html>
- Spring AI 2.1.0 GA 发布说明：<https://spring.io/blog/2026/11/20/spring-ai-2-1-0-GA-available-now/> 
- Spring Boot 4.2.0 GA 发布说明：<https://spring.io/blog/2026/11/19/spring-boot-4-2-0-available-now/>
- Spring AI 原生 DeepSeek Chat Model：<https://docs.spring.io/spring-ai/reference/api/chat/deepseek-chat.html>
- Spring AI ChatClient API：<https://docs.spring.io/spring-ai/reference/api/chatclient.html>

本方案按 Spring Boot 4.2.0 + Spring AI 2.1.0 GA 设计。Spring AI 2.1.0 于 2026-11-20 发布，并以 Spring Boot 4.2 为基础；两者必须配套升级，不能把 Spring AI 2.1 单独放到 Boot 4.0/4.1。由于两个 GA 版本刚发布，S0 必须先完成完整构建、DeepSeek 真实调用、MyBatis、Flyway、Security 和 Testcontainers 集成验证。若出现关键兼容缺陷，先检查补丁和依赖冲突，再由用户确认是否整体回退；回退到 Boot 4.0.10 + Spring AI 2.0.3 时，必须重新验证原生 DeepSeek Starter 的模型 ID、JSON Output 和 Thinking 能力，不能默认功能完全相同。

## MyBatis

- MyBatis Spring Boot Starter 官方文档：<https://mybatis.org/spring-boot-starter/mybatis-spring-boot-autoconfigure/>

官方兼容矩阵中 MyBatis Spring Boot Starter 4.0 对应 Spring Boot 4.0+、Java 17+，与本方案的 Boot 4 技术主线一致；仍需在 S0 用实际项目构建确认。

## Java-FSRS

- Java-FSRS GitHub：<https://github.com/open-spaced-repetition/java-fsrs>
- Maven Central `io.github.open-spaced-repetition:fsrs:1.0.0`：<https://central.sonatype.com/artifact/io.github.open-spaced-repetition/fsrs/1.0.0>

该库 README 说明支持 Scheduler、Card、Rating、ReviewLog、Retrievability 和 JSON 序列化；默认参数为 FSRS-6 的 21 个权重。是否能满足本项目显式 review time、Clock 注入和同日步骤要求，仍以锁定 JAR 的源码和 S0 黄金测试为准。

## LangChain4j（用于选型比较，不作为本项目依赖）

- 官方简介：<https://docs.langchain4j.dev/intro/>
- Spring Boot 集成：<https://docs.langchain4j.dev/tutorials/spring-boot-integration/>
- OpenAI 兼容模型：<https://docs.langchain4j.dev/integrations/language-models/openai-compatible/>

## DeepSeek

- Chat Completions API：<https://api-docs.deepseek.com/api/create-chat-completion/>
- JSON Output：<https://api-docs.deepseek.com/guides/json_mode/>
- Models & Pricing：<https://api-docs.deepseek.com/quick_start/pricing/>

DeepSeek 官方当前文档推荐 `deepseek-flash` 模型 ID，并支持 Chat Completions 与 JSON Output。Spring AI 提供原生 DeepSeek Starter，可通过 DeepSeekChatOptions 设置 JSON Output 和 thinking 模式。JSON 模式仍需 Prompt 明确要求 JSON，并处理空白 content 和截断输出。

---

# 19. 最终实施边界

本方案审定后，AI 开发只需要携带三个文件：

1. `yitu_responsive_prototype_v6.html`
2. `user_ai_development_manual.md`
3. `yitu_implementation_java_v3.md`

开发时遵守以下原则：

- 原型决定产品长什么样、功能如何交互。
- 协作手册决定 AI 如何组织代码、测试和交付。
- 实施方案决定正式技术架构、接口、数据、算法、部署和验收。
- 先验证基础技术栈，再实现业务闭环。
- 不为了“架构高级”而引入首版不需要的组件。
- 不为了“安全全面”而牺牲 SVG 正常显示和个人使用体验；只保留必要的基础保护。
- 不为了“代码简短”而牺牲 40% 注释要求、类型明确性、异常处理和可维护性。
- 不为了“看起来完成”而用假数据、假进度、空接口或 Mock 代替真实功能。

**本文件是待审定的技术实施方案，不代表软件已经开发、构建或验收。**
