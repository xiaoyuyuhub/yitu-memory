<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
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
  active.value = detail
  const { title, original, category, requestedType, allowAi } = detail.note
  form.value = { title, original, category, requestedType, allowAi }
  savedNote.value = JSON.stringify(form.value)
  setDraft(detail.cardId ? undefined : detail.draft ?? undefined)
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
  await load(list.value.page)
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
function refreshActive() {
  const id = active.value?.note.id
  if (id) return run(async () => {
    await open(id)
    await load(list.value.page)
  })
}
</script>

<template>
  <section class="business-view">
    <header class="view-heading"><div><h1>收集与 AI 加工</h1><p class="view-description">先保存原文，再把知识整理成可反复练习的卡片。</p></div><button :disabled="pending || uploading" @click="newNote">新建笔记</button></header>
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
            原文保存的主要按钮不触发 AI。
            复选框表达以后是否可以主动发送。
            未入库状态才支持软删除和继续加工。
            已入库时按钮不可用，并提供成品入口。
            这样用户能沿清楚的状态完成整理。
          -->
          <form class="editor" @submit.prevent="run(saveNote)">
            <fieldset :disabled="pending || Boolean(active?.cardId) || uploading">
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
          <AiPanel v-if="active && !active.cardId" target="NOTE" :id="active.note.id" :version="active.note.version"
            :allowed="active.note.allowAi" :dirty="Boolean(noteDirty || draftDirty || pending)" @open-result="refreshActive" />
        </section>
        <section v-if="content && draft" class="panel">
          <h2>人工加工草稿</h2>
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
