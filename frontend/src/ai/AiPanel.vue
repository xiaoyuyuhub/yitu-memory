<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { api, apiUrl, commandKey } from '../api/business'
import { useAction } from '../common/useAction'

/**
 * 收集箱和卡片共用异步任务面板。
 * 数据库任务为真源；刷新时按保存目标恢复状态。
 * 用户主动打开结果才刷新编辑副本，
 * 后台成功不会清空未提交内容。
 *
 * 支持笔记、稿件和成品三种目标。
 * 笔记入口只负责提交知识整理。
 * 图像入口既可人工编辑也可请求生成。
 * 任务信息从元数据独立更新。
 * 它不直接更改上层页面的表单。
 * 调用方传入自己当时持有的版本。
 * 这个版本仅用于手工图片写入。
 * 模型任务由服务端冻结自己的快照。
 * 模型进度的更新不会夺取输入焦点。
 * 按钮和状态标记共享同一个面板。
 */
const props = defineProps<{
  target: 'NOTE' | 'DRAFT' | 'CARD'
  id: string
  version: string
  allowed: boolean
  dirty?: boolean
  imageId?: string | null
}>()
const emit = defineEmits<{ 'open-result': [] }>()
type JobStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'FAILED' | 'CANCELLED'
interface Job { id: string; kind: 'ANALYZE' | 'SVG'; status: JobStatus; attempt: number; message: string | null }
const labels = { QUEUED: '等待处理', RUNNING: '正在处理', SUCCEEDED: '处理完成', FAILED: '处理失败', CANCELLED: '已取消' }
/**
 * 保存与轮询属于不同的状态来源。
 * 按钮通过动作锁避免重复提交。
 * 轮询不占用用户正在操作的标识。
 * 已持久的内容选择不会由面板推断。
 * dirty 表示宿主仍持有未保存编辑。
 * 刷新结果之前必须先处理这些变化。
 * 取消和重试只针对某个明确任务。
 * 面板所见状态不是直接修改权限的接口。
 */
const { pending, error, message, run } = useAction()
/**
 * 最近任务作为查询结果整体替换。
 * 它们既不是草稿也不是卡片实例。
 * 同一站点会话在多个标签中看到持久队列。
 * 回包包含可以访问的结果引用。
 * 显示一小组近期任务足以找回当前工作。
 */
const jobs = ref<Job[]>([])
// 轮询失败属于进度状态，可以恢复清除，避免覆盖手动命令报错。
const progressError = ref(false)
// 查询尚未结束时保留独立状态，避免把加载中误显示成配置故障。
type AvailabilityReason = 'READY' | 'SETTINGS_DISABLED' | 'SERVER_NOT_CONFIGURED'
const capability = ref<AvailabilityReason>()
const available = computed(() => capability.value === 'READY')
/**
 * 该开关只对新提交的分析生效。
 * 不会修改已经排队的其他任务。
 * 启用时文字准备好可先打开。
 * 图像进入另一个状态跟踪。
 * 用户可关闭它以仅处理问答。
 */
const autoVisual = ref(true)
/**
 * 是否展开源码属于当前对象的界面状态。
 * 任务完成不会自动修改正在编辑的源码。
 * 换到另一张记录时预览回到关闭状态。
 * 保存成功后可重新加载最终清理结果。
 * 无模型配置也能使用手工保存。
 */
const sourceVisible = ref(false)
const svg = ref('')
const visual = computed(() => props.target !== 'NOTE')
/**
 * 只要有正在执行或等待的任务就继续查询。
 * 完成、失败或取消代表状态已经结束。
 * 面板会保留近期结果供手工打开。
 * 同一目标的不同任务类型有不同标签。
 * 页面可继续读原文和编辑已经保存的草稿。
 */
const working = computed(() => jobs.value.some(job => job.status === 'RUNNING' || job.status === 'QUEUED'))
/**
 * 不同资源拥有明确的嵌套路由。
 * 路径不因浏览器位于图库或卡库而变化。
 * 公共 API 帮助方法补全统一前缀。
 * 版本号跟随上层已存对象。
 * 组件无需知道当前部署地址。
 */
const base = computed(() => ({ NOTE: 'notes', DRAFT: 'drafts', CARD: 'cards' })[props.target] + '/' + props.id)
const imageUrl = computed(() => props.imageId ? apiUrl(`assets/${props.imageId}/content`).href : undefined)
let timer: ReturnType<typeof setTimeout> | undefined
/**
 * 序号只用于识别过期的前端异步请求。
 * 切换资源就让此前发出的查询失效。
 * 因为服务器响应未必按请求先后到达。
 * 状态重置后也不能发布旧对象的行。
 * 这不会阻止服务器继续已排队的工作。
 */
let generation = 0
/**
 * 请求键与路径以及可选配置绑定。
 * 同一个按钮操作可能收到网络超时。
 * 无论是否真正提交，都可沿用旧键恢复。
 * 成功得到任务后清除本地键。
 * 下一次明确生成由新键开始。
 */
let requested: { key: string; path: string; auto: boolean } | undefined

/**
 * 刷新页面先查询能力和最近任务。
 * 只在有活动任务时轮询；
 * 退出或切换对象使旧请求的回包失效。
 * 连接中断后有限间隔自动恢复，
 * 任务仍由服务端执行。
 *
 * 每次查询携带声明的目标和已存 ID。
 * 查笔记时自动配图也会出现在结果中。
 * 用 URLSearchParams 编码查询值。
 * 浏览器不会依靠数组下标绑定资源。
 * 目标改变之后旧响应不能污染界面。
 * 只有仍属于本视图的请求才替换结果。
 */
async function update(ticket = generation) {
  const params = new URLSearchParams({ target: props.target, id: props.id })
  const rows = await api<Job[]>(`ai-jobs?${params}`)
  if (ticket !== generation) return
  jobs.value = rows
}
/**
 * 一次只存在一个轮询定时器。
 * 请求返回之后才安排下次读取。
 * 慢连接不会平行发多个查询。
 * 错误保留已有结果以供用户确认。
 * 重新连通后会恢复状态来源。
 * 组件销毁时取消下一个计时器。
 * 异步回包用代号确认组件仍在。
 */
function schedule(ticket = generation) {
  if (timer) clearTimeout(timer)
  if (!working.value || ticket !== generation) return
  timer = setTimeout(async () => {
    try {
      await update(ticket)
      if (ticket === generation) progressError.value = false
    } catch {
      if (ticket === generation) progressError.value = true
    } finally {
      if (ticket === generation) schedule(ticket)
    }
  }, 1800)
}
/**
 * 切换笔记重置局部任务数据。
 * 先清除之前的轮询时间点。
 * 此前创建命令键也不再适用。
 * 重新查询当前用户能力与最近结果。
 * 能力暂不可读时保持手工处理有效。
 * 挂载时就能恢复在另一个标签发起的任务。
 * 终态不需要再持续请求。
 * 近期任务读取异常不改变已知的配置状态。
 * 单卡 AI 授权与全局开关各自有明确文案。
 */
watch(() => `${props.target}:${props.id}`, async () => {
  const ticket = ++generation
  if (timer) clearTimeout(timer)
  jobs.value = []
  // 换到另一条知识时，不沿用前一条的重连提示。
  progressError.value = false
  capability.value = undefined
  error.value = ''
  message.value = ''
  sourceVisible.value = false
  requested = undefined
  // 能力和近期任务各自返回，单一请求失败时仍展示已得到的信息。
  /**
   * 服务能力来自独立检查，和已有任务执行状态无关。
   * 设置关闭时仍能查看或取消已有任务。
   * 旧查询返回前如果宿主已换目标，就丢弃旧回包。
   */
  const [status, recent] = await Promise.allSettled([
    api<{ reason: AvailabilityReason }>('ai/status'), update(ticket),
  ])
  if (ticket !== generation) return
  if (status.status === 'fulfilled') capability.value = status.value.reason
  if (status.status === 'rejected' || recent.status === 'rejected') {
    error.value = status.status === 'rejected' ? '无法读取 AI 设置，请刷新页面重试。' : '无法读取近期 AI 任务。'
  }
  schedule(ticket)
}, { immediate: true })
/**
 * 组件卸载只清除本机轮询。
 * 服务端持久任务不读取这个状态。
 * 其他浏览器仍可查看已经提交的工作。
 * 回包最晚回来时再比较本次代号。
 * 取消任务需要用户使用明确命令。
 */
onUnmounted(() => { generation++; if (timer) clearTimeout(timer) })

/**
 * 有意保留上次同一请求的幂等键，
 * 网络异常后重试不新建工作。
 * 可选自动配图与文字稿分开运行，
 * 不阻塞用户确认文字结果。
 *
 * 知识模式把是否立即配图作为实际输入。
 * 图片模式使用目标具体路由。
 * 未完成的提交保留它的请求键。
 * 变更选项代表新动作。
 * 服务器仍检查目标许可和输入是否合法。
 * 成功时读取最新队列而非假定已完成。
 * 只有活动时才安排后续状态查询。
 */
async function start() {
  const path = visual.value ? `${base.value}/svg-jobs` : `${base.value}/analysis-jobs`
  const auto = !visual.value && autoVisual.value
  if (!requested || requested.path !== path || requested.auto !== auto) requested = { key: commandKey(), path, auto }
  await api<Job>(path, 'POST', visual.value ? undefined : { autoVisual: auto }, requested.key)
  requested = undefined
  await update()
  schedule()
}

/**
 * 取消和重试使用服务端状态机，
 * 结束后刷新实际可操作状态。
 */
/**
 * 取消只影响未来的结果写回。
 * 前端不承诺远端网络会立刻中止。
 * 重新运行前保存已有的失败记录。
 * 当前是否还能重试由服务器判定。
 * 成功提交后即时刷新实际状态。
 */
async function command(id: string, action: 'cancel' | 'retry') {
  await api(`ai-jobs/${id}/${action}`, 'POST')
  await update()
  schedule()
}

/**
 * 源码只作为文本读取和编辑，
 * 绝不直接注入 DOM。
 * 预览读取服务端已经校验、重新序列化的资源。
 *
 * 有图时通过资源访问入口读真实 MIME。
 * 原先 SVG 可用它已经清理的源码开始。
 * 栅格图可改为新的 SVG 文档。
 * 文字编辑器不执行或内嵌原始标签。
 * 服务器再次序列化后才显示预览。
 * 图像编辑不会关闭其他手工功能。
 */
async function editSource() {
  svg.value = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 640 360"></svg>'
  if (imageUrl.value) {
    /**
     * 资源读取使用当前同源用户会话。
     * 服务器返回的内容类型区分栅格与 SVG。
     * 非矢量图不会作为 XML 字符串编辑。
     * 编辑器允许构造一份全新的空白矢量。
     * 不会将原文件的二进制误当作代码。
     */
    const response = await fetch(imageUrl.value)
    if (!response.ok) throw new Error('无法读取当前图片')
    if (response.headers.get('content-type')?.includes('image/svg+xml')) svg.value = await response.text()
  }
  sourceVisible.value = true
}
/**
 * 直接提交编辑时对应的对象版本。
 * 其他页面先修改时返回版本冲突。
 * 成功后只发出要求刷新对象的事件。
 * 已保存的资源才能重新出现在图片区。
 * 错误仍保留源码以供继续修改。
 */
async function saveSource() {
  await api(`${base.value}/svg`, 'PUT', { version: props.version, svg: svg.value })
  sourceVisible.value = false
  emit('open-result')
}
</script>

<template>
  <section class="ai-panel" :aria-label="visual ? '联想图工具' : 'DeepSeek 加工'">
    <!--
      说明文字优先告诉用户为什么按钮可用。
      已保存内容可以由用户选择是否发送。
      部署未配置时仍然可以人工处理。
      可用状态使用文本和颜色同时表达。
      这组状态不占用上方原文输入。
    -->
    <header class="ai-panel-heading">
      <div>
        <h3>{{ visual ? '联想图工具' : 'DeepSeek 加工' }}</h3>
        <!--
          服务端未配置时保留手工入口。
          全局偏好关闭才展示可操作的设置页链接。
          模型拒绝或暂时失败从具体任务读取。
          单条授权仍取自宿主已经保存的表单。
        -->
        <p v-if="capability === 'SERVER_NOT_CONFIGURED'">服务端尚未配置 AI，可以继续手工加工。</p>
        <p v-else-if="capability === 'SETTINGS_DISABLED'">全局 AI 开关已关闭。<RouterLink :to="{ name: 'settings' }">打开设置</RouterLink></p>
        <p v-else-if="!capability">{{ error ? '可以继续手工加工。' : '正在读取 AI 状态…' }}</p>
        <p v-else-if="!allowed">当前内容禁止发送给 AI。</p>
        <p v-else>仅在你主动提交后发送已保存的内容。</p>
      </div>
      <!-- 这里表示可发起任务，任务列表另行报告模型是否成功返回。 -->
      <span v-if="available && allowed" class="ai-tag">可以提交</span>
    </header>
    <!-- 临时轮询失败时保留任务列表，并在下一次成功读取后自动清除提示。 -->
    <p v-if="progressError" class="muted" role="status">暂时无法读取进度，正在重连。</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="message" class="notice" role="status">{{ message }}</p>
    <div class="action-row">
      <button class="primary" :disabled="pending || working || !available || !allowed || dirty" @click="run(start)">
        {{ visual ? (imageId ? '重新生成 SVG' : '生成 SVG') : '提交 AI 加工' }}
      </button>
      <label v-if="!visual && available && allowed" class="check">
        <input v-model="autoVisual" type="checkbox" :disabled="working" /> 加工后生成联想图
      </label>
      <button v-if="visual" :disabled="pending || dirty" @click="run(editSource)">查看或编辑 SVG 源码</button>
    </div>
    <!-- 原文有多个条目时，页面说明成品数量和联想图各自的作用。 -->
    <p v-if="!visual" class="view-description">长原文也整理成一张卡。可用 1.、2. 等给独立条目编号，便于逐条核对。</p>
    <p v-else class="view-description">编号问答会生成按原顺序排列的记忆路线图。</p>
    <p v-if="dirty" class="muted">请先保存或撤销编辑，再处理图文结果。</p>
    <!--
      同一列表能显示文字整理和联想图结果。
      服务端提供真实状态而不是虚构百分比。
      执行次数有助于分辨持续等待或重试。
      出错后允许用户先检查再选择重试。
      已成功的结果仍要用户主动载入。
      这可以防止刚才编辑的工作突然丢失。
    -->
    <ul v-if="jobs.length" class="ai-job-list" aria-label="近期任务">
      <li v-for="job in jobs.slice(0, 4)" :key="job.id" class="ai-job">
        <div>
          <strong>{{ job.kind === 'ANALYZE' ? '知识整理' : '联想图' }}</strong>
          <span class="ai-tag" :class="job.status.toLowerCase()">{{ labels[job.status] }}</span>
          <small v-if="job.attempt">第 {{ job.attempt }} 次执行</small>
          <p v-if="job.message">{{ job.message }}</p>
        </div>
        <button v-if="job.status === 'QUEUED' || job.status === 'RUNNING'" :disabled="pending" @click="run(() => command(job.id, 'cancel'))">取消</button>
        <button v-else-if="job.status === 'FAILED'" :disabled="pending || !available || !allowed" @click="run(() => command(job.id, 'retry'))">重试</button>
        <button v-else-if="job.status === 'SUCCEEDED'" :disabled="dirty || pending" @click="emit('open-result')">载入结果</button>
      </li>
    </ul>
    <!--
      源码框使用等宽字以便检查属性。
      编辑文本不是实时运行的 HTML。
      保存后通过真实资源端点预览。
      出错可以继续编辑或主动收起。
    -->
    <div v-if="sourceVisible" class="svg-source">
      <label>SVG 源码<textarea v-model="svg" rows="9" spellcheck="false" maxlength="1048576" /></label>
      <div class="action-row">
        <button class="primary" :disabled="pending || dirty" @click="run(saveSource)">保存并预览</button>
        <button :disabled="pending" @click="sourceVisible = false">收起源码</button>
      </div>
    </div>
  </section>
</template>
