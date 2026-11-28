<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { api, apiUrl, commandKey } from '../api/business'
import { useAction } from '../common/useAction'
import { modeGuidance, modes, ratingGuidance, ratings, statuses, unavailableTraining } from '../review/types'
import type { Mode, Plan, Rating, Session } from '../review/types'

/**
 * 页面仅负责输入、提示展示和命令重试。
 * 服务器返回的会话和该题版本是唯一进度基准。
 * 同一次开始或评分请求将持有同一 UUID，
 * 避免收到超时提示后重复写入或重复扣量。
 *
 * 屏幕状态分成计划、已建会话和暂存输入。
 * 计划读自服务端当前自然日的余量。
 * 会话给出真实参与题数及完成统计。
 * 回忆框和实践框不跨题共用内容。
 * 只有活动会话显示可操作的问题。
 * 结束态仍能在刷新后作为历史查看。
 * 活动会话恢复优先于新建队列。
 * 单卡入口来自卡库的当前选中卡。
 * 它仍会优先提示继续已有训练。
 * 模式和张数只在新建时使用。
 * 选卡暂存的签名只针对同一按钮操作。
 * 接口错误时保留上次会话供复核。
 * 错误消息不会被当作新会话状态。
 * 真实完成后由服务返回下一题。
 */
const { pending, error, message, run } = useAction()
const route = useRoute()
const router = useRouter()
const plan = ref<Plan>()
const session = ref<Session | null>(null)
const mode = ref<Exclude<Mode, 'SINGLE'>>('SMART')
const limit = ref(8)
/**
 * 预览使用真实目标库存和剩余额度。
 * 单卡是否达到新卡限制，由服务端按这张卡的状态判断。
 * 批量训练没有候选时直接提示可操作的去向，避免空队列请求。
 */
// 用服务端计算的候选和额度指导表单，不从卡片列表猜测算法结果。
const noTraining = computed(() => unavailableTraining(plan.value, mode.value, !!cardId.value))
/**
 * 输入内容与服务器快照分开存放。
 * 用户写字时不能改变题目版本。
 * 当前回忆和实践采用独立文本框。
 * 前者参与评分日志的问答快照。
 * 后者按题保存，不直接影响评分等级。
 */
const recall = ref('')
const practice = ref('')
/**
 * 队首由服务返回，因此无需维护题下标。
 * 同一张卡稍后出现时复用既有题记录。
 * 揭晓是否可见也以题记录为依据。
 * 如果后台重置了卡的安排就暂停旧题。
 * 由 stale 标记给用户可执行的选择。
 * 进度百分比按已评分和已跳过合计。
 * 界面仍会分别显示二者的实际数量。
 */
const current = computed(() => session.value?.current)
const cardId = computed(() => typeof route.query.card === 'string' ? route.query.card : undefined)
const active = computed(() => session.value?.progress.status === 'ACTIVE')
let lastStart: { input: string; key: string } | undefined
/**
 * 保留在页面内的键只用于尝试重放。
 * 离开页面后仍可从服务器恢复成绩。
 * 所有权不由这个键提供或推断。
 * 新一道题或新版本需要新的请求键。
 * 重试旧题后可读取真实的新题进度。
 */
let lastGrade: { input: string; key: string } | undefined

/**
 * 从服务器恢复已保存的回忆和实践。
 * 当同一题执行提示动作时，
 * 先保存回忆再刷新快照。
 * 揭晓后的辅助字段只从此处流入模板。
 *
 * 仅在请求成功时用新快照更新页面。
 * 未完成的文字输入不会写到全局 store。
 * 刷新显示最近一次明确保存的文本。
 * 已经揭晓的题可以重复进入查看。
 * 新题的答案块为空时不保留旧图像。
 * 体现在同一 DOM 区域也不会残留上一题。
 */
function apply(view: Session | null) {
  session.value = view
  recall.value = view?.current?.recall ?? ''
  practice.value = view?.current?.reveal?.practice ?? ''
}

/**
 * 直开完成记录可通过查询参数恢复；
 * 普通入口优先恢复活动会话。
 */
/**
 * 查询带 session 时按该持久 ID 恢复。
 * 可以从书签重开一轮已经完成的训练。
 * 普通入口只读取服务器当前活动队列。
 * 没有活动训练时才显示新建选项。
 * 计划与会话请求都从路径前缀内发送。
 * 加载前不推断可用新卡数量。
 * 两次读取完成后才替换界面。
 */
async function load() {
  const id = route.query.session
  const suffix = typeof id === 'string' ? encodeURIComponent(id) : 'active'
  const [nextPlan, nextSession] = await Promise.all([
    api<Plan>('training/plan'), api<Session | null>(`training/sessions/${suffix}`),
  ])
  plan.value = nextPlan
  apply(nextSession)
}

/**
 * 指定单卡时忽略快捷张数，
 * 后端仍校验当天新卡和总额。
 * 重试同样的选择复用命令键，
 * 切换模式或张数后生成新的键。
 *
 * 选择单卡时不沿用上一次的批量张数。
 * 后端根据提交时的份额重新选取成员。
 * 浏览器没有义务从整个卡库抽取候选。
 * 首次成功响应提供真正的会话 ID。
 * 把该 ID 写入站内查询参数用于刷新。
 * 请求失败仍可用同一个键重试同一操作。
 * 重新选择时生成新命令可以明确区分两次。
 * 若已有活动会话，刷新按钮可以载入它。
 */
async function start() {
  const input = cardId.value
    ? { mode: 'SINGLE', limit: 1, cardId: cardId.value }
    : { mode: mode.value, limit: limit.value }
  const signature = JSON.stringify(input)
  if (lastStart?.input !== signature) lastStart = { input: signature, key: commandKey() }
  const response = await api<Session>('training/sessions', 'POST', input, lastStart.key)
  apply(response)
  await router.replace({ name: 'review', query: { ...route.query, session: response.id } })
  lastStart = undefined
  if (response.progress.total < response.requestedLimit) message.value = '已按今日额度和可用卡片调整本次题数。'
}

/**
 * 当前题路径由持久会话和队首 ID 组成，
 * 版本始终来自快照。
 */
/**
 * 题目接口同时携带会话和题目的标识。
 * 后二者来自真实当前题，从不读取 DOM。
 * 操作名称由当前功能代码确定。
 * 对应写入已知版本，防止两端同时推进。
 * 当前为空时拒绝构造不存在的端点。
 */
function target(action: string) {
  if (!session.value || !current.value) throw new Error('当前没有可操作的训练题')
  return `training/sessions/${session.value.id}/items/${current.value.id}/${action}`
}

/**
 * 回忆文字明确保存。
 * 揭晓和提示前会自动提交已有输入，
 * 因此刷新或遇到网络失败时，
 * 不会丢失已经成功保存的回忆。
 *
 * 保存前比较输入与服务端已持久值。
 * 没有编辑时无需推进题目版本。
 * 有变化才发送正文和原版本。
 * 服务器成功后带回新题目版本。
 * 下一次动作必须使用这个新版本。
 * 揭晓后文本保留供用户对照答案。
 */
async function saveRecall() {
  if (!current.value || recall.value === current.value.recall) return
  apply(await api<Session>(target('recall'), 'PUT', { text: recall.value, version: current.value.version }))
}

/**
 * 获取提示或揭晓先持久化用户已经输入的回忆。
 * 跳过允许放弃并继续；
 * 题目快照失效时仅跳过，
 * 不尝试保存旧文本。
 *
 * 三种操作都会返回完整会话视图。
 * 提示需要记录使用与否再公开。
 * 揭晓需要重新拿最新可显示内容。
 * 首次稍后操作可能返回另一道题。
 * 再次遇到同题仍沿用提示与回忆记录。
 * 跳过已失效题不尝试提交旧卡片正文。
 */
async function action(kind: 'hint' | 'reveal' | 'skip') {
  if (!current.value?.reveal && !current.value?.stale) await saveRecall()
  if (!current.value) return
  apply(await api<Session>(target(kind), 'POST', { version: current.value.version }))
}

/** 保存后列表刷新和效果分析都会读取同一条实践记录。 */
/**
 * 实践不是给问题打分。
 * 文章可以在揭晓后补充或编辑。
 * 服务端每题只保留一条有效实践。
 * 重复保存会更新该记录。
 * 无需写入知识卡配置或改写参考答案。
 * 返回后的内容设置为下次比较基准。
 */
async function savePractice() {
  if (!current.value) return
  apply(await api<Session>(target('practice'), 'PUT', { text: practice.value, version: current.value.version }))
  message.value = '实践已保存。'
}

/**
 * 未保存实践先由用户决定是否保存，
 * 避免评分后题目立即前进。
 * 幂等键变更由题目、版本和本次等级共同决定。
 * 若成功响应丢失，
 * 再提交相同等级会收到原评分结果。
 *
 * 等级代表用户自己判定的回忆质量。
 * 界面不直接计算将来安排。
 * 把当前题和版本放进请求签名。
 * 用户切换等级即表达不同的请求。
 * 网络失败时签名保留在该页。
 * 服务端回放保证不会重复提交。
 * 成功后再查询渲染最新会话状态。
 * 本题的未保存实践不能静默丢弃。
 * 历史收据里的进度可能早于当前队列。
 * 所以用独立会话查询更新页面。
 */
async function grade(rating: Rating) {
  if (!session.value || !current.value) return
  if (practice.value !== (current.value.reveal?.practice ?? '')) {
    throw new Error('请先保存或撤销未保存的实践，再评分。')
  }
  const signature = `${current.value.id}/${current.value.version}/${rating}`
  if (lastGrade?.input !== signature) lastGrade = { input: signature, key: commandKey() }
  // 评分收据先于后续会话刷新返回，提示真正提交成功的时间。
  // 如果后续读取失败，仍让用户知道评分已写入并保留同一重试键。
  const result = await api<{ nextDueAt: string }>(target('grade'), 'POST',
    { rating, version: current.value.version }, lastGrade.key)
  // 使用当前设备的本地时间格式展示服务端安排的准确时点。
  const due = new Date(result.nextDueAt).toLocaleString('zh-CN', { dateStyle: 'medium', timeStyle: 'short' })
  // 说明单张卡的下次到期时间，即使本轮还有其他待答题也不混淆。
  message.value = `评分已保存。这张卡将在 ${due} 到期复习。`
  const refreshed = await api<Session>(`training/sessions/${session.value.id}`)
  apply(refreshed)
  lastGrade = undefined
  plan.value = await api<Plan>('training/plan')
}

/**
 * 结束只将未完成题标记为跳过，
 * 退出前提示当前操作范围。
 */
/**
 * 停止训练与跳过当前一题不同。
 * 提醒用户此操作作用于整轮队列。
 * 服务标记结束并保留所有已成功评分。
 * 结束态可以在该会话地址继续查看。
 * 另开训练仍需按最新实际额度选卡。
 */
async function end() {
  if (!session.value || !window.confirm('结束本次训练？已提交的评分与实践会保留。')) return
  apply(await api<Session>(`training/sessions/${session.value.id}/end`, 'POST'))
}

/**
 * 新一轮先验证服务端是否已经另有会话，
 * 避免跨设备重复创建。
 */
/**
 * 清掉历史会话参数后读取活动状态。
 * 如果另一设备已创建也会被发现。
 * 保留单卡来源方便用户选择同一目标。
 * 重开轮次不等价于重置某张卡的排期。
 * 训练开始的幂等命令由下一次提交决定。
 */
async function reset() {
  await router.replace({ name: 'review', query: cardId.value ? { card: cardId.value } : {} })
  await load()
}

/**
 * 首次挂载只查询计划及当前会话。
 * 不因页面刷新自动创建训练。
 * 若页面带历史会话参数则恢复该记录。
 * 加载过程统一通过动作锁展示。
 * 明确点击开始之后才请求选卡。
 */
onMounted(() => run(load))
</script>

<template>
  <section class="business-view review-view">
    <header class="view-heading">
      <h1>每日训练</h1>
      <button :disabled="pending" @click="run(load)">刷新会话</button>
    </header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="message" class="notice" role="status">{{ message }}</p>
    <!-- 预览显示真实份额。活动与完成视图不向用户重新创建同一队列。 -->
    <!--
      预览卡片单独展示额度和候选数。
      已学到期指曾经评分且已经超过复习时间的卡片。
      显示的可学新卡同时受库存、新卡限额和总剩余次数约束。
      若另一个窗口完成训练，这些数值可以通过刷新会话更新。
      提交评分后也从同一计划接口重新读取额度。
      尚未学习的卡使用自己的额度。
      关闭页面不会假装已经训练。
      进行中仍显示实际已经消耗多少。
      计划请求失败时不要画出默认份额。
      这样不会误导用户继续发起无效训练。
    -->
    <section v-if="plan" class="panel review-plan">
      <p>今日已训练 {{ plan.graded }} / {{ plan.dailyLimit }} 次 · 新知识 {{ plan.fresh }} / {{ plan.newLimit }}</p>
      <p>已学到期 {{ plan.due }} 张 · 今日可学新卡 {{ Math.min(plan.newCards, plan.remainingNew, plan.remaining) }} 张 · 今日剩余 {{ plan.remaining }} 次</p>
    </section>
    <!--
      首次访问先查是否已有活动会话。
      新建表单只负责收集这一次的选择。
      四个张数是请求的上限。
      真实返回的成员可能会少于这个值。
      单卡入口将张数固定在一。
      是否还有剩余额度来自服务端。
      切换模式不会自己更改队列。
      模式旁的简短说明用于判断当下应该选哪一项。
      如果新卡库存仍在但不可学习，提示区显示额度已用完。
    -->
    <section v-if="!session" class="panel review-panel">
      <h2>{{ cardId ? '单卡训练' : '本次训练设置' }}</h2>
      <form class="editor" @submit.prevent="run(start)">
        <fieldset :disabled="pending">
          <template v-if="!cardId">
            <label>训练模式<select v-model="mode">
              <option value="SMART">{{ modes.SMART }}</option>
              <option value="DUE">{{ modes.DUE }}</option>
              <option value="MIX">{{ modes.MIX }}</option>
            </select></label>
            <p class="view-description">{{ modeGuidance[mode] }}</p>
            <label>本次张数<select v-model.number="limit">
              <option v-for="size in [5, 8, 12, 20]" :key="size" :value="size">{{ size }} 张</option>
            </select></label>
          </template>
          <!--
            没有可开始的模式时说明能做的下一步。
            只有当前无法选到智能训练成员时才出现收集入口。
            加载计划失败时继续保留现有错误反馈和刷新入口。
            单卡入口的具体资格由后端按卡片状态校验。
          -->
          <p v-if="noTraining" class="next-step">{{ noTraining }}
            <RouterLink v-if="mode === 'SMART' && plan?.remaining && plan.newCards === 0 && !cardId" :to="{ name: 'inbox' }">收集知识</RouterLink>
          </p>
          <button type="submit" class="primary" :disabled="!plan || !!noTraining">开始训练</button>
        </fieldset>
      </form>
    </section>
    <section v-else class="panel review-panel">
      <h2>{{ statuses[session.progress.status] }}</h2>
      <p>{{ modes[session.mode] }} · 已评分 {{ session.progress.graded }} · 跳过 {{ session.progress.skipped }} · 共 {{ session.progress.total }} 张</p>
      <!--
        进度上限用真实冻结的题目数。
        完成度同时包括评分和最终跳过。
        旁边的文案始终把这两种结果分开。
        首次延后不会提前填充进度条。
        天然的进度组件带可访问名称。
        已结束的历史也仍可看到进度。
      -->
      <progress :value="session.progress.graded + session.progress.skipped" :max="session.progress.total" aria-label="训练进度"></progress>
      <!-- 旧快照仍可跳过或结束；不显示被改动后的新答案。 -->
      <!--
        只有活动中的队首可以继续写入。
        如果版本变化只提供离开旧题的办法。
        当前题可为空，历史视图不会误读。
        切换情况下不沿用上一张卡图片。
        卡片编辑在卡库完成，不混入训练参数。
        旧题提示给出跳过或结束两条路径。
      -->
      <div v-if="active && current" class="review-question">
        <p v-if="current.stale" role="status">这张卡已更新、归档或删除，请跳过该题或结束本次训练。</p>
        <template v-else>
          <p v-if="current.category" class="muted">{{ current.category }}</p>
          <h3>{{ current.question }}</h3>
          <p v-if="!current.reveal" class="view-description">先试着自己回答，可以只在脑中回忆。</p>
          <label v-if="!current.reveal">我的回忆<textarea v-model="recall" rows="3" maxlength="8000" :disabled="pending" /></label>
          <p v-else-if="current.recall" class="review-text">我的回忆 · {{ current.recall }}</p>
          <!--
            提示出现需要服务端确认使用标记。
            完全参考答案不在这里渲染。
            保存回忆可以持久化最近的文字。
            点击提示或揭晓之前也保存已经输入的内容。
            用户可以不用文字直接进行脑内训练。
            提示不会被算作一次有效评分。
          -->
          <p v-if="current.hint && !current.reveal" class="notice">{{ current.hint }}</p>
          <div v-if="!current.reveal" class="action-row">
            <button :disabled="pending || recall === current.recall" @click="run(saveRecall)">保存回忆</button>
            <button :disabled="pending || current.hintUsed" @click="run(() => action('hint'))">给我提示</button>
            <button class="primary" :disabled="pending" @click="run(() => action('reveal'))">揭晓答案</button>
          </div>
          <!--
            这块只在揭晓投影存在时创建。
            同时展示真实成品的答案和联想。
            图片 URL 从站内前缀拼接。
            如果没有图片就留空该可选区域。
            用户仍可查看之前填写的回忆。
            已经保存的实践可能为空。
            未保存的编辑可以在本题撤销。
            实际评分由下方四个等级发起。
          -->
          <div v-else class="review-answer">
            <h4>参考答案</h4><p class="review-text">{{ current.reveal.answer }}</p>
            <p v-if="current.reveal.mnemonic" class="review-text">{{ current.reveal.mnemonic }}</p>
            <div v-if="current.reveal.imageId" class="asset-preview">
              <img :src="apiUrl(`assets/${current.reveal.imageId}/content`).href" alt="知识联想图" />
            </div>
            <p v-if="current.reveal.practiceScene" class="review-text">{{ current.reveal.practiceScene }}</p>
            <label>应用实践（选填）<textarea v-model="practice" rows="2" maxlength="8000" :disabled="pending" /></label>
            <div class="action-row">
              <button :disabled="pending || !practice.trim() || practice === current.reveal.practice" @click="run(savePractice)">保存实践</button>
              <button v-if="practice !== current.reveal.practice" @click="practice = current.reveal.practice" :disabled="pending">撤销未保存实践</button>
            </div>
            <h4>给自己的回忆评分</h4>
            <!--
              使用提示不影响提交等级，但该题会从独立回忆统计分母中排除。
              评分前继续保留参考答案，方便对照揭晓前的实际回忆。
              说明文字通过描述属性补充按钮，旧自动化仍可按等级名访问。
              用户自行打分，空回忆文本也可以完成脑内练习。
            -->
            <p class="view-description">按揭晓前的回忆打分，系统会据此安排下一次复习。</p>
            <p v-if="current.hintUsed" class="view-description">这次使用了提示，评分仍会更新排期。</p>
            <!--
              同屏安排四个等级便于比较。
              手机保持两行两列，避免小触控区。
              评分按钮在当前请求进行时停用。
              页面不会为按钮反馈自行推算排期。
              等级到库的映射由后端处理。
              评分成功后从会话接口取得下一题。
            -->
            <div class="rating-grid">
              <button v-for="(label, value) in ratings" :key="value" :aria-label="label" :aria-describedby="'rating-' + value"
                :disabled="pending" @click="run(() => grade(value))">
                {{ label }}<small :id="'rating-' + value">{{ ratingGuidance[value] }}</small>
              </button>
            </div>
          </div>
        </template>
        <div class="action-row">
          <button :disabled="pending" @click="run(() => action('skip'))">{{ current.skipCount ? '跳过本题' : '稍后再做' }}</button>
          <button :disabled="pending" @click="run(end)">结束训练</button>
        </div>
      </div>
      <!--
        已结束包括自然完成和手工结束。
        也可能是旧自然日会话自动过期。
        终态不再显示一组可写题目。
        重新开始前会检查最新份额。
        分析入口只读取已经提交的事实。
      -->
      <div v-else class="action-row">
        <button v-if="!active" :disabled="pending" @click="run(reset)">返回训练设置</button>
        <RouterLink :to="{ name: 'insights' }">查看复习分析</RouterLink>
      </div>
    </section>
  </section>
</template>
