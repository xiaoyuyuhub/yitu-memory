<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { RouterLink, onBeforeRouteLeave, useRoute, useRouter } from 'vue-router'
import { api, commandKey } from '../api/business'
import AiPanel from '../ai/AiPanel.vue'
import ContentFields from '../knowledge/ContentFields.vue'
import { contentFrom, memoryTypes, noteStatuses } from '../knowledge/types'
import type { Card, Content, Draft, Note, NoteDetail, NoteInput, Page } from '../knowledge/types'
import { useAction } from '../common/useAction'

/**
 * 收集页持有未保存原文、服务端详情和可编辑稿件三个快照。
 * 善后刷新从数据库读已确认 ID，
 * 页面不会因为短暂断网丢弃输入。
 *
 * 收集页的输入分为列表筛选与原文表单。
 * 筛选状态影响服务端搜索结果。
 * 它不直接引用当前记录的字段。
 * 列表只显示服务已经持久化的数据。
 * 用户选中记录后才读取详情。
 * 详情内容包括是否已有归档前的成品入口。
 * 正在输入的草稿通过本地副本比较差异。
 * 浏览器刷新后读取的仍是最后一次保存。
 * 因此页面需要在切换前处理未保存状态。
 * 资源上传即使成功也只是完成独立保存。
 * 要让图片出现在草稿中仍须保存业务表单。
 */
const { pending, error, message, run } = useAction()
const list = ref<Page<Note>>({ items: [], page: 1, hasMore: false })
const query = ref('')
const status = ref('')
const active = ref<NoteDetail>()
const form = ref<NoteInput>(blankNote())
const draft = ref<Draft>()
const content = ref<Content>()
const uploading = ref(false)
// 新建或重新制卡时将阅读起点交给稿件标题，刷新保留浏览器默认位置。
const draftHeading = ref<HTMLElement>()
/**
 * 创建原文和确认稿件是两个独立命令。
 * 前者随新建表单的生命周期推进。
 * 后者随某一版已保存稿件推进。
 * 重新打开一条笔记也会得到新的当前上下文。
 * 同一未完成命令重试沿用当前键。
 */
let createKey = commandKey()
let confirmKey = commandKey()
/**
 * 发布不同内容时不能沿用本次已保存版本。
 * 原标题、正文、类型和权限一起比较。
 * 干净快照重建时同步更新比较基点。
 * 草稿使用自己的已保存 DTO 作为基点。
 * 图片 ID 的替换同样会产生未保存变化。
 * 跳入已确认笔记后不会再保留可编辑草稿。
 */
const savedNote = ref(JSON.stringify(blankNote()))
const noteDirty = computed(() => JSON.stringify(form.value) !== savedNote.value)
/**
 * 草稿比较不使用标题里的自动回显。
 * 始终用服务器回包经过的同一字段投影。
 * 这样序列化顺序不会引起误判。
 * 文件上传成功后生成新附件 ID。
 * 它也参与差异检查，避免用户意外离开。
 */
const draftDirty = computed(() => content.value && draft.value &&
  JSON.stringify(content.value) !== JSON.stringify(contentFrom(draft.value)))

/**
 * 离开记录前防止丢失正文或稿件编辑。
 * 上传或保存期间拒绝切换，
 * 避免回包进入另一条记录。
 * 即使没有未保存内容，进行中的事务也应先完成。
 *
 * 动作在途时先让数据库和响应处理完毕。
 * 当前草稿未保存时提示用户是否离开。
 * 这个判断不向服务器写入任何内容。
 * 确认后才会切换页面或选中新记录。
 * 认证退出有单独的导航边界。
 * 业务编辑状态不能阻止清理失效会话。
 */
function canLeave() {
  if (uploading.value || pending.value) return false
  return (!noteDirty.value && !draftDirty.value) || window.confirm('有未保存内容，继续离开？')
}
onBeforeRouteLeave((target) => target.name === 'login' || canLeave())

/**
 * 点击另一条记录时复用同一保护逻辑；
 * 内部保存成功的刷新可以直接读取。
 *
 * 列表的选择状态和保存动作不是同一入口。
 * 该入口先确认是否可以丢弃当前未保存副本。
 * 用户取消时继续留在原记录，输入不被替换。
 * 换到已有笔记要以详情响应覆盖编辑状态。
 * 原编辑稿件即使在另一页也仍由服务器保存。
 */
/**
 * 将已打开笔记写入同一个站内查询参数。
 * 浏览器刷新后可直接恢复进度面板。
 * 更换对象时仍优先处理未保存编辑。
 * 查询值只用来定位用户自己的持久记录。
 * 页面本身不会根据 URL 自动发送模型请求。
 */
function select(id: string) {
  if (canLeave()) return run(async () => {
    await open(id)
    await router.replace({ name: 'inbox', query: { note: id } })
  })
}

function newNote() {
  if (!canLeave()) return
  startNew()
  void router.replace({ name: 'inbox' })
}


/**
 * 新建仅生成浏览器表单，
 * 点击保存以前数据库不发生变化。
 */
function blankNote(): NoteInput {
  return { title: '', original: '', category: '', requestedType: 'AUTO', allowAi: true }
}
/**
 * 新建动作重置表单和稿件的关联。
 * 已有笔记仍留在服务器和当前列表。
 * 新建新命令键使相同原文也可独立保存。
 * 客户端不会填入数据库生成的版本。
 * 已保存快照由创建回包后的详情替换。
 */
function startNew() {
  active.value = undefined
  form.value = blankNote()
  savedNote.value = JSON.stringify(form.value)
  setDraft(undefined)
  createKey = commandKey()
  message.value = ''
  error.value = ''
}

/**
 * 列表筛选组合成已编码的查询参数。
 * 翻页不改写正在输入的原文；
 * 服务端返回额外一行的判断用于控制下一页按钮。
 *
 * 搜索默认从第一页开始。
 * 输入特殊字符由 URLSearchParams 编码。
 * 服务端搜索标题、分类和原文。
 * 状态筛选不在浏览器缓存中过滤。
 * 更新列表不丢弃旁边编辑区的文本。
 */
async function load(page = 1) {
  const params = new URLSearchParams({ q: query.value, page: String(page) })
  if (status.value) params.set('status', status.value)
  list.value = await api<Page<Note>>(`notes?${params}`)
}

/**
 * 详情一次读取源文、稿件和入库结果，
 * 便于跨设备恢复工作。
 *
 * 由详情回包决定源文是否仍可编辑。
 * 原文本身、稿件、成品拥有独立标识。
 * 格式化时跳过不可写状态和更新时间。
 * 已有稿件作为编辑副本的初始内容。
 * 若已入库只展示跳转，不再编辑原文。
 */
async function open(id: string) {
  const detail = await api<NoteDetail>(`notes/${id}`)
  // 原文和新副本使用同一加载动作，草稿版本随这次响应同步更新。
  active.value = detail
  const { title, original, category, requestedType, allowAi } = detail.note
  form.value = { title, original, category, requestedType, allowAi }
  savedNote.value = JSON.stringify(form.value)
  // 成品删除后卡片引用为空，已入库原文仍按其自身状态只读。
  setDraft(detail.note.status === 'CONVERTED' ? undefined : detail.draft ?? undefined)
}

/**
 * 草稿参考数据与编辑副本分开。
 * 确认只使用已保存的版本，
 * 不会把尚未通过保存校验的表单当成入库结果。
 *
 * 数据库稿件变化时，编辑器才替换用于比较的基准。
 * 原文表单继续保留独立的编辑状态。
 * 每次打开或成功保存都会产生对应确认命令的新键。
 * 确认同一保存版本的网络重试保留这个键。
 * 切换成已完成状态会清空稿件工作区。
 */
function setDraft(value: Draft | undefined) {
  draft.value = value
  content.value = value ? contentFrom(value) : undefined
  confirmKey = commandKey()
}

/**
 * 原文保存成功后读取真实详情，
 * 幂等键在重试时保持原值。
 *
 * 新建调用与更新调用共享原文表单。
 * 更新带版本，新建带固定幂等键。
 * 先禁止丢弃已经编辑的草稿。
 * 服务端成功后重新读取关联和版本。
 * 网络中断时仍持有键与本次输入。
 * 仅保存原文不会发出任何模型调用。
 */
async function saveNote() {
  if (draftDirty.value) throw new Error('请先保存草稿，再更新原文。')
  const note = active.value?.note
  const next = note
    ? await api<Note>(`notes/${note.id}`, 'PUT', { ...form.value, version: note.version })
    : await api<Note>('notes', 'POST', form.value, createKey)
  await open(next.id)
  await router.replace({ name: 'inbox', query: { note: next.id } })
  await load(list.value.page)
  message.value = '原文已保存。'
}

/**
 * 仅对已保存原文打开加工，
 * 重复调用恢复同一份服务器稿件。
 *
 * 开始加工要求原文已成功保存。
 * 未保存的原文先保持在编辑区。
 * 重复开始由后台定位原有唯一稿件。
 * 该路径也允许尚未填写训练问答。
 * 空字段状态可回到服务器继续维护。
 */
async function startDraft() {
  if (noteDirty.value) throw new Error('请先保存原文，再开始加工。')
  if (!active.value) return
  const id = active.value.note.id
  await api<Draft>(`notes/${id}/manual-draft`, 'POST')
  await open(id)
  await focusDraft()
  await load(list.value.page)
}

/**
 * 每条原文的重新加工动作独立持有命令键。
 * 请求响应丢失时，重按按钮可恢复同一个副本。
 * 确认创建后才切换页面，旧记录仍可从收集箱查看。
 * 新稿需要用户填写并确认，不会自动入库或调用 AI。
 */
let reworkCommand: { source: string; key: string } | undefined
async function rework() {
  /**
   * 只使用当前原文 ID，服务端判断关联是否已经删除。
   * 复制命令的键独立于普通保存和新稿确认。
   * 请求成功但详情读取失败时仍保留键，以便下一次打开原副本。
   * 完整载入后切换深链接，刷新便恢复在新稿。
   * 列表刷新在最后，读列表失败时也能继续编辑已取得的草稿。
   */
  const source = active.value?.note.id
  if (!source) return
  if (reworkCommand?.source !== source) reworkCommand = { source, key: commandKey() }
  // 这里只收到原文编号，新的草稿内容仍通过正式详情入口装配。
  const copy = await api<Note>(`notes/${source}/rework`, 'POST', undefined, reworkCommand.key)
  await open(copy.id)
  await router.replace({ name: 'inbox', query: { note: copy.id } })
  await focusDraft()
  reworkCommand = undefined
  message.value = '已带入原文。请填写训练问题和参考答案，再确认入库。'
  await load()
}

/**
 * 新工作入口明确移动到需要填写的区域。
 * 新稿视图由异步回包创建，必须等待下一次渲染后才能定位。
 * 聚焦标题后读屏能先读到任务名称，键盘再进入编辑字段。
 * 滚动保留顶部导航空间，手机仍能看到标题。
 */
async function focusDraft() {
  await nextTick()
  draftHeading.value?.focus({ preventScroll: true })
  draftHeading.value?.scrollIntoView({ block: 'start' })
}

/**
 * 保存完成的快照用于下次继续编辑或确认。
 * 如果管理员或其他页面修改了记录，
 * 服务端比较版本并拒绝覆盖。
 *
 * 发送明确的草稿版本与可编辑字段。
 * 保存成功时回包可能规范化空分类。
 * 前端接受返回内容作为新的比较基准。
 * 原文若之前更新，保存时刷新审核关联。
 * 服务端仍在确认时验证当时的原文版本。
 */
async function saveDraft() {
  if (!draft.value || !content.value) return
  const next = await api<Draft>(`drafts/${draft.value.id}`, 'PUT', {
    content: content.value, version: draft.value.version,
  })
  setDraft(next)
  message.value = '草稿已保存。'
}

/**
 * 确认入库由服务器完成事务；
 * 本页只更新返回的正式关联。
 *
 * 先比较两个表单是否仍有未保存变化。
 * 确认仅提交服务端已保存的稿件版本。
 * 同一操作的确认键可安全重放。
 * 后端原子创建成品和初始复习排期。
 * 收到成功后从详情读取卡库关联。
 * 不根据草稿 ID 伪造一个成品 ID。
 */
async function confirmDraft() {
  if (!draft.value || !content.value) return
  if (draftDirty.value || noteDirty.value) {
    throw new Error('请先保存草稿的最新修改，再确认入库。')
  }
  const noteId = draft.value.noteId
  await api<Card>(`drafts/${draft.value.id}/confirm`, 'POST', { version: draft.value.version }, confirmKey)
  await open(noteId)
  await load(list.value.page)
  message.value = '已入库并建立初始复习排期。'
}

/**
 * 删除先由用户确认，
 * 随后比较当前已打开笔记的版本。
 *
 * 确认框明示草稿和源文的关系。
 * 这种删除不作用于已经确认的知识卡。
 * 调用前使用已经加载的数据库版本。
 * 过期版本提示重新加载而不是丢弃新改动。
 * 成功后回到空白录入区并刷新第一页。
 */
async function remove() {
  const note = active.value?.note
  if (!note || !window.confirm('删除这条原文及其未入库加工内容？')) return
  await api<void>(`notes/${note.id}?version=${note.version}`, 'DELETE')
  startNew()
  await router.replace({ name: 'inbox' })
  await load()
  message.value = '原文已删除。'
}

/**
 * 图库链接可以直接恢复关联的已保存原文。
 * 加工结果由用户点击载入，避免覆盖当前尚未提交的输入。
 */
const route = useRoute()
const router = useRouter()
onMounted(() => run(async () => {
  await load()
  if (typeof route.query.note === 'string') await open(route.query.note)
}))
/**
 * 该入口由明确载入结果动作触发。
 * 不会在后台轮询时改变原文表单。
 * 更新后同时重新取得持久列表状态。
 * 生成成功仍需人工确认才能发布。
 * 当前稿件版本也随详情响应重新读取。
 */
function refreshActive(focus = false) {
  const id = active.value?.note.id
  if (id) return run(async () => {
    await open(id)
    // 文字稿就绪后滚动到审核起点，图片更新则保留当前位置。
    if (focus) await focusDraft()
    await load(list.value.page)
  })
}
</script>

<template>
  <section class="business-view">
    <header class="view-heading"><div><h1>收集与 AI 加工</h1><p class="view-description">先保存原文，再把知识整理成可反复练习的卡片。</p></div><button :disabled="pending || uploading" @click="newNote">新建笔记</button></header>
    <!--
      只保留三个实际可操作的阶段，读序与页面主要动作一致。
      未存原文和已保存的待加工原文都属于第一步。
      被删除的成品仍有已入库的历史状态，
      原文中的重新加工入口才会打开新流程。
      选中态只根据持久状态和已加载草稿推断。
    -->
    <ol class="learning-steps" aria-label="制卡步骤">
      <li :aria-current="!draft && active?.note.status !== 'CONVERTED' ? 'step' : undefined">保存原文</li>
      <li :aria-current="draft ? 'step' : undefined">填写问答</li>
      <li :aria-current="active?.note.status === 'CONVERTED' ? 'step' : undefined">确认入库</li>
    </ol>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-if="message" class="notice" role="status">{{ message }}</p>
    <!--
      列表使用真实持久数据。收集和加工独立提交，
      写入在途或文件上传时暂禁切换笔记，避免请求回包改变另一条。
    -->
    <div class="business-columns">
      <div class="panel">
        <!--
          查询与编辑位于不同表单。
          在搜索框回车只刷新当前列表。
          列表空状态仍可在右侧录入新知识。
          窄屏下 CSS 把列表与编辑器改为顺序显示。
        -->
        <form class="filters" @submit.prevent="run(() => load())">
          <label>搜索原文<input v-model="query" maxlength="200" type="search" /></label>
          <label>加工状态<select v-model="status">
            <option value="">全部</option><option value="INBOX">待加工</option>
            <option value="REVIEW_READY">待确认</option><option value="CONVERTED">已入库</option>
          </select></label>
          <button :disabled="pending" type="submit">搜索</button>
        </form>
        <p v-if="!list.items.length" class="muted">没有符合条件的笔记。</p>
        <!--
          条目控件包含标题和持久的状态标签。
          每条使用数据库 ID 作为 Vue key。
          这避免分页后不同记录复用原导航焦点。
          关联数据在选中后由详情接口加载。
        -->
        <ul class="record-list">
          <li v-for="note in list.items" :key="note.id">
            <button :disabled="pending || uploading" :aria-pressed="active?.note.id === note.id" @click="select(note.id)">
              <strong>{{ note.title }}</strong><small>{{ noteStatuses[note.status] }}</small>
            </button>
          </li>
        </ul>
        <div class="action-row">
          <button :disabled="pending || list.page <= 1" @click="run(() => load(list.page - 1))">上一页</button>
          <span>第 {{ list.page }} 页</span>
          <button :disabled="pending || !list.hasMore" @click="run(() => load(list.page + 1))">下一页</button>
        </div>
      </div>
      <div class="editor-stack">
        <section class="panel">
          <h2>{{ active ? '原文记录' : '新的知识片段' }}</h2>
          <p v-if="active?.cardId">
            已确认入库。<RouterLink :to="{ name: 'library', query: { card: active.cardId } }">打开知识卡</RouterLink>
          </p>
          <!--
            已入库且无可见成品时保留原文，告知为何没有详情链接。
            重新加工作用在新副本，不从这里解锁原始记录。
            新问答由用户编写，旧成品的附件和排期不进入新稿。
            写入期间停用入口，以免同一界面反复触发。
          -->
          <div v-else-if="active?.note.status === 'CONVERTED'" class="next-step">
            <p>原文已保留，关联的知识卡已删除。</p>
            <button class="primary" type="button" :disabled="pending" @click="run(rework)">用这条原文重新加工</button>
          </div>
          <!--
            原文保存的主要按钮不触发 AI。
            复选框表达以后是否可以主动发送。
            未入库状态才支持软删除和继续加工。
            已入库时按钮不可用，并提供成品入口。
            这样用户能沿清楚的状态完成整理。
          -->
          <form class="editor" @submit.prevent="run(saveNote)">
            <fieldset :disabled="pending || active?.note.status === 'CONVERTED' || uploading">
              <label>知识标题<input v-model="form.title" required maxlength="200" /></label>
              <label>原始内容<textarea v-model="form.original" required maxlength="20000" rows="6" /></label>
              <label>原文分类<input v-model="form.category" maxlength="200" /></label>
              <!--
                自动分类在 S1 是用户的收集偏好。
                开始人工处理时提供一个可修改的默认类型。
                入库之前才需要用户确认类型与问答。
                用复选框明确推送给 AI 的后续授权状态。
              -->
              <label>建议类型<select v-model="form.requestedType">
                <option value="AUTO">自动建议</option>
                <option v-for="(label, type) in memoryTypes" :key="type" :value="type">{{ label }}</option>
              </select></label>
              <label class="check"><input v-model="form.allowAi" type="checkbox" />允许日后手动发起 AI 加工</label>
              <div class="action-row">
                <button class="primary" type="submit">仅保存原文</button>
                <button v-if="active && !draft" type="button" @click="run(startDraft)">开始人工加工</button>
                <button v-if="active" type="button" @click="run(remove)">删除原文</button>
              </div>
            </fieldset>
          </form>
          <!-- 已入库内容由卡库负责，原文区只显示可执行的待加工动作。 -->
          <AiPanel v-if="active && active.note.status !== 'CONVERTED'" target="NOTE" :id="active.note.id" :version="active.note.version"
            :allowed="active.note.allowAi" :dirty="Boolean(noteDirty || draftDirty || pending)" @open-result="refreshActive(true)" />
        </section>
        <section v-if="content && draft" class="panel">
          <h2 ref="draftHeading" class="draft-heading" tabindex="-1">人工加工草稿</h2>
          <!--
            问题会在训练时先显示，帮助初学者写出可独立回忆的题目。
            参考答案和联想都属于揭晓后的内容。
            审核问题与答案后仍需自己点确认，
            草稿保存本身不会消耗学习额度。
          -->
          <p class="view-description">把知识写成一道可以独立回答的问题。训练时先看到问题，点击揭晓后才显示参考答案。</p>
          <!--
            保存草稿与确认是两个不同动作。
            确认要求实际保存，暂存表单不能绕过审核。
            上传中禁用这两个动作，避免漏绑定图片。
            成品建立后当前区域收起。
          -->
          <form class="editor" @submit.prevent="run(saveDraft)">
            <fieldset :disabled="pending">
              <ContentFields v-model="content" v-model:uploading="uploading" />
              <!--
                保存是可恢复的中间操作。
                确认才会发布正式卡与复习起点。
                未保存图像或问答时会提示提交步骤。
                用户可在卡库查看发布结果。
              -->
              <div class="action-row">
                <button :disabled="uploading" type="submit">保存草稿</button>
                <button class="primary" :disabled="uploading" type="button" @click="run(confirmDraft)">确认入库</button>
              </div>
            </fieldset>
          </form>
          <!-- 图像工具无需修改参考答案，也支持纯手工维护矢量。 -->
          <AiPanel target="DRAFT" :id="draft.id" :version="draft.version" :image-id="draft.visualAssetId"
            :allowed="active?.note.allowAi === true" :dirty="Boolean(noteDirty || draftDirty || pending)"
            @open-result="refreshActive" />
        </section>
      </div>
    </div>
  </section>
</template>
