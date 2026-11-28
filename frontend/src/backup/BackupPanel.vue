<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { api, apiUrl } from '../api/business'
import { useAction } from '../common/useAction'
import { useAuthStore } from '../stores/auth'

/**
 * 预检回包是候选摘要。
 * 文件正文已在服务器暂存，确认只带凭证。
 * 日期只用于提示有效时间，由服务器最终判断是否到期。
 * 宫殿范围专用于 V6 布局，完整恢复才会替换业务记录。
 */
interface Preview {
  id: string
  scope: 'FULL' | 'PALACE'
  records: Record<string, number>
  resourceCount: number
  expiresAt: string
  warnings: string[]
}

/**
 * 这组标签用于说明覆盖范围，值直接读取服务端清单。
 * 宫殿导入没有课程数据，界面只呈现布局和新增素材。
 * 完整恢复需要显示空表，因为零条也会覆盖旧内容。
 * 内部记录键不直接显示给用户。
 */
const labels: Record<string, string> = {
  user_settings: '训练设置', asset: '素材', note: '知识原文', note_draft: '加工稿',
  knowledge_card: '知识卡', card_schedule: '复习排期', training_session: '训练会话',
  training_item: '训练题', review_log: '评分', practice_log: '实践', palace_scene: '宫殿', palace_object: '摆件',
}
/**
 * 备份在设置页独立完成，
 * 不与训练偏好和密码输入复用表单值。
 * 认证状态仍由全应用的 Pinia 维护，
 * 恢复成功时可以明确清除当前身份。
 * 路由跳转保留合法的设置回跳，
 * 避免用户在重新登录后丢失恢复结果位置。
 */
const router = useRouter()
const auth = useAuthStore()
const { pending, error, message, run } = useAction()
/**
 * 新文件的预检开始时清除旧候选和确认文本。
 * 用户不会看到上一次的结果却确认了另一个文件。
 * 同一组件的操作用共享 pending 约束。
 * 下载交给浏览器，不占用这把动作锁。
 */
const candidate = ref<Preview>()
const confirmation = ref('')
// 原生输入在选择后清空，单独保留文件名让预览仍能指明候选。
// 这个显示值只来自本地 File，不作为权限凭证或写入服务端路径。
const filename = ref('')
const recoveries = ref<string[]>([])
/**
 * 数据表计数由服务端在预检后提供，
 * 显示为条目数即可解释此次覆盖影响。
 * 布局导入只会修改模型和物件，
 * 无须把不参与替换的表展示为零。
 * 完整 ZIP 的空表属于待恢复内容，
 * 因此仍显示它们的零条记录。
 */
const rows = computed(() => Object.entries(candidate.value?.records ?? {})
  .filter(([key]) => candidate.value?.scope !== 'PALACE' || ['asset', 'palace_scene', 'palace_object'].includes(key)))
const phrase = computed(() => candidate.value?.scope === 'PALACE' ? '覆盖宫殿' : '覆盖数据')

/**
 * 历史预备份在恢复完成后需重新登录才可下载。
 * 同一个 URL 生成器确保路径随部署前缀变化。
 * 浏览器直接接收附件，前端不把整个 ZIP 放进内存。
 */
function recoveryUrl(id: string) { return apiUrl(`backup/recovery/${id}`).href }

/**
 * 预备份列表按服务端顺序显示，
 * 用户无需自行记住成功恢复的编号。
 * 未完成的凭证不能作为恢复归档下载。
 * 请求失败用同一错误区域显示，
 * 已有设置页其他操作不会被这些结果覆盖。
 */
async function list() {
  recoveries.value = await api<string[]>('backup/recovery')
}
onMounted(() => run(list))

/**
 * 文件选择器负责把 ZIP 或旧原型文件交给正式接口。
 * 首选扩展名只决定传输媒体类型，服务器验证实际字节。
 * 原型 JSON 保持原文件正文，应用在服务端转换。
 * 清空选择器可让用户修正文件后重新选取同一个名称。
 */
function inspect(event: Event) {
  /**
   * 浏览器只处理当前选择的文件，
   * 取消选择时不发网络请求。
   * 清空 input 可在修正 ZIP 后选回同一文件。
   * 确认操作所用候选在新上传开始时重置，
   * 即使新文件无效也无法确认先前候选。
   */
  const element = event.target as HTMLInputElement
  const file = element.files?.[0]
  element.value = ''
  if (!file) return
  candidate.value = undefined
  confirmation.value = ''
  filename.value = file.name
  return run(async () => {
    const type = file.name.toLowerCase().endsWith('.json') ? 'application/json' : 'application/zip'
    /**
     * 用 Blob 包装原文件而不改写字节，
     * 服务器能按原始内容计算摘要。
     * 正规 ZIP 可以比普通小图更大，
     * 因此该入口用预定的原始媒体类型。
     * 请求仍经统一的同源认证层，
     * 部署前缀和写入令牌自动包含。
     */
    candidate.value = await api<Preview>('backup/import/validate', 'POST', file.slice(0, file.size, type))
  })
}

/**
 * 先检查明确输入的操作语句，再消耗预检凭证。
 * 失败仍保留候选以便恢复前的临时忙碌可以重试。
 * 成功响应来自已提交的事务，随后清理本地认证。
 * 登录页重新读取服务器数据，避免旧窗口状态继续复用。
 */
async function apply() {
  if (!candidate.value || confirmation.value.trim() !== phrase.value) return
  await api<{ recoveryBackupId: string }>(`backup/import/${candidate.value.id}/apply`, 'POST')
  /**
   * 只能在服务器已经响应成功后清除前端会话，
   * 失败时用户可保留候选继续操作。
   * 路由参数附在设置回跳内，
   * 重新登录后可展示这次恢复完成的提示。
   * 目标账号及密码由该实例自己的登录页验证，
   * 不会从 ZIP 继承源实例的会话。
   */
  auth.clear()
  await router.replace({ name: 'login', query: { next: '/settings?restored=1' } })
}

/**
 * 下载入口仍是普通 GET，只在已登录页面产生。
 * 成功恢复后回跳设置时展示一次结果。
 * 清理状态只针对用户主动取消的预检。
 */
function cancel() {
  candidate.value = undefined
  confirmation.value = ''
  filename.value = ''
  message.value = ''
}
</script>

<template>
  <section class="panel backup-panel">
    <h2>备份与恢复</h2>
    <p class="muted">完整 ZIP 包含知识、训练历史、宫殿和媒体。恢复会沿用本实例的账号。</p>
    <p v-if="$route.query.restored === '1'" class="notice" role="status">恢复完成。恢复前的 ZIP 可在下方下载。</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <!-- 下载保留原生附件行为；上传完成后只显示待确认摘要。 -->
    <!--
      全量导出和选择待恢复文件共用清晰的动作区，
      但下载不会偷偷启动导入。
      选择器同时接受 ZIP 与旧原型 JSON，
      页面仍以服务端的预检判断实际格式。
      下载在浏览器继续写盘，
      无需 Vue 保持大文件的内存副本。
    -->
    <div class="action-row backup-actions">
      <a class="button-link" :href="apiUrl('backup/export').href" download>导出完整备份</a>
      <label class="backup-file">
        校验 ZIP 或 V6 JSON
        <input type="file" accept=".zip,.json,application/zip,application/json" :disabled="pending" @change="inspect" />
      </label>
    </div>
    <!--
      归档读写可能持续到压缩和校验完成，
      只显示真实处理中状态。
      没有得到数据大小或进度时，
      不显示推算的百分比。
      页面返回错误后控件重新启用，
      用户可以修正文件或重试。
    -->
    <p v-if="filename" class="muted backup-name">所选文件 · {{ filename }}</p>
    <p v-if="pending" class="muted" role="status">正在处理，请保留当前页面。</p>
    <!--
      预览展示真实的写入范围、素材和兼容说明。
      清单为零的表仍可能被清空，完整恢复不能漏掉这些计数。
      本地取消清走按钮所用凭证，服务端按有效期回收。
      页面不要求备份中的旧密码，避免误把账号字段当业务数据。
    -->
    <section v-if="candidate" class="backup-preview" aria-label="恢复预览">
      <h3>{{ candidate.scope === 'PALACE' ? '仅覆盖宫殿布局' : '覆盖当前业务数据' }}</h3>
      <!--
        语义化列表把数据名称和数量成对告诉辅助技术，
        并可在窄屏按宽度重排。
        所有有效计数来自已预检的正文，
        不会用当前实例的数据估计待恢复的数量。
      -->
      <dl class="backup-counts">
        <div v-for="[key, count] in rows" :key="key"><dt>{{ labels[key] ?? key }}</dt><dd>{{ count }}</dd></div>
      </dl>
      <!--
        预检过期由服务器执行，
        本地日期只说明可操作的大致期限。
        这里告知会生成预备份和结束会话，
        用户在输入确认短语以前便可了解步骤。
      -->
      <p class="muted">预检凭证有效至 {{ new Date(candidate.expiresAt).toLocaleString('zh-CN') }}。确认后会生成当前数据的预备份，并结束现有登录会话。</p>
      <ul v-if="candidate.warnings.length">
        <li v-for="warning in candidate.warnings" :key="warning">{{ warning }}</li>
      </ul>
      <!-- 明确确认实际动作，避免一个误触将源和目标反过来。 -->
      <form class="editor" @submit.prevent="run(apply)">
        <label>输入「{{ phrase }}」确认<input v-model="confirmation" maxlength="8" :disabled="pending" /></label>
        <div class="action-row">
          <button class="primary" type="submit" :disabled="pending || confirmation.trim() !== phrase">确认恢复</button>
          <button type="button" :disabled="pending" @click="cancel">取消</button>
        </div>
      </form>
    </section>
    <!--
      预备份保持私有，重新登录后从已完成的恢复条目获取。
      列表保留恢复记录 UUID，不展示内部文件系统路径。
    -->
    <section v-if="recoveries.length" class="backup-recovery">
      <h3>恢复前预备份</h3>
      <ul>
        <li v-for="id in recoveries" :key="id"><a :href="recoveryUrl(id)" download>下载预备份 <small>{{ id }}</small></a></li>
      </ul>
    </section>
  </section>
</template>
