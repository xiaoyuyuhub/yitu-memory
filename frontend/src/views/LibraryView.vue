<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import { ApiError, api, apiUrl } from '../api/business'
/**
 * 联想图片面板工作在成品的编辑版本上。
 * 成品问答表单与图像任务互相独立。
 * 若表单还有未保存内容则先提示。
 * 打开生成结果需要用户主动刷新对象。
 * 这让后台处理不会悄悄丢掉本地编辑。
 */
import AiPanel from '../ai/AiPanel.vue'
import CardHistory from '../review/CardHistory.vue'
import ContentFields from '../knowledge/ContentFields.vue'
import { compareCard, describeField, mergeCard } from '../knowledge/cardComparison'
import { contentFrom, memoryTypes } from '../knowledge/types'
import type { Card, Content, Page } from '../knowledge/types'
import { useAction } from '../common/useAction'

/**
 * 卡库列表与正在编辑的成品分别保存。
 * 筛选不会改写成品表单，
 * 保存或归档后以接口回包更新版本。
 * 切换到已归档筛选可重新启用原卡和对应排期。
 *
 * 列表关注可浏览的记录，不拥有表单内容。
 * 筛选按归档、类型和文字请求服务器。
 * 操作版本存在详情对象中。
 * 加载失败时保留此前已展示的列表。
 * 新的详情响应才会替换编辑副本。
 * 搜索完成不清空正在编辑的卡片。
 * 归档后可在已归档范围再次打开同一个 ID。
 * 当前页记录是最终成品，不是原文或草稿。
 */
const { pending, error, message, run } = useAction()
const route = useRoute()
const router = useRouter()
const cards = ref<Page<Card>>({ items: [], page: 1, hasMore: false })
/**
 * 卡片尚未选中时不显示空编辑表单。
 * 会话可在同一页切换多张知识卡。
 * 只在真正选中新的成品时构造字段。
 * 被归档的卡仍然可被 ID 直接打开。
 * 通过其状态可以恢复到使用中筛选。
 */
const selected = ref<Card>()
const content = ref<Content>()
const original = ref('')
const allowAi = ref(true)
const resetSchedule = ref(false)
const uploading = ref(false)
const query = ref('')
const type = ref('')
const archived = ref(false)
/**
 * 布局在窄屏上只展示一栏。
 * 保存进入详情前的列表位置，返回时恢复之前的浏览上下文。
 * 宽屏沿用同一详情组件并排显示列表。
 */
const listScroll = ref(0)
const detailHeading = ref<HTMLElement>()
const libraryList = ref<HTMLElement>()

/**
 * 发生版本冲突时保留本地表单与打开时的快照。
 * 只额外读取一份最新卡片，以区分本地和远端各自改动的字段。
 * 采用本地改动时只覆盖本次确切改过的字段。
 * 用户确认合并后先回到编辑表单，再决定是否保存。
 */
const latest = ref<Card>()
/**
 * 对照由三个版本即时生成，
 * 不保存一份可能落后的第四个表单。
 * 只要离开详情或切换卡片，冲突快照一并清掉。
 * 本地正文和关联素材作为同一次编辑比较。
 * 排期重置是独立的一次性动作，不参与正文字段选择。
 */
const comparison = computed(() => selected.value && content.value && latest.value
  ? compareCard(selected.value, { ...content.value, original: original.value, allowAi: allowAi.value }, latest.value)
  : [])

/**
 * 路由切换和横向换卡统一保护未保存的原文及问答。
 * 这包含已经上传但尚未绑定的图片 ID。
 *
 * 归档、翻页、退出各自有独立语义。
 * 切换到另一张卡会丢弃当前编辑副本。
 * 因此副本和后端快照差异必须被识别。
 * 是否重置排期也纳入差异判断。
 * 用户可撤销未保存编辑后选择归档。
 * 归档并不隐式提交其他字段。
 * 浏览器只是快速提示，版本仍由后端校验。
 */
const dirty = computed(() => selected.value && (original.value !== selected.value.original ||
  allowAi.value !== selected.value.allowAi || resetSchedule.value ||
  JSON.stringify(content.value) !== JSON.stringify(contentFrom(selected.value))))

/**
 * 在保存期间等待服务端完成。
 * 未保存内容在路由变动前提示。
 * 即使用户从另一处导航也遵守这一规则。
 * 认证注销允许清理整个页面状态。
 * 业务保护不能让已注销用户留在受保护页。
 */
function canLeave() {
  if (pending.value || uploading.value) return false
  return !dirty.value || window.confirm('有未保存内容，继续离开？')
}
onBeforeRouteLeave((target) => target.name === 'login' || canLeave())

/**
 * 查询参数记录用户打开的正文，
 * 允许刷新和直接分享同应用链接。
 *
 * 点击卡片先读取权限限定下的详情。
 * 详情成功后更新查询参数。
 * 若请求失败不会用不存在的 ID 替换地址。
 * 查询参数不会作为资源 URL 直接执行。
 * 服务器仍按会话范围读取这一张卡。
 */
function select(id: string) {
  if (!canLeave()) return
  return run(async () => {
    // 在详情替换布局前记录列表可见位置。
    listScroll.value = window.scrollY
    await open(id)
    await router.replace({ name: 'library', query: { ...route.query, card: id } })
    await focusDetail()
  })
}

/**
 * 触摸屏打开详情后把阅读起点移动到标题。
 * 桌面的并排方式保留当前位置。
 * 读屏用户可在窄屏直接听到新区域名称。
 */
async function focusDetail() {
  // 与单列样式采用同一个断点，桌面仍可浏览左栏而不改变页面滚动。
  if (!window.matchMedia('(max-width: 900px)').matches) return
  await nextTick()
  window.scrollTo(0, 0)
  detailHeading.value?.focus({ preventScroll: true })
}

/**
 * 关闭详情保留列表筛选及滚动位置。
 * 焦点回到之前选中的卡，方便继续向下选择。
 * 如果卡片已经不在列表，焦点返回筛选区附近。
 */
async function backToList() {
  if (!canLeave()) return
  const card = selected.value?.id
  /**
   * 列表一直保持挂载，只用 CSS 隐藏。
   * 搜索词、当前页码和筛选因此由原组件继续持有。
   * 路由清掉深链接后，刷新会停留在列表入口。
   * 如果打开的是深链接，缺省返回位置是列表开头。
   */
  await run(async () => {
    selected.value = undefined
    content.value = undefined
    latest.value = undefined
    await router.replace({ name: 'library', query: { ...route.query, card: undefined } })
  })
  // 等待动作锁解除，目标按钮重新可聚焦后再恢复浏览位置。
  await nextTick()
  window.scrollTo(0, listScroll.value)
  const button = libraryList.value?.querySelector<HTMLButtonElement>(`[data-card-id="${card}"]`)
  // 筛选后的列表可能已移除该卡，此时回到列表面板仍可继续使用键盘。
  const focusTarget = button ?? libraryList.value
  focusTarget?.focus({ preventScroll: true })
}

/**
 * 读取完整详情，
 * 也支持从收集箱的卡片引用直接定位。
 *
 * 详情提供完整问答不是列表上的简短摘要。
 * 表单与详情绑定期间不接受其他卡片的回包。
 * 现有图片从资源接口单独传输而不在 JSON 嵌入。
 * 当用户取消选择时不覆盖已经输入的内容。
 */
async function open(id: string) {
  apply(await api<Card>(`cards/${id}`))
}

/**
 * 只将可写字段复制成表单，
 * 版本交给后续提交使用。
 *
 * 把服务器版本保留在只读快照。
 * 为表单复制独立字段避免修改列表。
 * 原文可在成品编辑中独立调整。
 * 重置排期的勾选只针对当前保存。
 * 回包成功时清除这次的一次性选项。
 * 后续保存再次勾选才会启动新学习周期。
 */
function apply(card: Card) {
  latest.value = undefined
  selected.value = card
  content.value = contentFrom(card)
  original.value = card.original
  allowAi.value = card.allowAi
  resetSchedule.value = false
}

/**
 * 传递用户的明确筛选，
 * 页码与下一页状态读服务器返回。
 *
 * 按关键词查询时保留用户选择的记忆类型。
 * 归档范围作为布尔值传输，不靠前端自行判断。
 * 翻页后只改变列表，成品表单仍持有当前版本。
 * 页面可以显示没有符合条件的状态。
 * 当前代码不读取或拼装全部卡片到一个数组。
 */
async function load(page = 1) {
  const filters = new URLSearchParams({ q: query.value, archived: String(archived.value), page: String(page) })
  if (type.value) filters.set('type', type.value)
  cards.value = await api<Page<Card>>(`cards?${filters}`)
}

/** 保存成品以及可能随改动明确选择的排期重置。 */
/**
 * 保存时传回原来的版本字符串。
 * 类型和问答由后端进行业务校验。
 * 图片空值表示明确解绑。
 * 原来的资源文件仍可由其他卡片引用。
 * 更新成功以后再更新列表摘要。
 */
async function save() {
  if (!selected.value || !content.value) return
  /**
   * 发送前读取最后接受的版本。
   * 接口返回冲突时保留选中卡对象作为旧基准。
   * 再次读取只能更新对照区域，不能刷新编辑输入。
   * 鉴权或校验失败交由统一提示，原表单仍可处理。
   * 成功时由服务端回包重建基准和表单。
   */
  const id = selected.value.id
  try {
    const saved = await api<Card>(`cards/${id}`, 'PUT', {
      version: selected.value.version, original: original.value, allowAi: allowAi.value,
      content: content.value, resetSchedule: resetSchedule.value,
    })
    apply(saved)
  } catch (cause) {
    if (!(cause instanceof ApiError) || cause.status !== 409) throw cause
    // 只在版本竞争时读最新卡片；查询失败仍保留用户输入。
    latest.value = await api<Card>(`cards/${id}`)
    return
  }
  await load(cards.value.page)
  message.value = '知识卡已保存。'
}

/**
 * 两种决策都先以最新版本为基准。
 * 有重叠时沿用用户已经看过的本地值。
 * 远端独有的改动直接保留。
 * 手动重置排期仍是用户的一次性选择。
 */
function resolveConflict(keepMine: boolean) {
  const remote = latest.value
  if (!remote) return
  /**
   * 应用最新卡片会清除比较引用，先保存本次决策需要的差异和排期选项。
   * 合并只更新表单，可以撤销至刚拿到的最新版。
   * 另一个请求仍可能比下一次提交早，因此再次保存仍带版本。
   * 用户放弃本地输入时，一并清除先前勾选的排期重置。
   */
  const changes = comparison.value
  const reset = resetSchedule.value
  apply(remote)
  if (keepMine && content.value) {
    const { original: mergedOriginal, allowAi: mergedAi, ...mergedContent } = mergeCard(
      { ...content.value, original: original.value, allowAi: allowAi.value }, changes,
    )
    original.value = mergedOriginal
    allowAi.value = mergedAi
    content.value = mergedContent
    resetSchedule.value = reset
  }
  message.value = keepMine ? '已合并到最新版本。请检查，再保存知识卡。' : '已载入最新版本。'
}

/**
 * 归档保留数据，重新启用后继续沿用排期。
 * 更新有版本保护，
 * 避免另一浏览器的成品编辑被旧视图覆盖。
 *
 * 先确认输入是否已经全部保存。
 * 归档只改变活跃状态，不丢失内容。
 * 重新启用恢复此前保留的内容与排期。
 * 接口返回的新版本适用于下一个动作。
 * 过滤条件不因本次归档而自动改变。
 */
async function archive() {
  const card = selected.value
  if (!card) return
  if (dirty.value) throw new Error('请先保存或撤销编辑，再修改归档状态。')
  if (!card.archived && !window.confirm('归档这张知识卡？原内容和排期将保留。')) return
  const next = await api<Card>(`cards/${card.id}/archive`, 'PUT', {
    archived: !card.archived, version: card.version,
  })
  apply(next)
  await load(cards.value.page)
  message.value = next.archived ? '知识卡已归档。' : '知识卡已重新启用。'
}

/**
 * 以服务端的成品版本删除，并等待操作完成再清理详情。
 * 确认弹窗使用可聚焦的组件，让键盘用户能取消或确认。
 * 对话框文字同时解释复习、原文和宫殿三个可见的影响。
 * 有未保存改动时先请用户保存或撤销，避免误丢正在编辑的内容。
 * 删除成功后主动清掉地址中的卡片 ID，以免刷新时重新访问旧详情。
 * 搜索末页只剩本卡时允许回到上一页。
 * 如果列表更新失败，界面仍保留已删除的提示，且旧记录不会重新出现。
 */
async function removeCard() {
  const card = selected.value
  if (!card) return
  if (dirty.value) throw new Error('请先保存或撤销编辑，再删除知识卡。')
  /**
   * 对话框通过纯文本显示标题，即使标题包含尖括号也只是文字。
   * 不允许点击遮罩触发操作，关闭按钮和 Escape 均按取消处理。
   * 取消仅关闭提示框，详情和地址仍停留在同一张卡。
   * 使用页面动作锁覆盖确认和提交，避免同一窗口弹出多个对话框。
   */
  const confirmed = await ElMessageBox.confirm(
    '删除后，卡片将从卡库和复习中移除。原文和已完成的学习记录会保留，宫殿摆件将解除关联。删除后无法在卡库恢复。',
    `删除「${card.title}」？`,
    { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消',
      customClass: 'card-delete-dialog', confirmButtonClass: 'card-delete-confirm',
      autofocus: false, closeOnClickModal: false },
  ).then(() => true, () => false)
  if (!confirmed) return

  // 将刚确认的版本原样提交，拒绝删除其他窗口刚更新的内容。
  const version = new URLSearchParams({ version: card.version })
  await api<void>(`cards/${card.id}?${version}`, 'DELETE')
  /**
   * 删除成功后不再持有这张卡的编辑副本。
   * 历史和 AI 组件随详情一起卸载。
   * 立即从当前列表剔除并显示结果。
   * 刷新筛选时服务端可能因另一窗口编辑而返回不同的分页。
   */
  selected.value = undefined
  content.value = undefined
  cards.value = { ...cards.value, items: cards.value.items.filter((item) => item.id !== card.id) }
  message.value = '知识卡已删除。'
  await router.replace({ name: 'library', query: { ...route.query, card: undefined } })
  // 上一页仍按当前搜索和筛选条件读取，不把删除动作变成重置搜索。
  // 第一页为空时继续读取第一页，显示当前筛选的空态。
  // 页面仍有卡片时保留原页，方便连续整理同一批资料。
  // 统一的请求错误提示会说明列表是否重新读取失败。
  await load(cards.value.items.length ? cards.value.page : Math.max(1, cards.value.page - 1))
}

/**
 * 直开地址仍不能跳过服务端鉴权，
 * ID 仅用于精确查询。
 *
 * 来源可能是侧栏或刚确认的收集箱记录。
 * 卡片参数单独读取所以不受第一页布局限制。
 * 加载列表后才读取有明确 ID 的详情。
 * 显示错误不应把地址栏参数改成另一张卡。
 */
onMounted(() => run(async () => {
  await load()
  if (typeof route.query.card === 'string') {
    await open(route.query.card)
    await focusDetail()
  }
}))
</script>

<template>
  <section class="business-view library-view">
    <header class="view-heading"><h1>知识卡库</h1><RouterLink class="view-action" :to="{ name: 'inbox' }">收集新知识</RouterLink></header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="message" class="notice" role="status">{{ message }}</p>
    <div class="business-columns" :class="{ 'knowledge-selected': !!selected }">
      <section ref="libraryList" class="panel knowledge-list-panel" tabindex="-1">
        <!--
          按类型和归档筛选保持彼此独立。
          列表展示的短标题不是完整卡片内容。
          查询限制由后端统一执行。
          窄屏下点击卡片后仍可继续向下查看详情。
        -->
        <form class="filters" @submit.prevent="run(() => load())">
          <label>搜索知识卡<input v-model="query" type="search" maxlength="200" /></label>
          <label>按记忆类型筛选<select v-model="type">
            <option value="">全部类型</option>
            <option v-for="(label, id) in memoryTypes" :key="id" :value="id">{{ label }}</option>
          </select></label>
          <label>显示范围<select v-model="archived"><option :value="false">使用中</option><option :value="true">已归档</option></select></label>
          <button :disabled="pending" type="submit">搜索</button>
        </form>
        <p v-if="!cards.items.length" class="muted">没有符合条件的知识卡。</p>
        <!--
          每条卡由稳定 ID 作为列表 key。
          列表行只预览标题、类型和用户分类。
          较长标题和分类可在窄屏换行。
          选择时才请求实际答案和排期。
          使用按钮保留回车和空格选择的行为。
          选中态由详情 ID 决定，搜索不会隐式选卡。
          类型色调辅助浏览，中文类型仍是主要识别信息。
        -->
        <ul class="record-list knowledge-list">
          <li v-for="card in cards.items" :key="card.id">
            <button :data-card-id="card.id" :disabled="pending || uploading" :aria-pressed="selected?.id === card.id" @click="select(card.id)">
              <!-- 分类与类型各自显示，长分类允许随可用宽度换行。 -->
              <span class="knowledge-card-title">{{ card.title }}</span>
              <span class="knowledge-card-meta">
                <small class="knowledge-type" :data-type="card.memoryType">{{ memoryTypes[card.memoryType] }}</small>
                <small v-if="card.category" class="knowledge-category">{{ card.category }}</small>
              </span>
            </button>
          </li>
        </ul>
        <div class="action-row">
          <button :disabled="pending || cards.page <= 1" @click="run(() => load(cards.page - 1))">上一页</button>
          <span>第 {{ cards.page }} 页</span>
          <button :disabled="pending || !cards.hasMore" @click="run(() => load(cards.page + 1))">下一页</button>
        </div>
      </section>
      <!-- 成品详情直接显示数据库排期；表单动作仅依赖这里持有的版本。 -->
      <section v-if="selected && content" class="panel knowledge-detail-panel">
        <!--
          移动端把关闭详情放在首屏，筛选仍由后方列表持有。
          桌面可以直接换卡，移动端先明确返回。
          返回时仍通过未保存检查，避免误触丢失输入。
          标题接受程序聚焦但不进入普通 Tab 顺序。
          清除卡片后列表显示原搜索结果。
        -->
        <button class="mobile-library-back" type="button" :disabled="pending" @click="backToList">返回卡库</button>
        <div class="action-row knowledge-detail-heading">
          <h2 ref="detailHeading" tabindex="-1">知识卡详情</h2>
          <RouterLink v-if="!selected.archived" class="view-action" :to="{ name: 'review', query: { card: selected.id } }">单卡训练</RouterLink>
        </div>
        <!-- 归档后保留排期；状态单独显示以免与到期日期混淆。 -->
        <p class="knowledge-schedule">
          <span class="knowledge-state">{{ selected.archived ? '已归档' : '使用中' }}</span>
          <span>下次到期 {{ new Date(selected.dueAt).toLocaleString('zh-CN') }}</span>
        </p>
        <!--
          成品卡原文与源笔记分开维护。
          图片上传入口和草稿沿用同一套字段。
          谨慎显示排期重置选项，默认不选。
          归档按钮与主保存按钮各自提交。
          内容未保存时允许先撤销。
        -->
        <section v-if="latest" class="card-conflict" aria-labelledby="card-conflict-title">
          <h3 id="card-conflict-title">这张卡在其他窗口有更新</h3>
          <p>对照差异后选择。保留我的改动会把你改过的字段放到最新版本上，保存前还能检查。</p>
          <!--
            比较仅列出一方发生变化的字段，避免大表单重复展示整页。
            默认展开这些差异，较长正文也可逐项收起。
            文本字段使用插值并保留原有换行。
            素材预览复用认证资源接口和当前部署前缀。
            一方清空素材时仍显示空值，以便识别解绑操作。
            因图像回写等原因冲突时，也可以仅出现素材字段。
            对照期间停用表单，动作聚焦于选择合并策略。
            合并只改本地编辑，沿用下方主按钮提交真实版本。
          -->
          <details v-for="row in comparison" :key="row.field" open>
            <summary>{{ row.label }}</summary>
            <dl>
              <!--
                图片也参与冲突判断，展示实际缩略图便于识别。
                两列采用同一格式化规则，空值不会显示为 UUID。
                仅在双方有任意变化时显示这行。
                手机按本地、最新版本的顺序纵向排列。
              -->
              <div v-for="side in [{ label: '我的编辑', value: row.mine }, { label: '最新版本', value: row.remote }]" :key="side.label">
                <dt>{{ side.label }}</dt>
                <dd v-if="row.field === 'visualAssetId' && typeof side.value === 'string' && side.value">
                  <img :src="apiUrl(`assets/${side.value}/content`).href" :alt="`${side.label}的联想图`" />
                </dd>
                <dd v-else>{{ describeField(row.field, side.value) }}</dd>
              </div>
            </dl>
          </details>
          <div class="action-row">
            <button type="button" @click="resolveConflict(false)">放弃我的改动并载入最新版本</button>
            <button class="primary" type="button" @click="resolveConflict(true)">保留我的改动</button>
          </div>
        </section>
        <form class="editor" @submit.prevent="run(save)">
          <!--
            提交期间表单不可编辑。
            接口回包返回最新版本后控件才恢复。
            撤销只重建本地编辑副本，不写数据库。
            归档只针对已保存内容。
          -->
          <fieldset :disabled="pending || !!latest">
            <label>卡片原始内容<textarea v-model="original" required maxlength="20000" rows="4" /></label>
            <ContentFields v-model="content" v-model:uploading="uploading" required-text />
            <label class="check"><input v-model="allowAi" type="checkbox" />允许日后手动发起 AI 加工</label>
            <label class="check"><input v-model="resetSchedule" type="checkbox" />为本次编辑重置复习排期</label>
            <div class="action-row">
              <button class="primary" :disabled="uploading" type="submit">保存知识卡</button>
              <button v-if="dirty" :disabled="uploading" type="button" @click="apply(selected)">撤销未保存编辑</button>
              <button :disabled="uploading" type="button" @click="run(archive)">{{ selected.archived ? '重新启用' : '归档知识卡' }}</button>
            </div>
          </fieldset>
        </form>
        <!-- 卡片图形变更和普通编辑分别比较同一个持久版本。 -->
        <AiPanel v-if="!selected.archived" target="CARD" :id="selected.id" :version="selected.version"
          :allowed="selected.allowAi" :image-id="selected.visualAssetId" :dirty="Boolean(dirty || uploading || pending || latest)"
          @open-result="run(() => open(selected!.id))" />
        <CardHistory :key="selected.id" :id="selected.id" />
        <!--
          删除单独放在详情底部，和常用保存、归档动作分开。
          归档卡也可以从这里删除。
          上传完成前禁止删除，避免留下正在提交的资源引用。
          确认后发出独立请求，不触发编辑表单提交。
          当前编辑有未保存内容时仍显示入口，以便提供明确的处理提示。
        -->
        <div class="knowledge-delete">
          <button class="danger" type="button" :disabled="pending || uploading || !!latest" @click="run(removeCard)">删除知识卡</button>
        </div>
      </section>
      <section v-else class="panel knowledge-placeholder"><p class="muted">选择一张卡查看原文、答案和联想。</p></section>
    </div>
  </section>
</template>
