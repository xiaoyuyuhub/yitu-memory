<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { api } from '../api/business'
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
    await open(id)
    await router.replace({ name: 'library', query: { ...route.query, card: id } })
  })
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
  const card = await api<Card>(`cards/${selected.value.id}`, 'PUT', {
    version: selected.value.version, original: original.value, allowAi: allowAi.value,
    content: content.value, resetSchedule: resetSchedule.value,
  })
  apply(card)
  await load(cards.value.page)
  message.value = '知识卡已保存。'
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
  if (typeof route.query.card === 'string') await open(route.query.card)
}))
</script>

<template>
  <section class="business-view">
    <header class="view-heading"><h1>知识卡库</h1><RouterLink :to="{ name: 'inbox' }">收集新知识</RouterLink></header>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="message" class="notice" role="status">{{ message }}</p>
    <div class="business-columns">
      <section class="panel">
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
          列表行只预览名称和类型。
          较长标题可在窄屏换行。
          选择时才请求实际答案和排期。
        -->
        <ul class="record-list">
          <li v-for="card in cards.items" :key="card.id">
            <button :disabled="pending || uploading" :aria-pressed="selected?.id === card.id" @click="select(card.id)">
              <strong>{{ card.title }}</strong><small>{{ memoryTypes[card.memoryType] }}</small>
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
      <section v-if="selected && content" class="panel">
        <div class="action-row">
          <h2>知识卡详情</h2>
          <RouterLink v-if="!selected.archived" :to="{ name: 'review', query: { card: selected.id } }">单卡训练</RouterLink>
        </div>
        <p class="muted">下次到期 {{ new Date(selected.dueAt).toLocaleString('zh-CN') }} · {{ selected.archived ? '已归档' : '使用中' }}</p>
        <!--
          成品卡原文与源笔记分开维护。
          图片上传入口和草稿沿用同一套字段。
          谨慎显示排期重置选项，默认不选。
          归档按钮与主保存按钮各自提交。
          内容未保存时允许先撤销。
        -->
        <form class="editor" @submit.prevent="run(save)">
          <!--
            提交期间表单不可编辑。
            接口回包返回最新版本后控件才恢复。
            撤销只重建本地编辑副本，不写数据库。
            归档只针对已保存内容。
          -->
          <fieldset :disabled="pending">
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
          :allowed="selected.allowAi" :image-id="selected.visualAssetId" :dirty="Boolean(dirty || uploading || pending)"
          @open-result="run(() => open(selected!.id))" />
        <CardHistory :key="selected.id" :id="selected.id" />
      </section>
      <section v-else class="panel"><p class="muted">选择一张卡查看原文、答案和联想。</p></section>
    </div>
  </section>
</template>
